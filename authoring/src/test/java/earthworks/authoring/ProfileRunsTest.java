package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Layered;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// Runs the shared grade profile cases through the authoring check, then lowers the solution the
/// writer encodes for the same surface. Both checks must reach the same verdict.
final class ProfileRunsTest {
  private static final Path CASES = Path.of("tests", "grade", "profile-runs.txt");
  private static final int NORTH = 2;
  private static final int SITE_TOP = 12;

  @ParameterizedTest(name = "{0}")
  @MethodSource("strips")
  void theAuthoringCheckFollowsTheSharedRule(Strip strip) throws Exception {
    var profile = strip.profile();
    var check = strip.prepare();

    var failure = profile.expectedFailure();
    if (failure == null) {
      check.verify();
      assertTrue(check.lowers(), "the saved solution lowers");
      return;
    }
    var refusal = assertThrows(Ground.Refusal.class, check::verify);

    var stop = refusal.stop();
    int destination = failure.destination();
    assertEquals(strip.axis().cell(destination, profile.heights()[destination]), stop.box());
    assertTrue(
        stop.reason()
            .startsWith(
                "The terrain exceeds the "
                    + failure.label()
                    + " of "
                    + Grade.numberText(profile.ratioOf(failure.rule()))
                    + "."),
        stop.reason());
    assertEquals(Optional.of(check.subjectOf(failure.rule())), stop.subject());
    assertThrows(LoweringRefusal.class, check::lowers);
  }

  /// Random strips with mixed ratios, overrides, keeps and faces. Whenever authoring decides on the
  /// grade profile, the lowerer must decide the same way for the solution the writer encodes.
  @Test
  void theSavedSolutionCheckAgreesWithAuthoringOnRandomStrips() throws Exception {
    var random = new Random(16);
    var ratios = List.of("1/3", "1/2", "2/3", "1");
    int decided = 0;
    for (int example = 0; example < 300; example++) {
      var profile = ProfileCase.random(random, ratios);
      var axis = Axis.values()[random.nextInt(2)];
      PreparedCheck check;
      try {
        check = new Strip(profile, axis).prepare();
      } catch (Ground.Refusal noDonor) {
        // A changed patch without untouched ground beside it has no materials to save.
        continue;
      }

      Boolean authoringAccepts = check.profileVerdict();
      if (authoringAccepts == null) continue;
      decided++;

      boolean lowererAccepts;
      try {
        lowererAccepts = check.lowers();
      } catch (LoweringRefusal refused) {
        lowererAccepts = false;
      }
      assertEquals(authoringAccepts, lowererAccepts, profile + " along " + axis);
    }
    assertTrue(decided > 200, "decided " + decided);
  }

  static Stream<Strip> strips() throws IOException {
    var strips = new ArrayList<Strip>();
    for (var profile : ProfileCase.readAll(CASES)) {
      for (var axis : Axis.values()) strips.add(new Strip(profile, axis));
    }
    return strips.stream();
  }

  /// One shared case laid out along one axis.
  record Strip(ProfileCase profile, Axis axis) {
    /// Captures the intact strip, declares the grades and keeps, and sets the solved surface.
    /// Terrace overrides follow the terrace rule directly, skipping kept columns, so the check sees
    /// the declared grades without tracing bands.
    PreparedCheck prepare() {
      var world = new CapturedWorld();
      int last = profile.heights().length - 1;
      var end = axis.at(last);
      world.setSiteBounds(new Box(new Position(0, 0, 0), new Position(end.x(), SITE_TOP, end.z())));
      for (int i = 0; i <= last; i++) {
        var at = axis.at(i);
        for (int y = CapturedWorld.GRASS_TOP + 1; y <= profile.intact()[i]; y++) {
          world.captureBlock(at.x(), y, at.z(), "minecraft:stone");
        }
      }
      world.allowSlopes(copy(profile.cut()), copy(profile.fill()));
      var keeps = new ArrayList<Box>();
      for (int column : profile.keep()) {
        var at = axis.at(column);
        int top = profile.intact()[column];
        keeps.add(new Box(new Position(at.x(), top, at.z()), new Position(at.x(), top, at.z())));
      }
      if (!keeps.isEmpty()) world.keep(keeps);
      var regions = new ArrayList<Box>();
      var slopes = new ArrayList<Rational>();
      for (var terrace : profile.terraces()) {
        var first = axis.at(terrace.first());
        var to = axis.at(terrace.last());
        regions.add(
            new Box(new Position(first.x(), 0, first.z()), new Position(to.x(), SITE_TOP, to.z())));
        slopes.add(copy(terrace.slope()));
      }
      if (!regions.isEmpty()) world.declareTerraceSlopes(regions, slopes);

      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = ground.intactTopY.clone();
      for (int i = 0; i <= last; i++) {
        int column = axis.column(ground, i);
        surface[column] = profile.heights()[i];
        // The strip has no interior, so only keeps hold their height.
        grade.holdIntactHeight[column] = ground.kept[column];
        // A face across the strip keeps every column in the saved solution without breaking it.
        grade.addFace(column, axis.acrossDirection);
        if (profile.faces().contains(i)) grade.addFace(column, axis.alongDirection);
      }
      for (int k = 0; k < profile.terraces().size(); k++) {
        var terrace = profile.terraces().get(k);
        grade.terraceSlopeRows.put(slopes.get(k), k);
        for (int i = terrace.first(); i <= terrace.last(); i++) {
          int column = axis.column(ground, i);
          if (!ground.kept[column]) grade.overrideTerraceSlope(column, slopes.get(k));
        }
      }
      return new PreparedCheck(world, ground, grade, Materials.choose(ground, surface, grade));
    }

    @Override
    public String toString() {
      return profile.name() + " along " + axis.label;
    }
  }

  /// The surveyed strip, its grade rules and the rows the writer would save for its surface.
  record PreparedCheck(CapturedWorld world, Ground ground, Grade grade, List<Layered> rows) {
    void verify() {
      new TerrainCheck(ground, grade).verify(rows);
    }

    /// True or false when the grade profile decides the check, or null when another rule refuses.
    Boolean profileVerdict() {
      try {
        verify();
        return true;
      } catch (Ground.Refusal refused) {
        return refused.stop().reason().startsWith("The terrain exceeds the") ? false : null;
      }
    }

    boolean lowers() throws Exception {
      var bytes = new ByteArrayOutputStream();
      SolvedWriter.layered(bytes, grade.design, rows, List.of(), List.of(), List.of(), List.of());
      world.acceptSolution(
          new Solution(new Name("solved"), ByteBuffer.wrap(bytes.toByteArray()), "", List.of()));
      world.lowerSolved();
      return true;
    }

    StopSubject subjectOf(String rule) {
      return switch (rule) {
        case "cut" -> ground.subject("cut_slope");
        case "fill" -> ground.subject("fill_slope");
        default ->
            ground.subject(
                "terraces", Integer.parseInt(rule.substring("terrace".length())), "edge_slope");
      };
    }
  }

  private record Coordinates(int x, int z) {}

  /// Lays the strip along one axis with the fixed coordinate at zero. Directions follow [Ground].
  enum Axis {
    X("x", 1, NORTH),
    Z("z", 3, 0);

    final String label;
    final int alongDirection;
    final int acrossDirection;

    Axis(String label, int alongDirection, int acrossDirection) {
      this.label = label;
      this.alongDirection = alongDirection;
      this.acrossDirection = acrossDirection;
    }

    Coordinates at(int column) {
      return this == X ? new Coordinates(column, 0) : new Coordinates(0, column);
    }

    int column(Ground ground, int column) {
      var at = at(column);
      return ground.at(at.x(), at.z());
    }

    Box cell(int column, int y) {
      var at = at(column);
      return Ground.cell(at.x(), y, at.z());
    }
  }

  /// A fresh object for each declaration, as separate declarations supply.
  private static Rational copy(Rational ratio) {
    return new Rational(ratio.numerator(), ratio.denominator());
  }

  /// One line of the shared case file. See the file's header for the fields.
  record ProfileCase(
      String name,
      int[] heights,
      int[] intact,
      Rational cut,
      Rational fill,
      List<TerraceRange> terraces,
      List<Integer> keep,
      List<Integer> faces,
      ExpectedFailure expectedFailure) {
    static List<ProfileCase> readAll(Path file) throws IOException {
      var cases = new ArrayList<ProfileCase>();
      for (String line : Files.readAllLines(file)) {
        if (!line.isBlank() && !line.startsWith("#")) cases.add(parse(line));
      }
      return cases;
    }

    static ProfileCase parse(String line) {
      var fields = new HashMap<String, String>();
      for (String field : line.trim().split("\\s+")) {
        int equals = field.indexOf('=');
        fields.put(field.substring(0, equals), field.substring(equals + 1));
      }
      int[] heights = integers(fields.get("heights"));
      var terraces = new ArrayList<TerraceRange>();
      for (String terrace : list(fields.get("terraces"), ";")) {
        String[] parts = terrace.split("[-:]");
        terraces.add(
            new TerraceRange(
                Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), ratio(parts[2])));
      }
      String expect = fields.get("expect");
      ExpectedFailure failure = null;
      if (!expect.equals("pass")) {
        String[] parts = expect.split(":");
        failure = new ExpectedFailure(Integer.parseInt(parts[1]), parts[2]);
      }
      return new ProfileCase(
          fields.get("case"),
          heights,
          fields.containsKey("intact") ? integers(fields.get("intact")) : heights,
          ratio(fields.get("cut")),
          ratio(fields.get("fill")),
          List.copyOf(terraces),
          list(fields.get("keep"), ",").stream().map(Integer::parseInt).toList(),
          list(fields.get("faces"), ",").stream().map(Integer::parseInt).toList(),
          failure);
    }

    /// A strip of two to eight columns whose heights change by at most two blocks per column.
    static ProfileCase random(Random random, List<String> ratios) {
      int length = random.nextInt(2, 9);
      int[] heights = new int[length];
      int[] intact = new int[length];
      var keep = new ArrayList<Integer>();
      var faces = new ArrayList<Integer>();
      heights[0] = 7;
      for (int i = 0; i < length; i++) {
        if (i > 0) heights[i] = Math.clamp(heights[i - 1] + random.nextInt(-2, 3), 5, 10);
        intact[i] = random.nextInt(3) == 0 ? Math.min(heights[i] + 1, 10) : heights[i];
        if (intact[i] == heights[i] && random.nextInt(4) == 0) keep.add(i);
        if (random.nextInt(8) == 0) faces.add(i);
      }
      var terraces = new ArrayList<TerraceRange>();
      int next = 0;
      while (next < length && terraces.size() < 2) {
        int first = next + random.nextInt(length - next);
        int last = first + random.nextInt(length - first);
        if (random.nextBoolean()) {
          terraces.add(new TerraceRange(first, last, ratio(pick(random, ratios))));
        }
        next = last + 1;
      }
      return new ProfileCase(
          "random",
          heights,
          intact,
          ratio(pick(random, ratios)),
          ratio(pick(random, ratios)),
          List.copyOf(terraces),
          List.copyOf(keep),
          List.copyOf(faces),
          null);
    }

    Rational ratioOf(String rule) {
      return switch (rule) {
        case "cut" -> cut;
        case "fill" -> fill;
        default -> terraces.get(Integer.parseInt(rule.substring("terrace".length()))).slope();
      };
    }

    private static String pick(Random random, List<String> values) {
      return values.get(random.nextInt(values.size()));
    }

    private static List<String> list(String text, String separator) {
      return text == null ? List.of() : Arrays.asList(text.split(separator));
    }

    private static int[] integers(String text) {
      return Arrays.stream(text.split(",")).mapToInt(Integer::parseInt).toArray();
    }

    private static Rational ratio(String text) {
      String[] parts = text.split("/");
      return new Rational(
          Long.parseLong(parts[0]), parts.length == 1 ? 1 : Long.parseLong(parts[1]));
    }

    @Override
    public String toString() {
      return name
          + " heights="
          + Arrays.toString(heights)
          + " intact="
          + Arrays.toString(intact)
          + " cut="
          + cut
          + " fill="
          + fill
          + " terraces="
          + terraces
          + " keep="
          + keep
          + " faces="
          + faces;
    }
  }

  record TerraceRange(int first, int last, Rational slope) {}

  record ExpectedFailure(int destination, String rule) {
    String label() {
      return switch (rule) {
        case "cut" -> "Cut slope";
        case "fill" -> "Fill slope";
        default -> "Terrace slope";
      };
    }
  }
}
