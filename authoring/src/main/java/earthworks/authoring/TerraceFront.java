package earthworks.authoring;

import static earthworks.authoring.Grade.numberText;

import java.util.Arrays;
import java.util.List;
import org.assemblyengine.extension.api.Rational;

/// Computes minimum rise from equal-height sources without rounding each step.
final class TerraceFront {
  private final Grade grade;
  // A common denominator makes the height budget and every cardinal edge exactly comparable.
  private final long riseUnitsPerBlock;
  private final long baseRisePerStep;
  private final long unreachableRiseUnits;
  private final int maxSurveyRiseBlocks;
  // Both arrays use Ground's survey index. Reaching the cap cannot constrain any survey height.
  private final long[] edgeRiseByColumn;
  private final long[] cumulativeRiseByColumn;
  // Reverse slots are -1 for columns not currently queued.
  private final int[] columnByHeapSlot;
  private final int[] heapSlotByColumn;
  private int queuedColumns;

  /// Expresses every local slope in the same units and caps rise at the surveyed height.
  TerraceFront(Grade grade, Rational base, String baseLabel, String baseMember) {
    this.grade = grade;
    riseUnitsPerBlock = commonDenominator(base, grade, baseLabel);
    maxSurveyRiseBlocks =
        Math.toIntExact((long) grade.surveyedGround.maxY - grade.surveyedGround.minY + 1);
    long benchRunColumns =
        grade.benchIntervalY == 0
            ? 0
            : ((long) (maxSurveyRiseBlocks - 1) / grade.benchIntervalY) * grade.benchWidthColumns;
    try {
      long vertical = Math.multiplyExact(maxSurveyRiseBlocks, riseUnitsPerBlock);
      baseRisePerStep =
          Math.multiplyExact(base.numerator(), riseUnitsPerBlock / base.denominator());
      unreachableRiseUnits =
          Math.addExact(vertical, Math.multiplyExact(benchRunColumns, baseRisePerStep));
    } catch (ArithmeticException overflow) {
      var refusal =
          new Ground.Refusal(
              "The terrace grade exceeds its numeric limit with "
                  + baseLabel
                  + " "
                  + numberText(base)
                  + ", Bench interval "
                  + grade.benchIntervalY
                  + " and Bench width "
                  + grade.benchWidthColumns
                  + ". The calculation uses "
                  + riseUnitsPerBlock
                  + " rise units per block, a survey height of "
                  + maxSurveyRiseBlocks
                  + " blocks and a total bench width of "
                  + benchRunColumns
                  + " columns.",
              grade.surveyedGround.bounds);
      throw Grade.attributeSetting(refusal, grade.surveyedGround, grade.design, baseMember);
    }

    int columns = grade.surveyedGround.columnCount;
    edgeRiseByColumn = new long[columns];
    cumulativeRiseByColumn = new long[columns];
    columnByHeapSlot = new int[columns];
    heapSlotByColumn = new int[columns];
    for (int i = 0; i < columns; i++) {
      edgeRiseByColumn[i] =
          grade.terraceSlopeByColumn[i] == null
              ? baseRisePerStep
              : stepRiseUnits(grade.terraceSlopeByColumn[i]);
    }
  }

  /// Finds the least common multiple so even different local grades sum exactly.
  private static long commonDenominator(Rational base, Grade grade, String baseLabel) {
    long riseUnitsPerBlock = base.denominator();
    for (int column = 0; column < grade.terraceSlopeByColumn.length; column++) {
      Rational slope = grade.terraceSlopeByColumn[column];
      if (slope == null || riseUnitsPerBlock % slope.denominator() == 0) {
        continue;
      }
      long divisor = riseUnitsPerBlock;
      long remainder = slope.denominator();
      while (remainder != 0) {
        long next = divisor % remainder;
        divisor = remainder;
        remainder = next;
      }
      if (riseUnitsPerBlock / divisor > Long.MAX_VALUE / slope.denominator()) {
        throw grade
            .surveyedGround
            .stop(
                "Terrace slope "
                    + numberText(slope)
                    + " is too precise for grading with "
                    + baseLabel
                    + " "
                    + numberText(base)
                    + ". The Terrace slope denominator is "
                    + slope.denominator()
                    + "; the combined denominator so far is "
                    + riseUnitsPerBlock
                    + ".",
                column,
                grade.surveyedGround.intactTopY[column])
            .at(Grade.terraceSlopeSubject(grade.surveyedGround, grade.terraceSlopeRows, slope));
      }
      riseUnitsPerBlock = (riseUnitsPerBlock / divisor) * slope.denominator();
    }
    return riseUnitsPerBlock;
  }

  private long stepRiseUnits(Rational slope) {
    long unit = riseUnitsPerBlock / slope.denominator();
    return slope.numerator() > unreachableRiseUnits / unit
        ? unreachableRiseUnits
        : slope.numerator() * unit;
  }

  /// Finds the tightest rise allowed by any path from any equal-height seed. Each positive edge
  /// adds to the allowed rise, so the minimum queued path cannot be tightened by a later detour.
  /// Severed edges impose no constraint.
  void spread(List<Integer> seeds) {
    Arrays.fill(cumulativeRiseByColumn, unreachableRiseUnits);
    Arrays.fill(heapSlotByColumn, -1);
    queuedColumns = 0;
    for (int seed : seeds) {
      cumulativeRiseByColumn[seed] = 0;
      columnByHeapSlot[queuedColumns] = seed;
      heapSlotByColumn[seed] = queuedColumns++;
    }

    while (queuedColumns > 0) {
      int column = popNearest();
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = grade.surveyedGround.neighbour[column][direction];
        if (!grade.linked(column, adjacent, direction)) {
          continue;
        }
        // Identity means one declaration: equal-valued overrides on opposite sides of
        // a terrace boundary still meet at the base grade.
        long step =
            grade.terraceSlopeByColumn[column] == grade.terraceSlopeByColumn[adjacent]
                ? edgeRiseByColumn[column]
                : baseRisePerStep;
        long next =
            cumulativeRiseByColumn[column]
                + Math.min(step, unreachableRiseUnits - cumulativeRiseByColumn[column]);
        if (next < cumulativeRiseByColumn[adjacent]) {
          shortenDistance(adjacent, next);
        }
      }
    }
  }

  /// Restores the heap after removing its minimum and keeps each reverse slot current.
  private int popNearest() {
    int nearest = columnByHeapSlot[0];
    int last = columnByHeapSlot[--queuedColumns];
    heapSlotByColumn[nearest] = -1;
    if (queuedColumns == 0) {
      return nearest;
    }

    int position = 0;
    while (2 * position + 1 < queuedColumns) {
      int child = 2 * position + 1;
      if (child + 1 < queuedColumns
          && cumulativeRiseByColumn[columnByHeapSlot[child + 1]]
              < cumulativeRiseByColumn[columnByHeapSlot[child]]) {
        child++;
      }
      if (cumulativeRiseByColumn[last] <= cumulativeRiseByColumn[columnByHeapSlot[child]]) {
        break;
      }
      columnByHeapSlot[position] = columnByHeapSlot[child];
      heapSlotByColumn[columnByHeapSlot[position]] = position;
      position = child;
    }
    columnByHeapSlot[position] = last;
    heapSlotByColumn[last] = position;
    return nearest;
  }

  /// Inserts an unvisited column or moves an existing heap entry toward the root.
  private void shortenDistance(int column, long next) {
    cumulativeRiseByColumn[column] = next;
    int position = heapSlotByColumn[column];
    if (position < 0) {
      position = queuedColumns++;
    }
    while (position > 0) {
      int parent = (position - 1) / 2;
      if (cumulativeRiseByColumn[columnByHeapSlot[parent]] <= next) {
        break;
      }
      columnByHeapSlot[position] = columnByHeapSlot[parent];
      heapSlotByColumn[columnByHeapSlot[position]] = position;
      position = parent;
    }
    columnByHeapSlot[position] = column;
    heapSlotByColumn[column] = position;
  }

  /// Finds the highest whole-block rise affordable after reserving the run for every bench.
  int allowance(int column) {
    long availableRiseUnits = cumulativeRiseByColumn[column];
    int upper = (int) Math.min(maxSurveyRiseBlocks, availableRiseUnits / riseUnitsPerBlock);
    if (grade.benchIntervalY == 0
        || grade.benchWidthColumns == 0
        || availableRiseUnits == unreachableRiseUnits) {
      return upper;
    }

    // A bench is level horizontal run. Reserve it at the site's base rate, not at a
    // local ramp rate, before spending the remaining budget on vertical rise.
    int lower = 0;
    while (lower < upper) {
      int rise = lower + (upper - lower + 1) / 2;
      long benchRunColumns = (long) ((rise - 1) / grade.benchIntervalY) * grade.benchWidthColumns;
      if (benchRunColumns <= (availableRiseUnits - rise * riseUnitsPerBlock) / baseRisePerStep) {
        lower = rise;
      } else {
        upper = rise - 1;
      }
    }
    return lower;
  }
}
