package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.assemblyengine.extension.api.Rational;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Checks the reverse sweep against an independent ceiling calculation in origin and prefix order.
class StraightProfileTest {
  private static final int EAST = 1;
  private static final Rational HALF = new Rational(1, 2);
  private static final Rational WIDE_RATIO =
      new Rational(4_611_686_018_427_387_903L, Long.MAX_VALUE);

  @Test
  void theSweepMatchesEveryPrefixAcrossMixedRatiosAndBrokenRuns() {
    var random = new Random(71);
    var ratios = List.of(new Rational(1, 4), HALF, new Rational(2, 3), WIDE_RATIO);
    for (int example = 0; example < 500; example++) {
      int length = random.nextInt(2, 60);
      int[] heights = new int[length];
      Rational[] grades = new Rational[length - 1];
      int[][] neighbours = stripNeighbours(length);
      Rational ratio = HALF;
      for (int edge = 0; edge < grades.length; edge++) {
        heights[edge + 1] = heights[edge] + random.nextInt(-1, 2);
        if (random.nextInt(4) == 0) {
          ratio = ratios.get(random.nextInt(ratios.size()));
        }
        if (random.nextInt(13) == 0) {
          neighbours[edge][EAST] = -1;
          neighbours[edge + 1][EAST ^ 1] = -1;
        } else if (random.nextInt(9) != 0) {
          grades[edge] = new Rational(ratio.numerator(), ratio.denominator());
        }
      }

      assertSameFirstViolation(heights, neighbours, grades, "strip " + example);
    }
  }

  @Test
  void signedHeightDifferencesRemainExactAtBothIntegerLimits() {
    var ratios =
        List.of(
            new Rational(Integer.MAX_VALUE, Integer.MAX_VALUE - 1),
            WIDE_RATIO,
            new Rational(Long.MAX_VALUE, 2));
    for (var ratio : ratios) {
      var grades = new Rational[] {ratio, ratio};
      assertSameFirstViolation(
          new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE},
          stripNeighbours(3),
          grades,
          "rise at " + ratio);
      assertSameFirstViolation(
          new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE},
          stripNeighbours(3),
          grades,
          "fall at " + ratio);
    }
  }

  @Test
  void reportsTheNearestFailingDestinationFromTheEarliestOrigin() {
    int[] heights = {0, 1, 2, 3, 4};
    var secondEdge = new Rational(1, 2);
    Rational[] grades = {HALF, secondEdge, HALF, HALF};
    var profile =
        new StraightProfile(
            stripNeighbours(heights.length), heights, EAST, (from, to) -> grades[from]);

    int origin = profile.firstSteepOrigin();
    var prefix = profile.firstSteepPrefix(origin);

    assertEquals(0, origin);
    assertEquals(2, prefix.destination());
    assertEquals(2, prefix.distance());
    assertSame(secondEdge, prefix.slope());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void visitsEachEdgeOnceAndReplaysOnlyTheSelectedLongPrefix(boolean endsInJump) {
    int[] heights = new int[32_768];
    int last = heights.length - 1;
    heights[last] = endsInJump ? 2 : 0;
    var ratio = new Rational(1, last);
    int[] visits = new int[last];
    int[] expectedVisits = new int[last];
    var profile =
        new StraightProfile(
            stripNeighbours(heights.length),
            heights,
            EAST,
            (from, to) -> {
              visits[from]++;
              return ratio;
            });

    int origin = profile.firstSteepOrigin();

    Arrays.fill(expectedVisits, 1);
    assertArrayEquals(expectedVisits, visits);
    assertEquals(endsInJump ? 0 : -1, origin);
    if (endsInJump) {
      // Earlier destinations are flat and the final jump exceeds one block even over the full
      // strip.
      assertEquals(new StraightProfile.Prefix(last, last, ratio), profile.firstSteepPrefix(origin));
      Arrays.fill(expectedVisits, 2);
      assertArrayEquals(expectedVisits, visits);
    }
  }

  private static int[][] stripNeighbours(int length) {
    int[][] neighbours = new int[length][2];
    for (int column = 0; column < length; column++) {
      neighbours[column][EAST ^ 1] = column - 1;
      neighbours[column][EAST] = column + 1 < length ? column + 1 : -1;
    }
    return neighbours;
  }

  private static void assertSameFirstViolation(
      int[] heights, int[][] neighbours, Rational[] grades, String example) {
    var expected = firstViolationByPrefixes(heights, neighbours, grades);
    var profile = new StraightProfile(neighbours, heights, EAST, (from, to) -> grades[from]);

    int actualOrigin = profile.firstSteepOrigin();

    assertEquals(expected == null ? -1 : expected.origin(), actualOrigin, example);
    if (expected != null) {
      var actual = profile.firstSteepPrefix(actualOrigin);
      assertEquals(expected.destination(), actual.destination(), example);
      assertEquals(expected.destination() - expected.origin(), actual.distance(), example);
      assertSame(grades[expected.destination() - 1], actual.slope(), example);
    }
  }

  private record Violation(int origin, int destination) {}

  /// Tests the ceiling directly, in the order of the original all-prefix verifier.
  private static Violation firstViolationByPrefixes(
      int[] heights, int[][] neighbours, Rational[] grades) {
    for (int origin = 0; origin < heights.length - 1; origin++) {
      Rational rule = grades[origin];
      for (int to = origin + 1; to < heights.length; to++) {
        if (rule == null || !rule.equals(grades[to - 1]) || neighbours[to - 1][EAST] < 0) {
          break;
        }
        var rise = BigInteger.valueOf(Math.abs((long) heights[to] - heights[origin]));
        var denominator = BigInteger.valueOf(rule.denominator());
        var allowed =
            BigInteger.valueOf(rule.numerator()).multiply(BigInteger.valueOf(to - origin));
        var ceiling = allowed.add(denominator).subtract(BigInteger.ONE).divide(denominator);
        if (rise.compareTo(ceiling) > 0) {
          return new Violation(origin, to);
        }
      }
    }
    return null;
  }
}
