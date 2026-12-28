package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// An earthwork under a building of its own design. The Engine names the block that stood in each
/// cell before the design built there, the earthwork surveys that block, and leaves the building
/// alone.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone.
final class KeptBuildingsTest {
  private static final String PLANKS = "minecraft:dark_oak_planks";
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final String GRASS = "minecraft:grass_block";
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

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  @Test
  void keepsBuildingAndPadOnASecondSolve() throws Exception {
    world.raisedPadAt(5);
    assertFalse(plan().isEmpty());
    build(cabin(TOP + 3));

    assertEquals(Map.of(), plan());
    assertSettled();
  }

  /// The floor takes the place of the grass that the earthwork laid on its pad.
  @Test
  void keepsAFloorInPlaceOfThePadsTopBlock() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(cabin(TOP + 2));

    assertEquals(Map.of(), plan());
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

  /// The game turns the grass under a floor to dirt, which the earthwork keeps.
  @Test
  void keepsTheDirtUnderABuildingsFloor() throws Exception {
    world.raisedPadAt(5);
    plan();
    build(cabin(TOP + 3));
    world.captureBlock(5, TOP + 2, 5, DIRT);

    assertEquals(Map.of(), plan());
    assertSettled();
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
