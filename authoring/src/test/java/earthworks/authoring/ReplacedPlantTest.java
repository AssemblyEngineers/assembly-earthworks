package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// An earthwork fills over plants, plans that, and is then moved down. The survey still sees each
/// plant in the saved ground, while its cell holds the earthwork's own block.
final class ReplacedPlantTest {
  private static final Position PLANT = new Position(5, 6, 5);
  private static final Position ABOVE = new Position(5, 7, 5);
  private static final int FILL = 8;
  private static final int CUT = 3;

  private final CapturedWorld world = new CapturedWorld();

  /// The plain's top is at Y 5, so a pad at Y 8 fills over a plant and one at Y 3 cuts below it.
  private Solution solve(int level) {
    world.raisedPadAt(5, level);
    var outcome = world.solve();
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Stop stop(int level) {
    world.raisedPadAt(5, level);
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  /// Accepts a solve and applies its plan, returning what each changed cell held before.
  private Map<Position, String> plan(Solution solution) throws Exception {
    var changes = world.apply(solution);
    var before = new HashMap<Position, String>();
    changes.forEach((cell, block) -> {
      before.put(cell, world.block(cell.x(), cell.y(), cell.z()));
      world.captureBlock(cell, block);
    });
    world.acceptProposal(solution);
    return before;
  }

  private void rollBack(Map<Position, String> before) {
    before.forEach(world::captureBlock);
  }

  private String at(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
  }

  @ParameterizedTest
  @ValueSource(strings = {"grass", "fern", "poppy", "oak_sapling", "dead_bush", "snow"})
  void cutRemovesTheFillWhereASingleBlockPlantStood(String plant) throws Exception {
    world.captureBlock(PLANT, "minecraft:" + plant);
    plan(solve(FILL));

    plan(solve(CUT));

    assertEquals(Ground.AIR, at(PLANT));
    assertEquals(Ground.AIR, at(ABOVE));
  }

  @Test
  void cutRemovesTheFillFromBothCellsOfATallPlant() throws Exception {
    world.captureBlock(PLANT, "minecraft:tall_grass");
    world.captureBlock(ABOVE, "minecraft:tall_grass");
    plan(solve(FILL));

    plan(solve(CUT));

    assertEquals(Ground.AIR, at(PLANT));
    assertEquals(Ground.AIR, at(ABOVE));
  }

  @Test
  void lowerFillRemovesItsBlockFromTheUpperCellOfATallPlant() throws Exception {
    world.captureBlock(PLANT, "minecraft:tall_grass");
    world.captureBlock(ABOVE, "minecraft:tall_grass");
    plan(solve(FILL));

    plan(solve(6));

    assertEquals("minecraft:grass_block", at(PLANT));
    assertEquals(Ground.AIR, at(ABOVE));
  }

  @ParameterizedTest
  @ValueSource(ints = {CUT, 6})
  void movingDownRemovesTheFillFromTheCellsOfATree(int level) throws Exception {
    var crown = new Position(5, 8, 5);
    world.captureBlock(PLANT, "minecraft:oak_log");
    world.captureBlock(ABOVE, "minecraft:oak_log");
    world.captureBlock(crown, "minecraft:oak_leaves");
    plan(solve(FILL));

    plan(solve(level));

    assertEquals(Ground.AIR, at(ABOVE));
    assertEquals(Ground.AIR, at(crown));
  }

  /// A formation's opening removes ground by the same rule, so it takes the block that a cut left.
  @Test
  void openingTakesGroundThatTheEarthworkRewrote() throws Exception {
    world.allowSlopes(1);
    world.fitFormations(world.registerFormation("pier", Formation.builder().column(5, 5, 2, 3)));
    var cut = plan(assertInstanceOf(Solution.class, world.solve()));
    var rewritten = new Position(5, 1, 5);
    assertEquals("minecraft:dirt", at(rewritten));
    world.fitFormations(
        world.registerFormation(
            "pier", Formation.builder().column(5, 5, 4, 3).opening(5, 5, 1, 2)));

    var opened = plan(assertInstanceOf(Solution.class, world.solve()));

    assertEquals(Ground.AIR, at(rewritten));
    rollBack(opened);
    rollBack(cut);
    assertEquals("minecraft:stone", at(rewritten));
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone_bricks", "minecraft:granite", "minecraft:water"})
  void blockPutInTheCellSinceTheFillStopsTheCutAndIsNamed(String placed) throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(FILL));
    world.captureBlock(PLANT, placed);

    var stop = stop(CUT);

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertTrue(stop.reason().contains("captured " + placed), stop::reason);
    assertEquals(Ground.cell(5, 6, 5), stop.box());
  }

  @Test
  void rollingBackBothPlansGivesThePlantBack() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    var filled = plan(solve(FILL));
    var cut = plan(solve(CUT));

    rollBack(cut);
    rollBack(filled);

    assertEquals("minecraft:grass", at(PLANT));
    for (var cell : filled.keySet()) {
      var intact = cell.equals(PLANT) ? "minecraft:grass" : CapturedWorld.intactBlock(cell.y());
      assertEquals(intact, at(cell), cell::toString);
    }
  }

  /// The saved original stays the plant, so a pad moved back to the ground restores it.
  @Test
  void movingBackToTheGroundAfterTheCutRestoresThePlant() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(FILL));
    plan(solve(CUT));

    plan(solve(CapturedWorld.GRASS_TOP));

    assertEquals("minecraft:grass", at(PLANT));
  }

  @Test
  void cutStaysSolvableBeforeAndAfterItsPlan() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(FILL));
    var cut = solve(CUT);
    world.acceptProposal(cut);
    var accepted = solve(CUT);
    assertArrayEquals(bytes(cut), bytes(accepted));

    plan(accepted);

    world.apply(solve(CUT)).forEach((cell, block) -> assertEquals(at(cell), block, cell::toString));
  }

  @Test
  void fillingAgainOverTheCutAndCuttingOnceMoreStaysSolvable() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(FILL));
    plan(solve(CUT));
    plan(solve(FILL));
    assertEquals("minecraft:stone", at(PLANT));

    plan(solve(CUT));

    assertEquals(Ground.AIR, at(PLANT));
  }

  /// A structure that holds the cell wins it in the plan, so the cut takes nothing from it there.
  @Test
  void cutKeepsTheSurveyedNameAtACellThatAStructureHolds() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(FILL));
    var claim = Formation.builder().hold(5, 5, 6, 6, originalState("minecraft:dirt"));
    world.fitFormations(world.registerFormation("pier", claim));

    var cut = solve(CUT);

    world.acceptSolution(cut);
    var atPlant =
        world.lowerSolved().stream()
            .filter(Form.Removal.class::isInstance)
            .map(Form.Removal.class::cast)
            .filter(removal -> removal.box().equals(Ground.cell(5, 6, 5)))
            .map(Form.Removal::blocks)
            .toList();
    assertEquals(List.of(List.of("minecraft:grass")), atPlant);
  }

  @Test
  void cutRemovesAFillOfTheSitesOwnNaturalBlock() throws Exception {
    var soil = "minecraft:sea_lantern";
    world.addNaturalBlock(soil);
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        world.captureBlock(x, 5, z, soil);
      }
    }
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(6));
    assertEquals(soil, at(PLANT));

    plan(solve(CUT));

    assertEquals(Ground.AIR, at(PLANT));
  }

  /// A block that stood while its cell was given back is in the history, and is still not a fill.
  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone_bricks", "minecraft:oak_log"})
  void structureBlockSeenWhileItsCellWasGivenBackStopsTheSolveWithoutItsClaim(String block)
      throws Exception {
    world.allowSlopes(1);
    world.captureBlock(PLANT, block);
    var holding = ClaimedCellsTest.platform(3).hold(5, 5, 6, 6, originalState("minecraft:grass"));
    var givingBack =
        ClaimedCellsTest.platform(3).giveBack(5, 5, 6, 6, originalState("minecraft:grass"));
    fit(holding);
    planAroundThePier(block);
    fit(givingBack);
    world.acceptProposal(assertInstanceOf(Solution.class, world.solve()));
    fit(holding);
    planAroundThePier(block);
    fit(ClaimedCellsTest.platform(3));

    assertStopsAtThePierBlock(block);
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone_bricks", "minecraft:oak_log"})
  void blockRebuiltInACellAfterItWasGivenBackStopsTheSolve(String block) throws Exception {
    world.allowSlopes(1);
    world.captureBlock(PLANT, block);
    fit(ClaimedCellsTest.platform(3).giveBack(5, 5, 6, 6, originalState("minecraft:grass")));
    plan(assertInstanceOf(Solution.class, world.solve()));
    assertEquals(Ground.AIR, at(PLANT));
    fit(ClaimedCellsTest.platform(3));
    world.captureBlock(PLANT, block);

    assertStopsAtThePierBlock(block);
  }

  private void fit(Formation.Builder formation) throws Exception {
    world.fitFormations(world.registerFormation("pier", formation));
  }

  /// A plan leaves a structure's block where the structure holds the cell.
  private void planAroundThePier(String block) throws Exception {
    plan(assertInstanceOf(Solution.class, world.solve()));
    world.captureBlock(PLANT, block);
  }

  private void assertStopsAtThePierBlock(String block) throws Exception {
    var stop = assertInstanceOf(Stopped.class, world.solve()).stops().getFirst();
    // The reason names the block's properties too, such as a log's axis.
    assertTrue(
        stop.reason().startsWith("The planned change cannot replace " + block), stop::reason);
    assertEquals(Ground.cell(5, 6, 5), stop.box());
  }

  /// A removal over air takes nothing, so it keeps the name the survey gave it.
  @Test
  void cutOverAPlantGivesTheSameBytesAfterItsPlan() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    var first = solve(CUT);
    plan(first);

    var again = solve(CUT);

    assertArrayEquals(bytes(first), bytes(again));
  }

  /// A basin's own source stands where a plant did, on a column one block below the plain. No fill
  /// writes a fluid, so a site that lists water as natural ground keeps the source guard too.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void cutRemovesItsOwnWaterWhereAPlantStoodThroughTheExactSourceGuard(boolean waterIsNatural)
      throws Exception {
    var planted = new Position(5, 5, 5);
    for (int x = 4; x <= 5; x++) {
      for (int z = 4; z <= 7; z++) {
        world.captureBlock(x, 4, z, "minecraft:grass_block");
        world.captureBlock(x, 5, z, "minecraft:grass");
      }
    }
    world.fitBasin(CapturedWorld.BasinShape.CHANNEL);
    var warm = new EarthworkSolver((x, y, z) -> WaterBodies.Climate.STABLE);
    var basin = assertInstanceOf(Solution.class, world.solve(warm));
    var filled = world.apply(basin);
    filled.forEach((cell, block) -> {
      if (block.equals("minecraft:water")) {
        world.captureState(cell, WaterBodies.SOURCE);
      } else {
        world.captureBlock(cell, block);
      }
    });
    world.acceptProposal(basin);
    assertEquals("minecraft:water", at(planted));
    world.fitNothing();
    if (waterIsNatural) {
      world.addNaturalBlock("minecraft:water");
    }

    var cut = solve(2);

    // One record removes the planted cell and another guards it on the exact source.
    assertEquals(2, records(cut, planted));
    assertEquals(Ground.AIR, world.apply(cut).get(planted));
  }

  @Test
  void fillingOverACutWhereAPlantStoodStaysSolvable() throws Exception {
    world.captureBlock(PLANT, "minecraft:grass");
    plan(solve(CUT));

    plan(solve(FILL));

    assertEquals("minecraft:stone", at(PLANT));
  }

  /// Counts the exact cell records of a solved payload that name this cell, in wire order x, z, y.
  private static int records(Solution solution, Position cell) {
    var record =
        ByteBuffer.allocate(3 * Integer.BYTES)
            .putInt((int) cell.x())
            .putInt((int) cell.z())
            .putInt((int) cell.y())
            .flip();
    var payload = ByteBuffer.wrap(bytes(solution));
    int found = 0;
    for (int at = 0; at + record.limit() <= payload.limit(); at++) {
      if (payload.slice(at, record.limit()).equals(record)) {
        found++;
      }
    }
    return found;
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }
}
