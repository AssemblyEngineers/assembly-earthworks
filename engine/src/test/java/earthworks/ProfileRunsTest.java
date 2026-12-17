package earthworks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter;
import earthworks.authoring.SolvedWriter.Column;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// Lowers the shared grade profile cases as saved solutions of every layout version, along both
/// axes, and expects the verdict and the failing edge that the authoring check reports.
final class ProfileRunsTest {
  private static final Path CASES = Path.of("tests", "grade", "profile-runs.txt");
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final Role EARTH =
      new Role(new RoleName("earthworks:ground"), SpatialClass.EARTH, Scope.UNSCOPED);
  private static final int AEWS_MAGIC = 0x41455753;
  private static final int LATEST_VERSION = Payload.PLANTING_GUARDS_VERSION;
  private static final Box SITE = new Box(new Position(-20, -20, -20), new Position(20, 20, 20));

  @ParameterizedTest(name = "{0}")
  @MethodSource("savedSolutions")
  void theSavedSolutionCheckFollowsTheSharedRule(SavedSolution solution)
      throws IOException, LoweringRefusal {
    var profile = solution.profile();
    Element element = solution.element();

    if (profile.expectedFailure() == null) {
      assertTrue(lower(element), "accepted");
      return;
    }
    var refusal = assertThrows(LoweringRefusal.class, () -> lower(element));

    var failure = profile.expectedFailure();
    int destination = failure.destination();
    String axis = solution.axis().label;
    String fixedAxis = solution.axis() == Axis.X ? "z" : "x";
    Rational slope = profile.ratioOf(failure.rule());
    assertTrue(
        refusal.getMessage().startsWith("Saved solution is too steep along " + axis + " at "),
        refusal.getMessage());
    assertTrue(
        refusal
            .getMessage()
            .endsWith(
                " to "
                    + axis
                    + "="
                    + destination
                    + ", y="
                    + profile.heights()[destination]
                    + ". "
                    + failure.label()
                    + ": "
                    + slope.numerator()
                    + "/"
                    + slope.denominator()
                    + " (rise rounded up)."),
        refusal.getMessage());
    assertTrue(refusal.getMessage().contains(" at " + fixedAxis + "=0: "), refusal.getMessage());
  }

  /// A column absent from the solution was not changed and ends the run, as a face does.
  @Test
  void anOmittedColumnEndsTheRun() throws IOException, LoweringRefusal {
    var profile = ProfileCase.parse("case=gap heights=5,6,7 cut=1/3 fill=1/3 expect=pass");
    var columns = new ArrayList<>(Axis.X.columns(profile, LATEST_VERSION));
    columns.remove(1);

    var element = design(profile, Axis.X).element(layered(LATEST_VERSION, columns));

    assertTrue(lower(element));
  }

  private boolean lower(Element element) throws LoweringRefusal {
    new Terrain(EARTH).lower(element);
    return true;
  }

  static Stream<SavedSolution> savedSolutions() throws IOException {
    var solutions = new ArrayList<SavedSolution>();
    for (var profile : ProfileCase.readAll(CASES)) {
      // Version 1 has neither faces nor terrace grades.
      int oldest = profile.terraces().isEmpty() && profile.faces().isEmpty() ? 1 : 2;
      for (var axis : Axis.values()) {
        for (int version = oldest; version <= LATEST_VERSION; version++) {
          solutions.add(new SavedSolution(profile, axis, version));
        }
      }
    }
    return solutions.stream();
  }

  /// One shared case encoded along one axis in one layout version.
  record SavedSolution(ProfileCase profile, Axis axis, int version) {
    Element element() throws IOException {
      var design = design(profile, axis);
      if (version == 1) {
        var columns = new ArrayList<Column>();
        for (int i = 0; i < profile.heights().length; i++) {
          var at = axis.at(i);
          columns.add(new Column(at.x(), at.z(), profile.intact()[i], profile.heights()[i], DIRT));
        }
        var bytes = new ByteArrayOutputStream();
        SolvedWriter.write(bytes, design.element(null), columns, List.of(), List.of());
        return design.element(bytes.toByteArray());
      }
      return design.element(layered(version, axis.columns(profile, version)));
    }

    @Override
    public String toString() {
      return profile.name() + " along " + axis.label + " in v" + version;
    }
  }

  private static Design design(ProfileCase profile, Axis axis) {
    var keeps = new ArrayList<Box>();
    for (int column : profile.keep()) {
      var at = axis.at(column);
      int top = profile.intact()[column];
      keeps.add(new Box(new Position(at.x(), top, at.z()), new Position(at.x(), top, at.z())));
    }
    var terraces = new ArrayList<RecordValue>();
    for (var terrace : profile.terraces()) {
      var first = axis.at(terrace.first());
      var last = axis.at(terrace.last());
      var box =
          new Box(new Position(first.x(), -20, first.z()), new Position(last.x(), 20, last.z()));
      terraces.add(terraceRecord(box, terrace.slope()));
    }
    return new Design(profile.cut(), profile.fill(), keeps, terraces);
  }

  /// Writes the layered columns of one version with every optional section empty.
  private static byte[] layered(int version, List<WireColumn> columns) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    data.writeInt(AEWS_MAGIC);
    data.writeByte(version);
    data.write(new byte[32]);
    data.writeInt(0);
    data.writeInt(0);
    byte[] block = DIRT.block().getBytes(StandardCharsets.US_ASCII);
    data.writeInt(1);
    data.writeByte(block.length);
    data.write(block);
    data.writeInt(0);

    if (version >= Payload.SOURCE_GUARDS_VERSION) data.writeInt(0);
    data.writeInt(columns.size());
    for (var column : columns) column.writeTo(data, version);
    if (version >= 3) {
      data.writeInt(0);
      data.writeInt(0);
    }
    if (version >= Payload.RESTORATIONS_VERSION) data.writeInt(0);

    var crc = new CRC32();
    crc.update(bytes.toByteArray());
    data.writeInt((int) crc.getValue());
    return bytes.toByteArray();
  }

  /// A layered column with dirt filling from its intact top through its target.
  private record WireColumn(int x, int z, int intactY, int targetY, int faces) {
    void writeTo(DataOutputStream data, int version) throws IOException {
      data.writeInt(x);
      data.writeInt(z);
      data.writeInt(intactY);
      data.writeInt(targetY);
      data.writeInt(faces);
      if (version >= 4) data.writeInt(0);
      if (targetY > intactY) {
        data.writeInt(1);
        data.writeInt(intactY + 1);
        data.writeInt(targetY);
        data.writeInt(0);
      } else {
        data.writeInt(0);
      }
    }
  }

  private record Coordinates(int x, int z) {}

  /// Places the strip along one axis, with the fixed coordinate at zero.
  enum Axis {
    X("x", 2),
    Z("z", 8);

    final String label;
    private final int farFace;

    Axis(String label, int farFace) {
      this.label = label;
      this.farFace = farFace;
    }

    Coordinates at(int column) {
      return this == X ? new Coordinates(column, 0) : new Coordinates(0, column);
    }

    List<WireColumn> columns(ProfileCase profile, int version) {
      var columns = new ArrayList<WireColumn>();
      for (int i = 0; i < profile.heights().length; i++) {
        var at = at(i);
        int faces = profile.faces().contains(i) ? farFace : 0;
        columns.add(
            new WireColumn(at.x(), at.z(), profile.intact()[i], profile.heights()[i], faces));
      }
      return columns;
    }
  }

  /// The design members the lowerer reads. Each base grade read returns a fresh object.
  private record Design(Rational cut, Rational fill, List<Box> keeps, List<RecordValue> terraces) {
    Element element(byte[] payload) {
      return proxy(Element.class, (method, args) -> read(method, args, payload));
    }

    private Object read(String method, Object[] args, byte[] payload) {
      return switch (method) {
        case "name" -> new Name("grade");
        case "has" ->
            switch (member(args)) {
              case "fits", "edges" -> false;
              case "solved" -> payload != null;
              case "keep" -> !keeps.isEmpty();
              case "terraces" -> !terraces.isEmpty();
              default -> throw new AssertionError(args[0]);
            };
        case "numberOrSetting" -> {
          var grade = ((Member) args[0]).equals(Engine.CUT) ? cut : fill;
          yield new Rational(grade.numerator(), grade.denominator());
        }
        case "count" ->
            switch (member(args)) {
              case "areas" -> 1;
              case "keep" -> keeps.size();
              case "terraces" -> terraces.size();
              default -> throw new AssertionError(args[0]);
            };
        case "digest" -> ByteBuffer.allocate(32);
        case "dataFile" -> ByteBuffer.wrap(payload).asReadOnlyBuffer();
        case "record" ->
            switch (member(args)) {
              case "areas" -> boxRecord(SITE);
              case "keep" -> boxRecord(keeps.get((int) args[1]));
              case "terraces" -> terraces.get((int) args[1]);
              default -> throw new AssertionError(args[0]);
            };
        case "setting" ->
            proxy(
                Setting.class,
                (read, _) -> {
                  assertEquals("has", read);
                  return false;
                });
        default -> throw new AssertionError(method);
      };
    }
  }

  private static RecordValue boxRecord(Box box) {
    return proxy(
        RecordValue.class,
        (method, args) -> {
          assertEquals("box", method);
          return box;
        });
  }

  private static RecordValue terraceRecord(Box box, Rational slope) {
    return proxy(
        RecordValue.class,
        (method, args) ->
            switch (method + " " + member(args)) {
              case "box box" -> box;
              case "has edge_slope" -> true;
              case "number edge_slope" -> slope;
              default -> throw new AssertionError(method);
            });
  }

  private static String member(Object[] arguments) {
    return assertInstanceOf(Name.class, arguments[0]).text();
  }

  private static <T> T proxy(Class<T> type, Callback callback) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> callback.read(method.getName(), arguments)));
  }

  private interface Callback {
    Object read(String method, Object[] arguments);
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

    Rational ratioOf(String rule) {
      return switch (rule) {
        case "cut" -> cut;
        case "fill" -> fill;
        default -> terraces.get(Integer.parseInt(rule.substring("terrace".length()))).slope();
      };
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
      return name;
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
