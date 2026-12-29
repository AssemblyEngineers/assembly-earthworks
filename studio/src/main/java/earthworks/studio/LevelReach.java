package earthworks.studio;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// Owns the picker callback on the EDT. A selection, survey or binding change invalidates both the
/// cached answers and any work in flight.
final class LevelReach implements Contributions.LevelRanges, AutoCloseable {
  private final Background background;
  private final Runnable refresh;
  private final StudioLifetime lifetime;
  private final LinkedHashMap<Query, SurveyBox> waiting = new LinkedHashMap<>();
  private final Map<Query, Contributions.ReachableLevels> answers = new HashMap<>();
  private Binding binding = Binding.UNKNOWN;
  private @Nullable Selection selection;
  private @Nullable SurveyedGround survey;
  private @Nullable PadGrade grade;
  private @Nullable Flight active;
  private boolean loadingGround;

  LevelReach(Background background, Runnable refresh, StudioLifetime lifetime) {
    this.background = background;
    this.refresh = refresh;
    this.lifetime = lifetime;
  }

  private record Selection(String element, Optional<PadDesign> design, boolean current) {}

  private record Binding(Map<String, String> grades, Optional<List<Jobs.Box>> protections) {
    private static final Binding UNKNOWN = new Binding(Map.of(), Optional.empty());
  }

  private record Query(Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    int row() {
      return address.row().orElse(-1);
    }

    /// The unwritten row supplies its footprint separately from the design text.
    Optional<SurveyBox> box(PadDesign design) {
      int row = row();
      if (row >= 0 && row < design.pads().size()) return Optional.of(design.pads().get(row).box());
      return footprint.map(corners ->
          new SurveyBox(
              new SurveyBox.Cell(corners.minX(), Integer.MIN_VALUE, corners.minZ()),
              new SurveyBox.Cell(corners.maxX(), Integer.MAX_VALUE, corners.maxZ())));
    }
  }

  /// Identity also distinguishes consecutive requests for the same row and footprint.
  private static final class Flight {
    final Query query;
    @Nullable Registration work;

    Flight(Query query) {
      this.query = query;
    }
  }

  private record Result(PadGrade grade, Contributions.ReachableLevels levels) {}

  /// Waits for ground only if there is an accepted solution to read.
  void select(String element, Optional<PadDesign> design, boolean loadingGround, boolean current) {
    clear();
    selection = new Selection(element, design, current);
    this.loadingGround = loadingGround;
  }

  /// Publishes the ground from that same design read after the host delivers it on the EDT.
  void ground(@Nullable SurveyedGround next) {
    forgetCalculation();
    survey = next;
    loadingGround = false;
  }

  void clear() {
    binding = Binding.UNKNOWN;
    selection = null;
    survey = null;
    loadingGround = false;
    forgetCalculation();
  }

  private void forgetCalculation() {
    waiting.clear();
    answers.clear();
    grade = null;
    cancelActive();
  }

  private void cancelActive() {
    var cancelled = active;
    active = null;
    if (cancelled != null && cancelled.work != null) cancelled.work.close();
  }

  @Override
  public Optional<Contributions.ReachableLevels> levelRange(
      Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    return query(address, footprint, Binding.UNKNOWN);
  }

  @Override
  public Optional<Contributions.ReachableLevels> levelRange(
      Jobs.Subject address,
      Optional<Contributions.Footprint> footprint,
      Contributions.LevelSettings settings) {
    return query(address, footprint, new Binding(gradeSettings(settings), settings.protections()));
  }

  /// Only the first four settings admit an element override. Shore policy belongs to the site.
  /// Ignore unrelated values so changing a material does not restart a grade search.
  private static Map<String, String> gradeSettings(Contributions.LevelSettings settings) {
    var site = settings.groups().getOrDefault("earthworks", Map.of());
    var values = new HashMap<String, String>();
    for (var name : List.of("cut_slope", "fill_slope", "bench_every", "bench_width")) {
      var value = settings.members().getOrDefault(name, site.get(name));
      if (value == null) return Map.of();
      values.put(name, value);
    }
    for (var name : List.of("shore_hold", "shore_blend")) {
      if (!site.containsKey(name)) return Map.of();
      values.put(name, site.get(name));
    }
    return Map.copyOf(values);
  }

  private Optional<Contributions.ReachableLevels> query(
      Jobs.Subject address, Optional<Contributions.Footprint> footprint, Binding effectiveBinding) {
    if (!applies(address) || address.row().isEmpty() && footprint.isEmpty())
      return Optional.empty();
    var query = new Query(address, footprint);
    useBinding(effectiveBinding);
    var chosen = Objects.requireNonNull(selection); // applies() has checked it.
    var design = chosen.design();
    var box = design.flatMap(query::box);
    if (design.isPresent() && box.isEmpty()) return Optional.empty();
    if (binding.protections().isEmpty())
      return unchecked("Site protections are unavailable. Solve to check this pad level.");
    if (binding.grades().isEmpty())
      return unchecked("Studio needs the effective grade settings to check this pad level.");
    if (design.isEmpty()) return unchecked("Studio could not read the design for this pad level.");
    if (survey == null) return waitingForSurvey(query.row());

    var answer = answers.get(query);
    if (answer != null) return Optional.of(answer);
    if (active == null || !active.query.equals(query)) enqueue(query, box.orElseThrow());
    return Optional.empty();
  }

  /// Cancels the matching unfinished pick. A different row or footprint may already be in use.
  @Override
  public void cancelLevelRange(Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    var query = new Query(address, footprint);
    waiting.remove(query);
    if (active != null && active.query.equals(query)) {
      cancelActive();
      startNext();
    }
    if (footprint.isPresent()) answers.remove(query);
  }

  /// A new footprint takes priority over passive Inspector reads. Multiple visible rows can keep
  /// polling during a search. Deduplicate those reads and complete them in order on one grade
  /// model.
  private void enqueue(Query query, SurveyBox box) {
    if (query.footprint().isPresent()) {
      cancelActive();
      answers.keySet().removeIf(old -> old.footprint().isPresent());
      waiting.putFirst(query, box);
    } else {
      waiting.putIfAbsent(query, box);
    }
    startNext();
  }

  private void startNext() {
    if (active != null || waiting.isEmpty() || !lifetime.isOpen()) return;
    var next = waiting.pollFirstEntry();
    // Rows wait only under a selection, and forgetting it empties the queue.
    var design = Objects.requireNonNull(selection).design().orElseThrow();
    calculate(next.getKey(), next.getValue(), design);
  }

  private void useBinding(Binding effectiveBinding) {
    if (!binding.equals(effectiveBinding)) {
      forgetCalculation();
      binding = effectiveBinding;
    }
  }

  private boolean applies(Jobs.Subject address) {
    return lifetime.isOpen()
        && selection != null
        && address.element().equals(selection.element())
        && address.member().equals("pads")
        && address.field().filter("level"::equals).isPresent();
  }

  private Optional<Contributions.ReachableLevels> waitingForSurvey(int row) {
    if (loadingGround) return Optional.empty();
    return unchecked(
        PadGrade.padName(row)
            + " needs a ground survey. Solve "
            + Objects.requireNonNull(selection).element()
            + " to check its level.");
  }

  /// Only the worker builds or searches the model. The EDT hands it immutable inputs and caches the
  /// completed model for subsequent queries on the same survey.
  private void calculate(Query query, SurveyBox footprint, PadDesign design) {
    var flight = new Flight(query);
    active = flight;
    var ground = Objects.requireNonNull(survey); // No row is queued without its ground.
    var prepared = grade;
    var effective = binding;
    boolean current = Objects.requireNonNull(selection).current();
    try {
      flight.work =
          lifetime.submit(
              background,
              () -> {
                var model = prepared;
                if (model == null) {
                  var settings = PadDesign.Settings.read(effective.grades(), design.changeShore());
                  model =
                      new PadGrade(
                          design, settings, ground, current, effective.protections().orElseThrow());
                }
                return new Result(model, model.range(footprint, query.row()));
              },
              result -> {
                if (active != flight) return;
                grade = result.grade();
                finish(flight, result.levels());
              },
              failure ->
                  finish(
                      flight,
                      failure instanceof GradeWork.LimitReached
                          ? PadGrade.workLimit(query.row())
                          : new Contributions.UncheckedLevel(
                              "Studio could not check this pad level. Solve to check it.")));
    } finally {
      if (active == flight && flight.work == null) active = null;
    }
    if (active != flight) flight.work.close();
  }

  private void finish(Flight flight, Contributions.ReachableLevels result) {
    if (active != flight) return;
    active = null;
    answers.put(flight.query, result);
    startNext();
    refresh.run();
  }

  private static Optional<Contributions.ReachableLevels> unchecked(String reason) {
    return Optional.of(new Contributions.UncheckedLevel(reason));
  }

  @Override
  public void close() {
    clear();
  }
}
