package earthworks.studio;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;

/// Checks pad heights against the work area union, the surveyed ground and the grading inputs. If
/// the available inputs do not describe the grade, a named reason is safer than a range.
final class LevelReach implements Contributions.LevelRanges {
  private static final int[] DX = {-1, 1, 0, 0};
  private static final int[] DZ = {0, 0, -1, 1};

  /// How far above and below the ground a level is tried; a pad this far off is not a plan.
  private static final int SEARCH = 400;

  private static final int MAX_RISE = 4096;

  /// Past this run a slope already allows the whole height of a site.
  private static final int MAX_RUN = 8192;

  /// An exact slope, `rise` blocks for every `run` columns.
  record Slope(BigInteger rise, BigInteger run) {
    static Slope read(String text) {
      if (text.contains("/")) {
        String[] parts = text.split("/");
        return new Slope(new BigInteger(parts[0]), new BigInteger(parts[1]));
      }
      var number = new BigDecimal(text);
      return new Slope(number.unscaledValue(), BigInteger.TEN.pow(Math.max(0, number.scale())));
    }
  }

  record Pad(SurveyBox box, long level) {}

  record Terrace(SurveyBox box, boolean overridesSlope) {
    static Terrace read(DesignFile.Value value) {
      var fields = (DesignFile.Fields) value;
      return new Terrace(SurveyBox.from(fields), fields.values().containsKey("edge_slope"));
    }
  }

  /// The current design can differ from the accepted survey.
  record Design(
      String element,
      List<SurveyBox> areas,
      List<Pad> pads,
      List<SurveyBox> keeps,
      Slope cut,
      Slope fill,
      int benchEvery,
      int benchWidth,
      List<Terrace> terraces,
      List<String> edges,
      List<String> fits,
      List<String> otherFits,
      boolean shaped,
      int shoreHold,
      int shoreBlend,
      long maxChange) {
    private static final Slope DEFAULT_SLOPE = new Slope(BigInteger.ONE, BigInteger.valueOf(3));

    /// Reads the pad and grade settings independently of whether they can be checked.
    static Optional<Design> of(
        DesignFile file, DesignFile.Block block, Map<String, DesignFile.Value> site) {
      try {
        var values = block.body().values();
        var fits = list(values.get("fits")).stream().map(DesignFile.Value::word).toList();
        var otherFits =
            fits.stream()
                .filter(name ->
                    file.blocks().stream()
                        .noneMatch(
                            other -> other.name().equals(name) && other.kind().equals("landform")))
                .toList();
        var areas = list(values.get("areas")).stream().map(SurveyBox::from).toList();
        var pads = new ArrayList<Pad>();
        for (var item : list(values.get("pads")))
          pads.add(new Pad(SurveyBox.from(item), Long.parseLong(item.member("level").scalar())));
        var keeps = list(values.get("keep")).stream().map(SurveyBox::from).toList();
        var cut = slope(values, site, "cut_slope");
        var fill = slope(values, site, "fill_slope");
        if (cut.rise().signum() <= 0 || fill.rise().signum() <= 0) return Optional.empty();
        return Optional.of(
            new Design(
                block.name(),
                areas,
                List.copyOf(pads),
                keeps,
                cut,
                fill,
                whole(values, site, "bench_every", 0),
                whole(values, site, "bench_width", 3),
                list(values.get("terraces")).stream().map(Terrace::read).toList(),
                list(values.get("edges")).stream().map(DesignFile.Value::word).toList(),
                fits,
                otherFits,
                !fits.isEmpty()
                    || !list(values.get("repair")).isEmpty()
                    || !list(values.get("smooth")).isEmpty(),
                values.containsKey("shoreline") && values.get("shoreline").word().equals("change")
                    ? -1
                    : whole(Map.of(), site, "shore_hold", 12),
                whole(Map.of(), site, "shore_blend", 20),
                values.containsKey("max_change")
                    ? Long.parseLong(values.get("max_change").scalar())
                    : Long.MAX_VALUE));
      } catch (RuntimeException unreadable) {
        return Optional.empty();
      }
    }

    private static List<DesignFile.Value> list(DesignFile.Value value) {
      return value == null ? List.of() : value.items();
    }

    private static Slope slope(
        Map<String, DesignFile.Value> own, Map<String, DesignFile.Value> site, String name) {
      var value = own.containsKey(name) ? own.get(name) : site.get(name);
      return value == null ? DEFAULT_SLOPE : Slope.read(value.scalar());
    }

    private static int whole(
        Map<String, DesignFile.Value> own,
        Map<String, DesignFile.Value> site,
        String name,
        int fallback) {
      var value = own.containsKey(name) ? own.get(name) : site.get(name);
      return value == null ? fallback : Math.toIntExact(Long.parseLong(value.scalar()));
    }
  }

  /// Rebuilds the solver's work area union, never treating an old survey boundary as an area edge.
  private static final class Survey {
    final int count;
    final int[] x;
    final int[] z;
    final int[] intact;
    final int[] candidate;
    final boolean[] terracePin;
    final int[][] neighbour;
    final boolean[] held;
    final boolean[] blending;
    final int[] missingArea;
    final int[] minimum;
    final int[] maximum;
    final SurveyedGround surface;

    /// Who holds each held column, in the solver's order: an area edge, then a keep area.
    final String[] holder;

    Survey(SurveyedGround surface, Design design, boolean current) {
      this.surface = surface;
      var columns =
          surface.columns().stream()
              .filter(column -> areaAt(design.areas(), column.x(), column.z()) >= 0)
              .toList();
      count = columns.size();
      x = new int[count];
      z = new int[count];
      intact = new int[count];
      candidate = new int[count];
      terracePin = new boolean[count];
      minimum = new int[count];
      maximum = new int[count];
      var at = new HashMap<Long, Integer>();
      for (int i = 0; i < count; i++) {
        var column = columns.get(i);
        x[i] = column.x();
        z[i] = column.z();
        intact[i] = column.intact();
        candidate[i] = current ? column.candidate() : intact[i];
        terracePin[i] = column.terracePin();
        at.put(key(x[i], z[i]), i);
        writableHeights(design.areas(), i);
      }

      neighbour = new int[count][4];
      held = new boolean[count];
      holder = new String[count];
      blending = new boolean[count];
      missingArea = new int[count];
      Arrays.fill(missingArea, -1);
      connectColumns(design, at);
      if (surface.complete() && design.shoreHold() >= 0) holdShore(columns, design);
    }

    /// A missing neighbour inside the area union is a survey gap. An area edge takes precedence
    /// over a keep area when both hold a surveyed column.
    private void connectColumns(Design design, HashMap<Long, Integer> at) {
      for (int i = 0; i < count; i++) {
        boolean edge = false;
        for (int direction = 0; direction < 4; direction++) {
          long nx = (long) x[i] + DX[direction];
          long nz = (long) z[i] + DZ[direction];
          int adjacent = nx == (int) nx && nz == (int) nz ? at.getOrDefault(key(nx, nz), -1) : -1;
          neighbour[i][direction] = adjacent;
          if (adjacent < 0) {
            int area = areaAt(design.areas(), nx, nz);
            if (area < 0) edge = true;
            else missingArea[i] = area;
          }
        }
        if (edge) {
          held[i] = true;
          holder[i] = "Area " + (areaAt(design.areas(), x[i], z[i]) + 1) + "'s edge";
          continue;
        }
        for (int keep = 0; keep < design.keeps().size(); keep++) {
          var box = design.keeps().get(keep);
          if (covers(box, x[i], z[i])
              && box.minimum().y() <= intact[i]
              && intact[i] <= box.maximum().y()) {
            held[i] = true;
            holder[i] = "Keep area " + (keep + 1);
            break;
          }
        }
      }
    }

    /// Fills must stay in the vertical area union from intact + 1 up; cuts from intact down.
    private void writableHeights(List<SurveyBox> areas, int column) {
      long low = intact[column];
      long high = intact[column];
      long previousLow;
      long previousHigh;
      do {
        previousLow = low;
        previousHigh = high;
        for (var area : areas) {
          if (!covers(area, x[column], z[column])) continue;
          if (area.minimum().y() <= low && area.maximum().y() >= low)
            low = Math.max(surface.minY(), area.minimum().y() - 1);
          if (area.minimum().y() <= high + 1 && area.maximum().y() > high)
            high = Math.min(surface.maxY(), area.maximum().y());
        }
      } while (low != previousLow || high != previousHigh);
      minimum[column] = (int) low;
      maximum[column] = (int) high;
    }

    /// The ungraded wet survey supplies exactly the same seeds as the solver's shore flood.
    private void holdShore(List<SurveyedGround.Column> columns, Design design) {
      var queue = new int[count];
      var distance = new int[count];
      Arrays.fill(distance, -1);
      int tail = 0;
      for (int i = 0; i < count; i++) {
        if (columns.get(i).wet()) {
          queue[tail++] = i;
          distance[i] = 0;
        }
      }
      for (int head = 0; head < tail; head++) {
        int i = queue[head];
        int run = distance[i];
        if (run <= design.shoreHold()) {
          held[i] = true;
          if (holder[i] == null) holder[i] = "the shore";
        } else if (run < (long) design.shoreHold() + design.shoreBlend()) {
          blending[i] = true;
        }
        if (run >= (long) design.shoreHold() + design.shoreBlend()) continue;
        for (int adjacent : neighbour[i]) {
          if (adjacent >= 0 && distance[adjacent] < 0) {
            distance[adjacent] = run + 1;
            queue[tail++] = adjacent;
          }
        }
      }
    }

    private static long key(long x, long z) {
      return x << 32 | (z & 0xffffffffL);
    }
  }

  /// The first covering area names a column; the union, not that area alone, covers its writes.
  private static int areaAt(List<SurveyBox> areas, long x, long z) {
    for (int i = 0; i < areas.size(); i++) if (covers(areas.get(i), x, z)) return i;
    return -1;
  }

  private static boolean covers(SurveyBox box, long x, long z) {
    return box.minimum().x() <= x
        && x <= box.maximum().x()
        && box.minimum().z() <= z
        && z <= box.maximum().z();
  }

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

  private record RangeKey(int row, SurveyBox footprint) {}

  /// Whether the unknown shaped candidate leaves intact columns alone or changes them.
  private enum CandidateEffect {
    INTACT,
    CHANGED
  }

  /// What the pad's own slopes and the held ground leave, ready to try one level at a time.
  private static final class Reach {
    final Design design;
    final Survey survey;
    final int[] cut;
    final int[] fill;

    /// What the held ground allows at each column, by the held column that allows least.
    final Limits anchors;

    /// The answers already given, by pad row and footprint; design and ground do not change.
    final Map<RangeKey, Contributions.ReachableLevels> answers = new HashMap<>();

    final boolean current;

    Reach(Design design, Survey survey, boolean current) {
      this.design = design;
      this.survey = survey;
      this.current = current;
      int longest = Math.min(survey.count, MAX_RUN);
      cut = allowances(design.cut(), longest);
      fill = allowances(design.fill(), longest);
      anchors = new Limits(survey.count);
      var heights = new TreeSet<Integer>();
      for (int i = 0; i < survey.count; i++) if (survey.held[i]) heights.add(survey.intact[i]);
      for (int height : heights) {
        var seeds = new ArrayList<Integer>();
        for (int i = 0; i < survey.count; i++)
          if (survey.held[i] && survey.intact[i] == height) seeds.add(i);
        int[] origin = new int[survey.count];
        int[] distance = distances(seeds, origin);
        tighten(distance, height, anchors, origin, survey.holder);
      }
    }

    /// The largest whole rise a ramp, with its benches, can make over each run of columns.
    private int[] allowances(Slope slope, int longest) {
      int[] result = new int[longest + 1];
      for (int run = 0; run <= longest; run++) {
        int lower = 0;
        int upper = MAX_RISE;
        while (lower < upper) {
          int rise = lower + (upper - lower + 1) / 2;
          long benches =
              design.benchEvery() == 0
                  ? 0
                  : ((long) (rise - 1) / design.benchEvery()) * design.benchWidth();
          if (run >= benches && fits(run - benches, rise, slope)) lower = rise;
          else upper = rise - 1;
        }
        result[run] = lower;
      }
      return result;
    }

    private static boolean fits(long run, int rise, Slope slope) {
      return BigInteger.valueOf(rise)
              .multiply(slope.run())
              .compareTo(BigInteger.valueOf(run).multiply(slope.rise()))
          <= 0;
    }

    /// Cardinal steps from the nearest seed, and which seed that is, or -1 where none reaches.
    int[] distances(List<Integer> seeds, int[] origin) {
      int[] distance = new int[survey.count];
      Arrays.fill(distance, -1);
      int[] queue = new int[survey.count];
      int head = 0;
      int tail = 0;
      for (int seed : seeds) {
        distance[seed] = 0;
        origin[seed] = seed;
        queue[tail++] = seed;
      }
      while (head < tail) {
        int column = queue[head++];
        for (int adjacent : survey.neighbour[column])
          if (adjacent >= 0 && distance[adjacent] < 0) {
            distance[adjacent] = distance[column] + 1;
            origin[adjacent] = origin[column];
            queue[tail++] = adjacent;
          }
      }
      return distance;
    }

    /// Narrows `limits` by what ground at `height` on every seed lets each column be. `names` gives
    /// whoever holds each seed.
    void tighten(int[] distance, int height, Limits limits, int[] origin, String[] names) {
      for (int i = 0; i < survey.count; i++) {
        if (distance[i] < 0) continue;
        int low = height - fill[Math.min(distance[i], fill.length - 1)];
        int high = height + cut[Math.min(distance[i], cut.length - 1)];
        if (low > limits.low[i]) {
          limits.low[i] = low;
          limits.lowBy[i] = names[origin[i]];
        }
        if (high < limits.high[i]) {
          limits.high[i] = high;
          limits.highBy[i] = names[origin[i]];
        }
      }
    }

    List<Integer> columns(SurveyBox box) {
      var found = new ArrayList<Integer>();
      for (int i = 0; i < survey.count; i++)
        if (covers(box, survey.x[i], survey.z[i])) found.add(i);
      return found;
    }

    /// The other pads as written, the columns they fix and at what level.
    private final class Others {
      final Limits limits = new Limits(survey.count);
      final boolean[] pinned = new boolean[survey.count];
      final int[] pinLevel = new int[survey.count];
      final String[] pinnedBy = new String[survey.count];

      Others(int skippedRow) {
        for (int row = 0; row < design.pads().size(); row++) {
          if (row == skippedRow) continue;
          var pad = design.pads().get(row);
          var seeds = columns(pad.box());
          if (seeds.isEmpty()) continue;
          String name = "Pad " + (row + 1);
          var names = new String[survey.count];
          for (int seed : seeds) {
            pinned[seed] = true;
            pinLevel[seed] = (int) pad.level();
            pinnedBy[seed] = name;
            names[seed] = name;
          }
          int[] origin = new int[survey.count];
          tighten(distances(seeds, origin), (int) pad.level(), limits, origin, names);
        }
      }
    }

    /// Searches only when the accepted survey and current constraints describe the pad's grade.
    Contributions.ReachableLevels range(SurveyBox footprint, int row) {
      String pad = padName(row);
      var own = columns(footprint);
      int[] distance = distances(own, new int[survey.count]);
      String areas = areaNames(footprint);
      var gap = surveyCoverageGap(footprint, own, distance, areas, pad);
      if (gap != null) return gap;

      var others = new Others(row);
      var direct = fixedLevel(own, others, row);
      if (direct != null) return direct;
      String reason = unmodelled(pad, distance, own, others);
      if (reason != null) return unchecked(reason);

      if (design.shaped() && (!current || !survey.surface.complete())) {
        // A stale shaped candidate cannot be reused. Bound both possibilities at each column:
        // the candidate leaves the intact height alone, or it makes the column an intervention.
        // If both checks agree, the answer does not depend on the unknown candidate.
        String shaping = design.fits().isEmpty() ? "repairs and smoothing" : named(design.fits());
        var unknown =
            unchecked(
                pad
                    + " needs an updated ground survey shaped by "
                    + shaping
                    + ". Solve to check its level.");
        int height = survey.intact[own.getFirst()];
        for (int i = 0; i < distance.length; i++)
          if (distance[i] >= 0 && survey.intact[i] != height) return unknown;
        var unchanged = search(own, distance, others, areas, pad, CandidateEffect.INTACT);
        var changed = search(own, distance, others, areas, pad, CandidateEffect.CHANGED);
        return unchanged.equals(changed) ? unchanged : unknown;
      }
      return search(own, distance, others, areas, pad, CandidateEffect.INTACT);
    }

    /// The survey must cover both the pad and the areas its slopes can reach.
    private Contributions.UncheckedLevel surveyCoverageGap(
        SurveyBox footprint, List<Integer> own, int[] distance, String areas, String pad) {
      if (areas.isEmpty())
        return unchecked(
            pad + " is outside the work areas. Move it into an area to check its level.");
      if (missingFootprint(footprint, own))
        return unchecked(
            pad + " needs a ground survey in " + areas + ". Solve to check its level.");
      for (int i = 0; i < distance.length; i++) {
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

    /// Checks the range under one assumption about interventions on the candidate surface.
    private Contributions.ReachableLevels search(
        List<Integer> own,
        int[] distance,
        Others others,
        String areas,
        String pad,
        CandidateEffect effect) {
      boolean[] ownColumn = new boolean[survey.count];
      for (int seed : own) ownColumn[seed] = true;
      boolean[] broken = brokenWithout(others);
      int bottom = Integer.MAX_VALUE;
      int top = Integer.MIN_VALUE;
      for (int i = 0; i < distance.length; i++) {
        if (distance[i] < 0) continue;
        bottom = Math.min(bottom, survey.intact[i]);
        top = Math.max(top, survey.intact[i]);
      }
      long from = Math.max(survey.surface.minY(), (long) bottom - SEARCH);
      long to = Math.min(survey.surface.maxY(), (long) top + SEARCH);
      int lowest = Integer.MAX_VALUE;
      int highest = Integer.MIN_VALUE;
      Blocked rise = null;
      Blocked sink = null;
      for (long height = from; height <= to; height++) {
        int level = (int) height;
        var blocked = blocked(level, own, distance, ownColumn, others, broken, areas, effect);
        if (blocked == null) {
          if (lowest <= highest && height != (long) highest + 1)
            return unchecked(
                pad
                    + " has separate bands of reachable levels in "
                    + areas
                    + ". Solve to check a level.");
          lowest = Math.min(lowest, level);
          highest = level;
        } else if (blocked.tooLow()) {
          rise = blocked;
        } else if (sink == null) {
          sink = blocked;
        }
      }
      if (lowest > highest) return new Contributions.NoLevel(holds(pad, rise, sink));
      if ((lowest == from && from > survey.surface.minY())
          || (highest == to && to < survey.surface.maxY()))
        return unchecked(
            pad
                + "'s slopes in "
                + areas
                + " reach beyond the levels Studio can check. Solve to check its level.");
      return new Contributions.LevelRange(lowest, highest);
    }

    /// An accepted level supplies a witness when a direct pin leaves only that one candidate.
    private Contributions.ReachableLevels fixedLevel(List<Integer> own, Others others, int row) {
      Long level = null;
      String source = null;
      for (int i : own) {
        if (isAcceptedTerracePin(row, i)) {
          // The terrace preparation doesn't depend on pad heights. Its accepted pin at this
          // column is therefore necessary, and the current solution witnesses that it works.
          int fixed = survey.candidate[i];
          return new Contributions.LevelRange(fixed, fixed);
        }
        if (survey.held[i] || survey.blending[i]) {
          int fixed = survey.intact[i];
          String by = survey.held[i] ? survey.holder[i] : "the shore blend";
          if (level != null && fixed != level) return conflicting(row, source, by);
          level = (long) fixed;
          source = by;
        }
        if (others.pinned[i]) {
          int fixed = others.pinLevel[i];
          String by = others.pinnedBy[i];
          if (level != null && fixed != level) return conflicting(row, source, by);
          if (level == null) {
            level = (long) fixed;
            source = by;
          }
        }
      }
      if (level != null && hasAcceptedPad(row) && level == design.pads().get(row).level())
        return new Contributions.LevelRange(level, level);
      return null;
    }

    private boolean isAcceptedTerracePin(int row, int column) {
      return hasAcceptedPad(row)
          && survey.terracePin[column]
          && survey.candidate[column] == design.pads().get(row).level();
    }

    /// A saved pad level witnesses feasibility only for the current design and survey.
    private boolean hasAcceptedPad(int row) {
      return current && row >= 0 && row < design.pads().size();
    }

    private static Contributions.NoLevel conflicting(int row, String first, String second) {
      return new Contributions.NoLevel(
          holds(padName(row), new Blocked(first, true), new Blocked(second, false)));
    }

    /// A rectangular work area can also add an entirely disjoint strip beneath a pad.
    private boolean missingFootprint(SurveyBox footprint, List<Integer> own) {
      for (var area : design.areas()) {
        long width = overlapX(area, footprint);
        long depth = overlapZ(area, footprint);
        if (width <= 0 || depth <= 0) continue;
        if (width > own.size() / depth) return true;
        int counted = 0;
        for (int i : own) if (covers(area, survey.x[i], survey.z[i])) counted++;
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
    private String unmodelled(String pad, int[] distance, List<Integer> own, Others others) {
      if (!design.otherFits().isEmpty())
        return pad
            + "'s level depends on the fitted surface from "
            + named(design.otherFits())
            + ". Solve to check it.";
      for (int row = 0; row < design.terraces().size(); row++) {
        var terrace = design.terraces().get(row);
        for (int i = 0; i < distance.length; i++) {
          if (distance[i] >= 0
              && (!survey.held[i] || terrace.overridesSlope())
              && covers(terrace.box(), survey.x[i], survey.z[i]))
            return "Terrace "
                + (row + 1)
                + " can change the slopes around "
                + pad
                + ". Solve to check its level.";
        }
      }
      if (!design.edges().isEmpty())
        return pad
            + "'s level depends on terrace edges "
            + named(design.edges())
            + ". Solve to check it.";
      if (design.shoreHold() >= 0 && !survey.surface.complete())
        return pad
            + " needs a new ground survey to check Keep the shore. Solve to check its level.";
      for (int i = 0; i < distance.length; i++) {
        if (distance[i] >= 0 && survey.blending[i])
          return "Shore blend can change the slopes around " + pad + ". Solve to check its level.";
      }
      if (!canCheckChangeLimit(distance, own, others))
        return "Height change limit can affect surrounding ground as well as "
            + pad
            + ". Solve to check its level.";
      return null;
    }

    /// On flat ground, clamping and averaging cannot leave the height band if every input is in it.
    private boolean canCheckChangeLimit(int[] distance, List<Integer> own, Others others) {
      long limit = design.maxChange();
      if (limit >= (long) survey.surface.maxY() - survey.surface.minY()) return true;
      int height = survey.intact[own.getFirst()];
      for (int i = 0; i < distance.length; i++) {
        if (distance[i] < 0) continue;
        if (survey.intact[i] != height
            || Math.abs((long) survey.candidate[i] - height) > limit
            || (others.pinned[i] && Math.abs((long) others.pinLevel[i] - height) > limit))
          return false;
      }
      return true;
    }

    /// Columns the other pads and the held ground already cannot agree on. They stop the solve
    /// whatever this pad's level, so they say nothing about this pad.
    private boolean[] brokenWithout(Others others) {
      boolean[] broken = new boolean[survey.count];
      for (int i = 0; i < survey.count; i++) {
        int low = others.limits.low[i];
        int high = others.limits.high[i];
        int base = clamp(survey.candidate[i], low, high);
        if (others.pinned[i] || survey.intact[i] != base) {
          low = Math.max(low, anchors.low[i]);
          high = Math.min(high, anchors.high[i]);
        }
        if (others.pinned[i] && survey.held[i] && others.pinLevel[i] != survey.intact[i])
          broken[i] = true;
        if ((long) low - high > 1) broken[i] = true;
      }
      return broken;
    }

    /// Why `level` fails for the pad, or null when the solver could grade it.
    private Blocked blocked(
        int level,
        List<Integer> own,
        int[] distance,
        boolean[] ownColumn,
        Others others,
        boolean[] broken,
        String areas,
        CandidateEffect effect) {
      var footprintBlock = blockedFootprint(level, own, others, areas);
      if (footprintBlock != null) return footprintBlock;

      for (int i = 0; i < survey.count; i++) {
        if (broken[i] || distance[i] < 0) continue;
        int low = others.limits.low[i];
        int high = others.limits.high[i];
        String lowBy = others.limits.lowBy[i];
        String highBy = others.limits.highBy[i];
        int ownLow = saturate((long) level - fill[Math.min(distance[i], fill.length - 1)]);
        int ownHigh = saturate((long) level + cut[Math.min(distance[i], cut.length - 1)]);
        boolean lowIsOwn = ownLow > low;
        boolean highIsOwn = ownHigh < high;
        low = Math.max(low, ownLow);
        high = Math.min(high, ownHigh);
        // The held ground only holds columns the work changes: a pinned one, or one the pads'
        // slopes pull away from the ground it has.
        boolean changed =
            effect == CandidateEffect.CHANGED
                || ownColumn[i]
                || others.pinned[i]
                || survey.intact[i] != clamp(survey.candidate[i], low, high);
        if (changed) {
          if (anchors.low[i] > low) {
            low = anchors.low[i];
            lowBy = anchors.lowBy[i];
            lowIsOwn = false;
          }
          if (anchors.high[i] < high) {
            high = anchors.high[i];
            highBy = anchors.highBy[i];
            highIsOwn = false;
          }
        }
        if ((long) low - high <= 1) continue;
        // The pad's own slope bounds one side; whoever bounds the other holds it. If neither side
        // is the pad's, its slope still moved this ground, the way it pulls the column.
        if (highIsOwn) return new Blocked(lowBy, true);
        if (lowIsOwn) return new Blocked(highBy, false);
        return new Blocked(lowBy != null ? lowBy : highBy, level < survey.intact[i]);
      }
      return null;
    }

    /// Checks direct height constraints before considering slopes around the pad.
    private Blocked blockedFootprint(int level, List<Integer> own, Others others, String areas) {
      // The solver fixes a pad's columns exactly: held ground keeps its height, and a column
      // another pad fixes keeps that pad's level.
      for (int seed : own) {
        if (survey.held[seed] && survey.intact[seed] != level)
          return new Blocked(survey.holder[seed], level < survey.intact[seed]);
        if (others.pinned[seed] && others.pinLevel[seed] != level)
          return new Blocked(others.pinnedBy[seed], level < others.pinLevel[seed]);
        if (level < survey.minimum[seed] || level > survey.maximum[seed])
          return new Blocked("the height of " + areas, level < survey.minimum[seed]);
        long delta = (long) level - survey.intact[seed];
        if (Math.abs(delta) > design.maxChange())
          return new Blocked("the Height change limit", delta < 0);
      }
      return null;
    }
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

  private static String padName(int row) {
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

  private Design design;
  private SurveyedGround ground;
  private Reach reach;
  private boolean loadingGround;
  private boolean current;

  /// Waits for a saved survey only when there is an accepted solution to read.
  void design(Design next, boolean loadingGround, boolean current) {
    design = next;
    this.loadingGround = loadingGround;
    this.current = current;
    reach = null;
  }

  /// The ground the last solve surveyed, or null when there is none to read.
  void ground(SurveyedGround next) {
    ground = next;
    loadingGround = false;
    reach = null;
  }

  void clear() {
    design = null;
    ground = null;
    reach = null;
    loadingGround = false;
    current = false;
  }

  @Override
  public Optional<Contributions.ReachableLevels> levelRange(
      Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    if (design == null
        || !address.element().equals(design.element())
        || !address.member().equals("pads")
        || address.field().filter("level"::equals).isEmpty()) return Optional.empty();
    int row = address.row().orElse(-1);
    SurveyBox box;
    if (row >= 0 && row < design.pads().size()) box = design.pads().get(row).box();
    else if (footprint.isPresent()) {
      var corners = footprint.get();
      box =
          new SurveyBox(
              new SurveyBox.Cell(corners.minX(), Integer.MIN_VALUE, corners.minZ()),
              new SurveyBox.Cell(corners.maxX(), Integer.MAX_VALUE, corners.maxZ()));
    } else return Optional.empty();
    if (ground == null)
      return loadingGround
          ? Optional.empty()
          : Optional.of(
              unchecked(
                  padName(row)
                      + " needs a ground survey. Solve "
                      + design.element()
                      + " to check its level."));
    if (reach == null) reach = new Reach(design, new Survey(ground, design, current), current);
    var key = new RangeKey(row, box);
    return Optional.of(reach.answers.computeIfAbsent(key, _ -> reach.range(box, row)));
  }
}
