package earthworks.studio;

import static earthworks.studio.GradeSurvey.checkpoint;
import static earthworks.studio.GradeSurvey.covers;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.function.IntFunction;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;

/// Evaluates pad levels against the geometry and height evidence from an accepted survey.
final class PadGrade {
  /// How far above and below the intact ground to search before deferring to the solver.
  private static final int SEARCH = 400;

  /// Limits on one column's height from a set of fixed heights, each with whoever set it.
  private static final class Limits {
    final int[] low;
    final int[] high;
    final String[] lowBy;
    final String[] highBy;

    Limits(int count) {
      low = new int[count];
      high = new int[count];
      lowBy = new String[count];
      highBy = new String[count];
      Arrays.fill(low, Integer.MIN_VALUE);
      Arrays.fill(high, Integer.MAX_VALUE);
    }
  }

  /// Why a level fails: whoever holds the pad there, and whether the level is below what they allow
  /// (so the pad would have to rise) or above it.
  private record Blocked(String by, boolean tooLow) {}

  /// Whether the unknown shaped candidate leaves intact columns alone or changes them.
  private enum CandidateEffect {
    KNOWN,
    ASSUME_INTERVENTION
  }

  private enum ProtectedWrite {
    NONE,
    CUT,
    FILL,
    POSSIBLE_REPLACEMENT
  }

  private final PadDesign design;
  private final PadDesign.Settings settings;
  private final GradeSurvey survey;
  private final int[] cut;
  private final int[] fill;

  /// What the held ground allows at each column, by the held column that allows least.
  private final Limits anchors;

  /// Prepares the immutable grade model for a selected design and accepted survey.
  PadGrade(
      PadDesign design,
      PadDesign.Settings settings,
      SurveyedGround surface,
      boolean current,
      List<Jobs.Box> protections)
      throws InterruptedException {
    this.design = design;
    this.settings = settings;
    survey = new GradeSurvey(surface, design, settings, current, protections);
    cut = allowances(settings.cut());
    fill = allowances(settings.fill());
    anchors = anchorLimits();
  }

  /// A front only needs one flood per intact height, even when many columns hold that height.
  private Limits anchorLimits() throws InterruptedException {
    var limits = new Limits(survey.count());
    var seedsByHeight = new TreeMap<Integer, List<Integer>>();
    for (int i = 0; i < survey.count(); i++) {
      checkpoint(i);
      if (survey.held(i))
        seedsByHeight.computeIfAbsent(survey.intact(i), _ -> new ArrayList<>()).add(i);
    }
    var origin = new int[survey.count()];
    for (var entry : seedsByHeight.entrySet()) {
      var distance = survey.distances(entry.getValue(), origin);
      tighten(distance, entry.getKey(), limits, i -> survey.holder[origin[i]]);
    }
    return limits;
  }

  /// A rise becomes available at the first run that fits its exact grade and intervening benches.
  /// The longest shortest path has fewer steps than the number of columns.
  private int[] allowances(PadDesign.Slope slope) throws InterruptedException {
    int[] result = new int[survey.count()];
    long span = (long) survey.surface.maxY() - survey.surface.minY() + 1;
    int rise = 0;
    int next = 0;
    for (int run = 0; run < result.length; run++) {
      checkpoint(run);
      while (next <= run && rise < span && rise < Integer.MAX_VALUE) {
        checkpoint(rise);
        next = requiredRun(slope, rise + 1, result.length);
        if (next <= run) rise++;
      }
      result[run] = rise;
    }
    return result;
  }

  /// A run beyond the graph has no effect, so cap it before narrowing.
  private int requiredRun(PadDesign.Slope slope, int rise, int cap) {
    long benches =
        settings.benchEvery() == 0
            ? 0
            : ((long) (rise - 1) / settings.benchEvery()) * settings.benchWidth();
    var ramp =
        slope
            .run()
            .multiply(BigInteger.valueOf(rise))
            .add(slope.rise())
            .subtract(BigInteger.ONE)
            .divide(slope.rise());
    return ramp.add(BigInteger.valueOf(benches)).min(BigInteger.valueOf(cap)).intValueExact();
  }

  /// Intersects each reachable column's limits with the nearest seed's height envelope.
  private void tighten(int[] distance, int height, Limits limits, IntFunction<String> source)
      throws InterruptedException {
    for (int i = 0; i < survey.count(); i++) {
      checkpoint(i);
      if (distance[i] < 0) continue;
      int low = saturate((long) height - fill[distance[i]]);
      int high = saturate((long) height + cut[distance[i]]);
      if (low > limits.low[i]) {
        limits.low[i] = low;
        limits.lowBy[i] = source.apply(i);
      }
      if (high < limits.high[i]) {
        limits.high[i] = high;
        limits.highBy[i] = source.apply(i);
      }
    }
  }

  private List<Integer> columns(SurveyBox box) throws InterruptedException {
    var found = new ArrayList<Integer>();
    for (int i = 0; i < survey.count(); i++) {
      checkpoint(i);
      if (covers(box, survey.x(i), survey.z(i))) found.add(i);
    }
    return found;
  }

  private record FixedHeight(int level, String by) {}

  /// The other pads as written, the columns they fix and at what level.
  private final class Others {
    final Limits limits = new Limits(survey.count());
    final FixedHeight[] pins = new FixedHeight[survey.count()];

    Others(int skippedRow) throws InterruptedException {
      for (int row = 0; row < design.pads().size(); row++) {
        if (row == skippedRow) continue;
        var pad = design.pads().get(row);
        var seeds = columns(pad.box());
        if (seeds.isEmpty()) continue;
        var fixed = new FixedHeight(Math.toIntExact(pad.level()), padName(row));
        for (int i = 0; i < seeds.size(); i++) {
          checkpoint(i);
          pins[seeds.get(i)] = fixed;
        }
        tighten(survey.distances(seeds, null), fixed.level(), limits, _ -> fixed.by());
      }
    }
  }

  /// Searches only when the accepted survey and current constraints describe the pad's grade.
  Contributions.ReachableLevels range(SurveyBox footprint, int row) throws InterruptedException {
    String pad = padName(row);
    var own = columns(footprint);
    int[] distance = survey.distances(own, null);
    String areas = areaNames(footprint);
    var gap = surveyCoverageGap(footprint, own, distance, areas, pad);
    if (gap != null) return gap;

    var others = new Others(row);
    var direct = fixedLevel(own, others, row);
    var protections = survey.connectedProtections(distance);
    // A saved witness predates the supplied protection binding. Recheck any connected writes.
    if (direct instanceof Contributions.NoLevel || (direct != null && protections.isEmpty()))
      return direct;
    String reason = unmodelled(pad, distance, own, others);
    if (reason != null) return unchecked(reason);

    var search = new Search(own, distance, others, brokenWithout(others), protections, areas, pad);
    if (design.shaped() && (!survey.current || !survey.surface.complete())) {
      return rangeWithoutCandidate(search);
    }
    return search(search, CandidateEffect.KNOWN);
  }

  private record Search(
      List<Integer> own,
      int[] distance,
      Others others,
      boolean[] broken,
      List<GradeSurvey.ProtectedColumn> protections,
      String areas,
      String pad) {}

  /// On a flat survey a stale candidate's intervention is bounded by the intact surface and by
  /// treating every column as changed. The range needs to agree at both bounds.
  private Contributions.ReachableLevels rangeWithoutCandidate(Search query)
      throws InterruptedException {
    String shaping = design.fits().isEmpty() ? "repairs and smoothing" : named(design.fits());
    var unknown =
        unchecked(
            query.pad()
                + " needs an updated ground survey shaped by "
                + shaping
                + ". Solve to check its level.");
    if (!query.protections().isEmpty()) return unknown;
    int height = survey.intact(query.own().getFirst());
    for (int i = 0; i < query.distance().length; i++) {
      checkpoint(i);
      if (query.distance()[i] >= 0 && survey.intact(i) != height) return unknown;
    }
    var unchanged = search(query, CandidateEffect.KNOWN);
    var changed = search(query, CandidateEffect.ASSUME_INTERVENTION);
    return unchanged.equals(changed) ? unchanged : unknown;
  }

  /// The survey must cover both the pad and the areas its slopes can reach.
  private Contributions.UncheckedLevel surveyCoverageGap(
      SurveyBox footprint, List<Integer> own, int[] distance, String areas, String pad)
      throws InterruptedException {
    if (areas.isEmpty())
      return unchecked(
          pad + " is outside the work areas. Move it into an area to check its level.");
    if (missingFootprint(footprint, own))
      return unchecked(pad + " needs a ground survey in " + areas + ". Solve to check its level.");
    for (int i = 0; i < distance.length; i++) {
      checkpoint(i);
      if (distance[i] < 0 || survey.missingArea[i] < 0) continue;
      String missing = "Area " + (survey.missingArea[i] + 1);
      if (areas.equals(missing))
        return unchecked(
            pad + " needs a ground survey in " + missing + ". Solve to check its level.");
      return unchecked(
          "Checking "
              + pad
              + "'s level across "
              + areas
              + " needs a survey in "
              + missing
              + ". Solve to check it.");
    }
    return null;
  }

  private record Heights(long from, long to) {}

  /// The trial band includes both sides of the intact surface in this pad's connected area.
  private Heights trialHeights(int[] distance) throws InterruptedException {
    int bottom = Integer.MAX_VALUE;
    int top = Integer.MIN_VALUE;
    for (int i = 0; i < distance.length; i++) {
      checkpoint(i);
      if (distance[i] < 0) continue;
      bottom = Math.min(bottom, survey.intact(i));
      top = Math.max(top, survey.intact(i));
    }
    return new Heights(
        Math.max(survey.surface.minY(), (long) bottom - SEARCH),
        Math.min(survey.surface.maxY(), (long) top + SEARCH));
  }

  /// Visits trial heights in order. The intervention filter and tie rounding can each switch state
  /// more than once as the level moves through the surrounding candidate heights.
  private Contributions.ReachableLevels search(Search query, CandidateEffect effect)
      throws InterruptedException {
    var heights = trialHeights(query.distance());
    if (!query.protections().isEmpty() && !coversProtectedTrials(query, heights))
      return beyondTrialBand(query);

    int lowest = Integer.MAX_VALUE;
    int highest = Integer.MIN_VALUE;
    Blocked rise = null;
    Blocked sink = null;
    for (long height = heights.from(); height <= heights.to(); height++) {
      checkpoint(0);
      int level = (int) height;
      var blocked = blocked(level, query, effect);
      if (blocked == null) {
        var write = protectedWrite(level, query);
        if (write == ProtectedWrite.POSSIBLE_REPLACEMENT)
          return unchecked(
              query.pad()
                  + " may replace ground inside a site protection. Solve to check its level.");
        if (write != ProtectedWrite.NONE)
          blocked = new Blocked("the site protection", write == ProtectedWrite.CUT);
      }
      if (blocked == null) {
        if (lowest <= highest && height != (long) highest + 1)
          return unchecked(
              query.pad()
                  + " has separate bands of reachable levels in "
                  + query.areas()
                  + ". Solve to check a level.");
        lowest = Math.min(lowest, level);
        highest = level;
      } else if (blocked.tooLow()) {
        rise = blocked;
      } else if (sink == null) {
        sink = blocked;
      }
    }
    return checkedRange(query, heights, lowest, highest, rise, sink);
  }

  /// A blocked trial at the edge cannot exclude another band beyond it. The pad's exact pins must
  /// fit their areas and meet the anchor bands, including the solver's one-block tolerance.
  private boolean coversProtectedTrials(Search query, Heights heights) throws InterruptedException {
    long low = survey.surface.minY();
    long high = survey.surface.maxY();
    if (heights.from() == low && heights.to() == high) return true;
    for (int i = 0; i < query.own().size(); i++) {
      checkpoint(i);
      int column = query.own().get(i);
      low = Math.max(low, survey.minimum[column]);
      high = Math.min(high, survey.maximum[column]);
      if (!query.broken()[column]) {
        low = Math.max(low, (long) anchors.low[column] - 1);
        high = Math.min(high, (long) anchors.high[column] + 1);
      }
    }
    return low > high || (low >= heights.from() && high <= heights.to());
  }

  private Contributions.ReachableLevels checkedRange(
      Search query, Heights heights, int lowest, int highest, Blocked rise, Blocked sink) {
    // Protected searches already proved that the trial band covers every possible pad level.
    boolean complete =
        !query.protections().isEmpty()
            || (heights.from() == survey.surface.minY() && heights.to() == survey.surface.maxY());
    if (lowest > highest && complete) {
      return new Contributions.NoLevel(holds(query.pad(), rise, sink));
    }
    if (lowest > highest
        || (!complete
            && ((lowest == heights.from() && heights.from() > survey.surface.minY())
                || (highest == heights.to() && heights.to() < survey.surface.maxY()))))
      return beyondTrialBand(query);
    return new Contributions.LevelRange(lowest, highest);
  }

  private static Contributions.UncheckedLevel beyondTrialBand(Search query) {
    return unchecked(
        query.pad()
            + "'s slopes in "
            + query.areas()
            + " reach beyond the levels Studio can check. Solve to check its level.");
  }

  /// An accepted level supplies a witness when a direct pin leaves only that one candidate.
  private Contributions.ReachableLevels fixedLevel(List<Integer> own, Others others, int row)
      throws InterruptedException {
    FixedHeight fixed = null;
    for (int index = 0; index < own.size(); index++) {
      checkpoint(index);
      int i = own.get(index);
      if (isAcceptedTerracePin(row, i)) {
        // The terrace preparation doesn't depend on pad heights. Its accepted pin at this
        // column is therefore necessary, and the current solution witnesses that it works.
        int level = survey.candidate(i);
        return new Contributions.LevelRange(level, level);
      }
      var held = heldHeight(i);
      if (held != null) {
        if (disagree(fixed, held)) return conflicting(row, fixed.by(), held.by());
        fixed = held;
      }
      var other = others.pins[i];
      if (other != null) {
        if (disagree(fixed, other)) return conflicting(row, fixed.by(), other.by());
        if (fixed == null) fixed = other;
      }
    }
    if (fixed != null && hasAcceptedPad(row) && fixed.level() == design.pads().get(row).level())
      return new Contributions.LevelRange(fixed.level(), fixed.level());
    return null;
  }

  /// A pin can survive a shore blend only at intact height, where the blend moves it zero blocks.
  private FixedHeight heldHeight(int column) {
    if (survey.held(column)) return new FixedHeight(survey.intact(column), survey.holder[column]);
    if (survey.blending[column]) return new FixedHeight(survey.intact(column), "the shore blend");
    return null;
  }

  private static boolean disagree(FixedHeight first, FixedHeight second) {
    return first != null && first.level() != second.level();
  }

  private boolean isAcceptedTerracePin(int row, int column) {
    return hasAcceptedPad(row)
        && survey.terracePin(column)
        && survey.candidate(column) == design.pads().get(row).level();
  }

  /// A saved pad level witnesses feasibility only for the current design and survey.
  private boolean hasAcceptedPad(int row) {
    return survey.current && row >= 0 && row < design.pads().size();
  }

  private static Contributions.NoLevel conflicting(int row, String first, String second) {
    return new Contributions.NoLevel(
        holds(padName(row), new Blocked(first, true), new Blocked(second, false)));
  }

  /// A rectangular work area can also add an entirely disjoint strip beneath a pad.
  private boolean missingFootprint(SurveyBox footprint, List<Integer> own)
      throws InterruptedException {
    for (var area : design.areas()) {
      long width = overlapX(area, footprint);
      long depth = overlapZ(area, footprint);
      if (width <= 0 || depth <= 0) continue;
      if (width > own.size() / depth) return true;
      int counted = 0;
      for (int index = 0; index < own.size(); index++) {
        checkpoint(index);
        int i = own.get(index);
        if (covers(area, survey.x(i), survey.z(i))) counted++;
      }
      if (counted != width * depth) return true;
    }
    return false;
  }

  private String areaNames(SurveyBox footprint) {
    var names = new ArrayList<String>();
    for (int row = 0; row < design.areas().size(); row++) {
      var area = design.areas().get(row);
      if (overlapX(area, footprint) > 0 && overlapZ(area, footprint) > 0)
        names.add("Area " + (row + 1));
    }
    return named(names);
  }

  /// Returns the named shaping constraint when the surface or variable slope is not modelled.
  private String unmodelled(String pad, int[] distance, List<Integer> own, Others others)
      throws InterruptedException {
    if (!design.otherFits().isEmpty())
      return pad
          + "'s level depends on the fitted surface from "
          + named(design.otherFits())
          + ". Solve to check it.";
    int terrace = affectingTerrace(distance);
    if (terrace >= 0)
      return "Terrace "
          + (terrace + 1)
          + " can change the slopes around "
          + pad
          + ". Solve to check its level.";
    if (!design.edges().isEmpty())
      return pad
          + "'s level depends on terrace edges "
          + named(design.edges())
          + ". Solve to check it.";
    if (settings.shoreHold() >= 0 && !survey.surface.complete())
      return pad + " needs a new ground survey to check Keep the shore. Solve to check its level.";
    for (int i = 0; i < distance.length; i++) {
      checkpoint(i);
      if (distance[i] >= 0 && survey.blending[i])
        return "Shore blend can change the slopes around " + pad + ". Solve to check its level.";
    }
    if (settings.cut().steeperThanOne() || settings.fill().steeperThanOne())
      return "The slopes around " + pad + " can leave a spike or a dip. Solve to check its level.";
    if (keepNeedsReplay(distance))
      return "A keep area can affect terrain writes around " + pad + ". Solve to check its level.";
    if (!canCheckChangeLimit(distance, own, others))
      return "Height change limit can affect surrounding ground as well as "
          + pad
          + ". Solve to check its level.";
    return null;
  }

  /// A terrace matters when it can pin usable ground or change a slope within the connected area.
  private int affectingTerrace(int[] distance) throws InterruptedException {
    for (int row = 0; row < design.terraces().size(); row++) {
      var terrace = design.terraces().get(row);
      for (int i = 0; i < distance.length; i++) {
        checkpoint(i);
        if (distance[i] >= 0
            && (!survey.held(i) || terrace.overridesSlope())
            && covers(terrace.box(), survey.x(i), survey.z(i))) return row;
      }
    }
    return -1;
  }

  /// A fill on the queried pad has a known height. Off the pad its final target depends on tie
  /// rounding, and below the intact surface the saved survey does not describe the soil writes.
  private boolean keepNeedsReplay(int[] distance) throws InterruptedException {
    for (int i = 0; i < distance.length; i++) {
      checkpoint(i);
      if (distance[i] < 0 || survey.held(i)) continue;
      if (survey.lowerKeep[i] || distance[i] > 0 && survey.upperKeep[i] >= 0) return true;
    }
    return false;
  }

  /// On flat ground, clamping and averaging cannot leave the height band if every input is in it.
  private boolean canCheckChangeLimit(int[] distance, List<Integer> own, Others others)
      throws InterruptedException {
    long limit = design.maxChange();
    if (limit >= (long) survey.surface.maxY() - survey.surface.minY()) return true;
    int height = survey.intact(own.getFirst());
    for (int i = 0; i < distance.length; i++) {
      checkpoint(i);
      if (distance[i] < 0) continue;
      var pin = others.pins[i];
      if (survey.intact(i) != height
          || Math.abs((long) survey.candidate(i) - height) > limit
          || (pin != null && Math.abs((long) pin.level() - height) > limit)) return false;
    }
    return true;
  }

  /// Columns the other pads and the held ground already cannot agree on. They stop the solve
  /// whatever this pad's level, so they say nothing about this pad.
  private boolean[] brokenWithout(Others others) throws InterruptedException {
    boolean[] broken = new boolean[survey.count()];
    for (int i = 0; i < survey.count(); i++) {
      checkpoint(i);
      int low = others.limits.low[i];
      int high = others.limits.high[i];
      int base = clamp(survey.candidate(i), low, high);
      var pin = others.pins[i];
      if (pin != null || survey.intact(i) != base) {
        low = Math.max(low, anchors.low[i]);
        high = Math.min(high, anchors.high[i]);
      }
      if (pin != null && survey.held(i) && pin.level() != survey.intact(i)) broken[i] = true;
      if ((long) low - high > 1) broken[i] = true;
    }
    return broken;
  }

  /// Checks the pad's exact height first, then the joins its slopes can reach.
  private Blocked blocked(int level, Search query, CandidateEffect effect)
      throws InterruptedException {
    var footprintBlock = blockedFootprint(level, query);
    if (footprintBlock != null) return footprintBlock;

    for (int i = 0; i < survey.count(); i++) {
      checkpoint(i);
      int run = query.distance()[i];
      if (query.broken()[i] || run < 0) continue;
      var join = blockedJoin(level, query.others(), effect, i, run);
      if (join != null) return join;
    }
    return null;
  }

  /// Held ground constrains only pins and interventions. Opposing grades can round past each other
  /// by one block before the solver considers their envelopes unable to meet.
  private Blocked blockedJoin(int level, Others others, CandidateEffect effect, int i, int run) {
    var pins = pinBand(level, others, i, run);
    var band = gradeBand(pins, others, effect, i, run);
    if ((long) band.low() - band.high() <= 1) return null;

    String lowBy = band.low() > pins.low() ? anchors.lowBy[i] : others.limits.lowBy[i];
    String highBy = band.high() < pins.high() ? anchors.highBy[i] : others.limits.highBy[i];
    if (band.high() == pins.high() && (long) level + cut[run] < others.limits.high[i])
      return new Blocked(lowBy, true);
    if (band.low() == pins.low() && (long) level - fill[run] > others.limits.low[i])
      return new Blocked(highBy, false);
    return new Blocked(lowBy != null ? lowBy : highBy, level < survey.intact(i));
  }

  private record HeightBand(int low, int high) {
    int clamp(int y) {
      return PadGrade.clamp(y, low, high);
    }
  }

  private HeightBand pinBand(int level, Others others, int column, int run) {
    return new HeightBand(
        Math.max(saturate((long) level - fill[run]), others.limits.low[column]),
        Math.min(saturate((long) level + cut[run]), others.limits.high[column]));
  }

  /// The solver freezes intervention from the pin limits before tightening them with anchors.
  private HeightBand gradeBand(
      HeightBand pins, Others others, CandidateEffect effect, int i, int run) {
    boolean intervention =
        effect == CandidateEffect.ASSUME_INTERVENTION
            || run == 0
            || others.pins[i] != null
            || survey.intact(i) != pins.clamp(survey.candidate(i));
    return intervention
        ? new HeightBand(
            Math.max(pins.low(), anchors.low[i]), Math.min(pins.high(), anchors.high[i]))
        : pins;
  }

  /// A definite write rules out this level even if another column needs the soil replay.
  private ProtectedWrite protectedWrite(int level, Search query) throws InterruptedException {
    var result = ProtectedWrite.NONE;
    for (int i = 0; i < query.protections().size(); i++) {
      checkpoint(i);
      var protection = query.protections().get(i);
      int target = roundedTarget(level, query, protection.column());
      var write = writeAt(protection, target);
      if (write == ProtectedWrite.CUT || write == ProtectedWrite.FILL) return write;
      if (write == ProtectedWrite.POSSIBLE_REPLACEMENT) result = write;
    }
    return result;
  }

  /// Removal includes the intact top and excludes the retained target. Fill includes the target and
  /// excludes the intact top. A changed column can also get new soil at or below the lower of the
  /// two tops, but the survey cannot tell which material runs differ from the captured blocks.
  private ProtectedWrite writeAt(GradeSurvey.ProtectedColumn protection, int target) {
    int intact = survey.intact(protection.column());
    if (target == intact) return ProtectedWrite.NONE;
    long below = protection.highestAtOrBelowTop();
    if (target < below) return ProtectedWrite.CUT;
    if (target >= protection.lowestAboveTop()) return ProtectedWrite.FILL;
    return below == Long.MIN_VALUE ? ProtectedWrite.NONE : ProtectedWrite.POSSIBLE_REPLACEMENT;
  }

  /// Off-pad writes follow the rounded target, not either bound of the grade envelope.
  private int roundedTarget(int level, Search query, int column) {
    var pin = exactTarget(level, query, column);
    if (pin != null) return pin;
    var band = targetBand(level, query, column);
    int bounded = band.clamp(survey.candidate(column));
    return band.clamp(
        survey.roundTie(column, bounded, adjacent -> boundedTarget(level, query, adjacent)));
  }

  private int boundedTarget(int level, Search query, int column) {
    var pin = exactTarget(level, query, column);
    return pin != null ? pin : targetBand(level, query, column).clamp(survey.candidate(column));
  }

  private Integer exactTarget(int level, Search query, int column) {
    if (survey.held(column)) return survey.intact(column);
    if (query.distance()[column] == 0) return level;
    var pin = query.others().pins[column];
    return pin == null ? null : pin.level();
  }

  private HeightBand targetBand(int level, Search query, int column) {
    int run = query.distance()[column];
    var others = query.others();
    var band =
        gradeBand(pinBand(level, others, column, run), others, CandidateEffect.KNOWN, column, run);
    return new HeightBand(
        Math.max(survey.surface.minY(), band.low()), Math.min(survey.surface.maxY(), band.high()));
  }

  /// Checks direct height constraints before considering slopes around the pad.
  private Blocked blockedFootprint(int level, Search query) throws InterruptedException {
    // The solver fixes a pad's columns exactly: held ground keeps its height, and a column
    // another pad fixes keeps that pad's level.
    for (int i = 0; i < query.own().size(); i++) {
      checkpoint(i);
      int seed = query.own().get(i);
      if (survey.held(seed) && survey.intact(seed) != level)
        return new Blocked(survey.holder[seed], level < survey.intact(seed));
      var pin = query.others().pins[seed];
      if (pin != null && pin.level() != level) return new Blocked(pin.by(), level < pin.level());
      if (level > survey.maximum[seed] && survey.upperKeep[seed] >= 0)
        return new Blocked("Keep area " + (survey.upperKeep[seed] + 1), false);
      if (level < survey.minimum[seed] || level > survey.maximum[seed])
        return new Blocked("the height of " + query.areas(), level < survey.minimum[seed]);
      long delta = (long) level - survey.intact(seed);
      if (Math.abs(delta) > design.maxChange())
        return new Blocked("the Height change limit", delta < 0);
    }
    return null;
  }

  private static int clamp(int value, int low, int high) {
    return Math.max(low, Math.min(value, high));
  }

  private static int saturate(long height) {
    return Math.clamp(height, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  private static long overlapX(SurveyBox first, SurveyBox second) {
    return Math.min(first.maximum().x(), second.maximum().x())
        - Math.max(first.minimum().x(), second.minimum().x())
        + 1;
  }

  private static long overlapZ(SurveyBox first, SurveyBox second) {
    return Math.min(first.maximum().z(), second.maximum().z())
        - Math.max(first.minimum().z(), second.minimum().z())
        + 1;
  }

  private static String named(List<String> names) {
    if (names.size() < 2) return names.isEmpty() ? "" : names.getFirst();
    return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
  }

  private static Contributions.UncheckedLevel unchecked(String reason) {
    return new Contributions.UncheckedLevel(reason);
  }

  static String padName(int row) {
    return row < 0 ? "The new pad" : "Pad " + (row + 1);
  }

  /// "Pad 2's slopes can't reach Area 2's edge." when one thing holds the pad from both sides, or
  /// "Pad 2 can't meet both Pad 1 and Area 1's edge." when one holds it up and another down.
  private static String holds(String pad, Blocked rise, Blocked sink) {
    String up = rise == null ? null : rise.by();
    String down = sink == null ? null : sink.by();
    if (up == null || down == null || up.equals(down)) {
      String by = up != null ? up : down != null ? down : "the ground around it";
      return pad + "'s slopes can't reach " + by + ".";
    }
    return pad + " can't meet both " + up + " and " + down + ".";
  }
}
