package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// An open gate between two pools, over several solves and with the water that the game leaves.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The upper channel
/// runs from x 2 to 4 and the lower one begins east of the gate, both over z 4 to 6, and their
/// water is at Y 4 and 5 where their levels are the same. The gate starts at x 5.
final class LevelGateTest {
  private static final String WATER = "minecraft:water";
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState FLOWING = new BlockState(WATER, Map.of("level", "1"));
  private static final EarthworkSolver SOLVER =
      new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  /// One captured world and the design of its gate.
  private static final class Lock {
    private final CapturedWorld world = new CapturedWorld();
    private final Map<Position, String> blocks = new HashMap<>();
    private final String kind;
    private final int width;
    // Sealed cells under the gate, which a lower pool below the upper one needs.
    private boolean hasSill;
    // One cell under the gate, which the structure seals first or keeps open.
    private String floor = "";
    // Cells east of the gate that the structure builds solid.
    private boolean hasEastWall;
    // A cell in the bank beside the gate, which the structure holds.
    private boolean hasPost;

    private Lock(String kind, int width) {
      this.kind = kind;
      this.width = width;
      world.allowSlopes(12);
      world.replantNothing();
    }

    private List<Position> gate() {
      var cells = new ArrayList<Position>();
      for (int x = 5; x < 5 + width; x++) {
        for (int z = 4; z <= 6; z++) {
          cells.add(new Position(x, 4, z));
          cells.add(new Position(x, 5, z));
        }
      }
      return cells;
    }

    private Name pool(String name, int fromX, int toX, int level) {
      var points = List.of(new Position(fromX, 0, 5), new Position(toX, 0, 5));
      return world.registerBody(name, BasinShape.CHANNEL, points, 3, level, 2, "minecraft:clay");
    }

    private Name structure() throws IOException {
      var formation = Formation.builder();
      for (int x = 5; x < 5 + width; x++) {
        for (int z = 4; z <= 6; z++) {
          switch (kind) {
            case "clearance" -> {
              int bed = floor.equals("open") ? 2 : 3;
              formation.column(x, z, bed, 6 - bed);
            }
            case "walkway" -> formation.column(x, z, 7, 2).opening(x, z, 4, 5);
            case "over a hole" -> formation.column(x, z, 2, 3);
            default -> {}
          }
          if (kind.equals("sill not yet built")) {
            formation.hold(x, z, 3, 3, AIR).seal(x, z, 3, 3);
          }
          if (floor.equals("sealed")) {
            var original = originalState(CapturedWorld.intactBlock(3));
            formation.hold(x, z, 3, 3, original).seal(x, z, 3, 3);
          }
          if (floor.equals("open")) {
            var original = originalState(CapturedWorld.intactBlock(3));
            formation.hold(x, z, 3, 3, original).spill(x, z, 3, 3);
          }
          if (hasEastWall && x == 5) {
            for (int y = 4; y <= 5; y++) {
              var original = originalState(CapturedWorld.intactBlock(y));
              formation.hold(x + 1, z, y, y, original).seal(x + 1, z, y, y);
            }
          }
          if (hasSill) {
            for (int y = 2; y <= 3; y++) {
              var original = originalState(CapturedWorld.intactBlock(y));
              formation.hold(x, z, y, y, original).seal(x, z, y, y);
            }
          }
          for (int y = 4; y <= 5; y++) {
            var original =
                kind.equals("raised bank") ? AIR : originalState(CapturedWorld.intactBlock(y));
            formation.hold(x, z, y, y, original).spill(x, z, y, y);
          }
        }
      }
      if (hasPost) {
        formation.hold(5, 3, 4, 4, originalState(CapturedWorld.intactBlock(4)));
      }
      return world.registerFormation("lock", formation);
    }

    private Solution solve() {
      var outcome = world.solve(SOLVER);
      if (outcome instanceof Stopped stopped) {
        throw new AssertionError(stopped.summary() + " " + stopped.stops());
      }
      return assertInstanceOf(Solution.class, outcome);
    }

    /// Applies a solution and returns the cells that it changes.
    private Map<Position, String> run(Solution solution) throws Exception {
      var changes = new HashMap<Position, String>();
      world
          .apply(solution)
          .forEach((cell, block) -> {
            if (!block.equals(block(cell))) {
              changes.put(cell, block);
            }
          });
      changes.forEach(this::show);
      world.acceptProposal(solution);
      return changes;
    }

    private String block(Position cell) {
      return blocks.getOrDefault(cell, world.block(cell.x(), cell.y(), cell.z()));
    }

    private void show(Position cell, String block) {
      blocks.put(cell, block);
      world.captureState(cell, block.equals(WATER) ? WaterBodies.SOURCE : originalState(block));
    }

    /// Fits the pools and the gate at these levels, solves and applies.
    private Map<Position, String> design(int upper, int lower) throws Exception {
      int east = 5 + width;
      world.fitFormations(
          structure(), pool("upper", 2, 4, upper), pool("lower", east, east + 2, lower));
      return run(solve());
    }

    /// Where the ground dips between the pools, a first design fills it as a bank.
    private void raiseTheBank() throws Exception {
      for (var cell : gate()) {
        show(cell, Ground.AIR);
      }
      var dam = Formation.builder();
      for (int x = 5; x < 5 + width; x++) {
        for (int z = 4; z <= 6; z++) {
          dam.column(x, z, 5, 0);
        }
      }
      world.fitFormations(world.registerFormation("dam", dam), pool("upper", 2, 4, 5));
      run(solve());
    }

    /// The structure keeps the gate open, and the game lets the water in: a cell between two
    /// sources over a solid block or a source is a source itself, and any other flows.
    private void letTheWaterIn() {
      for (var cell : gate()) {
        show(cell, Ground.AIR);
      }
      var sources = new HashSet<Position>();
      boolean isGrowing = true;
      while (isGrowing) {
        isGrowing = false;
        for (var cell : gate()) {
          int sides = 0;
          for (int i = 0; i < 4; i++) {
            var side = new Position(cell.x() + Ground.DX[i], cell.y(), cell.z() + Ground.DZ[i]);
            sides +=
                block(side).equals(WATER) && (!gate().contains(side) || sources.contains(side))
                    ? 1
                    : 0;
          }
          var below = new Position(cell.x(), cell.y() - 1, cell.z());
          boolean isHeldUp =
              gate().contains(below) ? sources.contains(below) : !block(below).equals(Ground.AIR);
          if (sides >= 2 && isHeldUp && sources.add(cell)) {
            isGrowing = true;
          }
        }
      }
      for (var cell : gate()) {
        blocks.put(cell, WATER);
        world.captureState(cell, sources.contains(cell) ? WaterBodies.SOURCE : FLOWING);
      }
    }

    private void fill(BlockState state) {
      for (var cell : gate()) {
        blocks.put(cell, WATER);
        world.captureState(cell, state);
      }
    }
  }

  private static byte[] bytes(ByteBuffer data) {
    var bytes = new byte[data.remaining()];
    data.duplicate().get(bytes);
    return bytes;
  }

  private static void assertSameBytes(Solution first, Solution second) {
    assertArrayEquals(bytes(first.data()), bytes(second.data()));
    assertArrayEquals(
        bytes(first.storeFiles().getFirst().data()), bytes(second.storeFiles().getFirst().data()));
  }

  private static Lock built(String kind, int width) throws Exception {
    var lock = new Lock(kind, width);
    if (kind.equals("raised bank")) {
      lock.raiseTheBank();
    }
    lock.design(5, 5);
    return lock;
  }

  /// A gate one column wide fills with sources, and the whole solve is that of a dry one. In a gate
  /// two columns wide no cell has two sources beside it, so it only flows from the pools. The solve
  /// is that of a dry gate then too.
  @ParameterizedTest
  @CsvSource({
    "bare, 1",
    "bare, 2",
    "clearance, 1",
    "clearance, 2",
    "walkway, 1",
    "walkway, 2",
    "raised bank, 1",
    "raised bank, 2",
    "sill not yet built, 1"
  })
  void aLevelGateSettlesWetAsItDoesDry(String kind, int width) throws Exception {
    var dry = built(kind, width);
    var wet = built(kind, width);
    Solution firstDry = null;
    Solution firstWet = null;

    for (int round = 0; round < 4; round++) {
      wet.letTheWaterIn();
      var expected = dry.solve();
      var solution = wet.solve();
      if (round == 0) {
        firstDry = expected;
        firstWet = solution;
      }

      assertArrayEquals(bytes(expected.data()), bytes(solution.data()), "round " + round);
      assertSameBytes(firstDry, expected);
      assertSameBytes(firstWet, solution);
      assertSameBytes(expected, solution);
      assertEquals(Map.of(), dry.run(expected), "dry, round " + round);
      assertEquals(Map.of(), wet.run(solution), "wet, round " + round);
    }
  }

  private static void assertCleared(Map<Position, String> changes, List<Position> cells) {
    for (var cell : cells) {
      assertEquals(Ground.AIR, changes.get(cell), () -> "at " + cell);
    }
  }

  private static void assertLeft(Map<Position, String> changes, List<Position> cells) {
    for (var cell : cells) {
      assertEquals(null, changes.get(cell), () -> "at " + cell);
    }
  }

  private static List<Position> atHeight(List<Position> cells, int y) {
    return cells.stream().filter(cell -> cell.y() == y).toList();
  }

  /// The game makes the gate's sources again, so the solve takes no water from beside a post that
  /// stands waterlogged next to the gate.
  @Test
  void aGateThatFillsAgainTakesNoWaterFromBesideAWaterloggedPost() throws Exception {
    var lock = built("raised bank", 1);
    lock.letTheWaterIn();
    lock.hasPost = true;
    var wall = Map.of("waterlogged", "true");
    var post = new Position(5, 4, 3);
    lock.world.captureState(post, new BlockState("minecraft:stone_brick_wall", wall));
    lock.blocks.put(post, "minecraft:stone_brick_wall");

    var changes = lock.design(5, 5);

    assertLeft(changes, lock.gate());
  }

  /// Water that the game would not make again is old water.
  @Nested
  class OldSources {
    /// Each cell of the gate has a source on one side only, since the lower water is below it.
    @ParameterizedTest
    @ValueSource(strings = {"clearance", "raised bank"})
    void sourcesInTheFallBetweenTwoLevelsAreCleared(String kind) throws Exception {
      var lock = new Lock(kind, 1);
      if (kind.equals("raised bank")) {
        lock.raiseTheBank();
      }
      lock.hasSill = true;
      lock.design(5, 3);
      lock.fill(WaterBodies.SOURCE);

      var changes = lock.design(5, 3);

      assertCleared(changes, lock.gate());
    }

    @ParameterizedTest
    @ValueSource(strings = {"clearance", "raised bank"})
    void aLoweredPoolLeavesNoSourceInTheGate(String kind) throws Exception {
      var lock = built(kind, 1);
      lock.letTheWaterIn();
      lock.hasSill = true;

      var changes = lock.design(5, 3);

      assertCleared(changes, lock.gate());
    }

    /// The lower water still stands at Y 4 beside the gate, and not at Y 5.
    @Test
    void aPoolLoweredByOneLeavesTheLowerRowOfTheGate() throws Exception {
      var lock = built("clearance", 1);
      lock.letTheWaterIn();
      lock.hasSill = true;

      var changes = lock.design(5, 4);

      assertLeft(changes, atHeight(lock.gate(), 4));
      assertCleared(changes, atHeight(lock.gate(), 5));
    }

    /// The game makes no source over a hole, whatever stands beside it.
    @Test
    void sourcesOverAHoleAreCleared() throws Exception {
      var lock = built("over a hole", 1);
      lock.fill(WaterBodies.SOURCE);

      var changes = lock.design(5, 5);

      assertCleared(changes, lock.gate());
    }

    /// The solve that takes the pools out puts their saved ground back, so their water is no side.
    @Test
    void removingBothPoolsLeavesNoSourceInTheGate() throws Exception {
      var lock = built("raised bank", 1);
      lock.letTheWaterIn();
      lock.world.fitFormations(lock.structure());

      var changes = lock.run(lock.solve());

      assertCleared(changes, lock.gate());
    }

    /// The structure has yet to build its sealing cells, which hold water now.
    @Test
    void aSealedCellIsNoSideWhateverStandsInItNow() throws Exception {
      var lock = new Lock("raised bank", 1);
      lock.raiseTheBank();
      for (var cell : lock.gate()) {
        lock.show(new Position(cell.x() + 1, cell.y(), cell.z()), WATER);
      }
      lock.hasEastWall = true;
      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
      lock.run(lock.solve());
      lock.fill(WaterBodies.SOURCE);
      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));

      var changes = lock.run(lock.solve());

      assertCleared(changes, lock.gate());
    }

    /// The structure keeps the cell under the gate open, so what stands there now holds nothing up.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSpillUnderTheGateIsNoFloor(boolean isBuiltSill) throws Exception {
      var lock = new Lock("clearance", 1);
      lock.floor = isBuiltSill ? "sealed" : "";
      lock.design(5, 5);
      if (isBuiltSill) {
        for (int z = 4; z <= 6; z++) {
          lock.show(new Position(5, 3, z), "minecraft:stone_bricks");
        }
      }
      lock.letTheWaterIn();
      lock.floor = "open";

      var changes = lock.design(5, 5);

      assertCleared(changes, lock.gate());
    }

    /// Two columns fill no cell from the pools, so sources that stand there would not come back.
    @Test
    void sourcesInAGateTwoColumnsWideAreCleared() throws Exception {
      var lock = built("raised bank", 2);
      lock.fill(WaterBodies.SOURCE);

      var changes = lock.design(5, 5);

      assertCleared(changes, lock.gate());
    }

    /// No body stands east of the gate. Water that was there first counts as the game counts it.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waterThatTheEarthworkDoesNotTouchCountsAsASide(boolean isThere) throws Exception {
      var lock = new Lock("raised bank", 1);
      lock.raiseTheBank();
      lock.world.allowShoreChange();
      if (isThere) {
        for (var cell : lock.gate()) {
          var east = new Position(cell.x() + 1, cell.y(), cell.z());
          lock.show(east, WATER);
        }
      }
      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
      lock.run(lock.solve());
      lock.fill(WaterBodies.SOURCE);

      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
      var changes = lock.run(lock.solve());

      if (isThere) {
        assertLeft(changes, lock.gate());
      } else {
        assertCleared(changes, lock.gate());
      }
    }

    /// The east column stays under a Keep box, so it makes the second side of the west one.
    @Test
    void waterThatStaysUnderAKeepBoxCountsAsASide() throws Exception {
      var lock = new Lock("raised bank", 2);
      lock.raiseTheBank();
      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
      lock.run(lock.solve());
      lock.fill(WaterBodies.SOURCE);
      lock.world.keep(new Box(new Position(6, 0, 4), new Position(6, 12, 6)));

      lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
      var changes = lock.run(lock.solve());

      assertEquals(Map.of(), changes);
    }
  }

  /// Natural water east of a gate is a side of it, whatever grows in it.
  @ParameterizedTest
  @ValueSource(
      strings = {
        "minecraft:seagrass",
        "minecraft:tall_seagrass",
        "minecraft:kelp",
        "minecraft:kelp_plant",
        "minecraft:bubble_column",
        "minecraft:oak_leaves"
      })
  void aGateBesideNaturalWaterWithPlantsSettles(String growth) throws Exception {
    var lock = new Lock("raised bank", 1);
    lock.raiseTheBank();
    lock.world.allowShoreChange();
    var properties =
        growth.equals("minecraft:oak_leaves")
            ? Map.of("waterlogged", "true")
            : Map.<String, String>of();
    for (var cell : lock.gate()) {
      var east = new Position(cell.x() + 1, cell.y(), cell.z());
      lock.blocks.put(east, growth);
      lock.world.captureState(east, new BlockState(growth, properties));
    }
    lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
    lock.run(lock.solve());
    lock.fill(WaterBodies.SOURCE);

    lock.world.fitFormations(lock.structure(), lock.pool("upper", 2, 4, 5));
    var changes = lock.run(lock.solve());

    assertLeft(changes, lock.gate());
  }

  /// A gate in a bank that the earthwork raised, with sources that no pool feeds.
  @Nested
  class OutOfReach {
    private Lock raisedGate() throws Exception {
      var lock = new Lock("raised bank", 1);
      lock.raiseTheBank();
      lock.world.fitFormations(lock.structure());
      lock.run(lock.solve());
      lock.fill(WaterBodies.SOURCE);
      lock.world.fitFormations(lock.structure());
      return lock;
    }

    @Test
    void oldWaterThatTheEarthworkMayWriteIsCleared() throws Exception {
      var lock = raisedGate();

      var changes = lock.run(lock.solve());

      assertCleared(changes, lock.gate());
    }

    @Test
    void waterUnderAKeepBoxStays() throws Exception {
      var lock = raisedGate();
      lock.world.keep(new Box(new Position(5, 0, 4), new Position(5, 12, 6)));

      var changes = lock.run(lock.solve());

      assertEquals(Map.of(), changes);
    }

    @Test
    void waterOutsideTheMovedAreasStays() throws Exception {
      var lock = raisedGate();
      lock.world.declareAreas(List.of(new Box(new Position(0, 0, 0), new Position(3, 12, 10))));

      var changes = lock.run(lock.solve());

      assertEquals(Map.of(), changes);
    }

    /// Water stays above the Areas and goes below, where it is in reach.
    @Test
    void onlyTheWaterWithinTheAreasHeightsIsCleared() throws Exception {
      var lock = raisedGate();
      lock.world.declareAreas(
          List.of(
              new Box(new Position(0, 0, 0), new Position(10, 4, 10)),
              new Box(new Position(0, 5, 7), new Position(10, 12, 10))));

      var changes = lock.run(lock.solve());

      assertCleared(changes, atHeight(lock.gate(), 4));
      assertLeft(changes, atHeight(lock.gate(), 5));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aWetLevelGateUnderAKeepBoxSolves(boolean isKeptFirst) throws Exception {
      var lock = built("raised bank", 1);
      var keep = new Box(new Position(5, 0, 4), new Position(5, 12, 6));
      if (isKeptFirst) {
        lock.world.keep(keep);
        lock.design(5, 5);
      }
      lock.letTheWaterIn();
      if (!isKeptFirst) {
        lock.world.keep(keep);
      }

      var changes = lock.design(5, 5);

      assertLeft(changes, lock.gate());
    }
  }
}
