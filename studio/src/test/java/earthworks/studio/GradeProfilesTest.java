package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/// Exercises the linear profile check against the independent all-prefix rule.
class GradeProfilesTest {
  @Test
  void anUnchangedDestinationUsesTheFillSlopeAcrossAllPrefixes() throws InterruptedException {
    int[] heights = {0, 1, 2};
    var profiles = profiles(heights, new boolean[3], settings("1", "1/2"));

    assertEquals(GradeProfiles.Failure.FILL, profiles.firstFailure(heights, columnOrder(3)));
  }

  @Test
  void aCutDestinationChangesTheRunOnlyWhenTheRatioChanges() throws InterruptedException {
    int[] heights = {0, 1, 2};
    int[] intact = {0, 1, 3};
    var different = profiles(intact, new boolean[3], settings("1", "1/2"));
    var equal = profiles(intact, new boolean[3], settings("2/4", "0.5"));

    assertNull(different.firstFailure(heights, columnOrder(3)));
    assertEquals(GradeProfiles.Failure.CUT, equal.firstFailure(heights, columnOrder(3)));
  }

  @Test
  void aPairOfKeptColumnsSplitsARun() throws InterruptedException {
    int[] heights = {0, 1, 2, 3};
    boolean[] kept = {false, true, true, false};
    var profiles = profiles(heights, kept, settings("1/2", "1/2"));

    assertNull(profiles.firstFailure(heights, columnOrder(4)));
  }

  @Test
  void theLinearSweepAgreesWithEveryPrefixOnSyntheticStrips() throws InterruptedException {
    var random = new Random(71);
    var slopes = List.of("1/4", "1/2", "2/3", "1", "4611686018427387903/9223372036854775807");
    for (int example = 0; example < 400; example++) {
      int length = random.nextInt(2, 40);
      int[] intact = new int[length];
      int[] heights = new int[length];
      boolean[] kept = new boolean[length];
      for (int i = 0; i < length; i++) {
        heights[i] = i == 0 ? -12 : heights[i - 1] + random.nextInt(-1, 2);
        intact[i] = heights[i] + random.nextInt(-1, 2);
        kept[i] = random.nextBoolean();
      }
      var settings =
          settings(
              slopes.get(random.nextInt(slopes.size())), slopes.get(random.nextInt(slopes.size())));
      var check = profiles(intact, kept, settings);

      assertEquals(
          anyPrefixFails(intact, heights, kept, settings),
          check.firstFailure(heights, columnOrder(length)) != null,
          "strip " + example);
    }
  }

  private static int[] columnOrder(int length) {
    return IntStream.range(0, length).toArray();
  }

  private static PadDesign.Settings settings(String cut, String fill) {
    return new PadDesign.Settings(
        PadDesign.Slope.read(cut), PadDesign.Slope.read(fill), 0, 0, -1, 0);
  }

  /// A one-column-wide strip isolates straight profiles from the four-neighbour shape rule.
  private static GradeProfiles profiles(int[] intact, boolean[] kept, PadDesign.Settings settings)
      throws InterruptedException {
    var columns = new ArrayList<SurveyedGround.Column>();
    var keeps = new ArrayList<SurveyBox>();
    for (int x = 0; x < intact.length; x++) {
      columns.add(new SurveyedGround.Column(x, 0, intact[x], intact[x], false, false));
      if (kept[x]) keeps.add(strip(x, x));
    }
    var design =
        new PadDesign(
            List.of(strip(0, intact.length - 1)),
            List.of(),
            keeps,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            false,
            true,
            Long.MAX_VALUE);
    var ground = new SurveyedGround(-64, 64, true, columns);
    return new GradeProfiles(new GradeSurvey(ground, design, settings, true, List.of()), settings);
  }

  private static SurveyBox strip(int from, int to) {
    return new SurveyBox(new SurveyBox.Cell(from, -64, 0), new SurveyBox.Cell(to, 64, 0));
  }

  private static boolean anyPrefixFails(
      int[] intact, int[] heights, boolean[] kept, PadDesign.Settings settings) {
    for (int from = 0; from < heights.length - 1; from++) {
      PadDesign.Slope rule = null;
      for (int to = from + 1; to < heights.length; to++) {
        if (kept[to - 1] && kept[to]) break;
        var next = heights[to] < intact[to] ? settings.cut() : settings.fill();
        if (rule != null && !rule.equals(next)) break;
        rule = next;
        long rise = Math.abs((long) heights[to] - heights[from]);
        var required = BigInteger.valueOf(rise - 1).multiply(rule.run());
        var allowed = BigInteger.valueOf(to - from).multiply(rule.rise());
        if (required.compareTo(allowed) >= 0) return true;
      }
    }
    return false;
  }
}
