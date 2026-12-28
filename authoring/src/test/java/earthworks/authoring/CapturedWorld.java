package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.Engine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.ElementArea;
import org.assemblyengine.authoring.api.ElementAreaPath;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.ChoiceValue;
import org.assemblyengine.extension.api.MemberPresentation.DataFileValue;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.ElementValue;
import org.assemblyengine.extension.api.MemberPresentation.IntegerValue;
import org.assemblyengine.extension.api.MemberPresentation.NumberValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Arranges one captured earthwork and exposes only the pinned API reads the solver exercises.
final class CapturedWorld {
  /// The choices of a landform's shape, in the order the kind declares them.
  static final int HILL = 0;

  static final int RIDGE = 1;

  static final int BOWL = 2;

  static final int VALLEY = 3;

  private static final FixtureDeclarations DECLARATIONS = registerFixture();
  private static final ElementKind EARTHWORK_KIND = DECLARATIONS.earthwork();

  private Box box = new Box(new Position(0, 0, 0), new Position(10, 12, 10));
  // Null declares the whole site bounds as the one Area.
  private List<Box> areaBoxes;
  private final List<Box> protections = new ArrayList<>();
  private final List<ElementAreaPath> peerAreas = new ArrayList<>();
  private final Map<String, Object> members = new HashMap<>();
  private Position uncapturedColumn;
  private final Set<Position> dataCells = new HashSet<>();
  // The plain's grass top is at 5; a pad at 7 requires two layers of fill.
  static final int GRASS_TOP = 5;
  private static final int PAD_TOP = GRASS_TOP + 2;
  private long padLevel;
  private final Map<Position, String> blocks = new HashMap<>();
  private final Map<String, BlockState> registryDefaults = new HashMap<>();
  private final Set<String> unregistered = new HashSet<>();
  private final Map<Position, BlockState> capturedStates = new HashMap<>();
  private final Set<Position> exactStateReads = new HashSet<>();
  private final List<SupportQuery> supportQueries = new ArrayList<>();
  private List<Position> stranded = List.of();
  private final Map<Name, Element> named = new HashMap<>();
  private final Map<Position, BlockState> firstBlocks = new HashMap<>();
  private final Map<Position, Builder> builders = new HashMap<>();
  private final Map<Position, Boolean> ownBlocks = new HashMap<>();
  private final List<List<Position>> firstBlockQueries = new ArrayList<>();
  private StoreFile acceptedGround;
  private final Element element = proxy(Element.class, this::readElement);
  private final SnapshotWorld world = proxy(SnapshotWorld.class, this::readWorld);
  private final Problem problem = proxy(Problem.class, this::readProblem);
  private final Job job = proxy(Job.class, CapturedWorld::readJob);

  private static final Set<String> EARTHWORK_MEMBERS =
      Set.of(
          "areas",
          "fits",
          "pads",
          "keep",
          "repair",
          "smooth",
          "terraces",
          "edges",
          "solved",
          "max_change",
          "cut_slope",
          "fill_slope",
          "bench_every",
          "bench_width",
          "shoreline",
          "clear",
          "replant",
          "replant_slope",
          "replant_from");
  private static final Set<String> SITE_SETTINGS =
      Set.of(
          "cut_slope",
          "fill_slope",
          "bench_every",
          "bench_width",
          "shore_hold",
          "shore_blend",
          "clear",
          "replant",
          "edge_smooth",
          "extra_natural");

  /// Fails at the unexpected read instead of supplying plausible data from another member.
  private static String requireMember(Object[] arguments, Set<String> allowed) {
    String member = key(arguments);
    assertTrue(
        allowed.contains(member), () -> "Unexpected read of " + member + "; expected " + allowed);
    return member;
  }

  private static String requireMember(Object[] arguments, String allowed) {
    assertEquals(allowed, key(arguments));
    return allowed;
  }

  /// Serves typed member reads and bounds-checks each list reference at the API boundary.
  private Object readElement(String method, Object[] arguments) {
    return switch (method) {
      case "name" -> new Name("grade");
      case "has" -> {
        var member = requireMember(arguments, EARTHWORK_MEMBERS);
        yield member.equals("areas") || members.containsKey(member);
      }
      case "choice" -> members.get(requireMember(arguments, "replant"));
      case "integer" -> members.get(requireMember(arguments, "max_change"));
      case "box" -> members.get(requireMember(arguments, "replant_from"));
      case "numberOrDefault", "choiceOrDefault" ->
          readDefaulted(members, EARTHWORK_KIND.presentation().members(), (Member) arguments[0]);
      case "integerOrSetting", "numberOrSetting", "choiceOrSetting" ->
          readInherited((Member) arguments[0]);
      case "count" -> entries(arguments).size();
      case "record" -> {
        String list = requireMember(arguments, Set.of("areas", "keep", "pads", "terraces"));
        Object row = entries(arguments).get((int) arguments[1]);
        yield row instanceof RecordValue spec
            ? spec
            : proxy(RecordValue.class, (field, args) -> readRecord(list, (Box) row, field, args));
      }
      case "setting" -> {
        String setting = requireMember(arguments, SITE_SETTINGS);
        yield setting.equals("extra_natural") && members.containsKey(setting)
            ? extraNatural()
            : proxy(Setting.class, (read, _) -> readSiteSetting(read, setting));
      }
      case "digest" -> ByteBuffer.allocate(32);
      case "digestOf", "element" -> {
        requireMember(arguments, Set.of("fits", "edges"));
        Object referenced = entries(arguments).get((int) arguments[1]);
        yield method.equals("element") ? referenced : ByteBuffer.allocate(32);
      }
      case "dataFile" -> ((Solution) members.get(requireMember(arguments, "solved"))).data();
      default -> throw new AssertionError(method);
    };
  }

  /// Resolves explicit overrides and defaults against the component registered for this fixture.
  private static Object readDefaulted(
      Map<String, Object> values, List<Declaration> declarations, Member member) {
    var declaration = declaration(declarations, member);
    return values.getOrDefault(member.name().text(), defaultValue(declaration));
  }

  private static Declaration declaration(List<Declaration> declarations, Member member) {
    return declarations.stream()
        .filter(candidate -> candidate.member().equals(member))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Unexpected member: " + member.name().text()));
  }

  private static Object defaultValue(Declaration declaration) {
    return switch (declaration.facts().defaultValue().orElseThrow()) {
      case ChoiceValue(var word) -> declaration.member().choices().indexOf(word);
      case IntegerValue(var integer) -> integer;
      case NumberValue(var number) -> number;
      case ElementValue(var name) ->
          throw new AssertionError("Unexpected element default: " + name.text());
      case DataFileValue(var file) ->
          throw new AssertionError("Unexpected data file default: " + file);
    };
  }

  /// Element overrides take precedence over the absent fixture site's declared defaults.
  private Object readInherited(Member member) {
    var facts = declaration(EARTHWORK_KIND.presentation().members(), member).facts();
    var inherited = facts.inherits().orElseThrow().text();
    return members.containsKey(member.name().text())
        ? members.get(member.name().text())
        : defaultValue(siteSetting(inherited));
  }

  private static Declaration siteSetting(String name) {
    return DECLARATIONS.settings().presentation().members().stream()
        .filter(declaration -> declaration.member().name().text().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private List<?> entries(Object[] arguments) {
    String member =
        requireMember(arguments, Set.of("areas", "keep", "pads", "fits", "edges", "terraces"));
    if (member.equals("areas")) {
      return areaBoxes == null ? List.of(box) : areaBoxes;
    }
    return (List<?>) members.get(member);
  }

  /// Only pads declare a level; areas and keep records supply a box and nothing else.
  private Object readRecord(String list, Box row, String field, Object[] arguments) {
    return switch (field) {
      case "box" -> {
        requireMember(arguments, "box");
        yield row;
      }
      case "integer" -> {
        assertEquals("pads", list);
        requireMember(arguments, "level");
        yield padLevel;
      }
      default -> throw new AssertionError(list + "." + field);
    };
  }

  /// The fixture has no written site settings; typed default reads use the registered values.
  private static Object readSiteSetting(String method, String name) {
    return switch (method) {
      case "has" -> false;
      case "integerOrDefault" -> (Long) defaultValue(siteSetting(name));
      case "numberOrDefault" -> (Rational) defaultValue(siteSetting(name));
      case "choiceOrDefault" -> (Integer) defaultValue(siteSetting(name));
      default -> throw new AssertionError(name + "." + method);
    };
  }

  /// Adds one block of the site's own to the natural ground.
  void addNaturalBlock(String block) {
    members.put("extra_natural", block);
  }

  private Setting extraNatural() {
    var row = proxy(RecordValue.class, (_, _) -> members.get("extra_natural"));
    return proxy(
        Setting.class,
        (read, _) ->
            switch (read) {
              case "has" -> true;
              case "count" -> 1;
              case "record" -> row;
              default -> throw new AssertionError("extra_natural." + read);
            });
  }

  /// Supplies a rock-backed plain with controlled block overrides and a missing capture seam.
  String block(long x, long y, long z) {
    if (uncapturedColumn != null && x == uncapturedColumn.x() && z == uncapturedColumn.z()) {
      throw new IllegalStateException("Unknown cell at " + x + "," + y + "," + z);
    }
    String override = blocks.get(new Position(x, y, z));
    return override != null ? override : intactBlock(y);
  }

  /// Supplies the plain's exact captured states; no biome was captured by default.
  private Object readWorld(String method, Object[] at) {
    String id = block((int) at[0], (int) at[1], (int) at[2]);
    return switch (method) {
      case "block" -> id;
      case "blockState" -> {
        exactStateReads.add(new Position((int) at[0], (int) at[1], (int) at[2]));
        var position = new Position((int) at[0], (int) at[1], (int) at[2]);
        yield capturedStates.getOrDefault(position, originalState(id));
      }
      case "hasBlockEntity" ->
          VanillaTraits.BLOCK_ENTITY.contains(Ground.shortId(id))
              || dataCells.contains(new Position((int) at[0], (int) at[1], (int) at[2]));
      case "biome" -> throw new IllegalStateException("missing biome");
      default -> throw new AssertionError(method);
    };
  }

  Set<Position> exactStateReads() {
    return Set.copyOf(exactStateReads);
  }

  void forgetStateReads() {
    exactStateReads.clear();
  }

  /// Captures a block in a state other than its usual one.
  void captureState(Position cell, BlockState state) {
    captureBlock(cell, state.block());
    capturedStates.put(cell, state);
  }

  /// The exact state that a capture of this cell holds.
  BlockState state(Position cell) {
    return capturedStates.getOrDefault(cell, originalState(block(cell.x(), cell.y(), cell.z())));
  }

  void forgetBlock(String block) {
    unregistered.add(block);
  }

  /// Capture states remain fixed when a solve selects different defaults for new writes.
  static BlockState originalState(String block) {
    var properties = VanillaTraits.legacyDefaults(block);
    return new BlockState(block, properties == null ? Map.of() : properties);
  }

  void setDefaultState(BlockState state) {
    registryDefaults.put(state.block(), state);
  }

  /// The fixture's plan fills in omitted properties of a bare placement from its current registry.
  BlockState plannedState(BlockState authored) {
    return authored.properties().isEmpty() ? defaultState(authored.block()) : authored;
  }

  private BlockState defaultState(String block) {
    var state = registryDefaults.get(block);
    return state == null ? originalState(block) : state;
  }

  /// The unmodified control world has one grass layer over dirt and a solid rock foundation.
  static String intactBlock(long y) {
    if (y > GRASS_TOP) {
      return Ground.AIR;
    }
    if (y == GRASS_TOP) {
      return "minecraft:grass_block";
    }
    return y == 4 ? "minecraft:dirt" : "minecraft:stone";
  }

  /// Supplies the frozen survey context and only the explicit named elements of the test.
  private Object readProblem(String method, Object[] arguments) {
    return switch (method) {
      case "element" -> element;
      // A dependent reads the site's settings from the problem, after the component's name.
      case "setting" -> {
        assertEquals(new Name("earthworks"), arguments[0]);
        yield readElement(method, new Object[] {arguments[1]});
      }
      case "named" -> {
        var found = named.get(arguments[0]);
        assertNotNull(found, () -> "Unknown named element " + arguments[0]);
        yield found;
      }
      case "defaultBlockState" ->
          Optional.of((String) arguments[0])
              .filter(block -> !unregistered.contains(block))
              .map(this::defaultState);
      case "stranded" -> recordSupportQuery(arguments);
      case "firstBlocks" -> answerFirstBlocks(arguments);
      case "builders" -> answer(builders, arguments);
      case "ownBlocks" -> answer(ownBlocks, arguments).keySet();
      case "storeFile" -> {
        if (acceptedGround == null) {
          yield Optional.empty();
        }
        assertEquals(acceptedGround.name(), arguments[0]);
        yield Optional.of(acceptedGround.data());
      }
      case "otherAreaPaths" -> peerAreas;
      case "bounds" -> box;
      case "world" -> world;
      case "protections" -> protections;
      default -> throw new AssertionError(method);
    };
  }

  private Map<Position, BlockState> answerFirstBlocks(Object[] arguments) {
    @SuppressWarnings("unchecked")
    var asked = (List<Position>) arguments[0];
    firstBlockQueries.add(List.copyOf(asked));
    return answer(firstBlocks, arguments);
  }

  private static <T> Map<Position, T> answer(Map<Position, T> known, Object[] arguments) {
    var found = new HashMap<Position, T>();
    for (var at : (List<?>) arguments[0]) {
      var entry = known.get((Position) at);
      if (entry != null) {
        found.put((Position) at, entry);
      }
    }
    return found;
  }

  /// Puts a block of another element of the design in a cell, as a plan would. The Engine then
  /// gives what stood there as the cell's first block.
  void construct(Position cell, String block) {
    firstBlocks.putIfAbsent(cell, state(cell));
    captureBlock(cell, block);
  }

  /// Gives a cell this first block, whatever stands there.
  void giveFirstBlock(Position cell, String block) {
    firstBlocks.put(cell, originalState(block));
  }

  /// Makes the block in a cell one that this element's own plan wrote. The Engine names no builder
  /// for it.
  void markOwn(Position cell) {
    ownBlocks.put(cell, true);
  }

  /// Names the element that built a cell, where the Engine can.
  void nameBuilder(Position cell, String element) {
    builders.put(cell, new Builder(new Name(element), false));
  }

  /// The cells of each first block query, in the order asked.
  List<List<Position>> firstBlockQueries() {
    return List.copyOf(firstBlockQueries);
  }

  /// The edit that a solve asked the Engine to check for stranded blocks.
  record SupportQuery(List<Position> removed, Map<Position, BlockState> replaced) {}

  /// Records what was asked and answers with the blocks that the test says are stranded, which is
  /// none unless it calls [#strand].
  @SuppressWarnings("unchecked")
  private List<Position> recordSupportQuery(Object[] arguments) {
    var removed = List.copyOf((List<Position>) arguments[0]);
    var replaced =
        arguments.length > 1
            ? Map.copyOf((Map<Position, BlockState>) arguments[1])
            : Map.<Position, BlockState>of();
    supportQueries.add(new SupportQuery(removed, replaced));
    return stranded;
  }

  /// Answers every later support query with these cells, in this order, as the Engine lists the
  /// blocks that an edit would leave without support.
  void strand(Position... cells) {
    stranded = List.of(cells);
  }

  SupportQuery lastSupportQuery() {
    return supportQueries.getLast();
  }

  private static Object readJob(String method, Object[] arguments) {
    return switch (method) {
      case "cancelled" -> false;
      case "progress" -> null;
      default -> throw new AssertionError(method);
    };
  }

  /// Describes callbacks exercised by the fixture; a proxy never guesses missing data.
  private interface Call {
    Object invoke(String method, Object[] arguments);
  }

  private static <T> T proxy(Class<T> type, Call call) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, arguments) ->
                method.getName().equals("intersectingAreaPaths")
                    ? InvocationHandler.invokeDefault(proxy, method, arguments)
                    : call.invoke(method.getName(), arguments)));
  }

  private static String key(Object[] arguments) {
    return ((Name) arguments[0]).text();
  }

  Problem problem() {
    return problem;
  }

  Outcome solve() {
    return solve(new EarthworkSolver());
  }

  Outcome solve(EarthworkSolver solver) {
    return solver.solve(problem, job);
  }

  Outcome solve(SolveHistory.StoreJob store) {
    return solve(new EarthworkSolver(), store);
  }

  Outcome solve(EarthworkSolver solver, SolveHistory.StoreJob store) {
    return solver.solve(problem, job, store);
  }

  void traceTerraces(Ground ground, Grade grade, int[] surface) {
    Terraces.apply(problem, element, ground, grade, surface);
  }

  Ground survey() {
    return new Ground(problem, job);
  }

  /// Surveys the capture with what the fitted structures claim in it.
  Ground survey(SurveyClaims claims) {
    return new Ground(problem, job, claims.over(problem.world()), claims);
  }

  /// The survey of an earthwork that fits these formations, as a solve without saved ground sees
  /// it.
  Ground surveyFits() {
    var claims = new SurveyClaims(FitReader.readAll(problem), Map.of());
    return new Ground(problem, job, claims.over(problem.world()), claims);
  }

  Grade grading(Ground ground) {
    return new Grade(ground, element);
  }

  /// A gentle grade: `rise` blocks for every `run` columns.
  void allowSlopes(long rise, long run) {
    var slope = new Rational(rise, run);
    members.put("cut_slope", slope);
    members.put("fill_slope", slope);
  }

  void allowSlopes(int risePerBlock) {
    var slope = new Rational(risePerBlock, 1);
    members.put("cut_slope", slope);
    members.put("fill_slope", slope);
  }

  /// Declares separate cut and fill grades, which may be distinct objects with equal ratios.
  void allowSlopes(Rational cut, Rational fill) {
    members.put("cut_slope", cut);
    members.put("fill_slope", fill);
  }

  Box raisedPadAt(int x) {
    return raisedPadAt(x, PAD_TOP);
  }

  /// Pins a pad inside the captured plain, allowing tests to supply an invalid requested level.
  Box raisedPadAt(int x, long level) {
    var pad = Ground.cell(x, PAD_TOP, 5);
    padLevel = level;
    members.put("pads", List.of(pad));
    allowSlopes(1);
    return pad;
  }

  void raisedPadsAt(int first, int second) {
    raisedPadAt(first);
    members.put("pads", List.of(Ground.cell(first, PAD_TOP, 5), Ground.cell(second, PAD_TOP, 5)));
  }

  void removePads() {
    members.remove("pads");
  }

  void captureBlock(int x, int y, int z, String block) {
    captureBlock(new Position(x, y, z), block);
  }

  void captureBlock(Position cell, String block) {
    blocks.put(cell, block);
    // A state that build() left here is not the state of the block that stands here now.
    capturedStates.remove(cell);
  }

  /// Makes a block of any namespace hold data.
  void holdData(Position cell) {
    dataCells.add(cell);
  }

  void captureTreeWithNest() {
    captureBlock(5, 6, 5, "minecraft:oak_log");
    captureBlock(5, 7, 5, "minecraft:oak_leaves");
    captureBlock(6, 6, 5, "minecraft:bee_nest");
  }

  void omitCapturedColumn(int x, int z) {
    uncapturedColumn = new Position(x, 0, z);
  }

  void reservePeerBox(Box reserved) {
    var area =
        new ElementArea(new Name("neighbour"), new Name("earthwork"), new Name("areas"), reserved);
    peerAreas.add(new ElementAreaPath(area, "areas[" + peerAreas.size() + "].box"));
  }

  void protect(Box protectedBox) {
    protections.add(protectedBox);
  }

  void clearProtections() {
    protections.clear();
  }

  /// Declares an Area smaller than the site bounds, as a builder does by editing its box.
  void limitAreaTo(Box narrowed) {
    declareAreas(List.of(narrowed));
  }

  void declareAreas(List<Box> areas) {
    areaBoxes = List.copyOf(areas);
  }

  void setSiteBounds(Box bounds) {
    box = bounds;
  }

  void keep(Box kept) {
    members.put("keep", List.of(kept));
  }

  void keep(List<Box> kept) {
    members.put("keep", List.copyOf(kept));
  }

  void limitChangeTo(long blocks) {
    members.put("max_change", blocks);
  }

  void allowShoreChange() {
    members.put("shoreline", 1);
  }

  void replantMatching() {
    members.put("replant", 0);
  }

  /// Samples planting from these cells, up to `slope` blocks of rise to a column.
  void replantFrom(Box donors, long slope) {
    members.put("replant_from", donors);
    members.put("replant_slope", new Rational(slope, 1));
  }

  void replantNothing() {
    members.put("replant", 1);
  }

  void clearAllVegetation() {
    members.put("clear", 1);
  }

  void clearOnlyObstructingVegetation() {
    members.put("clear", 0);
  }

  void acceptSolution(Solution solution) {
    members.put("solved", solution);
  }

  /// The solved file and saved ground as they stand accepted.
  Solution accepted() {
    var solution = (Solution) members.get("solved");
    return new Solution(solution.member(), solution.data(), "", List.of(), List.of(acceptedGround));
  }

  /// Models host acceptance of a proposal and its paired ground without applying any writes.
  void acceptProposal(Solution solution) {
    assertEquals(1, solution.storeFiles().size());
    acceptedGround = solution.storeFiles().getFirst();
    acceptSolution(solution);
  }

  /// Leaves the saved ground without its solved file.
  void removeAcceptedMember() {
    members.remove("solved");
  }

  void clearAcceptedSolution() {
    members.remove("solved");
    acceptedGround = null;
  }

  /// Lowers the accepted probe solution with the same registration path as a real component.
  List<Form> lowerSolved() throws Exception {
    return EARTHWORK_KIND.lowerer().lower(element);
  }

  /// Applies the lowered forms of a solution to the captured plain, as the plan would, and returns
  /// the cells that changed. Every cell must be written by exactly one form.
  Map<Position, String> apply(Solution solution) throws Exception {
    acceptSolution(solution);
    var changed = new HashMap<Position, String>();
    var written = new HashSet<Position>();
    for (var form : lowerSolved()) {
      var box = form instanceof Form.GuardedSolid solid ? solid.box() : ((Form.Removal) form).box();
      String target =
          form instanceof Form.GuardedSolid solid ? solid.part().content().block() : Ground.AIR;
      List<String> removable =
          form instanceof Form.GuardedSolid solid ? solid.over() : ((Form.Removal) form).blocks();
      for (long y = box.min().y(); y <= box.max().y(); y++) {
        var cell = new Position(box.min().x(), y, box.min().z());
        assertTrue(written.add(cell), () -> "two forms wrote " + cell);
        if (removable.contains(block(cell.x(), cell.y(), cell.z()))) {
          changed.put(cell, target);
        }
      }
    }
    clearAcceptedSolution();
    return changed;
  }

  /// Puts what a plan of the accepted solution changes into the capture, keeping the solution
  /// accepted, and returns the cells that changed.
  Map<Position, String> build() throws Exception {
    var changed = new HashMap<Position, BlockState>();
    for (var form : lowerSolved()) {
      var box = form instanceof Form.GuardedSolid solid ? solid.box() : ((Form.Removal) form).box();
      BlockState target =
          form instanceof Form.GuardedSolid solid
              ? plannedState(solid.part().content())
              : originalState(Ground.AIR);
      List<String> removable =
          form instanceof Form.GuardedSolid solid ? solid.over() : ((Form.Removal) form).blocks();
      for (long y = box.min().y(); y <= box.max().y(); y++) {
        var cell = new Position(box.min().x(), y, box.min().z());
        String there = block(cell.x(), cell.y(), cell.z());
        if (removable.contains(there) && !there.equals(target.block())) {
          changed.put(cell, target);
        }
      }
    }
    changed.forEach(this::captureState);
    var blocksChanged = new HashMap<Position, String>();
    changed.forEach((cell, state) -> blocksChanged.put(cell, state.block()));
    return blocksChanged;
  }

  /// The two declarations used by solver and lowerer reads in this fixture.
  private record FixtureDeclarations(ElementKind earthwork, SettingsDeclaration settings) {}

  /// Captures the same registrations used for lowerer reads and solver defaults.
  private static FixtureDeclarations registerFixture() {
    var kinds = new ArrayList<ElementKind>();
    var settings = new ArrayList<SettingsDeclaration>();
    Registry registry =
        proxy(
            Registry.class,
            (method, arguments) ->
                switch (method) {
                  case "role" ->
                      new Role(
                          new RoleName("earthworks:ground"), SpatialClass.EARTH, Scope.UNSCOPED);
                  case "elementKind" -> {
                    kinds.add((ElementKind) arguments[0]);
                    yield null;
                  }
                  case "settings" -> {
                    settings.add((SettingsDeclaration) arguments[0]);
                    yield null;
                  }
                  default -> throw new AssertionError(method);
                });
    new Engine().register(registry);
    var earthwork =
        kinds.stream()
            .filter(kind -> kind.name().text().equals("earthwork"))
            .findFirst()
            .orElseThrow();
    return new FixtureDeclarations(earthwork, settings.getFirst());
  }

  /// Matches the bounds and slopes of the measured historical berm.
  void prepareHistoricalBermSurvey() {
    box = new Box(new Position(95, 50, 80), new Position(104, 99, 89));
    allowSlopes(2);
  }

  /// Expands the old survey's run lengths from Y=50 through Y=99 inclusive.
  void captureHistoricalColumn(int x, int z, String terrain) {
    int y = 50;
    for (String span : terrain.split(",")) {
      String[] pair = span.split(":");
      int end = y + Integer.parseInt(pair[1]);
      for (; y < end; y++) {
        blocks.put(new Position(x, y, z), "minecraft:" + pair[0]);
      }
    }
    assertTrue(y == 100, "historical column did not cover the whole survey");
  }

  /// Declares a contour terrace inset from the survey boundary so it has room for its ramps.
  Box arrangeContourTerrace() {
    return arrangeTerrace(
        Map.of("edge_smooth", new Rational(0, 1), "edge_slope", new Rational(1, 2)));
  }

  /// Supplies explicit optional fields alongside the required dimensions.
  Box arrangeTerrace(Map<String, Object> fields) {
    box = new Box(new Position(0, 0, 0), new Position(35, 20, 20));
    var region = new Box(new Position(2, 0, 2), new Position(33, 20, 18));
    members.put("terraces", List.of(terraceSpec(region, fields)));
    return region;
  }

  /// Declares terraces that only override the grade, for checks that set the solved surface
  /// directly instead of tracing bands. The lowerer reads the same declarations.
  void declareTerraceSlopes(List<Box> regions, List<Rational> slopes) {
    var terraces = new ArrayList<RecordValue>();
    for (int i = 0; i < regions.size(); i++) {
      terraces.add(terraceSpec(regions.get(i), Map.of("edge_slope", slopes.get(i))));
    }
    members.put("terraces", List.copyOf(terraces));
  }

  /// References a raised crest marked as a retaining face along the length of the contour terrace.
  void drawRetainingCrest(List<Position> points, long level) {
    drawRetainingCrest(points, null, level);
  }

  /// References a retaining crest whose corners are rounded by `radius`, or sharp when it is null.
  void drawRetainingCrest(List<Position> points, List<Long> radius, long level) {
    var crestName = new Name("crest");
    var crest =
        proxy(
            Element.class,
            (method, arguments) ->
                switch (method) {
                  case "name" -> crestName;
                  case "positions" -> {
                    requireMember(arguments, "points");
                    yield points;
                  }
                  case "integer" -> {
                    requireMember(arguments, "level");
                    yield level;
                  }
                  case "integers" -> {
                    requireMember(arguments, "radius");
                    yield Objects.requireNonNull(radius, "the crest has no radius");
                  }
                  case "has" ->
                      requireMember(arguments, Set.of("face", "radius")).equals("face")
                          || radius != null;
                  default -> throw new AssertionError(method);
                });
    referenceEdge(crestName, crest);
  }

  /// A ridge through points, read only through the members a ridge declares.
  static Element ridge(List<Position> points, long height, long width) {
    return lineLandform(RIDGE, points, null, height, width);
  }

  /// A ridge or valley, by its shape's choice, through points whose corners are rounded by
  /// `radius`, or sharp when it is null, read only through the members a line landform declares.
  static Element lineLandform(
      int shape, List<Position> points, List<Long> radius, long height, long width) {
    var landformName = new Name(shape == VALLEY ? "valley" : "ridge");
    return proxy(
        Element.class,
        (method, arguments) ->
            switch (method) {
              case "name" -> landformName;
              case "choice" -> {
                requireMember(arguments, "shape");
                yield shape;
              }
              case "positions" -> {
                requireMember(arguments, "points");
                yield points;
              }
              case "integer" ->
                  switch (requireMember(arguments, Set.of("height", "width"))) {
                    case "height" -> height;
                    case "width" -> width;
                    default -> throw new AssertionError(key(arguments));
                  };
              case "integers" -> {
                requireMember(arguments, "radius");
                yield Objects.requireNonNull(radius, "the landform has no radius");
              }
              case "has" ->
                  switch (requireMember(arguments, Set.of("width", "floor", "radius"))) {
                    case "width" -> true;
                    case "radius" -> radius != null;
                    default -> false;
                  };
              default -> throw new AssertionError(method);
            });
  }

  /// A hill or bowl, by its shape's choice, through an outline, with or without a `radius` it must
  /// not have. A bowl has no floor.
  static Element outlineLandform(int shape, List<Position> points, List<Long> radius) {
    var landformName = new Name(shape == BOWL ? "bowl" : "hill");
    return proxy(
        Element.class,
        (method, arguments) ->
            switch (method) {
              case "name" -> landformName;
              case "choice" -> {
                requireMember(arguments, "shape");
                yield shape;
              }
              case "positions" -> {
                requireMember(arguments, "points");
                yield points;
              }
              case "integer" -> {
                requireMember(arguments, "height");
                yield 1L;
              }
              case "has" ->
                  switch (requireMember(arguments, Set.of("radius", "floor"))) {
                    case "radius" -> radius != null;
                    default -> false;
                  };
              default -> throw new AssertionError(method);
            });
  }

  /// Names a landform with readable points but no terrace level, just as the worker sees it.
  void referenceLandformAsEdge(String name, List<Position> points) {
    var landformName = new Name(name);
    var landform =
        proxy(
            Element.class,
            (method, arguments) ->
                switch (method) {
                  case "name" -> landformName;
                  case "positions" -> {
                    requireMember(arguments, "points");
                    yield points;
                  }
                  case "integer" -> {
                    requireMember(arguments, "level");
                    throw new IllegalArgumentException("undeclared member level");
                  }
                  default -> throw new AssertionError(method);
                });
    referenceEdge(landformName, landform);
  }

  private void referenceEdge(Name name, Element edge) {
    named.put(name, edge);
    members.put("edges", List.of(name));
  }

  /// Requests two-block bands with a four-column minimum unless a test overrides the dimensions.
  private static RecordValue terraceSpec(Box region, Map<String, Object> fields) {
    return proxy(
        RecordValue.class,
        (method, arguments) ->
            switch (method) {
              case "box" -> {
                requireMember(arguments, "box");
                yield region;
              }
              case "has" ->
                  fields.containsKey(
                      requireMember(
                          arguments, Set.of("shape", "axis", "edge_smooth", "edge_slope")));
              case "choice" -> fields.get(requireMember(arguments, Set.of("shape", "axis")));
              case "choiceOrDefault" -> {
                var terraces =
                    EARTHWORK_KIND.presentation().members().stream()
                        .filter(
                            declaration -> declaration.member().name().text().equals("terraces"))
                        .findFirst()
                        .orElseThrow();
                yield readDefaulted(fields, terraces.fields(), (Member) arguments[0]);
              }
              case "number" ->
                  switch (requireMember(
                      arguments, Set.of("step", "min_width", "edge_smooth", "edge_slope"))) {
                    case "step" -> fields.getOrDefault("step", new Rational(2, 1));
                    case "min_width" -> fields.getOrDefault("min_width", new Rational(4, 1));
                    case "edge_smooth", "edge_slope" -> fields.get(key(arguments));
                    default -> throw new AssertionError(key(arguments));
                  };
              default -> throw new AssertionError(method);
            });
  }

  /// Independent expected footprints for a closed lake and an even-width channel.
  ///
  /// The channel walks south from (5, 4) to (5, 7). Its extra column at width 2 lies on the right
  /// of the walk, to the west, so it covers x 4 to 5 and z 4 to 7 and ends at its end cells.
  enum BasinShape {
    LAKE(
        "pond",
        0,
        3,
        6,
        6,
        List.of(
            new Position(3, -30, 3),
            new Position(6, 37, 3),
            new Position(6, 0, 6),
            new Position(3, 0, 6))),
    CHANNEL("canal", 1, 4, 5, 7, List.of(new Position(5, 0, 4), new Position(5, 0, 7)));

    final Name name;
    private final int schemaChoice;
    final int min;
    final int maxX;
    final int maxZ;
    private final List<Position> points;

    BasinShape(String name, int schemaChoice, int min, int maxX, int maxZ, List<Position> points) {
      this.name = new Name(name);
      this.schemaChoice = schemaChoice;
      this.min = min;
      this.maxX = maxX;
      this.maxZ = maxZ;
      this.points = points;
    }
  }

  /// Supplies only declared water-body reads, including the pinned API's formation probe.
  Element fitBasin(BasinShape shape) {
    return fitBasin(shape, shape.points, 2, null);
  }

  /// Figures the same basin with a different lining without moving its water.
  Element fitBasin(BasinShape shape, String shore) {
    return fitBasin(shape, shape.points, 2, null, shore);
  }

  /// Fits a channel through points whose corners are rounded by `radius`, or sharp when it is null,
  /// with the level and depth of the basin fixture.
  Element fitChannel(List<Position> points, long width, List<Long> radius) {
    return fitBasin(BasinShape.CHANNEL, points, width, radius);
  }

  /// Fits the basin fixture's lake with corner radii, which a lake must not have.
  Element fitLake(List<Long> radius) {
    return fitBasin(BasinShape.LAKE, BasinShape.LAKE.points, 2, radius);
  }

  private Element fitBasin(BasinShape shape, List<Position> points, long width, List<Long> radius) {
    return fitBasin(shape, points, width, radius, "minecraft:sand");
  }

  private Element fitBasin(
      BasinShape shape, List<Position> points, long width, List<Long> radius, String shore) {
    var body = waterBody(shape.name, shape, points, width, radius, 5, 2, shore);
    members.put("fits", List.of(shape.name));
    named.put(shape.name, body);
    return body;
  }

  /// Registers one of several water bodies, without fitting it.
  Name registerBody(
      String name,
      BasinShape shape,
      List<Position> points,
      long width,
      long level,
      long depth,
      String shore) {
    var body = new Name(name);
    named.put(body, waterBody(body, shape, points, width, null, level, depth, shore));
    return body;
  }

  private Element waterBody(
      Name name,
      BasinShape shape,
      List<Position> points,
      long width,
      List<Long> radius,
      long level,
      long depth,
      String shore) {
    return proxy(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> name;
              case "choice" -> {
                requireMember(args, "shape");
                yield shape.schemaChoice;
              }
              case "choiceOrDefault" -> {
                assertEquals(Member.choice(new Name("shape"), "lake", "channel"), args[0]);
                yield shape.schemaChoice;
              }
              case "positions" -> {
                requireMember(args, "points");
                yield points;
              }
              case "integer" ->
                  switch (key(args)) {
                    case "level" -> level;
                    case "depth" -> depth;
                    case "width" -> {
                      assertEquals(BasinShape.CHANNEL, shape);
                      yield width;
                    }
                    default -> throw new AssertionError(key(args));
                  };
              case "integers" -> {
                requireMember(args, "radius");
                yield Objects.requireNonNull(radius, "the water body has no radius");
              }
              case "has" ->
                  switch (key(args)) {
                    case "width" -> shape == BasinShape.CHANNEL;
                    case "shore" -> true;
                    case "radius" -> radius != null;
                    default -> throw new AssertionError(key(args));
                  };
              case "resourceId" -> {
                requireMember(args, "shore");
                yield shore;
              }
              case "dataFile" -> {
                requireMember(args, "formation");
                throw new IllegalArgumentException("not a formation");
              }
              default -> throw new AssertionError(method);
            });
  }

  /// Replaces the sole raised road station while keeping the fitted member name unchanged.
  void fitRaisedRoadAt(int x) throws IOException {
    var road = fitRoad(Formation.builder().column(x, 5, 7, 3));
    members.put("fits", List.of(road));
    allowSlopes(1);
  }

  /// Registers a formation as the road used by the single-road and channel fixtures.
  private Name fitRoad(Formation.Builder formation) throws IOException {
    return registerFormation("road", formation);
  }

  /// Registers an independently written formation file without changing the fit order.
  Name registerFormation(String name, Formation.Builder formation) throws IOException {
    var bytes = new ByteArrayOutputStream();
    formation.writeTo(bytes);
    return registerFormationFile(name, bytes.toByteArray());
  }

  /// Registers the bytes of a formation file as they are, which may not be a valid formation.
  Name registerFormationFile(String name, byte[] file) {
    var fit = new Name(name);
    named.put(
        fit,
        proxy(
            Element.class,
            (method, args) -> {
              if (method.equals("name")) {
                return fit;
              }
              assertEquals("dataFile", method);
              requireMember(args, "formation");
              return ByteBuffer.wrap(file.clone());
            }));
    return fit;
  }

  /// Registers a fitted element whose formation has not been solved and accepted yet.
  Name registerUnsavedFormation(String name) {
    var fit = new Name(name);
    named.put(
        fit,
        proxy(
            Element.class,
            (method, args) -> {
              if (method.equals("name")) {
                return fit;
              }
              requireMember(args, "formation");
              throw new IllegalStateException("no saved formation");
            }));
    return fit;
  }

  /// Registers an unrelated kind with an integer depth and no other fit members.
  Name registerDepthSample() {
    var sample = new Name("sample");
    named.put(
        sample,
        proxy(
            Element.class,
            (method, args) -> {
              if (method.equals("name")) {
                return sample;
              }
              if (method.equals("integer") && key(args).equals("depth")) {
                return 2L;
              }
              throw new IllegalArgumentException("Unknown member " + args[0]);
            }));
    return sample;
  }

  /// References the registered formations in the order supplied by the design.
  void fitFormations(Name... fits) {
    members.put("fits", List.of(fits));
  }

  /// Fits only the road that a test's formation describes.
  void fitRoadOnly(Formation.Builder formation) throws IOException {
    members.put("fits", List.of(fitRoad(formation)));
  }

  /// Fits a road and the channel together, so the channel's footprint meets the road's columns.
  void fitRoadAndChannel(Formation.Builder formation) throws IOException {
    fitBasin(BasinShape.CHANNEL);
    var road = fitRoad(formation);
    members.put("fits", List.of(road, BasinShape.CHANNEL.name));
  }

  /// Leaves nothing to fit, so every write the Saved solution made is retired.
  void fitNothing() {
    members.remove("fits");
  }
}
