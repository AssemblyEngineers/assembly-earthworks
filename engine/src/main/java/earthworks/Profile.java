package earthworks;

import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.jspecify.annotations.Nullable;

/// Checks height changes along one line of saved columns, retaining only the witnesses that most
/// constrain the next rise and fall.
///
/// A run is a sequence of linked edges with the same grade ratio. Gaps, faces and a pair of columns
/// whose intact tops lie in Keep areas break the link. A terrace override applies to an edge only
/// when the terrace covers both columns and neither is kept; otherwise the destination's cut or
/// fill grade applies. A change of ratio ends the run, but a change of declaration with the same
/// ratio does not. The authoring check applies the same rule to the full survey.
final class Profile {
  private static final String TERRACE_SLOPE_LABEL = "Terrace slope";
  private boolean present;
  private long lastPosition;
  private long lastHeight;
  private boolean lastKept;
  private long upwardWitnessPosition;
  private long upwardWitnessHeight;
  private long downwardWitnessPosition;
  private long downwardWitnessHeight;
  // The ratio of the current run, or null before its first edge.
  private @Nullable Rational runGrade;

  /// A face separates the next sample from this run even when the coordinates are adjacent.
  void endRun() {
    present = false;
  }

  /// Extends the run with the edge from the previous sample, or starts a new run at this sample.
  /// `terraceGrade` is the override covering both columns of the incoming edge, or null.
  void sample(
      long position,
      long height,
      boolean kept,
      Rational baseGrade,
      String baseSlopeLabel,
      @Nullable Rational terraceGrade,
      String axis,
      int fixedCoordinate)
      throws LoweringRefusal {
    if (baseGrade.numerator() <= 0) {
      throw nonPositiveSlope(baseSlopeLabel, baseGrade);
    }

    boolean linked = present && position == lastPosition + 1 && !(kept && lastKept);
    if (!linked) {
      reset(position, height);
      runGrade = null;
    } else {
      Rational slope = baseGrade;
      String slopeLabel = baseSlopeLabel;
      if (terraceGrade != null && !kept && !lastKept) {
        slope = terraceGrade;
        slopeLabel = TERRACE_SLOPE_LABEL;
      }
      if (runGrade == null || !sameRatio(slope, runGrade)) {
        reset(lastPosition, lastHeight);
      }
      checkAndExtend(position, height, slope, slopeLabel, axis, fixedCoordinate);
      runGrade = slope;
    }

    present = true;
    lastPosition = position;
    lastHeight = height;
    lastKept = kept;
  }

  /// Both ratios are reduced with positive denominators, so equal values have equal parts.
  private static boolean sameRatio(Rational left, Rational right) {
    return left.numerator() == right.numerator() && left.denominator() == right.denominator();
  }

  static LoweringRefusal nonPositiveSlope(String slopeLabel, Rational slope) {
    return new LoweringRefusal(
        slopeLabel
            + " must be greater than 0. Got "
            + slope.numerator()
            + "/"
            + slope.denominator()
            + ".");
  }

  /// The minima of `y * denominator - position * numerator` and its reflected-height counterpart
  /// give the tightest bounds for the next height.
  private void checkAndExtend(
      long position,
      long height,
      Rational slope,
      String slopeLabel,
      String axis,
      int fixedCoordinate)
      throws LoweringRefusal {
    long upwardRise = height - upwardWitnessHeight;
    long upwardRun = position - upwardWitnessPosition;
    long downwardRise = downwardWitnessHeight - height;
    long downwardRun = position - downwardWitnessPosition;
    if (aboveRounded(upwardRise, upwardRun, slope)) {
      throw tooSteep(
          axis,
          fixedCoordinate,
          position,
          height,
          upwardWitnessPosition,
          upwardWitnessHeight,
          slope,
          slopeLabel);
    }
    if (aboveRounded(downwardRise, downwardRun, slope)) {
      throw tooSteep(
          axis,
          fixedCoordinate,
          position,
          height,
          downwardWitnessPosition,
          downwardWitnessHeight,
          slope,
          slopeLabel);
    }

    if (compareRise(upwardRise, upwardRun, slope) <= 0) {
      upwardWitnessPosition = position;
      upwardWitnessHeight = height;
    }
    if (compareRise(downwardRise, downwardRun, slope) <= 0) {
      downwardWitnessPosition = position;
      downwardWitnessHeight = height;
    }
  }

  /// Reports both limiting samples along with the declared rise and run.
  private static LoweringRefusal tooSteep(
      String axis,
      int fixedCoordinate,
      long position,
      long height,
      long witnessPosition,
      long witnessHeight,
      Rational slope,
      String slopeLabel) {
    String fixedAxis = axis.equals("x") ? "z" : "x";
    return new LoweringRefusal(
        "Saved solution is too steep along "
            + axis
            + " at "
            + fixedAxis
            + "="
            + fixedCoordinate
            + ": from "
            + axis
            + "="
            + witnessPosition
            + ", y="
            + witnessHeight
            + " to "
            + axis
            + "="
            + position
            + ", y="
            + height
            + ". "
            + slopeLabel
            + ": "
            + slope.numerator()
            + "/"
            + slope.denominator()
            + " (rise rounded up).");
  }

  /// Starts both limiting slope witnesses at the same sample when a profile run restarts.
  private void reset(long position, long height) {
    upwardWitnessPosition = position;
    downwardWitnessPosition = position;
    upwardWitnessHeight = height;
    downwardWitnessHeight = height;
  }

  /// A rise exceeds `ceil(run * slope)` exactly when its predecessor is at least `run * slope`.
  private static boolean aboveRounded(long rise, long run, Rational slope) {
    return rise > 0 && compareRise(rise - 1, run, slope) >= 0;
  }

  /// Compares `rise * denominator` with `run * numerator` without truncating a 128-bit product.
  private static int compareRise(long rise, long run, Rational slope) {
    if (rise < 0) return -1;

    long denominator = slope.denominator();
    long numerator = slope.numerator();
    long riseHigh = StrictMath.multiplyHigh(rise, denominator);
    long runHigh = StrictMath.multiplyHigh(run, numerator);
    if (riseHigh != runHigh) return riseHigh > runHigh ? 1 : -1;

    // Flipping the sign bit orders the low halves as unsigned longs.
    long riseLow = (rise * denominator) ^ 0x8000000000000000L;
    long runLow = (run * numerator) ^ 0x8000000000000000L;
    if (riseLow == runLow) return 0;
    return riseLow > runLow ? 1 : -1;
  }
}
