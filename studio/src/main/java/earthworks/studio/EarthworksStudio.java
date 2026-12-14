package earthworks.studio;

import earthworks.studio.EarthworkOverlay.Terrain;
import earthworks.studio.SurveyBox.Cell;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// Earthworks authoring and terrain review for one open Studio site. Only the host accepts edits.
public final class EarthworksStudio implements StudioModule {
  private static final String SOLVE = "solve";
  private static final String SELECT_EARTHWORK = "Select an earthwork in a local design file.";
  private static final Viewport.Overlay EMPTY = new Viewport.Overlay(List.of());
  private List<String> drawingNotices = List.of();
  private final TerrainSection section = new TerrainSection();
  private StudioContext context;
  private EarthworkInspector inspector;
  private SolveStops stops;
  private Registration reading;
  private Registration sectionReading;
  private Registration detailsSection;
  private SelectedEarthwork selected;
  private boolean resolving;
  private String designFailure = "";
  private boolean unreadable;
  private Projection saved;
  private Projection displayed;
  private SolvePreview reviewing;
  private Projection reviewSide;
  private Section line;
  private Workspace.Element sectionElement;
  private String message = "";
  private final LevelReach levelReach = new LevelReach();
  private final Layer workLimit = new Layer("work-limit");
  private final Layer kept = new Layer("kept-areas");
  private final Layer shading = new Layer("cut-fill");
  private final Consumer<String> clipboard;

  /// Studio creates one local authoring module per loaded site.
  public EarthworksStudio() {
    this(EarthworkInspector::copy);
  }

  EarthworksStudio(Consumer<String> clipboard) {
    this.clipboard = clipboard;
  }

  /// The two drawn cell centres delimit a view-only section.
  private record Section(Cell first, Cell last) {}

  @Override
  public void start(StudioContext supplied) {
    context = supplied;
    var solve = solveAction();
    inspector =
        new EarthworkInspector(
            context.controls(),
            context.tokens(),
            solve,
            this::showLegacyGround,
            this::copyGroundArchiveCommand,
            this::openRollbackReceipt);
    stops = new SolveStops(context);
    context.checkpointStore(SelectedEarthwork.GROUND_DIRECTORY);
    context.cellRoleNames(
        Map.of(
            Viewport.CellRole.WRITES, EarthworkOverlay.FILL_LABEL,
            Viewport.CellRole.CLEARS, EarthworkOverlay.CUT_LABEL));
    context.inspector(
        new Contributions.InspectorSection("solve-state", "Solve", inspector::stateLine, true));
    context.inspector(
        new Contributions.InspectorSection(
            "solve-repair", "Solve details", inspector::repair, false, true));
    context.profile("terrain-section", section);
    context.levelRanges(levelReach);

    // The host owns registrations and removes all contributions when the site closes.
    registerCommands(solve);
    inspector.repairCommands().forEach(context::action);

    context.selection().listen(this::selectionChanged);
    context.siteFiles().listenDesignChanges(this::reload);
    context
        .tokens()
        .listen(() -> {
          inspector.themeChanged();
          render();
        });
    selectionChanged(context.selection().current());
  }

  /// The tool registrations provide palette actions; only Solve starts a job.
  private void registerCommands(Contributions.Action solve) {
    var toolbar = new ArrayList<String>();
    for (var command : TerrainCommand.values()) {
      var tool = command.tool(() -> unavailable(command));
      var registration = context.tool(tool);
      if (command == TerrainCommand.SECTION) {
        registration.listenFinished(this::sectionFinished);
      } else if (command.fitted()) {
        registration.listenFinished(finished -> fitFinished(command, finished));
      }
      if (!command.paletteOnly()) toolbar.add(tool.actionId());
    }

    context.action(solve);
    // Pad uses the host's existing Inspector member drawing flow, not a second worker tool.
    var pad =
        new Contributions.ShapeTool(
            "pad",
            "Pad",
            "Draw a pad footprint and choose a reachable level.",
            "area",
            Set.of("earthwork"),
            "pads");
    context.shapeTool(pad);
    toolbar.add(1, pad.id());
    toolbar.add(solve.id());
    context.toolbar(new Contributions.ToolbarGroup("tools", "Earthworks", toolbar));
  }

  /// Reuse one action for the toolbar, palette and inspector.
  private Contributions.Action solveAction() {
    return new Contributions.Action(
        SOLVE,
        "Solve",
        "Propose the cut, fill and surface changes for the selected earthwork."
            + " Review the result before accepting it.",
        Optional.of("solve"),
        Optional.empty(),
        this::solveUnavailable,
        this::solve);
  }

  /// Grade and fitted tools can start a new element; the host checks for an open, editable file.
  private Optional<String> unavailable(TerrainCommand command) {
    if (command.fitted()) return Optional.empty();

    var readIssue = designUnavailable();
    if (readIssue.isPresent() || command == TerrainCommand.GRADE) return readIssue;
    if (selected == null) return Optional.of(SELECT_EARTHWORK);
    if (command == TerrainCommand.SECTION && displayed == null)
      return Optional.of("Solve the selected earthwork to draw a section through its surface.");
    return Optional.empty();
  }

  private Optional<String> designUnavailable() {
    if (resolving) return Optional.of("Wait for Studio to read the selected design file.");
    if (!designFailure.isEmpty()) return Optional.of(designFailure);
    if (unreadable)
      return Optional.of(
          "This design file has a syntax error. Fix it to use the Earthworks tools.");
    return Optional.empty();
  }

  /// Checks the selected earthwork and the ground its previous solve was made from.
  private Optional<String> solveUnavailable() {
    var readIssue = designUnavailable();
    if (readIssue.isPresent()) return readIssue;
    if (selected == null) return Optional.of(SELECT_EARTHWORK);
    if (stops.current(selected.legacyStore()).status() == SolveStops.Status.UNAVAILABLE)
      return Optional.of(
          EarthworkInspector.legacyHeadline(EarthworkInspector.legacyReceipt(selected)));
    if (stops.running()) return Optional.of(stops.busyReason());
    if (selected.solveState().isEmpty())
      return Optional.of("Wait for the engine to check the solve result.");
    if (selected.ground() == SelectedEarthwork.GroundRead.UNREADABLE)
      return Optional.of(groundReadMessage(selected));
    if (selected.solveState().orElseThrow() != Workspace.SolveState.ABSENT
        && selected.ground() == SelectedEarthwork.GroundRead.MISSING)
      return Optional.of(
          "This earthwork's saved ground is missing. Copy "
              + SelectedEarthwork.groundPath(selected.name())
              + " from the site folder where you accepted its last solve.");
    return Optional.empty();
  }

  /// Uses only a site-relative path, never the file system's exception message.
  private static String groundReadMessage(SelectedEarthwork earthwork) {
    return "Studio cannot read this earthwork's saved ground at "
        + SelectedEarthwork.groundDirectory(earthwork.name())
        + ". Check the folder's permissions.";
  }

  private void solve() {
    if (solveUnavailable().isEmpty()) {
      stops.start(
          selected.name(), this::solveChanged, new SolvePreview(selected, context.siteFiles()));
    }
  }

  /// A solve may discover a legacy folder created after the selected design was read.
  private void solveChanged() {
    render();
    if (selected != null
        && !selected.legacyStore()
        && stops.current(false).status() == SolveStops.Status.UNAVAILABLE) {
      checkLegacyGround(_ -> {});
    }
  }

  private void showLegacyGround() {
    context.siteFiles().showLegacyStore();
    checkLegacyGround(_ -> {});
  }

  private void copyGroundArchiveCommand() {
    checkLegacyGround(receipt -> {
      if (!(receipt instanceof SiteFiles.Applied)) {
        clipboard.accept(EarthworkInspector.ARCHIVE_COMMAND);
      }
    });
  }

  private void openRollbackReceipt() {
    checkLegacyGround(receipt -> {
      if (receipt instanceof SiteFiles.Applied applied
          && !context.siteFiles().openReceipt(applied.receiptId())) {
        applied.rollbackCommand().ifPresent(clipboard);
      }
    });
  }

  /// Rechecks receipt evidence before handing over a command, and drops results for old selections.
  private void checkLegacyGround(Consumer<SiteFiles.AppliedReceipt> action) {
    var requested = selected;
    if (requested == null) return;
    var files = context.siteFiles();
    context
        .background()
        .submit(
            () ->
                files.legacyStorePresent()
                    ? Optional.of(files.appliedReceipt(requested.name()))
                    : Optional.<SiteFiles.AppliedReceipt>empty(),
            receipt -> {
              if (selected != requested) return;
              if (receipt.isEmpty()) {
                reload();
                return;
              }
              var current = receipt.orElseThrow();
              selected = requested.withLegacyReceipt(current);
              render();
              action.accept(current);
            },
            this::failed);
  }

  /// The worker creates just the fitted block. Add its reference in the same undo step.
  private void fitFinished(TerrainCommand command, Viewport.Finished finished) {
    var before = finished.before().elements();
    var after = finished.after().elements();
    if (before.size() != 1 || after.size() != 1 || finished.design().isEmpty()) return;

    var source = before.getFirst();
    var fit = after.getFirst();
    var design = finished.design().orElseThrow();
    var file = Optional.of(design.file());
    if (source.id().equals(fit.id()) || !source.file().equals(file) || !fit.file().equals(file))
      return;

    DesignFile.read(design.text())
        .appendFit(source.id(), fit.id())
        .ifPresent(edited -> {
          var replacement = new ProposedEdits.Replace(design.file(), design.text(), edited);
          var proposal = new ProposedEdits.Proposal(command.resultLabel(), List.of(replacement));
          context.proposedEdits().oneUndoStep(command.id, proposal);
        });
  }

  private void sectionFinished(Viewport.Finished finished) {
    var elements = finished.after().elements();
    if (elements.size() != 1) return;
    var points = finished.points();
    line = new Section(cell(points.getFirst()), cell(points.getLast()));
    sectionElement = elements.getFirst();
    context.showProfile();
    if (displayed != null) showSection();
  }

  private static Cell cell(Workspace.Point point) {
    return new Cell((long) point.x(), (long) point.y(), (long) point.z());
  }

  /// A section is local to one element. Retained reports, unlike the line, belong to their element.
  private void selectionChanged(Workspace.Selected selection) {
    var elements = selection.elements();
    if (sectionElement != null
        && (elements.size() != 1
            || !sectionElement.id().equals(elements.getFirst().id())
            || !sectionElement.file().equals(elements.getFirst().file()))) {
      line = null;
      sectionElement = null;
    }
    stops.select(elements.size() == 1 ? elements.getFirst().id() : "");
    reload();
  }

  /// Cancelling the old read suppresses late callbacks from the previous selection or design text.
  private void reload() {
    resolving = false;
    designFailure = "";
    unreadable = false;
    if (reading != null) reading.close();
    if (sectionReading != null) sectionReading.close();
    section.publish(List.of());
    selected = null;
    saved = null;
    levelReach.clear();
    displayed = null;
    drawingNotices = List.of();
    shading.show(EMPTY);
    workLimit.show(EMPTY);
    kept.show(EMPTY);
    message = "";

    var elements = context.selection().current().elements();
    if (elements.size() != 1 || elements.getFirst().file().isEmpty()) {
      render();
      return;
    }
    var element = elements.getFirst();
    String path = element.file().orElseThrow();
    if (path.startsWith(".ae/")) {
      render();
      return;
    }
    resolving = true;
    render();
    SiteFiles files = context.siteFiles();
    reading =
        context
            .background()
            .submit(
                () -> SelectedEarthwork.read(files, path, element),
                result -> {
                  resolving = false;
                  if (result instanceof SelectedEarthwork earthwork) {
                    loaded(earthwork);
                    return;
                  }
                  // The engine reports the syntax finding; the module just has nothing to show.
                  unreadable = result == Reading.Unseen.UNREADABLE;
                  render();
                },
                failure -> {
                  resolving = false;
                  designFailure =
                      "The selected design file could not be read. Open a readable design file.";
                  failed(failure);
                });
  }

  /// Loads the saved terrain independently of the comparison; the host owns painting the latter.
  private void loaded(SelectedEarthwork earthwork) {
    stops.checkedLegacyStore(earthwork.name(), earthwork.legacyStore());
    selected = earthwork;
    var terrain = savedTerrain(earthwork);
    levelReach.design(
        earthwork.reach().orElse(null),
        terrain.isPresent(),
        terrain.filter(t -> t == Terrain.CURRENT).isPresent());
    var limits = EarthworkOverlay.boxes(earthwork.limits(), "cad-selection");
    var keeps = EarthworkOverlay.boxes(earthwork.keeps(), "cad-protection");
    var notices = new ArrayList<String>();
    if (limits.isEmpty()) notices.add("The areas are too large to draw.");
    if (keeps.isEmpty()) notices.add("The keep areas are too large to draw.");
    drawingNotices = List.copyOf(notices);
    workLimit.show(limits.orElse(EMPTY));
    kept.show(keeps.orElse(EMPTY));
    publishTerrain();
    if (terrain.isEmpty()) return;
    SiteFiles files = context.siteFiles();
    reading =
        context
            .background()
            .submit(
                () -> {
                  byte[] solved = earthwork.solvedBytes(files);
                  var projection = project(earthwork, solved).orElseThrow();
                  return new Saved(projection, earthwork.survey(files, solved));
                },
                read -> {
                  saved = read.projection();
                  levelReach.ground(read.survey().orElse(null));
                  publishTerrain();
                },
                failure -> {
                  levelReach.ground(null);
                  failed(failure);
                });
  }

  /// An immutable background projection; paint callbacks only retrieve it.
  private record Projection(
      FrozenSurface surface, Terrain terrain, Optional<Viewport.Overlay> shade) {
    Viewport.Overlay overlay() {
      return shade.orElseGet(() -> new Viewport.Overlay(List.of(), List.of(), terrain.caption));
    }
  }

  /// The saved result and the ground its solve surveyed, which only the level reach reads.
  private record Saved(Projection projection, Optional<SurveyedGround> survey) {}

  private static Optional<Terrain> savedTerrain(SelectedEarthwork earthwork) {
    return switch (earthwork.solveState().orElse(Workspace.SolveState.ABSENT)) {
      case CURRENT -> Optional.of(Terrain.CURRENT);
      case STALE -> Optional.of(Terrain.LAST_SOLVE);
      case ABSENT, INVALID -> Optional.empty();
    };
  }

  /// Reads the exact saved file corresponding to an engine-reported result.
  private static Optional<Projection> readSaved(SelectedEarthwork earthwork, SiteFiles files)
      throws Exception {
    if (savedTerrain(earthwork).isEmpty()) return Optional.empty();
    return project(earthwork, earthwork.solvedBytes(files));
  }

  private static Optional<Projection> project(SelectedEarthwork earthwork, byte[] solved)
      throws IOException {
    var terrain = savedTerrain(earthwork);
    if (terrain.isEmpty()) return Optional.empty();
    var surface = FrozenSurface.read(solved);
    var state = terrain.orElseThrow();
    return Optional.of(
        new Projection(surface, state, EarthworkOverlay.displacement(surface, state)));
  }

  /// A guarded comparison uses the original element even if the builder selects another.
  final class SolvePreview {
    private final SelectedEarthwork earthwork;
    private final SiteFiles files;

    SolvePreview(SelectedEarthwork earthwork, SiteFiles files) {
      this.earthwork = earthwork;
      this.files = files;
    }

    /// Studio calls in the background before it opens the Review card.
    Jobs.Preview prepare(Jobs.ProposedData result) throws Exception {
      var surface = FrozenSurface.read(result.read(SelectedEarthwork.MAX_SOLVED_BYTES));
      var before = readSaved(earthwork, files);
      var prior = before.map(Projection::surface);
      var after =
          new Projection(
              surface, Terrain.PROPOSED, EarthworkOverlay.displacement(surface, Terrain.PROPOSED));

      var bareGround = new Viewport.Overlay(List.of(), List.of(), "Before: ground only");
      return new Jobs.Preview(
          before.map(Projection::overlay).orElse(bareGround),
          after.overlay(),
          summary(surface, prior),
          compactSummary(surface, prior),
          side -> show(side == Jobs.PreviewSide.BEFORE ? before.orElse(null) : after));
    }

    private void show(Projection projection) {
      reviewing = this;
      reviewSide = projection;
      publishTerrain();
    }

    /// A rejection never rereads the staged bytes. Acceptance waits for the retained solve facts.
    void decided(String outcome) {
      if (reviewing == this) {
        reviewing = null;
        reviewSide = null;
      }
      if (outcome.equals("accepted")) reload();
      else publishTerrain();
    }
  }

  /// The difference leads, because that is what decides whether to accept: the totals alone make a
  /// builder compare two numbers from memory.
  private static String summary(FrozenSurface proposed, Optional<FrozenSurface> before) {
    if (before.isEmpty())
      return String.format(Locale.ROOT, "Cut %d · Fill %d", proposed.cut(), proposed.fill());
    var prior = before.orElseThrow();
    boolean cut = proposed.cut() != prior.cut();
    boolean fill = proposed.fill() != prior.fill();
    if (!cut && !fill) {
      return sameCountsDifference(proposed, prior)
          .map(difference -> difference + " · Cut " + proposed.cut() + " · Fill " + proposed.fill())
          .orElseGet(() ->
              String.format(
                  Locale.ROOT,
                  "Same result as before: cut %d, fill %d",
                  proposed.cut(),
                  proposed.fill()));
    }
    var changed = new java.util.ArrayList<String>(2);
    if (cut) changed.add(change("Cut", prior.cut(), proposed.cut()));
    if (fill) changed.add(change("Fill", prior.fill(), proposed.fill()));
    var text = String.join(" · ", changed);
    if (!cut) text += " · Cut " + proposed.cut() + " unchanged";
    if (!fill) text += " · Fill " + proposed.fill() + " unchanged";
    return text;
  }

  /// The same, without what did not change, for the narrow Review dock.
  private static String compactSummary(FrozenSurface proposed, Optional<FrozenSurface> before) {
    if (before.isEmpty())
      return String.format(Locale.ROOT, "Cut %d · Fill %d", proposed.cut(), proposed.fill());
    var prior = before.orElseThrow();
    boolean cut = proposed.cut() != prior.cut();
    boolean fill = proposed.fill() != prior.fill();
    if (!cut && !fill) return sameCountsDifference(proposed, prior).orElse("Same result as before");
    var changed = new java.util.ArrayList<String>(2);
    if (cut) changed.add(change("Cut", prior.cut(), proposed.cut()));
    if (fill) changed.add(change("Fill", prior.fill(), proposed.fill()));
    return String.join(" · ", changed);
  }

  /// What differs between two results that cut and fill the same number of cells, or empty when
  /// they write the same. Equal counts can hide cells that moved, or the same cells in other
  /// materials or with other plants, so neither counts nor heights alone say a result is the same.
  private static Optional<String> sameCountsDifference(
      FrozenSurface proposed, FrozenSurface prior) {
    long moved = FrozenSurface.cellsMoved(prior, proposed);
    if (moved > 0)
      return Optional.of(
          "Same counts, different cells: " + moved + (moved == 1 ? " cell" : " cells") + " moved");
    boolean fingerprinted = !proposed.content().isEmpty() && !prior.content().isEmpty();
    if (fingerprinted && !proposed.content().equals(prior.content()))
      return Optional.of("Same cells, different materials or plants");
    return Optional.empty();
  }

  private static String change(String name, long was, long now) {
    return name + " " + was + " → " + now;
  }

  /// The Inspector and Profile follow the same selected revision as the world preview.
  private void publishTerrain() {
    boolean comparing =
        reviewing != null && selected != null && reviewing.earthwork.name().equals(selected.name());
    var shown = comparing ? reviewSide : saved;
    shading.show(comparing || saved == null ? EMPTY : saved.overlay());
    if (displayed != shown) {
      displayed = shown;
      message = "";
      if (line != null && shown != null) showSection();
      else {
        if (sectionReading != null) sectionReading.close();
        section.publish(List.of());
      }
    }
    render();
  }

  /// Replaces any obsolete section read before publishing the trace for the current endpoints.
  private void showSection() {
    if (sectionReading != null) sectionReading.close();
    Section requested = line;
    var shown = displayed;
    section.publish(List.of());
    sectionReading =
        context
            .background()
            .submit(
                () ->
                    TerrainSection.along(
                        shown.surface(), requested.first(), requested.last(), shown.terrain()),
                trace -> {
                  section.publish(trace.lines());
                  message = trace.guidance();
                  render();
                },
                this::failed);
  }

  private void failed(Throwable failure) {
    message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
    render();
  }

  private void render() {
    var notices = new ArrayList<>(drawingNotices);
    if (displayed != null && displayed.shade().isEmpty())
      notices.add("The cut and fill are too large to draw.");
    var attempt = stops.current(selected != null && selected.legacyStore());
    String groundIssue =
        selected != null && selected.ground() == SelectedEarthwork.GroundRead.UNREADABLE
            ? groundReadMessage(selected)
            : "";
    if (!message.isEmpty()) notices.add(message);
    inspector.render(
        new EarthworkInspector.Snapshot(
            selected,
            displayed == null ? null : displayed.surface(),
            displayed == null ? Terrain.CURRENT : displayed.terrain(),
            attempt,
            groundIssue,
            List.copyOf(notices)));
    showDetailsSection(!notices.isEmpty());
    context.publishSolveStatus(inspector.solveStatus());
    context.refreshActionAvailability();
  }

  /// An empty section has no registration, so the host cannot show a heading on its own.
  private void showDetailsSection(boolean hasNotices) {
    if (hasNotices && detailsSection == null) {
      detailsSection =
          context.inspector(
              new Contributions.InspectorSection(
                  "details", "Earthworks details", inspector::panel));
    } else if (!hasNotices && detailsSection != null) {
      detailsSection.close();
      detailsSection = null;
    }
  }

  /// Replacing a snapshot invalidates the host viewport even if the camera is stationary.
  private final class Layer {
    private final String id;
    private Viewport.Overlay snapshot = EMPTY;
    private Registration registration;

    Layer(String id) {
      this.id = id;
    }

    /// Swaps the immutable drawing registration; empty layers never invalidate action state.
    void show(Viewport.Overlay next) {
      if (next == snapshot) return;
      if (registration != null) {
        registration.close();
        registration = null;
      }
      snapshot = next;
      if (!next.primitives().isEmpty() || !next.caption().isEmpty())
        registration = context.overlay(id, () -> next);
    }
  }

  @Override
  public void close() {
    if (context == null) return;
    if (reading != null) reading.close();
    if (sectionReading != null) sectionReading.close();
    showDetailsSection(false);
    if (stops != null) stops.close();
    context = null;
  }
}
