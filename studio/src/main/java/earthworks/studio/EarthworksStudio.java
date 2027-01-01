package earthworks.studio;

import earthworks.studio.EarthworkOverlay.Terrain;
import earthworks.studio.SurveyBox.Cell;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Earthworks authoring and terrain review for one open Studio site. Only the host accepts edits.
public final class EarthworksStudio implements StudioModule {
  private static final String SOLVE = "solve";
  private static final String SELECT_EARTHWORK = "Select an earthwork in a local design file.";
  private static final Viewport.Overlay EMPTY = new Viewport.Overlay(List.of());
  private final StudioLifetime lifetime = new StudioLifetime();
  private List<String> drawingNotices = List.of();
  private final TerrainSection section = new TerrainSection();
  private @Nullable StudioContext context;

  // start() sets these three before Studio can reach anything that reads them.
  @SuppressWarnings("NullAway.Init")
  private EarthworkInspector inspector;

  @SuppressWarnings("NullAway.Init")
  private SolveStops stops;

  @SuppressWarnings("NullAway.Init")
  private LevelReach levelReach;

  private @Nullable Registration detailsSection;
  // Null when the selection is not one element of a local design file.
  private @Nullable SelectionRead current;
  private @Nullable FittedDrawing fittedDrawing;
  private @Nullable Unlisted unlisted;
  private @Nullable Projection displayed;
  private @Nullable SolvePreview reviewing;
  private @Nullable Section line;
  private Workspace.@Nullable Element sectionElement;
  private String message = "";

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

  /// Studio supplies the context at start, and close releases it.
  private StudioContext context() {
    return Objects.requireNonNull(context);
  }

  /// The two drawn cell centres delimit a view-only section.
  private record Section(Cell first, Cell last) {}

  /// A drawing that is not in `fits`, reported for as long as it stays selected.
  private record Unlisted(String name, Workspace.Selected drawn) {}

  /// Site and module identity are implicit in the owning Studio lifetime.
  private record ElementAddress(String file, String element) {}

  /// A folder refresh must not supersede an explicit request to open a receipt.
  private enum LegacyCheck {
    REFRESH,
    OPEN_RECEIPT
  }

  @Override
  public void start(StudioContext supplied) {
    context = supplied;
    try {
      registerContributions();
      selectionChanged(context().selection().current());
    } catch (RuntimeException | Error failure) {
      try {
        lifetime.closeAfterFailure(failure);
      } finally {
        fittedDrawing = null;
        context = null;
      }
      throw failure;
    }
  }

  /// Keep handles as soon as Studio returns them so a partially installed site can unwind.
  private void registerContributions() {
    var solve = solveAction();
    inspector =
        new EarthworkInspector(
            context().controls(),
            context().tokens(),
            solve,
            this::showLegacyGround,
            this::openRollbackReceipt);
    stops = new SolveStops(context());
    lifetime.own(stops);
    lifetime.own(context().checkpointStore(SelectedEarthwork.GROUND_DIRECTORY));
    context()
        .cellRoleNames(
            Map.of(
                Viewport.CellRole.WRITES, EarthworkOverlay.FILL_LABEL,
                Viewport.CellRole.CLEARS, EarthworkOverlay.CUT_LABEL));
    lifetime.own(
        context()
            .inspector(
                new Contributions.InspectorSection(
                    "solve-state", "Solve", inspector::stateLine, true)));
    lifetime.own(
        context()
            .inspector(
                new Contributions.InspectorSection(
                    "solve-repair", "Solve details", inspector::repair, false, true)));
    lifetime.own(context().profile("terrain-section", section));
    levelReach =
        new LevelReach(context().background(), context()::refreshActionAvailability, lifetime);
    lifetime.own(levelReach::close);
    lifetime.own(context().levelRanges(levelReach));

    registerCommands(solve);
    for (var action : inspector.repairCommands()) lifetime.own(context().action(action));

    lifetime.own(context().selection().listen(this::selectionChanged));
    lifetime.own(context().siteFiles().listenDesignChanges(this::reload));
    lifetime.own(context().tokens().listen(this::themeChanged));
  }

  /// The tool registrations provide palette actions; only Solve starts a job.
  private void registerCommands(Contributions.Action solve) {
    var toolbar = new ArrayList<String>();
    for (var command : TerrainCommand.values()) {
      var tool = command.tool(() -> unavailable(command));
      var registration = context().tool(tool);
      lifetime.own(registration);
      if (command == TerrainCommand.SECTION) {
        lifetime.own(registration.listenFinished(this::sectionFinished));
      } else if (command.fitted()) {
        lifetime.own(registration.listenFinished(finished -> fitFinished(command, finished)));
      }
      if (!command.paletteOnly()) toolbar.add(tool.actionId());
    }

    lifetime.own(context().action(solve));
    // Pad uses the host's existing Inspector member drawing flow, not a second worker tool.
    var pad =
        new Contributions.ShapeTool(
            "pad",
            "Pad",
            "Draw a pad footprint and choose a reachable level.",
            "area",
            Set.of("earthwork"),
            "pads");
    lifetime.own(context().shapeTool(pad));
    toolbar.add(1, pad.id());
    toolbar.add(solve.id());
    lifetime.own(context().toolbar(new Contributions.ToolbarGroup("tools", "Earthworks", toolbar)));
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

  /// Grade and fitted tools can start a new element after any selected design has been read. The
  /// host checks for an open, editable file.
  private Optional<String> unavailable(TerrainCommand command) {
    var readIssue = designUnavailable();
    if (readIssue.isPresent() || command == TerrainCommand.GRADE || command.fitted())
      return readIssue;
    if (selected() == null) return Optional.of(SELECT_EARTHWORK);
    if (command == TerrainCommand.SECTION && displayed == null)
      return Optional.of("Solve the selected earthwork to draw a section through its surface.");
    return Optional.empty();
  }

  private Optional<String> designUnavailable() {
    if (!lifetime.isOpen()) return Optional.of(SELECT_EARTHWORK);
    return current == null ? Optional.empty() : current.designIssue;
  }

  /// The earthwork of the current selection, once its design has been read.
  private @Nullable SelectedEarthwork selected() {
    return current == null ? null : current.earthwork;
  }

  /// Checks the selected earthwork and the ground its previous solve was made from.
  private Optional<String> solveUnavailable() {
    var readIssue = designUnavailable();
    if (readIssue.isPresent()) return readIssue;
    var selected = selected();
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
      // Solve is available only with a selected earthwork.
      var read = Objects.requireNonNull(current);
      var selected = Objects.requireNonNull(read.earthwork);
      stops.start(
          selected.name(),
          this::solveChanged,
          new SolvePreview(read.address, selected, context().siteFiles()));
    }
  }

  /// A solve may discover a legacy folder created after the selected design was read.
  private void solveChanged() {
    render();
    var selected = selected();
    if (selected != null
        && !selected.legacyStore()
        && stops.current(false).status() == SolveStops.Status.UNAVAILABLE) {
      Objects.requireNonNull(current).checkLegacyGround(LegacyCheck.REFRESH);
    }
  }

  /// Showing the folder can change the selection, so the check confirms the read is still current.
  private void showLegacyGround() {
    var read = current;
    if (read == null || read.earthwork == null || !read.matchesSelection()) return;
    context().siteFiles().showLegacyStore();
    read.checkLegacyGround(LegacyCheck.REFRESH);
  }

  private void openRollbackReceipt() {
    var selected = selected();
    if (selected != null && selected.legacyReceipt().orElse(null) instanceof SiteFiles.Applied)
      Objects.requireNonNull(current).checkLegacyGround(LegacyCheck.OPEN_RECEIPT);
  }

  /// The host already applied the append and may have invalidated the selection read. Retain the
  /// last prepared spans across that invalidation; only the verified append can use them.
  private void fitFinished(TerrainCommand command, Viewport.Finished finished) {
    if (!lifetime.isOpen()) return;
    var listing = FittedDrawing.listing(command, finished, fittedDrawing);
    listing
        .edit()
        .ifPresent(proposal -> context().proposedEdits().oneUndoStep(command.id, proposal));
    if (listing.edit().isPresent()) unlisted = null;
    listing.unlisted().ifPresent(name -> unlisted = new Unlisted(name, finished.after()));
    render();
  }

  private void sectionFinished(Viewport.Finished finished) {
    if (!lifetime.isOpen()) return;
    var elements = finished.after().elements();
    if (elements.size() != 1) return;
    var points = finished.points();
    line = new Section(cell(points.getFirst()), cell(points.getLast()));
    sectionElement = elements.getFirst();
    context().showProfile();
    if (displayed != null) showSection();
  }

  private static Cell cell(Workspace.Point point) {
    return new Cell((long) point.x(), (long) point.y(), (long) point.z());
  }

  /// A section is local to one element. Retained reports, unlike the line, belong to their element.
  private void selectionChanged(Workspace.Selected selection) {
    if (!lifetime.isOpen()) return;
    var elements = selection.elements();
    if (sectionElement != null
        && (elements.size() != 1
            || !sectionElement.id().equals(elements.getFirst().id())
            || !sectionElement.file().equals(elements.getFirst().file()))) {
      line = null;
      sectionElement = null;
    }
    if (unlisted != null && !sameElements(unlisted.drawn(), selection)) unlisted = null;
    stops.select(elements.size() == 1 ? elements.getFirst().id() : "");
    reload();
  }

  /// Compares names and files, because solve facts change while an element stays selected.
  private static boolean sameElements(Workspace.Selected first, Workspace.Selected second) {
    return first.elements().stream()
        .map(element -> new ElementAddress(element.file().orElse(""), element.id()))
        .toList()
        .equals(
            second.elements().stream()
                .map(element -> new ElementAddress(element.file().orElse(""), element.id()))
                .toList());
  }

  /// Closing the previous selection's read cancels every result it could still deliver.
  private void reload() {
    if (!lifetime.isOpen()) return;
    if (current != null) current.close();
    current = null;
    section.publish(List.of());
    levelReach.clear();
    displayed = null;
    drawingNotices = List.of();
    shading.show(EMPTY);
    workLimit.show(EMPTY);
    kept.show(EMPTY);
    message = "";

    var elements = context().selection().current().elements();
    if (elements.size() != 1 || elements.getFirst().file().isEmpty()) {
      render();
      return;
    }
    var element = elements.getFirst();
    String path = element.file().orElseThrow();
    // The files of a locked library, which is no place to draw: a site and a world keep them here.
    if (path.startsWith(".ae/") || path.startsWith(".ae-world/")) {
      render();
      return;
    }
    current = new SelectionRead(new ElementAddress(path, element.id()));
    render();
    if (lifetime.isOpen()) current.readDesign(element);
  }

  /// The reads and saved projection of one selected element. Reload opens one per selection or
  /// design change and closes the one it replaces, and the module's lifetime closes the last.
  /// Closing cancels every read the selection started, so a late design, saved terrain, receipt or
  /// section result is dropped rather than applied to a later selection. A pending solve review is
  /// not part of it: [SolvePreview] keeps its own address.
  private final class SelectionRead {
    private final ElementAddress address;
    private final StudioLifetime reads = new StudioLifetime();
    private final Registration ownership = lifetime.own(reads);
    // Why the design tools cannot use this selection yet; empty once the design has been read.
    private Optional<String> designIssue =
        Optional.of("Wait for Studio to read the selected design file.");
    private @Nullable SelectedEarthwork earthwork;
    private @Nullable Projection saved;
    private @Nullable Registration legacyReading;
    private @Nullable Registration sectionReading;

    private SelectionRead(ElementAddress address) {
      this.address = address;
    }

    /// Text this module cannot interpret leaves nothing to show; the engine reports the syntax.
    private void readDesign(Workspace.Element element) {
      SiteFiles files = context().siteFiles();
      reads.submit(
          context().background(),
          () -> SelectedEarthwork.read(files, address.file(), element),
          result -> {
            designIssue = Optional.empty();
            if (result instanceof Reading.Loaded ready) {
              fittedDrawing = ready.drawing();
              loaded(ready.earthwork());
              return;
            }
            if (result instanceof Reading.Absent absent && !absent.unlisted()) unlisted = null;
            if (result == Reading.Unseen.UNREADABLE)
              designIssue =
                  Optional.of(
                      "This design file has a syntax error. Fix it to use the Earthworks tools.");
            render();
          },
          failure -> {
            designIssue =
                Optional.of(
                    "Studio could not read the selected design file. Check its permissions or"
                        + " use a smaller design file.");
            failed(failure);
          });
    }

    /// Shows the design's limits at once, then reads the saved terrain the engine reported.
    private void loaded(SelectedEarthwork loaded) {
      stops.checkedLegacyStore(loaded.name(), loaded.legacyStore());
      earthwork = loaded;
      var terrain = savedTerrain(loaded);
      levelReach.select(
          loaded.name(),
          loaded.reach(),
          terrain.isPresent(),
          terrain.filter(t -> t == Terrain.CURRENT).isPresent());
      var limits = EarthworkOverlay.boxes(loaded.limits(), "cad-selection");
      var keeps = EarthworkOverlay.boxes(loaded.keeps(), "cad-protection");
      var notices = new ArrayList<String>();
      if (limits.isEmpty()) notices.add("The areas are too large to draw.");
      if (keeps.isEmpty()) notices.add("The keep areas are too large to draw.");
      drawingNotices = List.copyOf(notices);
      workLimit.show(limits.orElse(EMPTY));
      kept.show(keeps.orElse(EMPTY));
      publishTerrain();
      if (!lifetime.isOpen() || terrain.isEmpty()) return;
      SiteFiles files = context().siteFiles();
      reads.submit(
          context().background(),
          () -> {
            byte[] solved = loaded.solvedBytes(files);
            var projection = project(loaded, solved).orElseThrow();
            return new Saved(projection, loaded.survey(files, solved));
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

    /// Selection notifications can be delayed. A matching name in another file is another address.
    private boolean matchesSelection() {
      if (!lifetime.isOpen() || this != current) return false;
      var elements = context().selection().current().elements();
      if (elements.size() != 1) return false;
      var element = elements.getFirst();
      return address.element().equals(element.id())
          && element.file().filter(address.file()::equals).isPresent();
    }

    /// Only the latest receipt check may publish receipt evidence or open a receipt. A refresh
    /// never replaces a check in flight; opening a receipt always does.
    private void checkLegacyGround(LegacyCheck check) {
      if (earthwork == null || !matchesSelection()) return;
      if (legacyReading != null) {
        if (check == LegacyCheck.REFRESH) return;
        legacyReading.close();
      }
      String element = earthwork.name();
      var files = context().siteFiles();
      legacyReading =
          reads.submit(
              context().background(),
              () ->
                  files.legacyStorePresent()
                      ? Optional.of(files.appliedReceipt(element))
                      : Optional.<SiteFiles.AppliedReceipt>empty(),
              receipt -> {
                legacyReading = null;
                if (!matchesSelection()) return;
                if (receipt.isEmpty()) {
                  reload();
                  return;
                }
                var evidence = receipt.orElseThrow();
                // The check began with an earthwork, and a selection never loses it.
                var verified = Objects.requireNonNull(earthwork).withLegacyReceipt(evidence);
                earthwork = verified;
                render();
                if (check == LegacyCheck.OPEN_RECEIPT
                    && evidence instanceof SiteFiles.Applied applied
                    && legacyReading == null
                    && earthwork == verified
                    && matchesSelection()) revealReceipt(files, applied);
              },
              failure -> {
                legacyReading = null;
                if (matchesSelection()) failed(failure);
              });
    }

    /// If Studio cannot navigate to this receipt, hand over only its exact recorded command.
    private void revealReceipt(SiteFiles files, SiteFiles.Applied receipt) {
      if (!files.openReceipt(receipt.receiptId()) && matchesSelection())
        receipt.rollbackCommand().ifPresent(clipboard);
    }

    /// Replaces any obsolete trace before tracing the displayed surface between the endpoints.
    private void traceSection(Section requested, Projection shown) {
      cancelSection();
      section.publish(List.of());
      if (!lifetime.isOpen()) return;
      sectionReading =
          reads.submit(
              context().background(),
              () ->
                  TerrainSection.along(
                      shown.surface(), requested.first(), requested.last(), shown.terrain()),
              trace -> {
                section.publish(trace.lines());
                message = trace.guidance();
                render();
              },
              EarthworksStudio.this::failed);
    }

    private void cancelSection() {
      if (sectionReading != null) sectionReading.close();
      sectionReading = null;
    }

    private void close() {
      ownership.close();
    }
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
    private final ElementAddress address;
    private final SelectedEarthwork earthwork;
    private final SiteFiles files;
    private @Nullable Projection side;
    private boolean decided;

    private SolvePreview(ElementAddress address, SelectedEarthwork earthwork, SiteFiles files) {
      this.address = address;
      this.earthwork = earthwork;
      this.files = files;
    }

    /// Studio calls in the background before it opens the Review card.
    Jobs.Preview prepare(Jobs.ProposedData result) throws Exception {
      var surface = FrozenSurface.read(result.read(SelectedEarthwork.MAX_SOLVED_BYTES));
      var before = readSaved(earthwork, files);
      var difference = TerrainComparison.of(surface, before.map(Projection::surface));
      var after =
          new Projection(
              surface, Terrain.PROPOSED, EarthworkOverlay.displacement(surface, Terrain.PROPOSED));

      var bareGround = new Viewport.Overlay(List.of(), List.of(), "Before: ground only");
      return new Jobs.Preview(
          before.map(Projection::overlay).orElse(bareGround),
          after.overlay(),
          difference.summary(),
          difference.compact(),
          chosen -> show(result, chosen == Jobs.PreviewSide.BEFORE ? before.orElse(null) : after));
    }

    private void show(Jobs.ProposedData result, @Nullable Projection projection) {
      if (decided || !lifetime.isOpen() || !result.pending()) return;
      reviewing = this;
      side = projection;
      if (showsCurrentSelection()) publishTerrain();
    }

    /// Compares addresses by value, so the same element selected again shows this review.
    private boolean showsCurrentSelection() {
      return current != null && address.equals(current.address);
    }

    /// Acceptance invalidates this element only. Studio's design and selection notifications drive
    /// any refresh of another element affected by the commit.
    void decided(String outcome) {
      decided = true;
      if (!lifetime.isOpen()) return;
      if (reviewing == this) reviewing = null;
      if (!showsCurrentSelection()) {
        render();
        return;
      }
      if (outcome.equals("accepted")) reload();
      else publishTerrain();
    }
  }

  /// The Inspector and Profile follow the same selected revision as the world preview.
  private void publishTerrain() {
    var saved = current == null ? null : current.saved;
    var compared =
        reviewing != null && selected() != null && reviewing.showsCurrentSelection()
            ? reviewing
            : null;
    var shown = compared != null ? compared.side : saved;
    shading.show(compared != null || saved == null ? EMPTY : saved.overlay());
    if (displayed != shown) {
      displayed = shown;
      message = "";
      if (line != null && shown != null) showSection();
      else {
        if (current != null) current.cancelSection();
        section.publish(List.of());
      }
    }
    render();
  }

  /// A displayed surface always belongs to the current selection, which owns the trace.
  private void showSection() {
    if (lifetime.isOpen() && current != null && displayed != null && line != null)
      current.traceSection(line, displayed);
  }

  private void failed(Throwable failure) {
    message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
    render();
  }

  private void themeChanged() {
    if (!lifetime.isOpen()) return;
    inspector.themeChanged();
    render();
  }

  private void render() {
    if (!lifetime.isOpen()) return;
    var notices = new ArrayList<>(drawingNotices);
    if (displayed != null && displayed.shade().isEmpty())
      notices.add("The cut and fill are too large to draw.");
    var selected = selected();
    var attempt = stops.current(selected != null && selected.legacyStore());
    String groundIssue =
        selected != null && selected.ground() == SelectedEarthwork.GroundRead.UNREADABLE
            ? groundReadMessage(selected)
            : "";
    if (!message.isEmpty()) notices.add(message);
    if (unlisted != null)
      notices.add(
          unlisted.name()
              + " is not in fits. Add it to fits on the earthwork that should include it.");
    inspector.render(
        new EarthworkInspector.Snapshot(
            selected,
            displayed == null ? null : displayed.surface(),
            displayed == null ? Terrain.CURRENT : displayed.terrain(),
            attempt,
            groundIssue,
            List.copyOf(notices)));
    showDetailsSection(!notices.isEmpty());
    if (lifetime.isOpen()) {
      context().publishSolveStatus(inspector.solveStatus());
      context().refreshActionAvailability();
    }
  }

  /// An empty section has no registration, so the host cannot show a heading on its own.
  private void showDetailsSection(boolean hasNotices) {
    if (hasNotices && detailsSection == null) {
      detailsSection =
          lifetime.own(
              context()
                  .inspector(
                      new Contributions.InspectorSection(
                          "details", "Earthworks details", inspector::panel)));
    } else if (!hasNotices && detailsSection != null) {
      var previous = detailsSection;
      detailsSection = null;
      previous.close();
    }
  }

  /// Replacing a snapshot invalidates the host viewport even if the camera is stationary.
  private final class Layer {
    private final String id;
    private Viewport.Overlay snapshot = EMPTY;
    private @Nullable Registration registration;

    Layer(String id) {
      this.id = id;
    }

    /// Swaps the immutable drawing registration; empty layers never invalidate action state.
    void show(Viewport.Overlay next) {
      if (next == snapshot) return;
      if (registration != null) {
        var previous = registration;
        registration = null;
        previous.close();
      }
      if (!next.primitives().isEmpty() || !next.caption().isEmpty())
        registration = lifetime.own(context().overlay(id, () -> next));
      snapshot = next;
    }
  }

  @Override
  public void close() {
    fittedDrawing = null;
    try {
      lifetime.close();
    } finally {
      context = null;
    }
  }
}
