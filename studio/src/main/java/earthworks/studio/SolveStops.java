package earthworks.studio;

import earthworks.studio.EarthworksStudio.SolvePreview;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;

/// Coordinates solve preview and local admission failures; Studio owns report stops.
final class SolveStops implements AutoCloseable {
  private final StudioContext context;
  private static final Set<String> ACTIVE = Set.of("pending", "running", "cancelling");
  private static final Attempt NONE = new Attempt(Status.NONE, "");
  private final Map<String, Attempt> attempts = new LinkedHashMap<>();
  private String selected = "";
  private Jobs.OwnedJob job;
  private String runningElement;
  private SolvePreview preview;
  private Jobs.ProposedData proposal;
  private Registration decision;

  enum Status {
    NONE(null),
    SOLVING(SolveStanding.SOLVING),
    STOPPED(SolveStanding.STOPPED),
    EARLIER_STOP(SolveStanding.NEEDS_SOLVE),
    FAILED(SolveStanding.FAILED),
    UNAVAILABLE(SolveStanding.UNAVAILABLE);

    final SolveStanding standing;

    Status(SolveStanding standing) {
      this.standing = standing;
    }

    boolean warning() {
      return this == STOPPED || this == FAILED || this == UNAVAILABLE;
    }

    boolean dimCounts() {
      return warning() || this == EARLIER_STOP;
    }
  }

  record Attempt(Status status, String detail) {}

  private static final Attempt CURRENT_STOP = new Attempt(Status.STOPPED, "");
  private static final Attempt EARLIER_STOP = new Attempt(Status.EARLIER_STOP, "");

  SolveStops(StudioContext context) {
    this.context = context;
  }

  Attempt current(boolean legacyStore) {
    if (legacyStore) return new Attempt(Status.UNAVAILABLE, "");
    if (job != null && proposal == null && selected.equals(runningElement))
      return new Attempt(Status.SOLVING, "");
    var stop = selected.isEmpty() ? null : context.jobs().latestStop(selected).orElse(null);
    return switch (stop) {
      case CURRENT -> CURRENT_STOP;
      case EARLIER -> EARLIER_STOP;
      case null -> attempts.getOrDefault(selected, NONE);
    };
  }

  boolean running() {
    return job != null;
  }

  String busyReason() {
    return proposal == null
        ? "Wait for the current solve to finish."
        : "Review the proposed solution first.";
  }

  /// Studio owns Run, cancellation and review. An update never accepts the edit or raises a
  /// finding.
  void start(String element, Runnable changed, SolvePreview preview) {
    if (running()) throw new IllegalStateException(busyReason());
    job = context.jobs().start(Jobs.Request.forElement("earthwork", element, true));
    runningElement = element;
    this.preview = preview;
    attempts.remove(element);
    job.follow(update -> updated(element, update, changed));
    if (job != null && proposal == null) updated(element, job.current(), changed);
  }

  /// A proposed file is readable only while this exact handle and its undecided review are alive.
  private void updated(String element, Jobs.Update update, Runnable changed) {
    if (ACTIVE.contains(update.state())) {
      changed.run();
      return;
    }
    switch (update.state()) {
      case "failed" ->
          attempts.put(
              element,
              new Attempt(
                  Status.FAILED,
                  update
                      .report()
                      .map(Jobs.Report::summary)
                      .filter(text -> !text.isBlank())
                      .orElse(update.message())));
      case "legacy-store" -> attempts.put(element, new Attempt(Status.UNAVAILABLE, ""));
      default -> {}
    }
    var data = job.proposedData();
    if (data.isEmpty()) {
      releaseJob();
      changed.run();
      return;
    }
    proposal = data.orElseThrow();
    var presentation = preview;
    var result = proposal;
    result.preparePreview(() -> presentation.prepare(result));
    decision =
        proposal.onDecision(outcome -> {
          releaseJob();
          presentation.decided(outcome);
        });
    changed.run();
  }

  private void releaseJob() {
    if (decision != null) decision.close();
    decision = null;
    proposal = null;
    preview = null;
    // The host may finish offering the review after its terminal-update listeners return.
    SwingUtilities.invokeLater(job::close);
    job = null;
    runningElement = null;
  }

  void select(String element) {
    selected = element;
  }

  void checkedLegacyStore(String element, boolean present) {
    if (!present && attempts.getOrDefault(element, NONE).status() == Status.UNAVAILABLE)
      attempts.remove(element);
  }

  @Override
  public void close() {
    if (decision != null) decision.close();
    if (job != null) job.close();
  }
}
