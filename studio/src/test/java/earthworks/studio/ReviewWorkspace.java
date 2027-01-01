package earthworks.studio;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// Runs the real module against the checked-in grade fixture. All registries reject ID collisions.
final class ReviewWorkspace implements StudioContext {
  private final Path root = TestWorld.assembly(Path.of("fixture"));
  final Map<String, Contributions.Action> actions = new LinkedHashMap<>();
  final Map<String, Viewport.Tool> tools = new LinkedHashMap<>();
  final Map<String, ProfileSource> profiles = new LinkedHashMap<>();
  private final Map<String, Consumer<Viewport.Finished>> completed = new LinkedHashMap<>();
  final Map<String, Supplier<Viewport.Overlay>> overlays = new LinkedHashMap<>();
  final List<String> stores = new ArrayList<>();
  final List<Contributions.ToolbarGroup> groups = new ArrayList<>();
  final List<Contributions.ShapeTool> shapeTools = new ArrayList<>();
  Contributions.LevelRanges levelRanges;
  Optional<Contributions.LevelSettings> boundSettings = Optional.empty();
  final List<String> drawnMembers = new ArrayList<>();
  final List<Contributions.InspectorSection> sections = new ArrayList<>();
  final List<String> controlRows = new ArrayList<>();
  Map<Viewport.CellRole, String> cellRoleNames = Map.of();
  final List<Workspace.CameraPlace> moves = new ArrayList<>();
  final List<Jobs.Request> requests = new ArrayList<>();
  private final Tokens tokens;
  private Workspace.Selected selected =
      new Workspace.Selected(
          List.of(
              new Workspace.Element(
                  "grade",
                  Optional.of("grade.ae"),
                  Map.of("solved", Workspace.SolveState.CURRENT))));
  private final Map<String, String> buffers = new LinkedHashMap<>();
  private final List<Consumer<Workspace.Selected>> selections = new ArrayList<>();
  private final List<Runnable> changes = new ArrayList<>();
  private final Map<String, List<Consumer<List<Workspace.Finding>>>> watchers =
      new LinkedHashMap<>();
  private final Map<String, List<Workspace.Finding>> findings = new LinkedHashMap<>();
  private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
  private final ArrayDeque<Runnable> deliveries = new ArrayDeque<>();
  // A host may already have dequeued a result for delivery when the module cancels its read.
  private boolean deliversCancelledResults;
  private Job active;
  private String finishingTool;
  final List<ProposedEdits.Proposal> drawingEdits = new ArrayList<>();
  Runnable availability = () -> {};
  Runnable toolbarRemoved = () -> {};
  Runnable decisionRemoved = () -> {};
  final Map<String, byte[]> binary = new LinkedHashMap<>();
  IOException directoryReadFailure;
  boolean legacyStore;
  int shownLegacyStore;
  final Map<String, SiteFiles.AppliedReceipt> appliedReceipts = new LinkedHashMap<>();
  final List<String> openedReceipts = new ArrayList<>();
  boolean receiptViewAvailable = true;
  private Jobs.Preview review;
  Optional<Contributions.SolveStatus> solveStatus = Optional.empty();
  private int profileOpens;
  private long sourceRevision;
  private long solveRevision;
  private String stoppedElement;
  private String runningElement;
  private static final Registration NO_SUBSCRIPTION = () -> {};

  ReviewWorkspace(Tokens tokens) {
    this.tokens = tokens;
  }

  @Override
  public Registration levelRanges(Contributions.LevelRanges ranges) {
    levelRanges = ranges;
    return () -> levelRanges = null;
  }

  void select(String name, String path) {
    select(name, path, Map.of());
  }

  void select(String name, String path, Map<String, Workspace.SolveState> solved) {
    selected =
        new Workspace.Selected(List.of(new Workspace.Element(name, Optional.of(path), solved)));
    for (var listener : List.copyOf(selections)) listener.accept(selected);
  }

  void buffer(String path, String text) {
    if (!text.equals(buffers.put(path, text))) sourceRevision++;
    for (var listener : List.copyOf(changes)) listener.run();
  }

  void siteFilesChanged() {
    for (var listener : List.copyOf(changes)) listener.run();
  }

  void findings(String element, List<Workspace.Finding> next) {
    findings.put(element, next);
    for (var listener : List.copyOf(watchers.getOrDefault(element, List.of())))
      listener.accept(next);
  }

  @Override
  public void publishSolveStatus(Optional<Contributions.SolveStatus> status) {
    solveStatus = status;
  }

  @Override
  public void cellRoleNames(Map<Viewport.CellRole, String> names) {
    cellRoleNames = Map.copyOf(names);
  }

  @Override
  public void refreshActionAvailability() {
    availability.run();
  }

  @Override
  public Registration pane(Contributions.Pane pane) {
    throw new AssertionError("Unexpected pane");
  }

  @Override
  public Registration toolbar(Contributions.ToolbarGroup group) {
    groups.add(group);
    return () -> {
      groups.remove(group);
      toolbarRemoved.run();
    };
  }

  @Override
  public Registration inspector(Contributions.InspectorSection section) {
    sections.add(section);
    return () -> sections.remove(section);
  }

  @Override
  public Registration action(Contributions.Action action) {
    if (actions.putIfAbsent(action.id(), action) != null) throw new AssertionError(action.id());
    return () -> actions.remove(action.id());
  }

  @Override
  public Controls controls() {
    return new ReviewControls(controlRows);
  }

  private static final class ReviewControls implements Controls {
    private final List<String> rows;

    ReviewControls(List<String> rows) {
      this.rows = rows;
    }

    @Override
    public Controls.NumberField number(String name, long value, String unit) {
      return unused();
    }

    @Override
    public Controls.RatioField ratio(String name, String value, String unit) {
      return unused();
    }

    @Override
    public Controls.CoordinateField coordinate(String name, long x, long y, long z) {
      return unused();
    }

    @Override
    public Controls.BoxField box(
        String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
      return unused();
    }

    @Override
    public Controls.ValueSource valueSource(
        javax.swing.JComponent field, Controls.Source source, Runnable reset) {
      return unused();
    }

    @Override
    public <T> Controls.SegmentedChoice<T> segmented(
        String name, List<Controls.Option<T>> options, T value) {
      return unused();
    }

    @Override
    public <T> Controls.DescribedMenu<T> menu(
        String name, List<Controls.Option<T>> options, T value) {
      return unused();
    }

    @Override
    public Controls.ReferenceList referenceList(String name) {
      return unused();
    }

    @Override
    public Controls.FormRow row(String label, javax.swing.JComponent field) {
      rows.add(label);
      var panel = new javax.swing.JPanel(new java.awt.BorderLayout());
      panel.setOpaque(false);
      panel.add(field, java.awt.BorderLayout.CENTER);
      var meta = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 0, 0));
      meta.setOpaque(false);
      panel.add(meta, java.awt.BorderLayout.EAST);
      var message = new javax.swing.JLabel();
      message.setVisible(false);
      panel.add(message, java.awt.BorderLayout.SOUTH);
      return new Controls.FormRow() {
        @Override
        public javax.swing.JComponent component() {
          return panel;
        }

        @Override
        public void setMeta(javax.swing.JComponent component) {
          meta.removeAll();
          if (component != null) meta.add(component);
          meta.revalidate();
          meta.repaint();
        }

        @Override
        public void setMessage(String text) {
          message.setText(text);
          message.setVisible(text != null && !text.isBlank());
        }
      };
    }

    private static <T> T unused() {
      throw new AssertionError("Unexpected Inspector control");
    }
  }

  @Override
  public Registration shapeTool(Contributions.ShapeTool tool) {
    if (shapeTools.stream().anyMatch(existing -> existing.id().equals(tool.id())))
      throw new AssertionError(tool.id());
    shapeTools.add(tool);
    var declaration =
        new Contributions.Action(
            tool.id(),
            tool.title(),
            tool.description(),
            Optional.of(tool.icon()),
            Optional.empty(),
            () ->
                selected.elements().size() == 1
                    ? Optional.empty()
                    : Optional.of("Select an earthwork first"),
            () -> drawnMembers.add(tool.member()));
    var action = action(declaration);
    return () -> {
      action.close();
      shapeTools.remove(tool);
    };
  }

  @Override
  public Viewport.ToolRegistration tool(Viewport.Tool tool) {
    if (tools.putIfAbsent(tool.actionId(), tool) != null) throw new AssertionError(tool.actionId());
    return new Viewport.ToolRegistration() {
      @Override
      public Optional<String> unavailableReason() {
        return tool.unavailableReason().get();
      }

      @Override
      public void requestActivation() {
        throw new AssertionError("This test host does not start worker sessions");
      }

      @Override
      public Registration listenFinished(Consumer<Viewport.Finished> listener) {
        if (completed.putIfAbsent(tool.id(), listener) != null) throw new AssertionError(tool.id());
        return () -> completed.remove(tool.id(), listener);
      }

      @Override
      public void close() {
        if (completed.containsKey(tool.id()))
          throw new AssertionError("Module must remove the finish listener first");
        tools.remove(tool.actionId(), tool);
      }
    };
  }

  /// Delivers the worker's committed snapshot while the drawing can still add to its undo step.
  void finish(String toolId, Viewport.Finished drawing) {
    finishingTool = toolId;
    try {
      completed.get(toolId).accept(drawing);
    } finally {
      finishingTool = null;
    }
  }

  /// Lets a test retain the callback from a drawing that was already in flight at unload.
  Optional<Consumer<Viewport.Finished>> finishListener(String toolId) {
    return Optional.ofNullable(completed.get(toolId));
  }

  @Override
  public Registration overlay(String id, Supplier<Viewport.Overlay> overlay) {
    if (overlays.putIfAbsent(id, overlay) != null) throw new AssertionError(id);
    return () -> overlays.remove(id);
  }

  @Override
  public Registration profile(String id, ProfileSource source) {
    if (profiles.putIfAbsent(id, source) != null) throw new AssertionError(id);
    return () -> profiles.remove(id, source);
  }

  @Override
  public void showProfile() {
    profileOpens++;
  }

  int profileOpens() {
    return profileOpens;
  }

  @Override
  public Registration checkpointStore(String directory) {
    stores.add(directory);
    return () -> stores.remove(directory);
  }

  @Override
  public Tokens tokens() {
    return tokens;
  }

  @Override
  public ProposedEdits proposedEdits() {
    return new ProposedEdits() {
      @Override
      public void review(Proposal proposal) {
        throw new AssertionError("Unexpected review: " + proposal.title());
      }

      @Override
      public void oneUndoStep(String tool, Proposal proposal) {
        if (!tool.equals(finishingTool)) throw new AssertionError(tool);
        drawingEdits.add(proposal);
      }
    };
  }

  @Override
  public Workspace.Selection selection() {
    return new Workspace.Selection() {
      @Override
      public Workspace.Selected current() {
        return selected;
      }

      @Override
      public Registration listen(Consumer<Workspace.Selected> listener) {
        selections.add(listener);
        return () -> selections.remove(listener);
      }
    };
  }

  @Override
  public Workspace.Findings findings() {
    return new Workspace.Findings() {
      @Override
      public List<Workspace.Finding> current(String element) {
        return findings.getOrDefault(element, List.of());
      }

      @Override
      public Registration listen(String element, Consumer<List<Workspace.Finding>> listener) {
        var listeners = watchers.computeIfAbsent(element, _ -> new ArrayList<>());
        listeners.add(listener);
        return () -> listeners.remove(listener);
      }
    };
  }

  @Override
  public Workspace.Camera camera() {
    return new Workspace.Camera() {
      @Override
      public Workspace.CameraPlace current() {
        return moves.getLast();
      }

      @Override
      public Registration listen(Consumer<Workspace.CameraPlace> listener) {
        return NO_SUBSCRIPTION;
      }

      @Override
      public void requestMove(Workspace.CameraPlace place) {
        moves.add(place);
      }
    };
  }

  @Override
  public SiteFiles siteFiles() {
    return new SiteFiles() {
      @Override
      public String readText(String file) throws IOException {
        return Files.readString(root.resolve(file), StandardCharsets.UTF_8);
      }

      @Override
      public String readDesignText(String file) throws IOException {
        return readDesignText(file, Integer.MAX_VALUE);
      }

      @Override
      public String readDesignText(String file, int maxChars) throws IOException {
        return readEffectiveDesignText(file, maxChars);
      }

      @Override
      public byte[] readBytes(String file, int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative byte limit");
        if (binary.containsKey(file)) {
          byte[] bytes = binary.get(file);
          if (bytes.length > maxBytes) throw new IOException(file + " exceeds the display limit.");
          return bytes.clone();
        }
        try (var in = Files.newInputStream(root.resolve(file))) {
          byte[] bytes = in.readNBytes(maxBytes);
          if (in.read() != -1) throw new IOException(file + " exceeds the display limit.");
          return bytes;
        }
      }

      @Override
      public boolean legacyStorePresent() {
        if (SwingUtilities.isEventDispatchThread()) throw new AssertionError("Store check on EDT");
        return legacyStore;
      }

      @Override
      public void showLegacyStore() {
        if (!SwingUtilities.isEventDispatchThread())
          throw new AssertionError("Legacy folder opened off EDT");
        shownLegacyStore++;
      }

      @Override
      public SiteFiles.AppliedReceipt appliedReceipt(String element) {
        if (SwingUtilities.isEventDispatchThread()) throw new AssertionError("Receipt read on EDT");
        return appliedReceipts.getOrDefault(element, new SiteFiles.Unknown());
      }

      @Override
      public boolean openReceipt(String receiptId) {
        if (!SwingUtilities.isEventDispatchThread())
          throw new AssertionError("Receipt opened off EDT");
        openedReceipts.add(receiptId);
        return receiptViewAvailable;
      }

      /// Lists the files put in `binary`, as the host lists a directory that exists.
      @Override
      public List<String> list(String directory) throws IOException {
        if (directoryReadFailure != null) throw directoryReadFailure;
        String prefix = directory + "/";
        var entries =
            binary.keySet().stream()
                .filter(name -> name.startsWith(prefix) && name.indexOf('/', prefix.length()) < 0)
                .sorted()
                .toList();
        if (entries.isEmpty()) throw new NoSuchFileException(directory);
        return entries;
      }

      @Override
      public Registration listenDesignChanges(Runnable listener) {
        changes.add(listener);
        return () -> changes.remove(listener);
      }
    };
  }

  /// Prefers open design buffers and reads at most one extra disk character to detect overflow.
  private String readEffectiveDesignText(String file, int maxChars) throws IOException {
    if (SwingUtilities.isEventDispatchThread()) throw new AssertionError("Read on EDT");
    if (maxChars < 0) throw new IllegalArgumentException("Negative character limit");
    if (buffers.containsKey(file)) {
      String text = buffers.get(file);
      if (text.length() > maxChars) throw new IOException(file + " exceeds the display limit.");
      return text;
    }

    try (var reader = Files.newBufferedReader(root.resolve(file), StandardCharsets.UTF_8)) {
      var text = new StringBuilder();
      char[] chunk = new char[4096];
      for (int n;
          (n =
                  reader.read(
                      chunk, 0, (int) Math.min(chunk.length, (long) maxChars - text.length() + 1)))
              >= 0; ) {
        if (n > maxChars - text.length())
          throw new IOException(file + " exceeds the display limit.");
        text.append(chunk, 0, n);
      }
      return text.toString();
    }
  }

  @Override
  public Background background() {
    return new Background() {
      @Override
      public <T> Registration submit(
          Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
        var task = new FutureTask<>(work);
        var delivery = new Delivery();
        workers.add(() -> {
          var worker = Thread.startVirtualThread(task);
          try {
            worker.join();
          } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
          }
          deliveries.add(() -> {
            if (delivery.closed && !deliversCancelledResults) return;
            try {
              success.accept(task.get());
            } catch (ExecutionException failed) {
              failure.accept(failed.getCause());
            } catch (InterruptedException interrupted) {
              throw new AssertionError(interrupted);
            }
          });
        });
        return () -> {
          delivery.closed = true;
          task.cancel(true);
        };
      }
    };
  }

  /// Worker completion and EDT delivery advance independently to model an overtaken read.
  private static final class Delivery {
    boolean closed;
  }

  void work() {
    workers.remove().run();
  }

  /// Delivers finished background results even after the module cancels their reads, so only the
  /// module itself can drop a late result.
  void deliverCancelledResults() {
    deliversCancelledResults = true;
  }

  void deliver() {
    if (!SwingUtilities.isEventDispatchThread()) throw new AssertionError("Delivery off EDT");
    deliveries.remove().run();
  }

  void drain() {
    while (!workers.isEmpty() || !deliveries.isEmpty()) {
      if (!deliveries.isEmpty()) deliver();
      else work();
    }
  }

  @Override
  public Jobs jobs() {
    return new Jobs() {
      @Override
      public OwnedJob start(Request request) {
        requests.add(request);
        active = new Job();
        runningElement = request.arguments().get("element");
        stoppedElement = null;
        solveRevision = sourceRevision;
        return active;
      }

      @Override
      public Optional<StopAge> latestStop(String element) {
        return element.equals(stoppedElement)
            ? Optional.of(solveRevision == sourceRevision ? StopAge.CURRENT : StopAge.EARLIER)
            : Optional.empty();
      }
    };
  }

  /// The host closes only the handle whose job or result has ended.
  private final class Job implements Jobs.OwnedJob {
    Consumer<Jobs.Update> observer;
    Offer offer;
    boolean closed;

    @Override
    public Jobs.Update current() {
      return new Jobs.Update("running", "", 0);
    }

    @Override
    public Optional<Jobs.ProposedData> proposedData() {
      return Optional.ofNullable(offer);
    }

    @Override
    public Registration follow(Consumer<Jobs.Update> listener) {
      observer = listener;
      return () -> observer = null;
    }

    @Override
    public void cancel() {
      throw new AssertionError("Unexpected cancellation");
    }

    @Override
    public void close() {
      if (closed) return;
      if (observer != null || offer != null && offer.decision != null)
        throw new AssertionError("Module must remove job and decision listeners first");
      closed = true;
      if (offer != null) {
        offer.pending = false;
        if (active == this) {
          overlays.remove("proposal-preview");
          review = null;
        }
      }
    }
  }

  boolean jobOpen() {
    return active != null && !active.closed;
  }

  void failed(String message, Optional<Jobs.Report> report) {
    active.observer.accept(new Jobs.Update("failed", message, 1, report));
  }

  void refuseLegacyStore() {
    legacyStore = true;
    active.observer.accept(new Jobs.Update("legacy-store", "old solver store", 0));
  }

  void stopped(Jobs.Stop... stops) {
    stoppedElement = runningElement;
    var report = new Jobs.Report("The solve stopped.", List.of(stops));
    active.observer.accept(new Jobs.Update("stopped", "", 1, Optional.of(report)));
  }

  /// A background read checks the offer lifetime without calling an EDT-only method.
  private final class Offer implements Jobs.ProposedData {
    final byte[] bytes;
    volatile boolean pending = true;
    Consumer<String> decision;

    Offer(byte[] bytes) {
      this.bytes = bytes;
    }

    @Override
    public byte[] read(int limit) throws IOException {
      if (SwingUtilities.isEventDispatchThread()) throw new AssertionError("Read on EDT");
      if (!pending || bytes.length > limit)
        throw new IOException("Cannot display the proposed solution.");
      return bytes.clone();
    }

    @Override
    public boolean pending() {
      if (!SwingUtilities.isEventDispatchThread())
        throw new AssertionError("Review checked off EDT");
      return pending;
    }

    @Override
    public Registration onDecision(Consumer<String> listener) {
      decision = listener;
      return () -> {
        decision = null;
        decisionRemoved.run();
      };
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      background()
          .submit(
              prepare,
              result -> {
                if (!pending) return;
                review = result;
                showReviewSide(Jobs.PreviewSide.PROPOSED);
              },
              failure -> {
                if (pending) throw new AssertionError(failure);
              });
    }
  }

  void offer(byte[] bytes) {
    active.offer = new Offer(bytes);
    active.observer.accept(
        new Jobs.Update("done", "", 1, Optional.of(new Jobs.Report("Solved", List.of()))));
  }

  Jobs.Preview review() {
    return review;
  }

  /// Captures a notification Studio may already have taken for delivery before listener removal.
  Consumer<String> reviewDecision() {
    return active.offer.decision;
  }

  void showReviewSide(Jobs.PreviewSide side) {
    var overlay = side == Jobs.PreviewSide.PROPOSED ? review.proposed() : review.before();
    overlays.put("proposal-preview", () -> overlay);
    review.shown().accept(side);
  }

  /// The host saves the offered file before notifying the module of acceptance.
  void accept(String solvedPath) {
    binary.put(solvedPath, active.offer.bytes.clone());
    decide("accepted");
  }

  void decide(String outcome) {
    var offer = active.offer;
    active.offer = null;
    offer.pending = false;
    overlays.remove("proposal-preview");
    review = null;
    offer.decision.accept(outcome);
  }

  @Override
  public void close() {
    actions.clear();
    overlays.clear();
    tools.clear();
    completed.clear();
    profiles.clear();
  }
}
