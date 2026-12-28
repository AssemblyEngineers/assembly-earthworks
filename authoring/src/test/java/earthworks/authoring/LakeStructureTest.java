package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Solves a lake with a bridge standing in it, as a bridge publishes itself: a row at the ground
/// under each support, clear up to the deck, a claim on each cell that the bridge fills, and a row
/// under each abutment on the banks.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The lake covers x 3
/// to 6 and z 3 to 6, with its bed at Y 3 and water at Y 4 and 5, which makes 32 sources. The deck
/// runs along x over z 4 at Y 8, between abutments at x 1 and x 9.
final class LakeStructureTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState WATER = WaterBodies.SOURCE;
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final int BED_Y = 3;
  private static final int LEVEL = 5;
  private static final int DECK_Y = 8;
  private static final int SOURCES = 32;

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  @BeforeEach
  void allowTheRiseToAnAbutment() {
    world.allowSlopes(2);
    world.setDefaultState(WATER);
    world.fitBasin(BasinShape.LAKE);
  }

  /// A column of a support: the ground it stands on, and what each cell over it held before.
  private record Pier(int x, int z, int groundY) {
    List<Position> cells() {
      var cells = new ArrayList<Position>();
      for (int y = groundY + 1; y <= DECK_Y; y++) {
        cells.add(new Position(x, y, z));
      }
      return cells;
    }
  }

  /// What stood in a cell before a bridge built over the built lake.
  private static BlockState overTheLake(Position cell) {
    return cell.y() <= LEVEL ? WATER : AIR;
  }

  private static void hold(Formation.Builder formation, Position cell, BlockState original) {
    int y = (int) cell.y();
    formation.hold((int) cell.x(), (int) cell.z(), y, y, original);
  }

  private static void giveBack(Formation.Builder formation, Position cell, BlockState original) {
    int y = (int) cell.y();
    formation.giveBack((int) cell.x(), (int) cell.z(), y, y, original);
  }

  private static void stand(Formation.Builder formation, Pier pier, boolean isOverWater) {
    formation.column(pier.x(), pier.z(), pier.groundY(), DECK_Y - 1 - pier.groundY());
    for (var cell : pier.cells()) {
      hold(formation, cell, isOverWater ? overTheLake(cell) : AIR);
    }
  }

  private static List<Position> abutmentCells() {
    return List.of(new Position(1, LEVEL + 1, 4), new Position(9, LEVEL + 1, 4));
  }

  private static Formation.Builder bridge() {
    var formation = Formation.builder();
    for (var cell : abutmentCells()) {
      formation.column((int) cell.x(), (int) cell.z(), LEVEL, DECK_Y - LEVEL);
      hold(formation, cell, AIR);
    }
    return formation;
  }

  /// A bridge solved over the built lake, so that its pier stands on the bed.
  private static Formation.Builder wetBridge(Pier pier) {
    var formation = bridge();
    stand(formation, pier, true);
    return formation;
  }

  /// A bridge solved over dry ground, so that its pier stands on the plain.
  private static Formation.Builder dryBridge(Pier pier) {
    var formation = bridge();
    stand(formation, pier, false);
    return formation;
  }

  private void fit(Formation.Builder structure) throws IOException {
    var bridge = world.registerFormation("bridge", structure);
    world.fitFormations(bridge, BasinShape.LAKE.name);
  }

  private void fitLakeAlone() {
    world.fitFormations(BasinShape.LAKE.name);
  }

  private Solution solved() {
    Outcome outcome = world.solve(warm);
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve(warm));
    return stopped.stops().getFirst();
  }

  private void place(Position cell, String block) {
    world.captureState(cell, originalState(block));
  }

  /// Accepts a solution, applies it to the capture and then places the structure's blocks, which
  /// win the cells that the structure holds.
  private void build(Solution solution, List<Position> structure) throws Exception {
    world.acceptProposal(solution);
    world.build();
    structure.forEach(cell -> place(cell, BRICKS));
  }

  private static List<Position> built(Pier pier) {
    var cells = new ArrayList<>(abutmentCells());
    cells.addAll(pier.cells());
    return cells;
  }

  private int water() {
    int count = 0;
    for (int x = 0; x <= 10; x++) {
      for (int y = 0; y <= 12; y++) {
        for (int z = 0; z <= 10; z++) {
          if (world.block(x, y, z).equals("minecraft:water")) {
            count++;
          }
        }
      }
    }
    return count;
  }

  /// Accepts a second solve of the same design and returns what its plan would change.
  private Map<Position, String> solveAgain() throws Exception {
    world.acceptProposal(solved());
    return world.build();
  }

  /// The lake is built first, and the bridge is solved over its water.
  @Nested
  class BridgeOverALake {
    private final Pier pier = new Pier(4, 4, BED_Y);

    @BeforeEach
    void buildTheLake() throws Exception {
      fitLakeAlone();
      build(solved(), List.of());
      assertEquals(SOURCES, water());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFittedBridgeStandsInTheWaterAndThePlanThenEmpties(boolean areAbutmentsInTheArea)
        throws Exception {
      if (!areAbutmentsInTheArea) {
        world.limitAreaTo(new Box(new Position(2, 0, 2), new Position(8, 12, 8)));
      }
      fit(wetBridge(pier));
      var structure = areAbutmentsInTheArea ? built(pier) : new ArrayList<>(pier.cells());
      build(solved(), structure);
      abutmentCells().forEach(cell -> place(cell, BRICKS));

      var changed = solveAgain();

      assertEquals(Map.of(), changed);
      assertEquals(SOURCES - 2, water());
    }

    /// Nothing but its formation tells the lake about a bridge.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theBuiltBridgeStopsTheLakeThatDoesNotFitIt(boolean areAbutmentsInTheArea)
        throws Exception {
      if (!areAbutmentsInTheArea) {
        world.limitAreaTo(new Box(new Position(2, 0, 2), new Position(8, 12, 8)));
      }
      built(pier).forEach(cell -> place(cell, BRICKS));

      var stop = stop();

      assertTrue(stop.reason().contains("built or unknown block"), stop::reason);
    }

    /// A column under a cap holds only the cap, clear of the water that fills the column.
    @Test
    void waterRunsUnderACapThatStandsOnTheBed() throws Exception {
      var formation = wetBridge(pier).column(5, 4, BED_Y, DECK_Y - 1 - BED_Y);
      var cap = new Position(5, DECK_Y - 1, 4);
      hold(formation, cap, AIR);
      fit(formation);
      var structure = new ArrayList<>(built(pier));
      structure.add(cap);
      build(solved(), structure);

      assertEquals(Map.of(), solveAgain());
      assertEquals(SOURCES - 2, water());
    }

    /// The bridge was solved over dry ground and built with the lake, which left its pier in air.
    @Test
    void aBridgeThatStandsOnDryGroundGetsItsGroundBack() throws Exception {
      var dry = new Pier(4, 4, LEVEL);
      built(dry).forEach(cell -> place(cell, BRICKS));
      fit(dryBridge(dry));

      build(solved(), List.of());

      assertEquals("minecraft:dirt", world.block(4, LEVEL - 1, 4));
      assertEquals("minecraft:dirt", world.block(4, LEVEL, 4));
      assertEquals(SOURCES - 2, water());
      assertEquals(Map.of(), solveAgain());
    }

    /// A footing sunk into the bed is the row's own cell, with the deck over the clear space.
    @Test
    void aFootingInTheBedLeavesTheWaterOverIt() throws Exception {
      var footing = new Position(4, BED_Y, 4);
      var deck = new Position(4, DECK_Y, 4);
      var formation = bridge().column(4, 4, BED_Y, DECK_Y - 1 - BED_Y);
      hold(formation, footing, originalState("minecraft:sand"));
      hold(formation, deck, AIR);
      fit(formation);
      var structure = new ArrayList<>(abutmentCells());
      structure.add(footing);
      structure.add(deck);

      build(solved(), structure);

      assertEquals(SOURCES, water());
      assertEquals(Map.of(), solveAgain());
    }

    @Test
    void aMovedPierLeavesWaterWhereItStood() throws Exception {
      fit(wetBridge(pier));
      build(solved(), built(pier));
      var moved = new Pier(5, 5, BED_Y);
      var next = wetBridge(moved);
      pier.cells().forEach(cell -> giveBack(next, cell, overTheLake(cell)));
      fit(next);

      var solution = solved();
      build(solution, moved.cells());
      pier.cells().stream()
          .filter(cell -> cell.y() > LEVEL)
          .forEach(cell -> place(cell, Ground.AIR));

      assertEquals(SOURCES - 2, water());
      for (int y = BED_Y + 1; y <= LEVEL; y++) {
        assertEquals("minecraft:water", world.block(pier.x(), y, pier.z()));
        assertEquals(BRICKS, world.block(moved.x(), y, moved.z()));
      }
      assertEquals(Map.of(), solveAgain());
    }
  }

  /// The bridge is solved before there is water, so its pier stands on the plain.
  @Nested
  class LakeUnderABridge {
    private final Pier pier = new Pier(4, 4, LEVEL);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theLakeKeepsTheGroundUnderThePier(boolean isBuiltFirst) throws Exception {
      if (isBuiltFirst) {
        built(pier).forEach(cell -> place(cell, BRICKS));
      }
      fit(dryBridge(pier));

      build(solved(), built(pier));

      assertEquals(SOURCES - 2, water());
      assertEquals("minecraft:grass_block", world.block(4, LEVEL, 4));
      assertEquals(Map.of(), solveAgain());
    }

    @Test
    void theLakeReadsTheBridgeInEitherFitOrder() throws Exception {
      fit(dryBridge(pier));
      var first = solved();
      var bridge = world.registerFormation("bridge", dryBridge(pier));
      world.fitFormations(BasinShape.LAKE.name, bridge);

      var second = solved();

      assertArrayEquals(bytes(first), bytes(second));
    }

    /// The ground under a cap lies under the water here, so the water runs over it, up to the cap.
    /// Sand above that ground is dug as in any other column of the lake.
    @ParameterizedTest
    @ValueSource(strings = {Ground.AIR, "minecraft:sand"})
    void waterStandsOverGroundThatARowHoldsUnderTheSurface(String atTheSurface) throws Exception {
      place(new Position(4, LEVEL, 4), atTheSurface);
      var cap = new Pier(4, 4, LEVEL);
      var formation = bridge().column(4, 4, LEVEL - 1, DECK_Y - LEVEL);
      cap.cells().forEach(cell -> hold(formation, cell, AIR));
      fit(formation);

      build(solved(), cap.cells());

      assertEquals(SOURCES - 1, water());
      assertEquals("minecraft:sand", world.block(4, LEVEL - 1, 4));
      assertEquals("minecraft:water", world.block(4, LEVEL, 4));
      assertEquals(Map.of(), solveAgain());
    }

    /// A footing buried in dry ground lies under the row, and only the deck holds a cell over it.
    @Test
    void aBuriedFootingKeepsTheGroundOverIt() throws Exception {
      var footing = new Position(4, LEVEL - 1, 4);
      var deck = new Position(4, DECK_Y, 4);
      var formation = bridge().column(4, 4, LEVEL, DECK_Y - 1 - LEVEL);
      hold(formation, footing, originalState("minecraft:dirt"));
      hold(formation, deck, AIR);
      fit(formation);

      build(solved(), List.of(footing, deck));

      assertEquals(SOURCES - 2, water());
      assertEquals("minecraft:grass_block", world.block(4, LEVEL, 4));
      assertEquals(Map.of(), solveAgain());
    }

    /// A road's own blocks replace its top cell, so it crosses the lake as a causeway.
    @Test
    void aRoadThatHoldsItsTopCellsStandsAsACauseway() throws Exception {
      var road = bridge().column(4, 4, LEVEL, 2);
      var surface = new Position(4, LEVEL, 4);
      hold(road, surface, originalState("minecraft:grass_block"));
      fit(road);

      build(solved(), List.of(surface));

      assertEquals(SOURCES - 2, water());
      assertEquals(Map.of(), solveAgain());
    }

    /// A footing that seals water stands under the row, where no water goes.
    @Test
    void aSealedFootingUnderTheRowIsNoPlaceForWater() throws Exception {
      place(new Position(4, LEVEL, 4), Ground.AIR);
      var cap = new Pier(4, 4, LEVEL);
      var formation = bridge().column(4, 4, LEVEL - 1, DECK_Y - LEVEL);
      cap.cells().forEach(cell -> hold(formation, cell, AIR));
      formation.hold(4, 4, LEVEL - 1, LEVEL - 1, originalState("minecraft:dirt"));
      formation.seal(4, 4, LEVEL - 1, LEVEL - 1);
      fit(formation);

      build(solved(), cap.cells());

      assertEquals(SOURCES - 1, water());
    }
  }

  /// A lake 4 deep, with its bed at Y 1, and a cap in the column (4, 4) over ground at Y 4.
  @Nested
  class DeepLake {
    private static final int DEEP_BED_Y = 1;

    @BeforeEach
    void deepen() throws IOException {
      var points =
          List.of(
              new Position(3, 0, 3),
              new Position(6, 0, 3),
              new Position(6, 0, 6),
              new Position(3, 0, 6));
      world.registerBody("pond", BasinShape.LAKE, points, 0, LEVEL, 4, "minecraft:sand");
      var cap = new Pier(4, 4, LEVEL);
      var formation = bridge().column(4, 4, LEVEL - 1, DECK_Y - LEVEL);
      cap.cells().forEach(cell -> hold(formation, cell, AIR));
      fit(formation);
    }

    /// The raised bed stands three blocks over the lake's, which its own slope would not allow.
    @Test
    void aRowRaisesTheBedOfItsColumnAlone() throws Exception {
      build(solved(), new Pier(4, 4, LEVEL).cells());

      assertEquals("minecraft:sand", world.block(4, LEVEL - 1, 4));
      assertEquals("minecraft:sand", world.block(5, DEEP_BED_Y, 4));
      assertEquals(16 * 4 - 3, water());
    }

    @ParameterizedTest
    @ValueSource(ints = {LEVEL - 2, LEVEL})
    void aSpillInTheRaisedBedOrOverItStops(int y) throws Exception {
      var spill = new Position(4, y, 4);
      var formation = bridge().column(4, 4, LEVEL - 1, DECK_Y - LEVEL);
      new Pier(4, 4, LEVEL).cells().forEach(cell -> hold(formation, cell, AIR));
      hold(formation, spill, originalState("minecraft:dirt"));
      formation.spill(4, 4, y, y);
      fit(formation);

      var stop = stop();

      assertEquals(Ground.cell(4, y, 4), stop.box());
    }

    @Test
    void aHollowInTheRaisedGroundBesideTheWaterStops() {
      place(new Position(4, DEEP_BED_Y + 1, 4), Ground.AIR);

      var stop = stop();

      assertTrue(stop.reason().contains("gap in bank containment"), stop::reason);
      assertEquals(Ground.cell(4, DEEP_BED_Y + 1, 4), stop.box());
    }
  }

  /// What a structure holds in the water without a row under it.
  @Nested
  class HeldInTheWater {
    private final Position held = new Position(6, LEVEL, 4);

    private static Formation.Builder holding(Position cell) {
      var formation = Formation.builder();
      hold(formation, cell, AIR);
      return formation;
    }

    @Test
    void aLakePutsNoSourceThere() throws Exception {
      var formation = Formation.builder();
      hold(formation, held, originalState("minecraft:grass_block"));
      fit(formation);

      world.acceptProposal(solved());
      var changed = world.build();
      place(held, BRICKS);

      assertEquals(Ground.AIR, changed.get(held));
      assertEquals(SOURCES - 1, water());
      assertEquals(BRICKS, world.block(held.x(), held.y(), held.z()));
      assertEquals(Map.of(), solveAgain());
    }

    /// The block may be waterlogged, so the bank beside it has to hold as beside water.
    @Test
    void theBankBesideItStillHasToHold() throws Exception {
      world.captureBlock(7, LEVEL, 4, Ground.AIR);
      fit(holding(held));

      var stop = stop();

      assertEquals(Ground.cell(7, LEVEL, 4), stop.box());
    }

    @Test
    void aChannelKeepsItsSource() throws Exception {
      world.fitBasin(BasinShape.CHANNEL);
      var cell = new Position(5, LEVEL, 5);
      var bridge = world.registerFormation("bridge", holding(cell));
      world.fitFormations(bridge, BasinShape.CHANNEL.name);

      var changed = world.apply(solved());

      assertEquals("minecraft:water", changed.get(cell));
    }

    @Test
    void aSpillBesideItAloneIsNotReported() throws Exception {
      var spill = new Position(7, LEVEL, 4);
      var formation = holding(held);
      hold(formation, spill, AIR);
      formation.spill(7, 4, LEVEL, LEVEL);
      fit(formation);

      var solution = solved();

      assertTrue(!solution.summary().contains("Water leaves"), solution::summary);
    }
  }

  /// Registers the lake again with its water at `level`, over the same bed.
  private void relay(int level) {
    var points =
        List.of(
            new Position(3, 0, 3),
            new Position(6, 0, 3),
            new Position(6, 0, 6),
            new Position(3, 0, 6));
    var name = BasinShape.LAKE.name.text();
    world.registerBody(name, BasinShape.LAKE, points, 0, level, level - BED_Y, "minecraft:sand");
  }

  private void waterlog(Position cell) {
    world.captureState(
        cell, new BlockState("minecraft:stone_brick_wall", Map.of("waterlogged", "true")));
  }

  private static StopSubject lakeLevel() {
    return new StopSubject(BasinShape.LAKE.name, new Name("level"));
  }

  private static StopSubject fits() {
    return new StopSubject(new Name("grade"), new Name("fits"));
  }

  /// Expects the stop for water taken away beside what a structure keeps at `cell`.
  private void assertDrains(String change, Position cell, StopSubject subject) {
    var stop = stop();

    var starts = change + " takes away the water beside the ";
    var at = " at X " + cell.x() + ", Y " + cell.y() + ", Z " + cell.z() + ", which a structure";
    assertTrue(stop.reason().startsWith(starts), stop::reason);
    assertTrue(stop.reason().contains(at), stop::reason);
    assertEquals(Ground.cell((int) cell.x(), (int) cell.y(), (int) cell.z()), stop.box());
    assertEquals(Optional.of(subject), stop.subject());
  }

  /// A built lake and bridge, with walls that stand waterlogged in the water, and then a lake
  /// lowered to Y 4.
  @Nested
  class LoweredLake {
    private final Pier pier = new Pier(4, 4, BED_Y);
    private final Position wall = new Position(4, LEVEL, 4);

    @BeforeEach
    void buildBoth() throws Exception {
      fitLakeAlone();
      build(solved(), List.of());
      fit(wetBridge(pier));
      build(solved(), built(pier));
    }

    private void lower() {
      relay(LEVEL - 1);
    }

    @Test
    void stopsAtAWallThatKeepsItsWater() {
      waterlog(wall);
      lower();

      assertDrains("Lowering pond", wall, lakeLevel());
      assertTrue(stop().reason().contains("take the structure away first"));
    }

    /// Water flows down too, so a source under a kept cell counts as one beside it.
    @Test
    void stopsAtWaterTakenFromUnderAKeptCell() throws Exception {
      var slab = new Position(6, LEVEL + 1, 4);
      var formation = wetBridge(pier);
      hold(formation, slab, AIR);
      fit(formation);
      waterlog(slab);
      lower();

      assertDrains("Lowering pond", slab, lakeLevel());
    }

    @Test
    void goesDownPastDryBlocks() {
      lower();

      solved();
    }

    /// The wall stands over all the water, with air on its four sides and the pier under it.
    @Test
    void goesDownPastAWallWithNoWaterToLose() {
      waterlog(new Position(4, LEVEL + 1, 4));
      lower();

      solved();
    }

    private List<Position> aroundTheWall() {
      return new ArrayList<>(
          List.of(
              new Position(3, LEVEL, 4),
              new Position(5, LEVEL, 4),
              new Position(4, LEVEL, 3),
              new Position(4, LEVEL, 5)));
    }

    /// The structure's own cells stand between the wall and the rest of the water. Built, they are
    /// blocks with no water. Before that, their water stays for the blocks that will go there.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void goesDownWhereItsOwnCellsStandBetween(boolean areBuilt) throws Exception {
      var formation = wetBridge(pier);
      var around = aroundTheWall();
      around.forEach(cell -> hold(formation, cell, WATER));
      fit(formation);
      build(solved(), areBuilt ? around : List.of());
      waterlog(wall);
      lower();

      solved();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void stopsAtWaterOnAnyOneSide(int open) throws Exception {
      var formation = wetBridge(pier);
      var around = aroundTheWall();
      around.remove(open);
      around.forEach(cell -> hold(formation, cell, WATER));
      fit(formation);
      build(solved(), around);
      waterlog(wall);
      lower();

      assertDrains("Lowering pond", wall, lakeLevel());
    }

    @Test
    void keepsItsLevelAroundAWaterloggedWall() throws Exception {
      waterlog(wall);

      assertEquals(Map.of(), solveAgain());
    }

    /// The way out: the bridge gives its pier back, the lake goes down and the pier comes again.
    @Test
    void goesDownOnceTheStructureIsAway() throws Exception {
      waterlog(wall);
      var away = bridge();
      pier.cells().forEach(cell -> giveBack(away, cell, overTheLake(cell)));
      fit(away);
      build(solved(), List.of());
      pier.cells().forEach(cell -> world.captureState(cell, overTheLake(cell)));
      lower();

      build(solved(), List.of());
      fit(wetBridge(pier));

      solved();
    }
  }

  /// A structure that holds one cell of the built lake, in no column of its own.
  private Position holdOneCell(boolean isSealed) throws Exception {
    var cell = new Position(6, LEVEL, 4);
    var formation = Formation.builder();
    hold(formation, cell, WATER);
    if (isSealed) {
      formation.seal(6, 4, LEVEL, LEVEL);
    }
    fitLakeAlone();
    build(solved(), List.of());
    fit(formation);
    waterlog(cell);
    return cell;
  }

  /// A structure may hold a cell with a block that lets no water through, and says so by sealing
  /// it.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSealingCellHoldsTheWaterBackWhileTheLakeGoesDown(boolean isSealed) throws Exception {
    var cell = holdOneCell(isSealed);
    relay(LEVEL - 1);

    if (isSealed) {
      solved();
    } else {
      assertDrains("Lowering pond", cell, lakeLevel());
    }
  }

  /// A structure may keep a spill open, and water passes through it instead of staying.
  @Test
  void aSpillKeepsNoWaterWhileTheLakeGoesDown() throws Exception {
    var cell = new Position(6, LEVEL, 4);
    fitLakeAlone();
    build(solved(), List.of());
    var formation = Formation.builder();
    hold(formation, cell, WATER);
    formation.spill(6, 4, LEVEL, LEVEL);
    fit(formation);
    waterlog(cell);
    relay(LEVEL - 1);

    solved();
  }

  /// The cells that a new lake digs hold no water yet, so it takes none from beside the block.
  @Test
  void aNewLakeIsDugBesideAWaterloggedBlock() throws Exception {
    var cell = new Position(6, LEVEL, 4);
    var formation = Formation.builder();
    hold(formation, cell, originalState("minecraft:grass_block"));
    fit(formation);
    waterlog(cell);
    relay(LEVEL - 1);

    solved();
  }

  /// Plain water in a held cell says nothing about the block that will go there, so a structure
  /// that is not built yet stops no change of the lake.
  @Nested
  class BeforeTheStructureIsBuilt {
    private final Pier pier = new Pier(4, 4, BED_Y);

    @BeforeEach
    void buildTheLake() throws Exception {
      fitLakeAlone();
      build(solved(), List.of());
    }

    @Test
    void aBridgeAddedBeforeTheLoweredLakeIsBuiltSolves() throws Exception {
      relay(LEVEL - 1);
      world.acceptProposal(solved());
      fit(wetBridge(pier));

      solved();
    }

    @Test
    void aBridgeAddedAsTheLakeGoesDownSolves() throws Exception {
      relay(LEVEL - 1);
      fit(wetBridge(pier));

      solved();
    }
  }

  /// The cells that a moved bridge gives back keep no water, though its blocks still stand there.
  @Test
  void aBuiltBridgeMovesAsTheLakeGoesDown() throws Exception {
    var pier = new Pier(4, 4, BED_Y);
    fitLakeAlone();
    build(solved(), List.of());
    fit(wetBridge(pier));
    build(solved(), built(pier));
    waterlog(new Position(4, LEVEL, 4));
    var next = wetBridge(new Pier(5, 5, BED_Y));
    pier.cells().forEach(cell -> giveBack(next, cell, overTheLake(cell)));
    fit(next);
    relay(LEVEL - 1);

    solved();
  }

  /// A lake with a hollow under one corner, beside the pier, so that taking the water away from
  /// there leaves air.
  @Nested
  class LakeOverAHollow {
    private final Pier pier = new Pier(3, 4, BED_Y);
    private final Position wall = new Position(3, LEVEL, 4);

    @BeforeEach
    void buildBoth() throws Exception {
      place(new Position(3, LEVEL, 3), Ground.AIR);
      place(new Position(3, LEVEL - 1, 3), Ground.AIR);
      fitLakeAlone();
      build(solved(), List.of());
      fit(wetBridge(pier));
      build(solved(), built(pier));
      waterlog(wall);
    }

    @Test
    void stopsWhereTheLakeIsMadeSmaller() {
      var points =
          List.of(
              new Position(5, 0, 3),
              new Position(6, 0, 3),
              new Position(6, 0, 6),
              new Position(5, 0, 6));
      var name = BasinShape.LAKE.name.text();
      world.registerBody(name, BasinShape.LAKE, points, 0, LEVEL, LEVEL - BED_Y, "minecraft:sand");

      assertDrains("Making pond smaller", wall, lakeLevel());
    }

    @Test
    void stopsWhereTheLakeIsRemoved() throws Exception {
      world.fitFormations(world.registerFormation("bridge", wetBridge(pier)));

      assertDrains("Removing the water body", wall, fits());
      var reason = stop().reason();
      assertTrue(reason.contains("take the structure away first"), reason);
    }

    @Test
    void keepsItsWaterWhereNothingChanges() throws Exception {
      assertEquals(Map.of(), solveAgain());
    }
  }

  /// Ground that comes back where the lake was fills the cells beside the wall, so nothing flows.
  @Test
  void aLakeThatGroundReplacesCanBeRemoved() throws Exception {
    holdOneCell(false);
    var alone = Formation.builder();
    hold(alone, new Position(6, LEVEL, 4), WATER);
    world.fitFormations(world.registerFormation("bridge", alone));

    solved();
  }

  @Nested
  class Refused {
    private static final String NOTHING_HELD = "It holds no cell of this column";

    private void assertOverlaps(String because) {
      assertOverlaps("bridge", because);
    }

    private void assertOverlaps(String name, String because) {
      var stop = stop();
      assertTrue(stop.reason().contains("overlaps the structure " + name + ". "), stop::reason);
      assertTrue(stop.reason().contains(because), stop::reason);
    }

    @Test
    void aRowWithNothingStandingOnIt() throws Exception {
      fit(bridge().column(4, 4, BED_Y, 4));

      assertOverlaps(NOTHING_HELD);
    }

    /// The cells that a moved structure still has to give back are not ones that it stands on.
    @Test
    void aRowThatOnlyGivesCellsBack() throws Exception {
      var formation = bridge().column(4, 4, BED_Y, 4);
      giveBack(formation, new Position(4, LEVEL, 4), originalState("minecraft:grass_block"));
      fit(formation);

      assertOverlaps(NOTHING_HELD);
    }

    @Test
    void aRowWhoseOnlyClaimIsAboveTheSite() throws Exception {
      var formation = bridge().column(4, 4, BED_Y, 4);
      hold(formation, new Position(4, 10_000, 4), AIR);
      fit(formation);

      assertOverlaps(NOTHING_HELD);
    }

    /// Another structure's deck over the road says nothing about the road.
    @Test
    void aRoadUnderAnotherStructure() throws Exception {
      var road = world.registerFormation("road", Formation.builder().column(4, 4, LEVEL - 1, 2));
      var over = Formation.builder();
      hold(over, new Position(4, DECK_Y, 4), AIR);
      var deck = world.registerFormation("deck", over);
      world.fitFormations(road, deck, BasinShape.LAKE.name);

      assertOverlaps("road", NOTHING_HELD);
    }

    /// Each formation that has a row in a column has to hold a cell there.
    @Test
    void aRoadOnTheRowOfAStructure() throws Exception {
      var road = world.registerFormation("road", Formation.builder().column(4, 4, LEVEL - 1, 2));
      var pier = Formation.builder();
      stand(pier, new Pier(4, 4, LEVEL - 1), false);
      var bridge = world.registerFormation("bridge", pier);
      world.fitFormations(bridge, road, BasinShape.LAKE.name);

      assertOverlaps("road", NOTHING_HELD);
    }

    @Test
    void aStructureOverAnOpening() throws Exception {
      var formation = bridge();
      stand(formation, new Pier(4, 4, LEVEL), false);
      formation.opening(4, 4, BED_Y - 1, BED_Y);
      fit(formation);

      assertOverlaps("It keeps an opening under its surface here");
    }

    @Test
    void aStructureThatStandsBelowTheBed() throws Exception {
      var formation = bridge();
      stand(formation, new Pier(4, 4, BED_Y - 1), false);
      fit(formation);

      assertOverlaps("Its ground here is at Y 2, under the lake's bed at Y 3.");
    }

    @Test
    void aStructureThatRaisesTheGroundInTheLake() throws Exception {
      var formation = bridge();
      stand(formation, new Pier(4, 4, LEVEL + 1), false);
      fit(formation);

      assertOverlaps("Its ground here is at Y 6, above the ground at Y 5,");
    }

    @Test
    void aStructureThatLowersTheBank() throws Exception {
      var formation = Formation.builder();
      stand(formation, new Pier(2, 4, BED_Y), false);
      fit(formation);

      var stop = stop();

      assertTrue(stop.reason().contains("gap in bank containment"), stop::reason);
    }
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }
}
