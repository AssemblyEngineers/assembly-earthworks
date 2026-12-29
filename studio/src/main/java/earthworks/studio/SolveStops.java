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
import org.jspecify.annotations.Nullable;

/// Coordinates solve preview and local admission failures; Studio owns report stops.
final class SolveStops implements Registration {
  private final StudioContext context;
  private final StudioLifetime lifetime = new StudioLifetime();
  private static final Set<String> ACTIVE = Set.of("pending", "running", "cancelling");
  private static final Attempt NONE = new Attempt(Status.NONE, "");
  private final Map<String, Attempt> attempts = new LinkedHashMap<>();
  private String selected = "";
  private @Nullable Run running;

  /// The job may outlive its listeners until Studio finishes processing its last notification.
  private final class Run {
    final StudioLifetime listeners = new StudioLifetime();
    final Jobs.OwnedJob job;
    final Registration releaseJob;
    final Registration releaseListeners;
    final String element;
    final SolvePreview preview;
    boolean reviewing;

    Run(String element, SolvePreview preview) {
      this.element = element;
      this.preview = preview;
      job = context.jobs().start(Jobs.Request.forElement("earthwork", element, true));
      releaseJob = lifetime.own(job);
      releaseListeners = lifetime.own(listeners);
    }
  }

  enum Status {
    NONE(null),
    SOLVING(SolveStanding.SOLVING),
    STOPPED(SolveStanding.STOPPED),
    EARLIER_STOP(SolveStanding.NEEDS_SOLVE),
    FAILED(SolveStanding.FAILED),
    UNAVAILABLE(SolveStanding.UNAVAILABLE);

    final @Nullable SolveStanding standing;

    Status(@Nullable SolveStanding standing) {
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
    if (running != null && !running.reviewing && selected.equals(running.element))
      return new Attempt(Status.SOLVING, "");
    var stop = selected.isEmpty() ? null : context.jobs().latestStop(selected).orElse(null);
    return switch (stop) {
      case CURRENT -> CURRENT_STOP;
      case EARLIER -> EARLIER_STOP;
      case null -> attempts.getOrDefault(selected, NONE);
    };
  }

  boolean running() {
    return running != null;
  }

  String busyReason() {
    return running != null && running.reviewing
        ? "Review the proposed solution first."
        : "Wait for the current solve to finish.";
  }

  /// Studio owns Run, cancellation and review. An update never accepts the edit or raises a
  /// finding.
  void start(String element, Runnable changed, SolvePreview preview) {
    if (running()) throw new IllegalStateException(busyReason());
    var run = new Run(element, preview);
    running = run;
    attempts.remove(element);
    run.listeners.own(run.job.follow(update -> updated(run, update, changed)));
    if (running == run && !run.reviewing) updated(run, run.job.current(), changed);
  }

  /// A proposed file is readable only while this exact handle and its undecided review are alive.
  private void updated(Run run, Jobs.Update update, Runnable changed) {
    if (running != run) return;
    if (ACTIVE.contains(update.state())) {
      changed.run();
      return;
    }
    if (run.reviewing) return;
    switch (update.state()) {
      case "failed" ->
          attempts.put(
              run.element,
              new Attempt(
                  Status.FAILED,
                  update
                      .report()
                      .map(Jobs.Report::summary)
                      .filter(text -> !text.isBlank())
                      .orElse(update.message())));
      case "legacy-store" -> attempts.put(run.element, new Attempt(Status.UNAVAILABLE, ""));
      default -> {}
    }
    var data = run.job.proposedData();
    if (data.isEmpty()) {
      releaseJob(run);
      changed.run();
      return;
    }
    run.reviewing = true;
    var result = data.orElseThrow();
    result.preparePreview(() -> run.preview.prepare(result));
    run.listeners.own(result.onDecision(outcome -> decided(run, outcome)));
    changed.run();
  }

  /// A decision ends this run even if unregistering one listener fails during delivery.
  private void decided(Run run, String outcome) {
    if (running != run) return;
    try {
      releaseJob(run);
    } finally {
      run.preview.decided(outcome);
    }
  }

  /// Studio finishes processing the terminal notification before the job handle is released. Keep
  /// that release owned until it runs so shutdown can still close it immediately.
  private void releaseJob(Run run) {
    running = null;
    SwingUtilities.invokeLater(run.releaseJob::close);
    run.releaseListeners.close();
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
    running = null;
    lifetime.close();
  }
}
