package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// An embankment is built over plants and trees, and an opening then goes through it, as when a
/// road gets a culvert.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The embankment's top
/// is at Y 9 over nine columns around (5, 5), and a culvert is an opening in one row of three of
/// them, along z.
final class OpeningHistoryTest {
  private static final int TOP = 9;
  private static final int SURFACE = CapturedWorld.GRASS_TOP;
  private static final Position GRASS = new Position(5, 6, 4);
  private static final Position TALL_GRASS = new Position(5, 6, 5);
  private static final Position TALL_GRASS_TOP = new Position(5, 7, 5);
  private static final Position POPPY = new Position(5, 6, 6);

  private final CapturedWorld world = new CapturedWorld();
  // What every cell held before the first plan of the test.
  private final Map<Position, BlockState> firstGround = new HashMap<>();
  private final List<Map<Position, BlockState>> plans = new ArrayList<>();

  @BeforeEach
  void allowSlopedSides() {
    world.allowSlopes(1);
  }

  private static Formation.Builder embankment() {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, TOP, 1);
      }
    }
    return formation;
  }

  private static Formation.Builder culvert(int x, int fromY, int toY) {
    var formation = embankment();
    for (int z = 4; z <= 6; z++) {
      formation.opening(x, z, fromY, toY);
    }
    return formation;
  }

  private void fit(Formation.Builder formation) throws Exception {
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private void plant() {
    var tallGrass = originalState("minecraft:tall_grass");
    put(GRASS, "minecraft:grass");
    world.captureState(TALL_GRASS, tallGrass);
    world.captureState(TALL_GRASS_TOP, new BlockState(tallGrass.block(), Map.of("half", "upper")));
    put(POPPY, "minecraft:poppy");
  }

  private void put(Position cell, String block) {
    var state = block.equals("minecraft:water") ? WaterBodies.SOURCE : originalState(block);
    world.captureState(cell, state);
  }

  private String at(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
  }

  private Map<Position, BlockState> ground() {
    var states = new HashMap<Position, BlockState>();
    for (int x = 0; x <= 10; x++) {
      for (int y = 0; y <= 12; y++) {
        for (int z = 0; z <= 10; z++) {
          var cell = new Position(x, y, z);
          states.put(cell, world.state(cell));
        }
      }
    }
    return states;
  }

  private Solution solve(EarthworkSolver solver) {
    var outcome = world.solve(solver);
    return assertInstanceOf(
        Solution.class,
        outcome,
        () -> outcome instanceof Stopped stopped ? stopped.stops().toString() : "");
  }

  private Solution solve() {
    return solve(new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE));
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  /// Solves, applies the plan with each written state, and accepts the solution, keeping what each
  /// written cell held.
  private void plan() throws Exception {
    if (firstGround.isEmpty()) {
      firstGround.putAll(ground());
    }
    var solution = solve();
    world.acceptSolution(solution);
    var writes = new HashMap<Position, BlockState>();
    for (var form : world.lowerSolved()) {
      var fill = form instanceof Form.GuardedSolid solid ? solid : null;
      var box = fill != null ? fill.box() : ((Form.Removal) form).box();
      var over = fill != null ? fill.over() : ((Form.Removal) form).blocks();
      var state =
          fill != null ? world.plannedState(fill.part().content()) : originalState(Ground.AIR);
      for (long y = box.min().y(); y <= box.max().y(); y++) {
        var cell = new Position(box.min().x(), y, box.min().z());
        if (over.contains(at(cell))) {
          writes.put(cell, state);
        }
      }
    }
    var before = new HashMap<Position, BlockState>();
    writes.forEach((cell, state) -> {
      before.put(cell, world.state(cell));
      world.captureState(cell, state);
    });
    world.acceptProposal(solution);
    plans.add(before);
  }

  /// Rolls every plan back, newest first, and checks that the first ground is back exactly.
  private void assertRollsBackToTheFirstGround() {
    for (var plan : plans.reversed()) {
      plan.forEach(world::captureState);
    }
    assertEquals(firstGround, ground());
  }

  /// The opening holds air, the columns beside it are still filled and the top is whole.
  private void assertOpen(int x, int fromY, int toY) {
    for (int z = 4; z <= 6; z++) {
      for (int y = fromY; y <= toY; y++) {
        var cell = new Position(x, y, z);
        assertEquals(Ground.AIR, at(cell), cell::toString);
      }
      assertTrue(isGround(new Position(x, toY + 1, z)), "roof at x " + x + ", z " + z);
      assertEquals("minecraft:grass_block", at(new Position(x, TOP, z)));
    }
  }

  private boolean isGround(Position cell) {
    var block = at(cell);
    return !Ground.air(block) && !Forest.organism(block);
  }

  /// A solve after the plan finds nothing left to change.
  private void assertSettled() throws Exception {
    world.apply(solve()).forEach((cell, block) -> assertEquals(at(cell), block, cell::toString));
  }

  /// The lowest openings here start at Y 4, below the dirt and grass that the fill turned to stone.
  @ParameterizedTest
  @CsvSource({"5, false", "5, true", "4, false", "4, true"})
  void openingGoesThroughAnEmbankmentThatWasBuiltOverPlants(int fromY, boolean clearAll)
      throws Exception {
    if (clearAll) {
      world.clearAllVegetation();
    }
    plant();
    fit(embankment());
    plan();
    assertEquals("minecraft:stone", at(new Position(5, SURFACE, 5)));
    fit(culvert(5, fromY, 7));

    plan();

    assertOpen(5, fromY, 7);
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  /// The trunk stands in the opening, and the crown reaches over its edge on both sides and above.
  private List<Position> plantTree() {
    var logs = List.of(new Position(5, 6, 5), new Position(5, 7, 5), new Position(5, 8, 5));
    var leaves =
        List.of(
            new Position(5, 9, 5),
            new Position(4, 7, 5),
            new Position(3, 7, 5),
            new Position(6, 7, 5),
            new Position(6, 8, 5));
    logs.forEach(log -> put(log, "minecraft:oak_log"));
    leaves.forEach(leaf -> put(leaf, "minecraft:oak_leaves"));
    var tree = new ArrayList<>(logs);
    tree.addAll(leaves);
    return tree;
  }

  private void assertFelled(List<Position> tree) {
    for (var cell : tree) {
      assertTrue(!Forest.organism(at(cell)), () -> cell + " holds " + at(cell));
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {5, 4})
  void openingGoesThroughAnEmbankmentThatWasBuiltOverATree(int fromY) throws Exception {
    var tree = plantTree();
    fit(embankment());
    plan();
    fit(culvert(5, fromY, 7));

    plan();

    assertOpen(5, fromY, 7);
    assertFelled(tree);
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  @ParameterizedTest
  @CsvSource({"5, false", "5, true", "4, false", "4, true"})
  void openingOnUntouchedGroundClearsItsPlantsInTheFirstSolve(int fromY, boolean clearAll)
      throws Exception {
    if (clearAll) {
      world.clearAllVegetation();
    }
    plant();
    fit(culvert(5, fromY, 7));

    plan();

    assertOpen(5, fromY, 7);
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  @Test
  void openingOnUntouchedGroundFellsItsTreeInTheFirstSolve() throws Exception {
    var tree = plantTree();
    fit(culvert(5, SURFACE, 7));

    plan();

    assertOpen(5, SURFACE, 7);
    assertFelled(tree);
    assertRollsBackToTheFirstGround();
  }

  /// A formation level with the ground has an opening in a cave under it. Its plants go, although
  /// vegetation under a fitted formation is otherwise left alone.
  @ParameterizedTest
  @CsvSource({"brown_mushroom, false", "brown_mushroom, true", "oak_log, false", "oak_log, true"})
  void openingClearsThePlantsBelowTheIntactSurface(String plant, boolean clearAll)
      throws Exception {
    if (clearAll) {
      world.clearAllVegetation();
    }
    var lower = new Position(5, 2, 5);
    var upper = new Position(5, 3, 5);
    put(lower, "minecraft:" + plant);
    put(upper, Ground.AIR);
    fit(Formation.builder().column(5, 5, SURFACE, 0).opening(5, 5, 2, 3));

    plan();

    assertEquals(Ground.AIR, at(lower));
    assertRollsBackToTheFirstGround();
  }

  /// A log that the site lists as natural ground is removed as ground, with no second removal.
  @Test
  void openingTakesAPlantThatTheSiteCountsAsGroundOnce() throws Exception {
    var buried = new Position(5, 2, 5);
    world.addNaturalBlock("minecraft:oak_log");
    put(buried, "minecraft:oak_log");
    fit(Formation.builder().column(5, 5, SURFACE, 0).opening(5, 5, 2, 3));

    plan();

    assertEquals(Ground.AIR, at(buried));
    assertRollsBackToTheFirstGround();
  }

  @Test
  void openingThatMovesByTwoColumnsRefillsTheFirstOne() throws Exception {
    plant();
    fit(embankment());
    plan();
    fit(culvert(4, SURFACE, 7));
    plan();
    assertOpen(4, SURFACE, 7);
    fit(culvert(6, SURFACE, 7));

    plan();

    assertOpen(6, SURFACE, 7);
    for (int y = SURFACE; y <= 7; y++) {
      assertTrue(isGround(new Position(4, y, 5)), "refilled at Y " + y);
    }
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  @Test
  void openingThatIsRemovedAgainIsFilled() throws Exception {
    plant();
    fit(embankment());
    plan();
    var built = ground();
    fit(culvert(5, SURFACE - 1, 7));
    plan();
    fit(embankment());

    plan();

    assertEquals(built, ground());
    assertRollsBackToTheFirstGround();
  }

  @Test
  void droppingTheDesignAfterItsOpeningGivesThePlantsBack() throws Exception {
    plant();
    var tree = new Position(4, 6, 4);
    put(tree, "minecraft:oak_log");
    fit(embankment());
    plan();
    fit(culvert(5, SURFACE - 1, 7));
    plan();
    world.fitNothing();

    plan();

    assertEquals(firstGround, ground());
    assertRollsBackToTheFirstGround();
  }

  /// The channel's bed at Y 3 is clay, under water at Y 4 and 5.
  @Test
  void openingGoesThroughAClayBedThatIsBeingRetired() throws Exception {
    var bed = new Position(5, 3, 5);
    world.fitBasin(CapturedWorld.BasinShape.CHANNEL, "minecraft:clay");
    plan();
    assertEquals("minecraft:clay", at(bed));
    assertEquals("minecraft:water", at(new Position(5, 4, 5)));
    fit(culvert(5, 3, 7));

    plan();

    assertOpen(5, 3, 7);
    assertRollsBackToTheFirstGround();
  }

  @ParameterizedTest
  @CsvSource({
    "minecraft:bricks, 5",
    "minecraft:oak_planks, 5",
    "minecraft:granite, 5",
    "minecraft:bricks, 7",
    "minecraft:oak_planks, 7"
  })
  void blockPutInATrackedCellSinceTheFillStopsTheOpening(String placed, int y) throws Exception {
    fit(embankment());
    plan();
    var cell = new Position(5, y, 5);
    put(cell, placed);
    fit(culvert(5, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertTrue(stop.reason().contains("captured " + placed), stop::reason);
    assertEquals(Ground.cell(5, y, 5), stop.box());
  }

  /// Builds the embankment, then claims a cell of the opening to come for a structure whose own
  /// natural block stands there.
  private Position claimACellOfTheOpening(Consumer<Formation.Builder> claim) throws Exception {
    var cell = new Position(5, SURFACE, 5);
    fit(embankment());
    plan();
    put(cell, "minecraft:granite");
    var pier = Formation.builder();
    claim.accept(pier);
    world.fitFormations(
        world.registerFormation("pier", culvert(5, SURFACE, 7)),
        world.registerFormation("abutment", pier));
    return cell;
  }

  @Test
  void openingKeepsTheSurveyedNameAtACellThatAStructureHolds() throws Exception {
    claimACellOfTheOpening(
        pier -> pier.hold(5, 5, SURFACE, SURFACE, originalState("minecraft:grass_block")));

    var solution = solve();

    world.acceptSolution(solution);
    var atClaim =
        world.lowerSolved().stream()
            .filter(Form.Removal.class::isInstance)
            .map(Form.Removal.class::cast)
            .filter(removal -> removal.box().equals(Ground.cell(5, SURFACE, 5)))
            .map(Form.Removal::blocks)
            .toList();
    assertEquals(List.of(List.of("minecraft:grass_block")), atClaim);
  }

  @Test
  void openingReplacesTheBlockInACellThatAStructureGivesBack() throws Exception {
    var cell =
        claimACellOfTheOpening(
            pier -> pier.giveBack(5, 5, SURFACE, SURFACE, originalState("minecraft:grass_block")));

    plan();

    assertEquals(Ground.AIR, at(cell));
  }

  @Test
  void keepOverAPlantInTheOpeningStopsTheSolve() throws Exception {
    plant();
    world.keep(Ground.cell(5, 6, 6));
    fit(culvert(5, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().contains("Keep area 1"), stop::reason);
    assertEquals(Ground.cell(5, 6, 6), stop.box());
  }

  @Test
  void protectionOverAPlantInTheOpeningStopsTheSolve() throws Exception {
    plant();
    world.protect(Ground.cell(5, 6, 6));
    fit(culvert(5, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().startsWith("Site protection"), stop::reason);
    assertEquals(Ground.cell(5, 6, 6), stop.box());
  }

  /// The keep holds one leaf of the crown, outside the opening.
  @Test
  void treeInTheOpeningThatCannotBeTakenWholeStopsTheSolve() throws Exception {
    plantTree();
    world.keep(Ground.cell(3, 7, 5));
    fit(culvert(5, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().contains("touch Keep areas"), stop::reason);
  }

  /// The planks of the house are built blocks, so its log is not taken alone.
  @Test
  void logOfAHouseBesideTheOpeningStopsTheSolve() throws Exception {
    put(new Position(4, 6, 5), "minecraft:oak_log");
    put(new Position(3, 6, 5), "minecraft:oak_planks");
    world.allowSlopes(5);
    fit(culvert(4, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().contains("built or unknown block"), stop::reason);
    assertEquals(Ground.cell(3, 6, 5), stop.box());
  }

  /// A birch outside the embankment supports the leaf that the oak in the opening owns, so the leaf
  /// stays when the oak is felled, and the opening cannot take it.
  @Test
  void leafThatANeighboringTreeSupportsStopsTheOpening() throws Exception {
    var leaf = new Position(5, 7, 6);
    put(new Position(5, 6, 6), "minecraft:oak_log");
    put(leaf, "minecraft:oak_leaves");
    put(new Position(5, 6, 7), "minecraft:birch_log");
    put(new Position(5, 7, 7), "minecraft:birch_log");
    world.allowSlopes(5);
    fit(culvert(5, SURFACE, 7));

    var stop = stop();

    assertTrue(stop.reason().contains("minecraft:oak_leaves"), stop::reason);
    assertEquals(Ground.cell(5, 7, 6), stop.box());
  }

  @Test
  void waterloggedPlantInAnOpeningStopsTheSolve() throws Exception {
    put(new Position(5, 3, 5), "minecraft:hanging_roots");
    put(new Position(6, 3, 5), "minecraft:water");
    fit(Formation.builder().column(5, 5, SURFACE, 0).opening(5, 5, 2, 3));

    var stop = stop();

    assertTrue(stop.reason().contains("holds minecraft:hanging_roots"), stop::reason);
    assertEquals(Ground.cell(5, 3, 5), stop.box());
  }

  @Test
  void plantBelowTheSurfaceBesideWaterStopsTheOpening() throws Exception {
    put(new Position(5, 3, 5), "minecraft:brown_mushroom");
    put(new Position(6, 3, 5), "minecraft:water");
    fit(Formation.builder().column(5, 5, SURFACE, 0).opening(5, 5, 2, 3));

    var stop = stop();

    assertTrue(stop.reason().contains("The opening touches water"), stop::reason);
    assertEquals(Ground.cell(5, 3, 5), stop.box());
  }
}
