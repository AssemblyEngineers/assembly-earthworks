package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Solves an earthwork again while water from a spill runs through the cells that it dug.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. In the lock, the pool
/// runs from x 2 to 4 with its water at Y 4 and 5, the gate at x 5 is a spill that the earthwork
/// dug, and a chamber that it dug too runs from x 6 to 8. All of them are over z 4 to 6.
final class RunningSpillsTest {
  private static final String WATER = "minecraft:water";
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final EarthworkSolver SOLVER =
      new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);
  private static final String CHANGED = "This block changed since the Saved solution was accepted.";

  private final CapturedWorld world = new CapturedWorld();

  private static BlockState water(int level) {
    return new BlockState(WATER, Map.of("level", Integer.toString(level)));
  }

  private static BlockState intact(int y) {
    return originalState(CapturedWorld.intactBlock(y));
  }

  private static List<Position> box(int fromX, int toX, int fromY, int toY) {
    var cells = new ArrayList<Position>();
    for (int x = fromX; x <= toX; x++) {
      for (int z = 4; z <= 6; z++) {
        for (int y = fromY; y <= toY; y++) {
          cells.add(new Position(x, y, z));
        }
      }
    }
    return cells;
  }

  private Solution solve() {
    var outcome = world.solve(SOLVER);
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve(SOLVER));
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private void assertChangedAt(Position cell, String captured) {
    var stop = stop();
    assertTrue(stop.reason().startsWith(CHANGED), stop::reason);
    assertTrue(stop.reason().contains("captured " + captured), stop::reason);
    assertEquals(Ground.cell((int) cell.x(), (int) cell.y(), (int) cell.z()), stop.box());
  }

  private String block(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
  }

  /// Applies a solution to the capture, accepts it, and returns the cells that it changed.
  private Map<Position, String> run(Solution solution) throws Exception {
    var changes = new LinkedHashMap<Position, String>();
    world
        .apply(solution)
        .forEach((cell, block) -> {
          boolean isStilled = block.equals(WATER) && !world.state(cell).equals(WaterBodies.SOURCE);
          if (isStilled || !block.equals(block(cell))) {
            changes.put(cell, block);
          }
        });
    changes.forEach((cell, block) -> {
      world.captureState(cell, block.equals(WATER) ? WaterBodies.SOURCE : originalState(block));
    });
    world.acceptProposal(solution);
    return changes;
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

  private Name pool(String name, int fromX, int toX, int level, int depth) {
    var points = List.of(new Position(fromX, 0, 5), new Position(toX, 0, 5));
    return world.registerBody(name, BasinShape.CHANNEL, points, 3, level, depth, "minecraft:clay");
  }

  /// The design of the lock.
  private final class Lock {
    // The columns of the chamber, and the height of its floor.
    private int chamberTop = 3;
    private boolean hasChamber = true;
    private boolean hasSpill = true;
    private boolean hasUpperPool = true;
    private boolean hasLowerPool;
    private boolean isGone;
    // Cells that the structure holds, and those of them that are spills.
    private final Map<Position, BlockState> held = new LinkedHashMap<>();
    private final List<Position> spills = new ArrayList<>();
    private final List<Position> givenBack = new ArrayList<>();
    private final Map<Position, BlockState> owed = new LinkedHashMap<>();

    private Lock() {
      world.allowSlopes(12);
      world.replantNothing();
    }

    private void hold(Position cell, boolean isSpill) {
      held.put(cell, intact((int) cell.y()));
      if (isSpill) {
        spills.add(cell);
      }
    }

    private void fit() throws IOException {
      var names = new ArrayList<Name>();
      if (!isGone) {
        names.add(world.registerFormation("lock", structure()));
      }
      if (hasUpperPool) {
        names.add(pool("upper", 2, 4, 5, 2));
      }
      if (hasLowerPool) {
        names.add(pool("lower", 6, 8, 4, 1));
      }
      world.fitFormations(names.toArray(Name[]::new));
    }

    private Formation.Builder structure() {
      var formation = Formation.builder();
      for (int z = 4; z <= 6; z++) {
        // A gate that is dug without being a spill would be a gap in the bank.
        if (hasSpill) {
          formation.column(5, z, 3, 3);
        }
        for (int x = 6; hasChamber && x <= 8; x++) {
          formation.column(x, z, chamberTop, 6 - chamberTop);
        }
        for (int y = 4; y <= 5; y++) {
          formation.hold(5, z, y, y, intact(y));
          if (hasSpill) {
            formation.spill(5, z, y, y);
          }
        }
      }
      held.forEach((cell, original) -> {
        int y = (int) cell.y();
        formation.hold((int) cell.x(), (int) cell.z(), y, y, original);
      });
      for (var cell : spills) {
        int y = (int) cell.y();
        formation.spill((int) cell.x(), (int) cell.z(), y, y);
      }
      for (var cell : givenBack) {
        int y = (int) cell.y();
        formation.giveBack((int) cell.x(), (int) cell.z(), y, y, intact(y));
      }
      owed.forEach((cell, original) -> {
        int y = (int) cell.y();
        formation.owe((int) cell.x(), (int) cell.z(), y, y, original);
      });
      return formation;
    }

    /// Fits the design, then solves, applies and solves again, so that the accepted solution is one
    /// that was made over its own work.
    private Solution built() throws Exception {
      fit();
      run(solve());
      var dry = solve();
      assertEquals(Map.of(), run(dry));
      return dry;
    }

    /// Water from the gate, one level lower for each block east of the pool.
    private void letWaterRun() {
      for (var cell : box(5, 8, 4, 5)) {
        world.captureState(cell, water((int) cell.x() - 4));
      }
    }

    /// Water from the east, one level lower for each block west of x 9.
    private void letWaterRunFromTheEast() {
      for (var cell : box(6, 8, 4, 5)) {
        world.captureState(cell, water(9 - (int) cell.x()));
      }
    }

    private void drain() {
      for (var cell : box(5, 8, 4, 5)) {
        world.captureBlock(cell, Ground.AIR);
        world.captureState(cell, AIR);
      }
    }
  }

  private void accept() {
    world.acceptProposal(solve());
  }

  /// The blocks of the site, with flowing water shown as the air that it runs through.
  private Map<Position, String> ground() {
    var ground = new HashMap<Position, String>();
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        for (int y = 0; y <= 12; y++) {
          var cell = new Position(x, y, z);
          var state = world.state(cell);
          boolean isFlowing = state.block().equals(WATER) && !state.equals(WaterBodies.SOURCE);
          ground.put(cell, isFlowing ? Ground.AIR : state.block());
        }
      }
    }
    return ground;
  }

  /// Takes everything down in the README's order, from a site where the lock was built. The water
  /// bodies go first and the water over the spill runs out. Then the structure goes.
  private void takeDown(Lock lock) throws Exception {
    lock.hasUpperPool = false;
    lock.hasLowerPool = false;
    lock.fit();
    run(solve());
    for (var cell : ground().keySet()) {
      var state = world.state(cell);
      if (state.block().equals(WATER) && !state.equals(WaterBodies.SOURCE)) {
        world.captureState(cell, AIR);
      }
    }
    lock.isGone = true;
    lock.fit();
    run(solve());

    var changed = new HashMap<Position, String>();
    ground()
        .forEach((cell, block) -> {
          if (!block.equals(CapturedWorld.intactBlock(cell.y()))) {
            changed.put(cell, block);
          }
        });
    assertEquals(Map.of(), changed);
  }

  /// The ways to a solve that was accepted over other water than it now finds, with no plan of it
  /// standing.
  private enum Way {
    SAME_DESIGN,
    CHAMBER_BACK,
    RAISED_FLOOR,
    LOWER_POOL,
    LEVEL_CHANGED,
    ROLLED_BACK,
    GATE_OPENS
  }

  /// A built lock on the given way, with water in the gate and the chamber if `isWet`.
  private Lock reach(Way way, boolean isWet) throws Exception {
    var lock = new Lock();
    lock.built();
    if (isWet && way != Way.GATE_OPENS) {
      lock.letWaterRun();
    }
    switch (way) {
      case RAISED_FLOOR -> lock.chamberTop = 4;
      case LOWER_POOL -> {
        lock.hasChamber = false;
        lock.hasLowerPool = true;
      }
      default -> lock.hasChamber = false;
    }
    lock.fit();
    if (way == Way.ROLLED_BACK) {
      var before = new HashMap<Position, BlockState>();
      ground().keySet().forEach(cell -> before.put(cell, world.state(cell)));
      run(solve());
      before.forEach(world::captureState);
    } else {
      accept();
    }
    if (way == Way.CHAMBER_BACK) {
      lock.hasChamber = true;
      lock.fit();
    }
    if (isWet && way == Way.LEVEL_CHANGED) {
      world.captureState(new Position(7, 4, 5), water(5));
    }
    if (isWet && way == Way.GATE_OPENS) {
      lock.letWaterRun();
    }
    return lock;
  }

  @Nested
  class NotApplied {
    /// The solve goes through, and its plan leaves what the same steps leave on dry ground.
    @ParameterizedTest
    @EnumSource(Way.class)
    void solvesAgain(Way way) throws Exception {
      var dry = new RunningSpillsTest();
      dry.reach(way, false);
      dry.run(dry.solve());
      reach(way, true);

      var wet = solve();

      run(wet);
      assertEquals(dry.ground(), ground());
    }

    @ParameterizedTest
    @EnumSource(Way.class)
    void aSourceStops(Way way) throws Exception {
      reach(way, true);
      // Over the lower pool, whose own cells a source may stand in.
      var cell = new Position(7, way == Way.LOWER_POOL ? 5 : 4, 5);
      world.captureState(cell, WaterBodies.SOURCE);

      assertChangedAt(cell, WATER + " {level=0}");
    }

    @ParameterizedTest
    @EnumSource(Way.class)
    void waterThatNothingFeedsStops(Way way) throws Exception {
      reach(way, true);
      box(5, 8, 4, 5).forEach(cell -> world.captureState(cell, water(3)));

      var stop = stop();

      assertTrue(stop.reason().contains("captured " + WATER + " {level=3}"), stop::reason);
    }

    @ParameterizedTest
    @EnumSource(Way.class)
    void takingEverythingDownEndsOnTheFirstGround(Way way) throws Exception {
      takeDown(reach(way, true));
    }
  }

  /// The chamber's cells, and the two under it where its floor was laid, with their first blocks.
  private static Map<Position, String> chamberGround() {
    var ground = new HashMap<Position, String>();
    box(6, 8, 2, 5).forEach(cell -> ground.put(cell, CapturedWorld.intactBlock(cell.y())));
    return ground;
  }

  @Test
  void aLockWithADugChamberSolvesAgainWhileItsWaterRuns() throws Exception {
    var lock = new Lock();
    var dry = lock.built();
    lock.letWaterRun();

    // Twice, so that the second reads the history of a solve that was made while the water ran.
    for (int round = 0; round < 2; round++) {
      var wet = solve();

      assertSameBytes(dry, wet);
      assertEquals(Map.of(), run(wet), "round " + round);
    }
  }

  /// The saved ground holds what the capture showed, so the accepted solve that dug the chamber
  /// differs in that file alone.
  @Test
  void theFirstSolutionsPayloadStaysWhenTheWaterRunsAtOnce() throws Exception {
    var lock = new Lock();
    lock.fit();
    var first = solve();
    run(first);
    lock.letWaterRun();

    var wet = solve();

    assertArrayEquals(bytes(first.data()), bytes(wet.data()));
  }

  /// The upper pool stands two blocks over the lower one, and the wall between them spills at the
  /// upper water. That falls past the two cells that the earthwork dug over the lower water.
  @Test
  void aWeirWithAFallSolvesAgainWhileItsWaterRuns() throws Exception {
    world.allowSlopes(12);
    world.replantNothing();
    var weir = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      weir.column(5, z, 4, 1);
      for (int y = 2; y <= 4; y++) {
        weir.hold(5, z, y, y, intact(y)).seal(5, z, y, y);
      }
      weir.hold(5, z, 5, 5, intact(5)).spill(5, z, 5, 5);
    }
    world.fitFormations(
        world.registerFormation("weir", weir),
        pool("upper", 2, 4, 5, 2),
        pool("lower", 6, 8, 3, 2));
    run(solve());
    var dry = solve();
    assertEquals(Map.of(), run(dry));
    for (int z = 4; z <= 6; z++) {
      world.captureState(new Position(5, 5, z), water(1));
      world.captureState(new Position(6, 5, z), water(2));
      world.captureState(new Position(6, 4, z), water(8));
    }

    var wet = solve();

    assertSameBytes(dry, wet);
    assertEquals(Map.of(), run(wet));
  }

  @Nested
  class Removal {
    @Test
    void theFirstOriginalGoesBackOnceTheWaterHasRunOut() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      run(solve());
      lock.drain();
      lock.hasChamber = false;
      lock.fit();

      var changes = run(solve());

      assertEquals(chamberGround(), changes);
    }

    /// The design gives up the chamber and keeps the spill, so the water is still the earthwork's
    /// own to replace.
    @Test
    void theGroundGoesBackOverRunningWater() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      lock.hasChamber = false;
      lock.fit();

      var changes = run(solve());

      assertEquals(chamberGround(), changes);
    }

    @Test
    void aSpillThatTheStructureGaveUpStops() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      lock.hasSpill = false;
      lock.fit();

      assertChangedAt(new Position(6, 4, 4), WATER + " {level=2}");
    }
  }

  /// A new design may put a block where the water runs, and its plan has to replace the water.
  @Nested
  class Written {
    /// The floor of the chamber comes up by one, and its new top block is grass.
    @Test
    void aBlockOverRunningWaterReplacesIt() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      lock.chamberTop = 4;
      lock.fit();

      var changes = run(solve());

      var floor = new HashMap<Position, String>();
      box(6, 8, 4, 4).forEach(cell -> floor.put(cell, "minecraft:grass_block"));
      // Under the new floor the soil moves up too. The water over it stays.
      changes.keySet().removeIf(cell -> cell.y() < 4);
      assertEquals(floor, changes);
    }

    /// A lower pool goes into the chamber, and its sources replace the water that runs there.
    @Test
    void aSourceOverRunningWaterReplacesIt() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      // The pool digs the same columns as the chamber, so it takes the chamber's place.
      lock.hasChamber = false;
      lock.hasLowerPool = true;
      lock.fit();

      var applied = world.apply(solve());

      for (var cell : box(6, 8, 4, 4)) {
        assertEquals(WATER, applied.get(cell), () -> "at " + cell);
      }
    }

    @Test
    void aBlockInACellThatTheStructureGivesBackReplacesTheWater() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      var vacated = new Position(7, 4, 5);
      lock.givenBack.add(vacated);
      lock.chamberTop = 4;
      lock.fit();

      var changes = run(solve());

      assertEquals("minecraft:grass_block", changes.get(vacated));
    }

    @Test
    void aBlockInACellThatTheStructureOwesReplacesTheWater() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      var vacated = new Position(7, 4, 5);
      lock.owed.put(vacated, intact(4));
      lock.chamberTop = 4;
      lock.fit();

      var changes = run(solve());

      assertEquals("minecraft:grass_block", changes.get(vacated));
    }

    /// The first ground here was a hollow. The chamber's floor was solved to fill it and never
    /// applied, and then the structure gave the cell back for another block. The first ground goes
    /// back, which is air, so the plan takes the water.
    @Test
    void airGoesBackOverRunningWater() throws Exception {
      var lock = new Lock();
      var hollow = new Position(7, 4, 5);
      world.captureState(hollow, AIR);
      lock.built();
      lock.chamberTop = 4;
      lock.fit();
      accept();
      lock.letWaterRun();
      lock.hasChamber = false;
      lock.givenBack.add(hollow);
      lock.fit();

      var changes = run(solve());

      assertEquals(Ground.AIR, changes.get(hollow));
    }

    /// The guard of a cell that a structure gives back names what stands there, so that the
    /// structure's restoration does not take the cell.
    @Test
    void aCellThatTheStructureGivesBackIsTakenFromTheWater() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      var vacated = new Position(7, 4, 5);
      lock.givenBack.add(vacated);
      lock.fit();

      var changes = run(solve());

      assertEquals(Map.of(vacated, Ground.AIR), changes);
    }
  }

  /// The structure owes the upper half of a plant whose lower half its post stands in. The chamber
  /// keeps the owed cell empty, so the water over the post stays.
  @Test
  void theOwedHalfOfAPlantKeepsItsWater() throws Exception {
    var lock = new Lock();
    var post = new Position(7, 4, 5);
    var vacated = new Position(7, 5, 5);
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    world.setDefaultState(lower);
    world.captureState(post, lower);
    world.captureState(vacated, upper);
    lock.held.put(post, lower);
    lock.owed.put(vacated, upper);
    lock.fit();
    run(solve());
    world.captureState(post, originalState(BRICKS));
    run(solve());

    assertSameAsDry(lock, post);
  }

  /// The structure comes to owe a cell of the chamber for a leaf.
  @Test
  void anOwedCellOfTheChamberKeepsItsWater() throws Exception {
    var lock = new Lock();
    lock.built();
    lock.owed.put(
        new Position(7, 5, 5),
        new BlockState(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "false", "waterlogged", "false")));
    lock.fit();
    run(solve());

    assertSameAsDry(lock, null);
  }

  /// Lets the water run everywhere but at the post, and asserts the solve of the dry site.
  private void assertSameAsDry(Lock lock, Position post) throws Exception {
    var dry = solve();
    assertEquals(Map.of(), run(dry));
    lock.letWaterRun();
    if (post != null) {
      world.captureState(post, originalState(BRICKS));
    }

    var wet = solve();

    assertSameBytes(dry, wet);
    assertEquals(Map.of(), run(wet));
  }

  /// A door of the structure stands where the chamber that was given up had been dug. Without
  /// water, its state has no part in the solve.
  @Test
  void aSolveWithoutWaterReadsNoStateOfTheStructuresBlock() throws Exception {
    var lock = new Lock();
    var cell = new Position(7, 4, 5);
    var door = new BlockState("minecraft:iron_door", Map.of("half", "lower", "open", "false"));
    lock.held.put(cell, intact(4));
    lock.fit();
    run(solve());
    world.captureState(cell, door);
    run(solve());
    lock.hasChamber = false;
    lock.fit();
    run(solve());
    world.captureState(cell, door);
    world.forgetStateReads();

    solve();

    assertTrue(!world.exactStateReads().contains(cell));
  }

  @Nested
  class OtherWater {
    @Test
    void aSourceInADugCellStops() throws Exception {
      var lock = new Lock();
      lock.built();
      lock.letWaterRun();
      var cell = new Position(7, 4, 5);
      world.captureState(cell, WaterBodies.SOURCE);

      assertChangedAt(cell, WATER + " {level=0}");
    }

    @Test
    void waterThatNothingFeedsStops() throws Exception {
      var lock = new Lock();
      lock.built();
      box(5, 8, 4, 5).forEach(cell -> world.captureState(cell, water(3)));

      assertChangedAt(new Position(6, 4, 4), WATER + " {level=3}");
    }

    /// The structure's cell east of the chamber holds a source, and it is no spill.
    @ParameterizedTest
    @CsvSource({
      "minecraft:water, level, 0",
      "minecraft:oak_slab, waterlogged, true",
      "minecraft:seagrass, , ",
      "minecraft:tall_seagrass, half, lower",
      "minecraft:kelp, age, 3",
      "minecraft:kelp_plant, , ",
      "minecraft:bubble_column, , "
    })
    void aSourceOutsideEverySpillStops(String block, String property, String value)
        throws Exception {
      var lock = feeder(block, property, value, false);

      assertChangedAt(new Position(6, 4, 4), WATER + " {level=3}");
    }

    /// The same blocks feed their neighbors as sources, so in a spill they are where water leaves.
    @ParameterizedTest
    @CsvSource({
      "minecraft:water, level, 0",
      "minecraft:oak_slab, waterlogged, true",
      "minecraft:seagrass, , ",
      "minecraft:tall_seagrass, half, lower",
      "minecraft:kelp, age, 3",
      "minecraft:kelp_plant, , ",
      "minecraft:bubble_column, , "
    })
    void aSourceInASpillFeeds(String block, String property, String value) throws Exception {
      var lock = feeder(block, property, value, true);

      assertEquals(Map.of(), run(solve()));
    }

    private Lock feeder(String block, String property, String value, boolean isSpill)
        throws Exception {
      var lock = new Lock();
      for (var cell : box(9, 9, 4, 5)) {
        lock.hold(cell, isSpill);
      }
      if (!isSpill) {
        // A spill higher in the same columns says nothing about the cells under it.
        box(9, 9, 6, 6).forEach(cell -> lock.hold(cell, true));
      }
      lock.built();
      var state = new BlockState(block, property == null ? Map.of() : Map.of(property, value));
      box(9, 9, 4, 5).forEach(cell -> world.captureState(cell, state));
      lock.letWaterRunFromTheEast();
      return lock;
    }

    /// The structure moves its spill from the gate to the far side of the chamber, or does not, and
    /// the water comes from there.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theSpillHasToBeWhereTheWaterComesFrom(boolean isMoved) throws Exception {
      var lock = new Lock();
      box(9, 9, 4, 5).forEach(cell -> lock.hold(cell, false));
      lock.built();
      box(9, 9, 4, 5).forEach(cell -> world.captureState(cell, WaterBodies.SOURCE));
      if (isMoved) {
        lock.hasSpill = false;
        lock.spills.addAll(box(9, 9, 4, 5));
      }
      lock.fit();
      lock.letWaterRunFromTheEast();

      if (isMoved) {
        var changes = run(solve());

        // The gate is no spill now, so the pool is lined against it. Nothing touches the water.
        changes.keySet().removeIf(cell -> cell.x() == 5);
        assertEquals(Map.of(), changes);
      } else {
        assertChangedAt(new Position(6, 4, 4), WATER + " {level=3}");
      }
    }
  }

  /// The water reaches the chamber from a spill east of it, through cells that the structure holds
  /// and the earthwork never wrote. The Areas may end short of the spill, as where the structure
  /// stands in the Areas of another earthwork, and the capture may miss a column beside the path.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void waterRunsFromAFarSpillThroughCellsThatWereNeverDug(boolean isBeyondTheAreas)
      throws Exception {
    world.setSiteBounds(new Box(new Position(0, 0, 0), new Position(12, 12, 10)));
    var lock = new Lock();
    box(9, 10, 4, 5).forEach(cell -> lock.hold(cell, false));
    box(11, 11, 4, 5).forEach(cell -> lock.hold(cell, true));
    int east = isBeyondTheAreas ? 9 : 12;
    world.declareAreas(List.of(new Box(new Position(0, 0, 0), new Position(east, 12, 10))));
    lock.built();
    for (var cell : box(6, 11, 4, 5)) {
      world.captureState(cell, water(Math.max(1, 12 - (int) cell.x())));
    }
    if (isBeyondTheAreas) {
      world.omitCapturedColumn(10, 3);
    }

    assertEquals(Map.of(), run(solve()));
  }

  /// Water that a spill feeds counts only where the earthwork left the cell empty, so it stops the
  /// solve where the earthwork put a source or ground.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void waterWhereTheEarthworkWroteABlockStops(boolean isPool) throws Exception {
    var lock = new Lock();
    lock.hasChamber = !isPool;
    lock.hasLowerPool = isPool;
    lock.built();
    world.captureState(new Position(5, 4, 4), water(1));
    // The top of the lower pool stands beside the gate. The floor is under a cell of the chamber.
    var cell = new Position(6, isPool ? 4 : 3, 4);
    if (!isPool) {
      world.captureState(new Position(6, 4, 4), water(2));
    }
    int level = isPool ? 2 : 8;
    world.captureBlock(cell, WATER);
    world.captureState(cell, water(level));

    assertChangedAt(cell, WATER + " {level=" + level + "}");
  }

  @Test
  void aBuiltBlockInADugCellStillStops() throws Exception {
    var lock = new Lock();
    lock.built();
    lock.letWaterRun();
    var cell = new Position(7, 4, 5);
    world.captureBlock(cell, BRICKS);
    world.captureState(cell, originalState(BRICKS));

    assertTrue(stop().reason().contains(BRICKS), stop()::reason);
  }
}
