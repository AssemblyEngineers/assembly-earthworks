package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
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
    put(GRASS, "minecraft:grass");
    world.captureState(TALL_GRASS, half("tall_grass", "lower"));
    world.captureState(TALL_GRASS_TOP, half("tall_grass", "upper"));
    put(POPPY, "minecraft:poppy");
  }

  private static BlockState half(String plant, String half) {
    return new BlockState("minecraft:" + plant, Map.of("half", half));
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

  /// A formation level with the ground, with one opening in the column at (5, 5) under it.
  private static Formation.Builder undercroft(int fromY, int toY) {
    return Formation.builder().column(5, 5, SURFACE, 0).opening(5, 5, fromY, toY);
  }

  /// Stands the blocks in the column at (5, 5), the first at `base`, and returns their cells.
  private List<Position> stack(int base, List<BlockState> blocks) {
    var cells = new ArrayList<Position>();
    for (var block : blocks) {
      var cell = new Position(5, base + cells.size(), 5);
      world.captureState(cell, block);
      cells.add(cell);
    }
    return cells;
  }

  /// The plant's cells are named from the bottom, and the opening holds only some of them.
  @ParameterizedTest
  @CsvSource({
    "tall_grass:lower tall_grass:upper, 1, 2, 3",
    "tall_grass:lower tall_grass:upper, 2, 1, 2",
    "large_fern:lower large_fern:upper, 1, 2, 3",
    "sunflower:lower sunflower:upper, 1, 2, 3",
    "small_dripleaf:lower small_dripleaf:upper, 2, 1, 2",
    "big_dripleaf_stem big_dripleaf_stem big_dripleaf, 1, 0, 1",
    "big_dripleaf_stem big_dripleaf_stem big_dripleaf, 0, 2, 3",
    "sugar_cane sugar_cane sugar_cane, 1, 0, 1",
    "sugar_cane sugar_cane sugar_cane, 0, 2, 3",
    "bamboo bamboo bamboo, 1, 0, 1",
    "cactus cactus cactus, 0, 2, 3",
    "cave_vines cave_vines_plant cave_vines_plant, 1, 0, 1"
  })
  void openingTakesAPlantWhole(String plant, int base, int fromY, int toY) throws Exception {
    var blocks = new ArrayList<BlockState>();
    for (var part : plant.split(" ")) {
      var named = part.split(":");
      blocks.add(
          named.length == 2 ? half(named[0], named[1]) : originalState("minecraft:" + named[0]));
    }
    var cells = stack(base, blocks);
    fit(undercroft(fromY, toY));

    plan();

    cells.forEach(cell -> assertEquals(Ground.AIR, at(cell), cell::toString));
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  /// A plant of another kind that stands on the one in the opening is not part of it.
  @Test
  void openingLeavesThePlantThatOnlyStandsOnAnother() throws Exception {
    var cells =
        stack(1, List.of(originalState("minecraft:sugar_cane"), originalState("minecraft:poppy")));
    fit(undercroft(0, 1));

    plan();

    assertEquals("minecraft:poppy", at(cells.getLast()));
  }

  /// Tall grass at Y 1 and 2 under an opening that holds only its upper half.
  private Position tallGrassUnderAnOpening() throws Exception {
    var cells = stack(1, List.of(half("tall_grass", "lower"), half("tall_grass", "upper")));
    fit(undercroft(2, 3));
    return cells.getFirst();
  }

  private static void assertNamesThePlant(Stop stop, Position cell, String reason) {
    assertTrue(
        stop.reason().startsWith("The opening takes minecraft:tall_grass whole"), stop::reason);
    assertTrue(stop.reason().contains(reason), stop::reason);
    assertEquals(new Box(cell, cell), stop.box());
  }

  @Test
  void keepOverTheOtherHalfStopsTheOpening() throws Exception {
    var lower = tallGrassUnderAnOpening();
    world.keep(new Box(lower, lower));

    assertNamesThePlant(stop(), lower, "Keep area 1");
  }

  @Test
  void protectionOverTheOtherHalfStopsTheOpening() throws Exception {
    var lower = tallGrassUnderAnOpening();
    world.protect(new Box(lower, lower));

    assertNamesThePlant(stop(), lower, "Site protection");
  }

  @Test
  void otherHalfBelowTheAreaStopsTheOpening() throws Exception {
    var lower = tallGrassUnderAnOpening();
    world.limitAreaTo(new Box(new Position(0, 2, 0), new Position(10, 12, 10)));

    assertNamesThePlant(stop(), lower, "below Area 1");
  }

  /// A claim stops the opening where it can still strand a half: where that half stands now, or
  /// where the claim says that the structure found it, and so will put it back.
  @ParameterizedTest
  @CsvSource({"true, true", "false, true", "true, false"})
  void claimOnTheOtherHalfStopsTheOpening(boolean claimsThePlant, boolean standing)
      throws Exception {
    var cells = stack(1, List.of(half("tall_grass", "lower"), half("tall_grass", "upper")));
    if (!standing) {
      world.captureState(cells.getFirst(), originalState("minecraft:stone_bricks"));
    }
    world.setDefaultState(half("tall_grass", "lower"));
    var original = claimsThePlant ? half("tall_grass", "lower") : originalState(Ground.AIR);
    var pier = Formation.builder().hold(5, 5, 1, 1, original);
    world.fitFormations(
        world.registerFormation("pier", undercroft(2, 3)),
        world.registerFormation("abutment", pier));

    assertNamesThePlant(stop(), cells.getFirst(), "A structure claims this cell.");
  }

  /// Someone has stood the plant again where the opening cleared it, and a structure then claims a
  /// half with the air that it found there before.
  @Test
  void claimOnAHalfThatStandsAgainStopsTheOpening() throws Exception {
    var tallGrass = List.of(half("tall_grass", "lower"), half("tall_grass", "upper"));
    var cells = stack(1, tallGrass);
    fit(undercroft(2, 3));
    plan();
    stack(1, tallGrass);
    var pier = Formation.builder().hold(5, 5, 1, 1, originalState(Ground.AIR));
    world.fitFormations(
        world.registerFormation("pier", undercroft(2, 3)),
        world.registerFormation("abutment", pier));

    assertNamesThePlant(stop(), cells.getFirst(), "A structure claims this cell.");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void waterloggedOtherHalfStopsTheOpening(boolean waterBeside) throws Exception {
    var waterlogged = Map.of("half", "lower", "waterlogged", Boolean.toString(!waterBeside));
    var cells =
        stack(
            1,
            List.of(
                new BlockState("minecraft:small_dripleaf", waterlogged),
                half("small_dripleaf", "upper")));
    if (waterBeside) {
      put(new Position(6, 1, 5), "minecraft:water");
    }
    fit(undercroft(2, 3));

    var stop = stop();

    assertTrue(stop.reason().contains("It holds or touches water."), stop::reason);
    assertEquals(new Box(cells.getFirst(), cells.getFirst()), stop.box());
  }

  /// The first plan records stone at Y 0 and 1, and tall grass stands at Y 1 and 2 by the second.
  @Test
  void otherHalfWhereTheSavedGroundHoldsAnotherBlockStopsTheOpening() throws Exception {
    fit(undercroft(0, 1));
    plan();
    var cells = stack(1, List.of(half("tall_grass", "lower"), half("tall_grass", "upper")));
    fit(undercroft(2, 3));

    assertNamesThePlant(stop(), cells.getFirst(), "The Saved ground holds another block here.");
  }

  /// The half outside the opening is beside water, and the opening's own cells are not.
  @Test
  void otherHalfBelowTheSurfaceBesideWaterStopsTheOpening() throws Exception {
    var lower = tallGrassUnderAnOpening();
    put(new Position(6, 1, 5), "minecraft:water");

    var stop = stop();

    assertTrue(stop.reason().contains("The opening touches water"), stop::reason);
    assertEquals(new Box(lower, lower), stop.box());
  }

  /// The embankment has filled both halves, and the opening holds only the lower one.
  @Test
  void openingUnderTheUpperHalfOfAPlantInTheFillLeavesTheFillAboveIt() throws Exception {
    plant();
    fit(embankment());
    plan();
    fit(culvert(5, SURFACE, 6));

    plan();

    assertOpen(5, SURFACE, 6);
    assertTrue(isGround(TALL_GRASS_TOP), () -> at(TALL_GRASS_TOP));
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  /// The half outside the opening stays removed while the opening stands, and comes back with it.
  @Test
  void droppingTheDesignGivesBackTheHalfOutsideTheOpening() throws Exception {
    tallGrassUnderAnOpening();
    plan();
    plan();
    world.fitNothing();

    plan();

    assertEquals(firstGround, ground());
    assertRollsBackToTheFirstGround();
  }

  private void assertAir(List<Position> cells) {
    cells.forEach(cell -> assertEquals(Ground.AIR, at(cell), cell::toString));
  }

  /// Clears the plant in `cells` with an opening, then has a structure claim the cell at Y `brick`
  /// with the air it found there, build in it, give it back and go.
  private void assertAStructureBringsNothingBack(
      List<Position> cells, int fromY, int toY, int brick) throws Exception {
    fit(undercroft(fromY, toY));
    plan();
    assertAir(cells);
    var road = world.registerFormation("road", undercroft(fromY, toY));
    var air = originalState(Ground.AIR);
    var built = new Position(5, brick, 5);

    var holding = Formation.builder().hold(5, 5, brick, brick, air);
    world.fitFormations(road, world.registerFormation("pier", holding));
    plan();
    assertAir(cells);
    world.captureState(built, originalState("minecraft:stone_bricks"));
    plan();
    assertEquals("minecraft:stone_bricks", at(built));
    assertAir(cells.stream().filter(cell -> !cell.equals(built)).toList());

    var givingBack = Formation.builder().giveBack(5, 5, brick, brick, air);
    world.fitFormations(road, world.registerFormation("pier", givingBack));
    plan();
    assertAir(cells);
    world.fitFormations(road);
    plan();
    assertAir(cells);
    assertSettled();
    assertRollsBackToTheFirstGround();
  }

  /// Tall grass at Y 1 and 2. The opening holds the lower half from Y 0 or the upper from Y 2, and
  /// the brick goes into that half's cell or into the other one.
  @ParameterizedTest
  @CsvSource({"0, 1, 1", "2, 3, 2", "0, 1, 2", "2, 3, 1"})
  void structureWhereAnOpeningClearedTallGrassBringsNoHalfBack(int fromY, int toY, int brick)
      throws Exception {
    var cells = stack(1, List.of(half("tall_grass", "lower"), half("tall_grass", "upper")));

    assertAStructureBringsNothingBack(cells, fromY, toY, brick);
  }

  /// The brick is between the opening and the far end of the plant, or at that end.
  @ParameterizedTest
  @CsvSource({
    "sugar_cane sugar_cane sugar_cane, 1, 0, 1, 2",
    "big_dripleaf_stem big_dripleaf_stem big_dripleaf, 0, 2, 3, 1",
    "cave_vines cave_vines_plant cave_vines_plant, 1, 0, 1, 3"
  })
  void structureBesideAnOpeningThatClearedAColumnPlantBringsNoneOfItBack(
      String plant, int base, int fromY, int toY, int brick) throws Exception {
    var blocks =
        Arrays.stream(plant.split(" ")).map(name -> originalState("minecraft:" + name)).toList();

    assertAStructureBringsNothingBack(stack(base, blocks), fromY, toY, brick);
  }

  /// The embankment has filled both halves before the culvert opens the lower one's cell, and a
  /// structure holds the upper one's cell for its slab, which may be built already.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void structureInTheFillWhereAHalfStoodDoesNotStopTheOpening(boolean built) throws Exception {
    plant();
    fit(embankment());
    plan();
    var fill = world.state(TALL_GRASS_TOP);
    var slab =
        new BlockState(
            "minecraft:stone_brick_slab", Map.of("type", "bottom", "waterlogged", "true"));
    if (built) {
      world.captureState(TALL_GRASS_TOP, slab);
    }
    var pier = Formation.builder().hold(5, 5, 7, 7, fill);
    world.fitFormations(
        world.registerFormation("road", culvert(5, SURFACE, 6)),
        world.registerFormation("pier", pier));

    plan();

    assertOpen(5, SURFACE, 6);
    assertEquals(built ? slab : fill, world.state(TALL_GRASS_TOP));
  }

  /// One leaf and a vine of the tree are in the opening with the trunk.
  @Test
  void openingTakesTheLeafAndTheVineOfAFelledTreeInIt() throws Exception {
    var tree = plantTree();
    var vine = new Position(5, 7, 4);
    put(vine, "minecraft:vine");
    fit(culvert(5, SURFACE, 7));

    plan();

    assertOpen(5, SURFACE, 7);
    assertFelled(tree);
    assertEquals(Ground.AIR, at(vine));
    assertRollsBackToTheFirstGround();
  }

  /// The sides are steep enough that the water beside the embankment is not filled.
  @Test
  void plantAboveTheSurfaceBesideWaterDoesNotStopTheOpening() throws Exception {
    world.allowSlopes(5);
    world.allowShoreChange();
    var mushroom = new Position(4, SURFACE + 1, 5);
    put(mushroom, "minecraft:brown_mushroom");
    put(new Position(3, SURFACE + 1, 5), "minecraft:water");
    fit(culvert(4, SURFACE, 7));

    plan();

    assertEquals(Ground.AIR, at(mushroom));
  }

  @Test
  void airBelowTheSurfaceBesideWaterDoesNotStopTheOpening() throws Exception {
    put(new Position(5, 3, 5), Ground.AIR);
    put(new Position(6, 3, 5), "minecraft:water");
    fit(undercroft(2, 3));

    solve();
  }
}
