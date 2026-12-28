package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// An earthwork under a building of its own design. The Engine names the block that stood in each
/// cell before the design built there, the earthwork surveys that block, and leaves the building
/// alone.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone.
final class KeptBuildingsTest {
  private static final String PLANKS = "minecraft:dark_oak_planks";
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final String GRASS = "minecraft:grass_block";
  private static final String STONE = "minecraft:stone";
  private static final String DIRT = "minecraft:dirt";
  private static final int TOP = CapturedWorld.GRASS_TOP;
  private static final String WHERE = "would change the ground where ";
  private static final String UNDER = "would change the ground under ";
  private static final String UNNAMED = "another element of this design";

  private final CapturedWorld world = new CapturedWorld();

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class,
        outcome,
        () -> outcome instanceof Stopped stopped ? stopped.stops().toString() : "");
  }

  private String stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size(), stopped.stops()::toString);
    return stopped.stops().getFirst().reason();
  }

  /// Solves, accepts and applies the plan, and returns the cells that the plan changed.
  private Map<Position, String> plan() throws Exception {
    world.acceptProposal(solved(world.solve()));
    return world.build();
  }

  private static byte[] bytes(ByteBuffer data) {
    var copy = new byte[data.remaining()];
    data.duplicate().get(copy);
    return copy;
  }

  /// A second solve gives the same bytes and saved ground, and its plan writes nothing.
  private void assertSettled() throws Exception {
    var first = solved(world.solve());
    world.acceptProposal(first);
    var second = solved(world.solve());
    assertArrayEquals(bytes(first.data()), bytes(second.data()));
    assertArrayEquals(
        bytes(first.storeFiles().getFirst().data()), bytes(second.storeFiles().getFirst().data()));
    world.acceptProposal(second);
    assertEquals(Map.of(), world.build());
  }

  /// A floor on the three by three cells around (5, 5) at `y`, a wall above its west side and a
  /// roof over all of it.
  private static List<Position> cabin(int y) {
    var cells = new ArrayList<Position>();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        cells.add(new Position(x, y, z));
        if (x == 4) {
          cells.add(new Position(x, y + 1, z));
        }
        cells.add(new Position(x, y + 2, z));
      }
    }
    return cells;
  }

  private void build(List<Position> cells) {
    cells.forEach(cell -> world.construct(cell, PLANKS));
  }

  @Test
  void asksNothingWhereTheSurveyFindsNothingToExplain() throws Exception {
    world.raisedPadAt(5);
    plan();
    assertSettled();

    assertEquals(List.of(), world.firstBlockQueries());
  }

  @Test
  void looksForNoBuildingInAKeepAreaOrOutsideTheAreas() {
    world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(10, 8, 10)));
    world.keep(new Box(new Position(8, 0, 8), new Position(10, 8, 10)));
    world.captureBlock(8, TOP + 1, 8, BRICKS);
    world.captureBlock(2, TOP + 5, 2, BRICKS);

    solved(world.solve());

    assertEquals(List.of(), world.firstBlockQueries());
  }

  /// A bee nest is part of its tree, so nobody is asked about it, whatever the solve says of it.
  @Test
  void looksForNoBuildingBehindABeeNest() {
    world.captureTreeWithNest();

    world.solve();

    assertEquals(List.of(), world.firstBlockQueries());
  }

  @Test
  void surveysABuildingAsTheBlocksThatStoodThereAndAsksOnlyForThem() throws Exception {
    plan();
    build(cabin(TOP + 1));

    assertEquals(Map.of(), plan());
    assertEquals(cabin(TOP + 1).size(), world.firstBlockQueries().getFirst().size());
    assertSettled();
  }

  @Test
  void stopsAtABlockThatNobodyOfTheDesignBuilt() throws Exception {
    plan();
    build(cabin(TOP + 1));
    world.captureBlock(8, TOP + 1, 8, BRICKS);

    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertTrue(
        stopped.stops().getFirst().reason().contains("built or unknown block in Area 1: " + BRICKS),
        stopped.stops()::toString);
    assertEquals(new Position(8, TOP + 1, 8), stopped.stops().getFirst().box().min());
  }

  @Test
  void stopsAtTheBuildingsBlockWhereTheEngineHasNoFirstBlock() {
    world.captureBlock(5, TOP + 1, 5, PLANKS);
    world.nameBuilder(new Position(5, TOP + 1, 5), "cabin");

    assertTrue(stop().contains("built or unknown block in Area 1: " + PLANKS));
  }

  @Test
  void stopsAtAFirstBlockThatSomebodyBuilt() {
    world.captureBlock(5, TOP + 1, 5, PLANKS);
    world.giveFirstBlock(new Position(5, TOP + 1, 5), BRICKS);

    assertTrue(stop().contains("built or unknown block in Area 1: " + BRICKS));
  }

  @Test
  void leavesABuildingsDataBlockAlone() throws Exception {
    plan();
    world.construct(new Position(5, TOP + 1, 5), "minecraft:chest");
    world.holdData(new Position(5, TOP + 1, 5));

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  /// The chest takes the place of the grass on the pad, which the earthwork writes again.
  @Test
  void leavesABuildingsDataBlockInPlaceOfThePadsTopBlock() throws Exception {
    world.raisedPadAt(5);
    plan();
    var chest = new Position(5, TOP + 2, 5);
    world.construct(chest, "minecraft:chest");
    world.holdData(chest);

    plan();
    assertSettled();
  }

  @Test
  void asksAboutLeavesOnTheFirstSurveyOfALevelPad() throws Exception {
    world.raisedPadAt(5, TOP);
    var leaf = new Position(5, TOP + 2, 5);
    world.captureBlock(leaf, "minecraft:oak_leaves");

    assertEquals(Map.of(), plan());
    assertSettled();
    assertEquals(List.of(List.of(leaf), List.of(leaf), List.of(leaf)), world.firstBlockQueries());
  }

  @Test
  void asksAboutALogOnTheFirstSurveyOfALevelPad() throws Exception {
    world.raisedPadAt(5, TOP);
    var post = new Position(5, TOP + 1, 5);
    world.captureBlock(post, "minecraft:oak_log");

    assertEquals(Map.of(), plan());
    assertSettled();
    assertEquals(List.of(List.of(post), List.of(post), List.of(post)), world.firstBlockQueries());
  }

  @Test
  void protectsAPostReachedByTheSlopeOutsideTheNewPad() throws Exception {
    world.raisedPadAt(5, TOP);
    plan();
    var post = new Position(5, TOP + 1, 5);
    world.construct(post, "minecraft:oak_log");
    world.raisedPadAt(6, TOP + 2);

    var reason = stop();

    assertTrue(reason.contains(WHERE + UNNAMED), reason);
    assertTrue(world.firstBlockQueries().getFirst().contains(post));
  }

  @Test
  void protectsALogOnALevelPadWithoutPriorWrites() throws Exception {
    world.raisedPadAt(5, TOP);
    plan();
    var post = new Position(5, TOP + 1, 5);
    world.construct(post, "minecraft:oak_log");

    assertEquals(Map.of(), plan());
    assertEquals(List.of(List.of(post)), world.firstBlockQueries());
    world.raisedPadAt(5, TOP + 1);
    assertTrue(stop().contains(WHERE + UNNAMED));
  }

  @Test
  void protectsAStoneFloorMatchingTheOriginalRockInACut() throws Exception {
    world.raisedPadAt(5, TOP - 2);
    var soil = new Position(5, TOP - 2, 5);
    var floor = new Position(5, TOP - 1, 5);
    world.captureBlock(floor, STONE);
    var cut = plan();
    assertEquals(GRASS, cut.get(soil));
    assertEquals(Ground.AIR, cut.get(floor));
    world.construct(floor, STONE);

    assertEquals(Map.of(soil, DIRT), plan());
    assertEquals(List.of(List.of(floor)), world.firstBlockQueries());
    assertSettled();
    world.raisedPadAt(5, TOP - 1);
    assertTrue(stop().contains(WHERE + UNNAMED));
    assertTrue(world.firstBlockQueries().getLast().contains(floor));
  }

  @Test
  void stopsBeforeOverwritingAnAmbiguousStoneInAnUnappliedCut() throws Exception {
    world.raisedPadAt(5, TOP - 2);
    world.captureBlock(5, TOP - 1, 5, STONE);
    world.acceptProposal(solved(world.solve()));

    world.acceptProposal(solved(world.solve()));
    assertEquals(List.of(), world.firstBlockQueries());
    world.raisedPadAt(5, TOP - 1);
    var reason = stop();

    assertTrue(reason.contains(STONE), reason);
    assertTrue(reason.contains("Move the block or put it into the design"), reason);
  }

  @Test
  void leavesUnreceiptedStoneInAnUnchangedAppliedCut() throws Exception {
    world.raisedPadAt(5, TOP - 2);
    var floor = new Position(5, TOP - 1, 5);
    world.captureBlock(floor, STONE);
    var cut = plan();
    assertEquals(GRASS, cut.get(new Position(5, TOP - 2, 5)));
    assertEquals(Ground.AIR, cut.get(floor));
    world.captureBlock(floor, STONE);

    assertEquals(Map.of(), plan());
    assertSettled();
    world.raisedPadAt(5, TOP - 1);
    assertTrue(stop().contains(STONE));
  }

  @Test
  void namesAnAmbiguousStoneAfterThePadMovesAway() throws Exception {
    world.raisedPadAt(5, TOP - 2);
    var floor = new Position(5, TOP - 1, 5);
    world.captureBlock(floor, STONE);
    assertEquals(Ground.AIR, plan().get(floor));
    world.captureBlock(floor, STONE);
    world.raisedPadAt(6, TOP - 2);

    var reason = stop();

    assertTrue(reason.contains(STONE), reason);
  }

  @Test
  void treatsItsOwnRestoredRockAsGroundInACut() throws Exception {
    world.raisedPadAt(5, TOP - 2);
    var floor = new Position(5, TOP - 1, 5);
    world.captureBlock(floor, STONE);
    plan();
    world.construct(floor, STONE);
    world.markOwn(floor);
    world.raisedPadAt(5, TOP - 1);

    solved(world.solve());
    assertTrue(world.firstBlockQueries().getFirst().contains(floor));
  }

  @Test
  void leavesAnUnrecordedStoneOutsideThePadAsGround() throws Exception {
    world.raisedPadAt(5, TOP);
    plan();
    world.captureBlock(2, TOP + 1, 2, STONE);

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  @Test
  void asksAboutStoneOnALevelPadWithoutPriorWrites() throws Exception {
    world.raisedPadAt(5, TOP);
    plan();
    var wall = new Position(5, TOP + 1, 5);
    world.construct(wall, STONE);

    assertEquals(Map.of(), plan());
    assertEquals(List.of(List.of(wall)), world.firstBlockQueries());
    assertSettled();
  }

  @Test
  void asksNothingAboutLeavesAlreadyInTheSavedColumn() throws Exception {
    world.raisedPadAt(5);
    world.captureBlock(5, TOP + 4, 5, "minecraft:oak_leaves");
    plan();

    assertSettled();
    assertEquals(List.of(), world.firstBlockQueries());
  }

  @Test
  void asksNothingAboutBlocksOutsideTheSurveyOrInAKeep() throws Exception {
    world.raisedPadAt(5);
    world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(10, 8, 10)));
    world.keep(new Box(new Position(8, 0, 8), new Position(10, 8, 10)));
    plan();
    world.construct(new Position(8, TOP + 1, 8), STONE);
    world.construct(new Position(5, TOP + 4, 5), STONE);

    world.solve();

    assertEquals(List.of(), world.firstBlockQueries());
  }

  @Test
  void treatsAnUnrecordedLogAsATree() throws Exception {
    world.raisedPadAt(5);
    plan();
    world.captureBlock(5, TOP + 3, 5, "minecraft:oak_log");

    var reason = stop();

    assertTrue(reason.contains("minecraft:oak_log) sits directly above"), reason);
  }

  @Test
  void asksOnlyAboutNewBlocksOverThePad() throws Exception {
    world.raisedPadAt(5);
    plan();
    var post = new Position(5, TOP + 3, 5);
    var leaf = new Position(5, TOP + 4, 5);
    var wall = new Position(5, TOP + 5, 5);
    world.construct(post, "minecraft:oak_log");
    world.construct(leaf, "minecraft:oak_leaves");
    world.construct(wall, "minecraft:calcite");

    assertEquals(Map.of(new Position(5, TOP + 2, 5), DIRT), plan());
    assertEquals(List.of(List.of(wall, leaf, post)), world.firstBlockQueries());
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:oak_log", "minecraft:stone", "minecraft:calcite"})
  void stopsRatherThanBuryABuilding(String block) throws Exception {
    world.raisedPadAt(5);
    plan();
    world.construct(new Position(5, TOP + 3, 5), block);
    world.raisedPadAt(5, TOP + 3);

    var reason = stop();

    assertTrue(reason.contains(WHERE + UNNAMED), reason);
  }

  @Test
  void doesNotMistakeItsOwnLaterFillForABuilding() throws Exception {
    world.raisedPadAt(5);
    plan();
    var later = new Position(5, TOP + 3, 5);
    world.construct(later, STONE);
    world.markOwn(later);

    var reason = stop();

    assertTrue(reason.contains("existing cave"), reason);
  }

  @Test
  void aStoneWithNoReceiptStillReadsAsGround() throws Exception {
    world.raisedPadAt(5);
    plan();
    world.captureBlock(5, TOP + 3, 5, STONE);

    var reason = stop();

    assertTrue(reason.contains("existing cave"), reason);
  }

  @Test
  void laysDirtOnlyUnderTheCabinAndRestoresGrassWhenItGoes() throws Exception {
    world.raisedPadAt(5);
    world.allowSlopes(1, 2);
    var fill = plan();
    var cabin = cabin(TOP + 3);
    build(cabin);

    var dirt = new HashMap<Position, String>();
    for (var cell : cabin) {
      var soil = new Position(cell.x(), cell.y() - 1, cell.z());
      if (GRASS.equals(fill.get(soil))) {
        dirt.put(soil, DIRT);
      }
    }
    assertEquals(5, dirt.size());
    assertEquals(dirt, plan());
    assertSettled();

    cabin.forEach(cell -> world.captureBlock(cell, Ground.AIR));
    dirt.replaceAll((cell, block) -> GRASS);
    assertEquals(dirt, plan());
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:grass_block", "minecraft:mycelium"})
  void aBuildingKeepsTheIntendedSurfaceEvenWhenOnlySomeOfItTurned(String surface) throws Exception {
    world.raisedPadAt(5);
    world.allowSlopes(1, 2);
    for (int x = 2; x <= 8; x++) {
      for (int z = 2; z <= 8; z++) {
        world.captureBlock(x, TOP, z, surface);
      }
    }
    var first = new Position(5, TOP + 2, 5);
    var second = new Position(6, TOP + 2, 5);
    var floor = List.of(new Position(5, TOP + 3, 5), new Position(6, TOP + 3, 5));
    var fill = plan();
    assertEquals(surface, fill.get(first));
    assertEquals(surface, fill.get(second));
    build(floor);
    world.captureBlock(first, DIRT);

    assertEquals(Map.of(second, DIRT), plan());
    assertSettled();
    floor.forEach(cell -> world.captureBlock(cell, Ground.AIR));
    assertEquals(Map.of(first, surface, second, surface), plan());
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone", "minecraft:oak_log", "minecraft:oak_leaves"})
  void aSingleBlockOfTheDesignCoversOnlyTheSoilRightBelowIt(String block) throws Exception {
    world.raisedPadAt(5);
    plan();
    world.construct(new Position(5, TOP + 3, 5), block);
    world.construct(new Position(6, TOP + 4, 5), PLANKS);

    assertEquals(Map.of(new Position(5, TOP + 2, 5), DIRT), plan());
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:grass", "minecraft:snow", "minecraft:air"})
  void openCoverOfTheDesignLeavesGrassAlone(String block) throws Exception {
    world.raisedPadAt(5);
    plan();
    world.construct(new Position(5, TOP + 3, 5), block);

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  /// The floor replaces the grass at the center. Only the four slope cells it touches need dirt.
  @Test
  void keepsAFloorInPlaceOfThePadsTopBlock() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(cabin(TOP + 2));
    build(List.of(new Position(5, TOP + 3, 5)));

    assertEquals(
        Map.of(
            new Position(4, TOP + 1, 5), DIRT,
            new Position(6, TOP + 1, 5), DIRT,
            new Position(5, TOP + 1, 4), DIRT,
            new Position(5, TOP + 1, 6), DIRT),
        plan());
    assertSettled();
  }

  /// Lowering the pad cuts the ground away from under the floor, and raising it fills the air under
  /// a corner that hangs over the pad's side.
  @ParameterizedTest
  @CsvSource({"5, 'X 5, Y 7, Z 5'", "9, 'X 4, Y 7, Z 4'"})
  void stopsRatherThanChangeTheGroundUnderABuilding(int level, String at) throws Exception {
    world.raisedPadAt(5);
    plan();
    build(cabin(TOP + 3));
    world.raisedPadAt(5, level);

    var reason = stop();

    assertTrue(reason.contains(UNDER + UNNAMED + ", at " + at + "."), reason);
  }

  @Test
  void namesTheElementThatStandsOnTheGround() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(cabin(TOP + 3));
    cabin(TOP + 3).forEach(cell -> world.nameBuilder(cell, "cabin"));
    world.removePads();

    var reason = stop();

    assertTrue(reason.contains(UNDER + "cabin, at X 5, Y 7, Z 5."), reason);
  }

  /// The saved files are older than the world: this earthwork's own later plan wrote the cell. The
  /// same block of an element without a name is a building.
  @Test
  void stopsAtABlockOfItsOwnLaterPlan() throws Exception {
    world.raisedPadAt(5);
    plan();
    var later = new Position(5, TOP + 2, 5);
    world.construct(later, STONE);
    solved(world.solve());

    world.markOwn(later);

    var reason = stop();
    assertTrue(reason.contains("changed since the Saved solution was accepted"), reason);
  }

  /// Somebody broke a block of the pad before the floor went there. History reads that cell as the
  /// earthwork left it.
  @Test
  void keepsAFloorWhoseCellWasEmptyBeforeIt() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(List.of(new Position(5, TOP + 2, 5)));
    world.giveFirstBlock(new Position(5, TOP + 2, 5), Ground.AIR);

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  /// A fitted road comes to hold a block that the earthwork filled, and a lamp stands on it. The
  /// brick under that column is below the fitted surface.
  @Test
  void takesACellThatAStructureHoldsAsFooting() throws Exception {
    world.allowSlopes(1);
    world.fitRoadOnly(Formation.builder().column(5, 5, TOP + 2, 3));
    plan();
    var stone = CapturedWorld.originalState(STONE);
    world.fitRoadOnly(
        Formation.builder().column(5, 5, TOP + 2, 3).hold(5, 5, TOP + 2, TOP + 2, stone));
    world.captureBlock(5, TOP + 2, 5, STONE);
    world.captureBlock(5, TOP - 2, 5, BRICKS);
    var lamp = new Position(5, TOP + 3, 5);
    world.construct(lamp, PLANKS);

    plan();
    assertEquals(List.of(List.of(lamp)), world.firstBlockQueries());
  }

  /// A cut takes a plant away, the game grows it again under a floor, and both leave the cell open.
  @Test
  void takesAPlantThatGrewBackAsTheOpenCellThatTheEarthworkLeft() throws Exception {
    var grass = new Position(5, TOP + 1, 5);
    world.captureBlock(grass, "minecraft:short_grass");
    world.raisedPadAt(5, TOP - 1);
    assertEquals(Ground.AIR, plan().get(grass));
    build(List.of(new Position(5, TOP + 2, 5)));
    world.captureBlock(grass, "minecraft:short_grass");

    assertEquals(Map.of(grass, Ground.AIR), plan());
  }

  /// A plant of the design holds no dirt under it, so the earthwork lays its grass again.
  @Test
  void laysItsGrassAgainUnderABuildingsPlant() throws Exception {
    world.raisedPadAt(5, TOP - 1);
    plan();
    world.construct(new Position(5, TOP, 5), "minecraft:poppy");
    world.captureBlock(5, TOP - 1, 5, DIRT);

    assertEquals(Map.of(new Position(5, TOP - 1, 5), GRASS), plan());
  }

  @Test
  void aPlayersLeavesLeaveGrassAloneUntilTheGameTurnsIt() throws Exception {
    world.raisedPadAt(5);
    plan();
    var soil = new Position(5, TOP + 2, 5);
    world.captureBlock(5, TOP + 3, 5, "minecraft:oak_leaves");

    assertEquals(Map.of(), plan());
    world.captureBlock(soil, DIRT);
    assertEquals(Map.of(), plan());
    world.captureBlock(5, TOP + 3, 5, Ground.AIR);
    assertEquals(Map.of(soil, GRASS), plan());
  }

  /// The game turns the grass under a floor to dirt, which the earthwork keeps.
  @Test
  void keepsTheDirtUnderABuildingsFloor() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(List.of(new Position(5, TOP + 3, 5)));
    var soil = new Position(5, TOP + 2, 5);
    world.captureBlock(soil, DIRT);

    assertEquals(Map.of(), plan());
    assertSettled();
    world.captureBlock(5, TOP + 3, 5, Ground.AIR);
    assertEquals(Map.of(soil, GRASS), plan());
  }

  /// A pad cut into the plain, with the cabin standing in the cut. The Engine may give air as the
  /// first block there, and the earthwork's own history still holds the grass from before the cut.
  @Test
  void keepsTheGroundFromBeforeACutUnderABuilding() throws Exception {
    world.raisedPadAt(5, TOP - 1);
    assertEquals(Ground.AIR, plan().get(new Position(5, TOP, 5)));
    world.construct(new Position(5, TOP, 5), PLANKS);
    world.giveFirstBlock(new Position(5, TOP, 5), Ground.AIR);
    world.captureBlock(5, TOP - 1, 5, DIRT);

    assertEquals(Map.of(), plan());
    assertSettled();

    world.removePads();
    var reason = stop();
    assertTrue(reason.contains(WHERE + UNNAMED + " stands"), reason);

    world.captureBlock(5, TOP, 5, Ground.AIR);
    assertEquals(GRASS, plan().get(new Position(5, TOP, 5)));
  }
}
