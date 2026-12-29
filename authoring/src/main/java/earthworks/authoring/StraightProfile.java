package earthworks.authoring;

import java.math.BigInteger;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;

/// Checks straight profiles on one axis. The survey supplies reciprocal neighbours and the grade of
/// each forward edge. Only consecutive edges with the same ratio belong to a prefix.
final class StraightProfile {
  /// Resolves the positive slope of a forward edge, even when visited in reverse. Null breaks it.
  interface EdgeSlope {
    @Nullable Rational between(int origin, int destination);
  }

  /// The slope is the destination edge's own instance, which may identify its declaration.
  record Prefix(int destination, int distance, Rational slope) {}

  private final int[][] neighbours;
  private final int[] heights;
  private final int direction;
  private final EdgeSlope slopes;

  StraightProfile(int[][] neighbours, int[] heights, int direction, EdgeSlope slopes) {
    this.neighbours = neighbours;
    this.heights = heights;
    this.direction = direction;
    this.slopes = slopes;
  }

  /// Visits each existing edge once, walking backwards from each line end. The minimum column index
  /// preserves the survey's origin order across lines. Returns -1 if every prefix passes.
  int firstSteepOrigin() {
    int first = heights.length;
    var extremes = new Extremes();
    for (int end = 0; end < heights.length; end++) {
      if (neighbours[end][direction] < 0) {
        first = sweepFromEnd(end, extremes, first);
      }
    }
    return first == heights.length ? -1 : first;
  }

  /// At a grade change, the destination of the current edge is the only usable suffix station from
  /// the previous run. A broken edge leaves no active run at all.
  private int sweepFromEnd(int end, Extremes extremes, int first) {
    int reverse = direction ^ 1;
    int station = 0;
    int to = end;
    Rational rule = null;
    for (int from = neighbours[to][reverse]; from >= 0; from = neighbours[to][reverse]) {
      Rational slope = slopes.between(from, to);
      if (slope != null) {
        if (!slope.equals(rule)) {
          extremes.reset(heights[to], station);
        }
        if (extremes.include(heights[from], station + 1, slope)) {
          first = Math.min(first, from);
        }
      }
      rule = slope;
      station++;
      to = from;
    }
    return first;
  }

  /// Replays only the selected failing origin. Extrema prove a violation exists, while replay
  /// recovers the nearest failing destination in the verifier's original prefix order.
  Prefix firstSteepPrefix(int origin) {
    Rational rule = null;
    int distance = 0;
    int from = origin;
    for (int to = neighbours[from][direction]; to >= 0; to = neighbours[from][direction]) {
      Rational slope = slopes.between(from, to);
      if (slope == null || rule != null && !rule.equals(slope)) {
        break;
      }
      rule = slope;
      distance++;
      long rise = Math.abs((long) heights[to] - heights[origin]);
      if (compareRise(rise - 1, distance, slope) >= 0) {
        return new Prefix(to, distance, slope);
      }
      from = to;
    }
    throw new IllegalStateException("The selected profile origin has no steep prefix.");
  }

  /// Compares a signed rise with the unrounded grade using exact products. For the ceiling check,
  /// callers subtract one block: integer rise > ceil(grade) exactly when rise - 1 >= grade.
  private static int compareRise(long rise, int distance, Rational slope) {
    long numerator = slope.numerator();
    long denominator = slope.denominator();
    // A signed difference of int heights, even after subtracting 1, fits the long product
    // with a positive int denominator. The distance is also bounded by the survey array size.
    if (numerator <= Integer.MAX_VALUE && denominator <= Integer.MAX_VALUE) {
      return Long.compare(rise * denominator, distance * numerator);
    }
    return BigInteger.valueOf(rise)
        .multiply(BigInteger.valueOf(denominator))
        .compareTo(BigInteger.valueOf(distance).multiply(BigInteger.valueOf(numerator)));
  }

  /// With stations increasing backwards, the minimum q*y - p*x and maximum q*y + p*x among
  /// destinations witness the steepest differences. Store heights and stations so comparisons use
  /// differences with bounded products on ordinary ratios.
  private static final class Extremes {
    private int riseWitnessHeight;
    private int riseWitnessStation;
    private int fallWitnessHeight;
    private int fallWitnessStation;

    void reset(int height, int station) {
      riseWitnessHeight = fallWitnessHeight = height;
      riseWitnessStation = fallWitnessStation = station;
    }

    /// Reports whether this origin has a steep prefix. Even a failing origin can become a witness
    /// for earlier origins in the run.
    boolean include(int height, int station, Rational slope) {
      long rise = (long) height - riseWitnessHeight;
      long fall = (long) fallWitnessHeight - height;
      int riseRun = station - riseWitnessStation;
      int fallRun = station - fallWitnessStation;
      boolean steep =
          compareRise(rise - 1, riseRun, slope) >= 0 || compareRise(fall - 1, fallRun, slope) >= 0;
      if (compareRise(rise, riseRun, slope) < 0) {
        riseWitnessHeight = height;
        riseWitnessStation = station;
      }
      if (compareRise(fall, fallRun, slope) < 0) {
        fallWitnessHeight = height;
        fallWitnessStation = station;
      }
      return steep;
    }
  }
}
