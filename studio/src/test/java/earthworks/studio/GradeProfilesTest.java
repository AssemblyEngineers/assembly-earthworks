package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Exercises the linear profile check against the independent all-prefix rule.
class GradeProfilesTest {
  private static final Path SHARED_CASES = Path.of("tests", "grade", "profile-runs.txt");

  /// The level picker has no faces or terrace overrides, so it replays the shared cases without
  /// them, along both axes.
  @ParameterizedTest(name = "{0} along {1}")
  @MethodSource("sharedCases")
  void thePickerFollowsTheSharedRule(String name, String axis, Map<String, String> profile)
      throws InterruptedException {
    int[] heights = integers(profile.get("heights"));
    int[] intact = profile.containsKey("intact") ? integers(profile.get("intact")) : heights;
    boolean[] kept = new boolean[heights.length];
    if (profile.containsKey("keep")) {
      for (String column : profile.get("keep").split(",")) kept[Integer.parseInt(column)] = true;
    }
    var settings = settings(profile.get("cut"), profile.get("fill"));
    var check = profiles(intact, kept, settings, axis.equals("z"));

    var failure = check.firstFailure(heights, columnOrder(heights.length));

    String expect = profile.get("expect");
    var expected =
        expect.equals("pass")
            ? null
            : GradeProfiles.Failure.valueOf(expect.split(":")[2].toUpperCase(Locale.ROOT));
    assertEquals(expected, failure);
  }

  static Stream<Arguments> sharedCases() throws IOException {
    var cases = new ArrayList<Arguments>();
    for (String line : Files.readAllLines(SHARED_CASES)) {
      if (line.isBlank() || line.startsWith("#")) continue;
      var fields = new HashMap<String, String>();
      for (String field : line.trim().split("\\s+")) {
        int equals = field.indexOf('=');
        fields.put(field.substring(0, equals), field.substring(equals + 1));
      }
      if (fields.containsKey("terraces") || fields.containsKey("faces")) continue;
      for (String axis : List.of("x", "z")) {
        cases.add(Arguments.of(fields.get("case"), axis, Map.copyOf(fields)));
      }
    }
    return cases.stream();
  }

  private static int[] integers(String text) {
    return Arrays.stream(text.split(",")).mapToInt(Integer::parseInt).toArray();
  }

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
    return profiles(intact, kept, settings, false);
  }

  private static GradeProfiles profiles(
      int[] intact, boolean[] kept, PadDesign.Settings settings, boolean alongZ)
      throws InterruptedException {
    var columns = new ArrayList<SurveyedGround.Column>();
    var keeps = new ArrayList<SurveyBox>();
    for (int x = 0; x < intact.length; x++) {
      columns.add(
          alongZ
              ? new SurveyedGround.Column(0, x, intact[x], intact[x], false, false)
              : new SurveyedGround.Column(x, 0, intact[x], intact[x], false, false));
      if (kept[x]) keeps.add(strip(x, x, alongZ));
    }
    var design =
        new PadDesign(
            List.of(strip(0, intact.length - 1, alongZ)),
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

  private static SurveyBox strip(int from, int to, boolean alongZ) {
    return alongZ
        ? new SurveyBox(new SurveyBox.Cell(0, -64, from), new SurveyBox.Cell(0, 64, to))
        : new SurveyBox(new SurveyBox.Cell(from, -64, 0), new SurveyBox.Cell(to, 64, 0));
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
