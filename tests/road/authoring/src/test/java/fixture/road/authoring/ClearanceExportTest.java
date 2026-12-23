package fixture.road.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import earthworks.authoring.VegetationClearing;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The exported clearing and natural ground, used from another module on a structure of the
/// dependent's own kind.
final class ClearanceExportTest {
  private static final Box SITE = new Box(new Position(0, -64, 0), new Position(31, -44, 15));
  private static final Name GATE = new Name("gate");

  /// Three clear blocks above the ground, whose top is at Y -61.
  private static final Box ROOM = new Box(new Position(6, -60, 6), new Position(9, -58, 8));

  /// Flat rock up to Y -61 under air, except where a test puts something else.
  private final Map<Position, BlockState> world = new HashMap<>();

  /// The blocks that the Engine names as stranded while they are not among the removals.
  private final List<Position> stranded = new ArrayList<>();

  private final Element element = fake(Element.class, this::readElement);
  private final SnapshotWorld snapshot = fake(SnapshotWorld.class, this::readWorld);
  private final Problem problem = fake(Problem.class, this::readProblem);

  private static <T> T fake(Class<T> type, BiFunction<String, Object[], Object> answers) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> answers.apply(method.getName(), arguments)));
  }

  private Object readElement(String method, Object[] arguments) {
    return switch (method) {
      case "name" -> GATE;
      case "box" -> ROOM;
      default -> throw new AssertionError("Unexpected element read: " + method);
    };
  }

  private BlockState captured(Position at) {
    var usual = new BlockState(at.y() <= -61 ? "minecraft:stone" : "minecraft:air", Map.of());
    return world.getOrDefault(at, usual);
  }

  private Object readWorld(String method, Object[] arguments) {
    var at = new Position((int) arguments[0], (int) arguments[1], (int) arguments[2]);
    return switch (method) {
      case "block" -> captured(at).block();
      case "blockState" -> captured(at);
      case "hasBlockEntity" -> false;
      default -> throw new AssertionError("Unexpected world read: " + method);
    };
  }

  private Object readProblem(String method, Object[] arguments) {
    return switch (method) {
      case "element" -> element;
      case "bounds" -> SITE;
      case "world" -> snapshot;
      case "protections" -> List.of();
      case "stranded" ->
          stranded.stream().filter(cell -> !((List<?>) arguments[0]).contains(cell)).toList();
      case "setting" -> fake(Setting.class, (_, _) -> false);
      default -> throw new AssertionError("Unexpected problem read: " + method);
    };
  }

  private Outcome solve() {
    return new Clearance().solve(problem, null);
  }

  private void place(String block, int x, int y, int z) {
    Map<String, String> properties =
        VanillaTraits.leaves().contains(block)
            ? Map.of("distance", "1", "persistent", "false", "waterlogged", "false")
            : Map.of();
    world.put(new Position(x, y, z), new BlockState(block, properties));
  }

  /// A trunk in the room, and another beside it whose crown hangs above the room.
  private void standingAndOverhangingTrees() {
    for (int y = -60; y <= -57; y++) {
      place("minecraft:oak_log", 7, y, 7);
    }
    place("minecraft:oak_leaves", 5, -57, 7);
    place("minecraft:oak_leaves", 6, -57, 7);
    for (int y = -60; y <= -55; y++) {
      place("minecraft:spruce_log", 12, y, 7);
    }
    for (int x = 9; x <= 11; x++) {
      place("minecraft:spruce_leaves", x, -55, 7);
    }
  }

  @Test
  void felledTreeStandsInTheRoomAndTheOverhangingOneStays() {
    standingAndOverhangingTrees();

    var solution = assertInstanceOf(Solution.class, solve());

    assertEquals("Clears 6 blocks. 12 of 12 columns stand on rock.", solution.summary());
    assertEquals(
        List.of("5 -57 7", "6 -57 7", "7 -60 7", "7 -59 7", "7 -58 7", "7 -57 7"),
        removed(solution.data()));
  }

  /// The spruce's limb reaches into the room, and a vine hangs beside the room on a leaf of it.
  @Test
  void crownsAreCutWhereTheDependentAsks() {
    for (int y = -60; y <= -55; y++) {
      place("minecraft:spruce_log", 12, y, 7);
    }
    for (int x = 7; x <= 11; x++) {
      place("minecraft:spruce_leaves", x, -58, 7);
    }
    place("minecraft:spruce_leaves", 7, -58, 8);
    place("minecraft:vine", 7, -58, 9);
    stranded.add(new Position(7, -58, 9));

    var kept = assertInstanceOf(Solution.class, solve());
    var cut =
        assertInstanceOf(
            Solution.class, new Clearance(VegetationClearing.Crowns.CUT).solve(problem, null));

    assertEquals("Clears 13 blocks. 12 of 12 columns stand on rock.", kept.summary());
    assertEquals(
        List.of("7 -58 7", "7 -58 8", "7 -58 9", "8 -58 7", "9 -58 7"), removed(cut.data()));
  }

  /// An oak's limb reaches from X 13 through the room to X 4. The two leaves past the room never
  /// had a log within six steps, so the cut leaves them and the Engine names them.
  private void oakWithALongLimb() {
    for (int y = -60; y <= -55; y++) {
      place("minecraft:oak_log", 13, y, 7);
    }
    for (int x = 4; x <= 12; x++) {
      place("minecraft:oak_leaves", x, -58, 7);
    }
    stranded.add(new Position(4, -58, 7));
    stranded.add(new Position(5, -58, 7));
  }

  @Test
  void leavesThatTheCutLeavesOnNothingAreTaken() {
    oakWithALongLimb();

    var kept = assertInstanceOf(Solution.class, solve());
    var cut =
        assertInstanceOf(
            Solution.class, new Clearance(VegetationClearing.Crowns.CUT).solve(problem, null));

    assertEquals("Clears 15 blocks. 12 of 12 columns stand on rock.", kept.summary());
    assertEquals(
        List.of("4 -58 7", "5 -58 7", "6 -58 7", "7 -58 7", "8 -58 7", "9 -58 7"),
        removed(cut.data()));
  }

  @Test
  void persistentLeafThatTheCutLeavesOnNothingStops() {
    oakWithALongLimb();
    var placed = new Position(4, -58, 7);
    world.put(placed, new BlockState("minecraft:oak_leaves", Map.of("persistent", "true")));

    var stopped =
        assertInstanceOf(
            Stopped.class, new Clearance(VegetationClearing.Crowns.CUT).solve(problem, null));

    var stop = stopped.stops().getFirst();
    assertTrue(stop.reason().contains("a player placed that block"), stop::reason);
    assertEquals(new Box(placed, placed), stop.box());
  }

  @Test
  void stopOfTheClearingBecomesTheDependentsOwn() {
    place("minecraft:oak_leaves", 6, -59, 6);

    var stopped = assertInstanceOf(Stopped.class, solve());

    var stop = stopped.stops().getFirst();
    var leaf = new Position(6, -59, 6);
    assertTrue(stop.reason().contains("no trunk of theirs was found"), stop::reason);
    assertEquals(new Box(leaf, leaf), stop.box());
    assertEquals(Optional.of(new StopSubject(GATE, new Name("box"))), stop.subject());
  }

  @Test
  void plantThatTheRemovalsWouldStrandIsTakenToo() {
    standingAndOverhangingTrees();
    place("minecraft:snow", 7, -56, 7);
    stranded.add(new Position(7, -56, 7));

    var solution = assertInstanceOf(Solution.class, solve());

    assertTrue(removed(solution.data()).contains("7 -56 7"), solution.summary());
  }

  /// Adding any of these to the room would fell the tree that it belongs to.
  @ParameterizedTest
  @ValueSource(strings = {"minecraft:spruce_log", "minecraft:spruce_leaves", "minecraft:vine"})
  void treeThatTheRemovalsWouldStrandStopsTheSolve(String block) {
    standingAndOverhangingTrees();
    var cell = new Position(13, -55, 7);
    place(block, 13, -55, 7);
    stranded.add(cell);

    var stopped = assertInstanceOf(Stopped.class, solve());

    var stop = stopped.stops().getFirst();
    assertEquals("Clearing the room would leave " + block + " without support.", stop.reason());
    assertEquals(new Box(cell, cell), stop.box());
  }

  @Test
  void classifiesOneStateWithoutATableOfItsOwn() {
    var ground = NaturalGround.read(problem);

    assertEquals(NaturalGround.Kind.ROCK, ground.kindOf(captured(new Position(0, -61, 0))));
    assertEquals(
        NaturalGround.Kind.SOIL, ground.kindOf(new BlockState("minecraft:sand", Map.of())));
    assertEquals(
        NaturalGround.Kind.NONE, ground.kindOf(new BlockState("minecraft:bricks", Map.of())));
  }

  /// The cells that the fixture's payload removes, in its order.
  private static List<String> removed(ByteBuffer payload) {
    var bytes = payload.duplicate();
    bytes.get();
    int count = bytes.getInt();
    var cells = new ArrayList<String>(count);
    for (int i = 0; i < count; i++) {
      cells.add(bytes.getInt() + " " + bytes.getInt() + " " + bytes.getInt());
      skipToken(bytes);
      for (int properties = bytes.getInt(); properties > 0; properties--) {
        skipToken(bytes);
        skipToken(bytes);
      }
      skipToken(bytes);
    }
    return cells;
  }

  private static void skipToken(ByteBuffer bytes) {
    int length = bytes.get();
    bytes.position(bytes.position() + length);
  }
}
