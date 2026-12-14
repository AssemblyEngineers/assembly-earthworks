package earthworks;

import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// Checks height changes within consecutive samples joined by the same grade object, retaining only
/// the witnesses that most constrain the next rise and fall. Gaps and faces end a run.
final class Profile {
  private boolean present;
  private long lastPosition;
  private long lastHeight;
  private long upwardWitnessPosition;
  private long upwardWitnessHeight;
  private long downwardWitnessPosition;
  private long downwardWitnessHeight;
  private Rational grade;

  /// A face separates the next sample from this run even when the coordinates are adjacent.
  void endRun() {
    present = false;
  }

  /// The caller reuses each base grade and each declared terrace override by identity. Switching
  /// objects restarts both witnesses at the previous sample even if the slope values are equal.
  void sample(
      long position,
      long height,
      Rational slope,
      Rational baseSlope,
      String baseSlopeLabel,
      String axis,
      int fixedCoordinate)
      throws LoweringRefusal {
    if (slope.numerator() <= 0) {
      throw nonPositiveSlope(slopeLabel(slope, baseSlope, baseSlopeLabel), slope);
    }

    if (!present || position != lastPosition + 1) {
      reset(position, height);
    } else {
      if (slope != grade) {
        reset(lastPosition, lastHeight);
      }
      checkAndExtend(position, height, slope, baseSlope, baseSlopeLabel, axis, fixedCoordinate);
    }

    present = true;
    lastPosition = position;
    lastHeight = height;
    grade = slope;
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

  private static String slopeLabel(Rational slope, Rational baseSlope, String baseSlopeLabel) {
    return slope == baseSlope ? baseSlopeLabel : "Terrace slope";
  }

  /// The minima of `y * denominator - position * numerator` and its reflected-height counterpart
  /// give the tightest bounds for the next height.
  private void checkAndExtend(
      long position,
      long height,
      Rational slope,
      Rational baseSlope,
      String baseSlopeLabel,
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
          slopeLabel(slope, baseSlope, baseSlopeLabel));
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
          slopeLabel(slope, baseSlope, baseSlopeLabel));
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
