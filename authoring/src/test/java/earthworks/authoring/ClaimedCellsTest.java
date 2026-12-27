package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Solves an earthwork around the cells that a fitted structure claims.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A road platform of
/// nine columns around (5, 5) has its top at Y 7, two blocks of fill, or at Y 3, a two-block cut.
final class ClaimedCellsTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState DIRT = originalState("minecraft:dirt");
  private static final BlockState GRASS = originalState("minecraft:grass_block");
  private static final BlockState STONE = originalState("minecraft:stone");
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final Position FILLED = new Position(5, 6, 5);
  static final int NO_PLATFORM = 0;

  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void allowSteepSides() {
    world.allowSlopes(1);
  }

  /// A road platform of nine columns around (5, 5), or nothing for [#NO_PLATFORM].
  static Formation.Builder platform(int top) {
    var formation = Formation.builder();
    for (int x = 4; top != NO_PLATFORM && x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, 3);
      }
    }
    return formation;
  }

  /// A pier at (5, 5) from the dirt up through the clearance above a platform at Y 7.
  private static Formation.Builder withPier(Formation.Builder formation) {
    return formation.hold(5, 5, 4, 4, DIRT).hold(5, 5, 5, 5, GRASS).hold(5, 5, 6, 9, AIR);
  }

  private void buildPier() {
    for (int y = 4; y <= 9; y++) {
      world.captureBlock(5, y, 5, BRICKS);
    }
  }

  private void fit(Formation.Builder formation) throws IOException {
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static Stop stop(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  private static int version(Solution solution) {
    return bytes(solution)[4];
  }

  /// The guard list of the one form that writes this cell, if any form does.
  private Optional<List<String>> over(Solution solution, Position cell) throws Exception {
    world.acceptSolution(solution);
    var found =
        world.lowerSolved().stream()
            .filter(form -> contains(box(form), cell))
            .map(form ->
                form instanceof Form.GuardedSolid solid
                    ? solid.over()
                    : ((Form.Removal) form).blocks())
            .toList();
    world.clearAcceptedSolution();
    assertTrue(found.size() <= 1, () -> "several forms write " + cell);
    return found.stream().findFirst();
  }

  private static Box box(Form form) {
    return form instanceof Form.GuardedSolid solid ? solid.box() : ((Form.Removal) form).box();
  }

  private static boolean contains(Box box, Position cell) {
    return Ground.contains(box, cell.x(), cell.y(), cell.z());
  }

  private static byte[] storedBytes(Solution solution) {
    var data = solution.storeFiles().getFirst().data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  private static IntactGround savedGround(Solution solution) {
    var store = solution.storeFiles().getFirst().data();
    return IntactGround.decode(store, solution.data(), 0, 12);
  }

  private static BlockState savedOriginal(Solution solution, Position cell) {
    var column = savedGround(solution).columns.get(Ground.key((int) cell.x(), (int) cell.z()));
    assertTrue(column.writes().containsKey((int) cell.y()), () -> cell + " is not tracked");
    return column.original((int) cell.y());
  }

  private static boolean tracked(Solution solution, Position cell) {
    var column = savedGround(solution).columns.get(Ground.key((int) cell.x(), (int) cell.z()));
    return column != null && column.writes().containsKey((int) cell.y());
  }

  /// Plants on the plain for the earthwork to copy onto the ground it shapes.
  private void growPlantsAroundThePlatform() {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        if (Math.max(Math.abs(x - 5), Math.abs(z - 5)) > 2) {
          world.captureBlock(x, 6, z, "minecraft:grass");
        }
      }
    }
    world.replantMatching();
  }

  /// A structure that stands leaves the earthwork's answer as it was before it was built.
  @Nested
  class Built {
    @Test
    void solvingAgainGivesTheSameBytes() throws Exception {
      fit(withPier(platform(7)));
      var before = solved(world.solve());

      buildPier();
      var after = solved(world.solve());

      assertArrayEquals(bytes(before), bytes(after));
      assertEquals(Optional.empty(), over(after, FILLED).filter(list -> list.contains(BRICKS)));
    }

    @Test
    void solvingAgainOverItsOwnAppliedGroundGivesTheSameBytes() throws Exception {
      fit(withPier(platform(7)));
      var first = solved(world.solve());
      world.apply(first).forEach(world::captureBlock);
      world.acceptProposal(first);

      buildPier();
      var again = solved(world.solve());

      assertArrayEquals(bytes(first), bytes(again));
    }

    @Test
    void naturalBlocksOfTheStructureAreNotReadAsGround() throws Exception {
      fit(withPier(platform(7)));
      var before = solved(world.solve());

      for (int y = 6; y <= 9; y++) {
        world.captureBlock(5, y, 5, "minecraft:stone");
      }
      var after = solved(world.solve());

      assertArrayEquals(bytes(before), bytes(after));
    }

    @Test
    void liningInsideAnOpeningDoesNotStopTheClearing() throws Exception {
      var formation =
          platform(7).opening(5, 5, 4, 5).hold(5, 5, 4, 4, DIRT).hold(5, 5, 5, 5, GRASS);
      fit(formation);
      var before = solved(world.solve());

      world.captureBlock(5, 4, 5, BRICKS);
      world.captureBlock(5, 5, 5, BRICKS);
      var after = solved(world.solve());

      assertArrayEquals(bytes(before), bytes(after));
    }

    @Test
    void cutThroughAHeldCellNeedsNoGuard() throws Exception {
      fit(platform(3).hold(5, 5, 4, 4, DIRT));
      world.captureBlock(5, 4, 5, BRICKS);

      var solution = solved(world.solve());

      assertFalse(over(solution, new Position(5, 4, 5)).orElseThrow().contains(BRICKS));
    }
  }

  /// A block that stands in a cell the structure gives back is replaced in the same plan.
  @Nested
  class GivingBack {
    @Test
    void fillCarriesAGuardForTheStandingBlock() throws Exception {
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));
      world.captureBlock(FILLED, BRICKS);

      var solution = solved(world.solve());

      assertEquals(8, version(solution));
      assertEquals(Optional.of(List.of(BRICKS)), over(solution, FILLED));
      assertEquals("minecraft:dirt", world.apply(solution).get(FILLED));
    }

    @Test
    void cutCarriesAGuardForTheStandingBlock() throws Exception {
      fit(platform(3).giveBack(5, 5, 4, 4, DIRT));
      world.captureBlock(5, 4, 5, BRICKS);

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(BRICKS)), over(solution, new Position(5, 4, 5)));
    }

    @Test
    void cutThroughAStandingLogCarriesItsGuard() throws Exception {
      fit(platform(3).giveBack(5, 5, 4, 4, DIRT));
      world.captureBlock(5, 4, 5, "minecraft:oak_log");

      var solution = solved(world.solve());

      // A structure's timber is not a planting of this earthwork, so it needs no saved planting.
      assertEquals(8, version(solution));
      assertEquals(
          Optional.of(List.of("minecraft:oak_log")), over(solution, new Position(5, 4, 5)));
    }

    @Test
    void treeBlocksGivenBackInACutGiveTheSameAnswerOnEverySolve() throws Exception {
      var log = new Position(5, 4, 5);
      var leaves = new Position(4, 4, 5);
      fit(platform(3).giveBack(5, 5, 4, 4, DIRT).giveBack(4, 5, 4, 4, DIRT));
      world.captureBlock(log, "minecraft:oak_log");
      world.captureBlock(leaves, "minecraft:oak_leaves");

      var first = solved(world.solve());
      world.acceptProposal(first);
      var second = solved(world.solve());
      world.acceptProposal(second);
      var third = solved(world.solve());

      for (var again : List.of(second, third)) {
        assertArrayEquals(bytes(first), bytes(again));
        assertArrayEquals(storedBytes(first), storedBytes(again));
      }
      assertEquals(8, version(third));
      assertEquals(Optional.of(List.of("minecraft:oak_log")), over(third, log));
      assertEquals(Optional.of(List.of("minecraft:oak_leaves")), over(third, leaves));
    }

    @Test
    void cutOverACellGivenBackGuardsTheAirThere() throws Exception {
      var cell = new Position(5, 4, 5);
      fit(platform(3).giveBack(5, 5, 4, 4, DIRT));
      world.captureBlock(cell, Ground.AIR);

      var solution = solved(world.solve());

      assertEquals(8, version(solution));
      assertEquals(Optional.of(List.of(Ground.AIR)), over(solution, cell));
    }

    @Test
    void clearOfACellGivenBackGuardsTheAirThere() throws Exception {
      // The structure cleared a plant, and the earthwork now cuts the ground below it.
      fit(platform(3).giveBack(5, 5, 6, 6, originalState("minecraft:grass")));

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(Ground.AIR)), over(solution, FILLED));
      assertEquals(Ground.AIR, world.apply(solution).get(FILLED));
    }

    @Test
    void openingClearOfACellGivenBackGuardsTheAirThere() throws Exception {
      var cell = new Position(5, 4, 5);
      fit(platform(7).opening(5, 5, 4, 5).giveBack(5, 5, 4, 4, DIRT));
      world.captureBlock(cell, Ground.AIR);

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(Ground.AIR)), over(solution, cell));
    }

    @Test
    void fillOverACellGivenBackGuardsTheAirThere() throws Exception {
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(Ground.AIR)), over(solution, FILLED));
      assertEquals("minecraft:dirt", world.apply(solution).get(FILLED));
    }

    @Test
    void fillThatAlreadyStandsInACellGivenBackIsStillGuarded() throws Exception {
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));
      world.captureBlock(FILLED, "minecraft:dirt");

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of("minecraft:dirt")), over(solution, FILLED));
    }

    @Test
    void plantingInACellGivenBackGuardsTheAirThere() throws Exception {
      // The earthwork plants on the side of its fill, west of the platform.
      var planted = new Position(3, 7, 5);
      growPlantsAroundThePlatform();
      fit(platform(7).giveBack(3, 5, 7, 7, AIR));

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(Ground.AIR)), over(solution, planted));
      assertEquals("minecraft:grass", world.apply(solution).get(planted));
    }

    @Test
    void plantingThatConsumesACutInACellGivenBackTakesTheOnlyGuard() throws Exception {
      // The earthwork cuts the side west of the platform and plants on the new surface.
      var planted = new Position(3, 5, 5);
      growPlantsAroundThePlatform();
      fit(platform(3).giveBack(3, 5, 5, 5, GRASS));
      world.captureBlock(planted, BRICKS);

      var solution = solved(world.solve());

      assertEquals(Optional.of(List.of(BRICKS)), over(solution, planted));
      assertEquals("minecraft:grass", world.apply(solution).get(planted));
    }

    @Test
    void cellGivenBackWithTheSavedOriginalIsLeftToTheStructuresRestoration() throws Exception {
      // Filled together with the structure, then retired while it stands, then the structure leaves
      // behind a Keep box, where the earthwork may not write.
      var held = List.of(FILLED, new Position(5, 7, 5));
      fit(platform(7).hold(5, 5, 6, 7, AIR));
      var built = solved(world.solve());
      world.apply(built).forEach(world::captureBlock);
      held.forEach(cell -> world.captureBlock(cell, BRICKS));
      world.acceptProposal(built);
      fit(Formation.builder().hold(5, 5, 6, 7, AIR));
      world.keep(new Box(FILLED, new Position(5, 12, 5)));
      var retired = solved(world.solve());
      world.apply(retired).forEach(world::captureBlock);
      world.acceptProposal(retired);

      fit(Formation.builder().giveBack(5, 5, 6, 7, AIR));
      var left = solved(world.solve());

      assertEquals(Optional.empty(), over(left, FILLED));
      assertFalse(tracked(left, FILLED));
      world.acceptProposal(left);
      assertArrayEquals(bytes(left), bytes(solved(world.solve())));
    }

    @Test
    void cellThatTheEarthworkLeavesAloneTakesNoWrite() throws Exception {
      var above = new Position(5, 9, 5);
      fit(platform(7).giveBack(5, 5, 9, 9, AIR));
      world.captureBlock(above, BRICKS);

      var solution = solved(world.solve());

      assertEquals(Optional.empty(), over(solution, above));
    }

    @Test
    void retiredFillUnderTheStructureIsRestoredOverIt() throws Exception {
      world.fitRoadOnly(platform(7));
      var filled = solved(world.solve());
      world.acceptProposal(filled);
      fit(Formation.builder().giveBack(5, 5, 6, 6, DIRT));
      world.captureBlock(FILLED, BRICKS);

      var retired = solved(world.solve());

      assertEquals(Optional.of(List.of(BRICKS)), over(retired, FILLED));
      assertEquals(Ground.AIR, world.apply(retired).get(FILLED));
    }

    @Test
    void retiredFillThatAlreadyShowsItsOriginalStillOutranksTheStructure() throws Exception {
      world.fitRoadOnly(platform(7));
      world.acceptProposal(solved(world.solve()));
      fit(Formation.builder().giveBack(5, 5, 6, 6, DIRT));

      var retired = solved(world.solve());
      world.acceptProposal(retired);
      var again = solved(world.solve());

      assertArrayEquals(bytes(retired), bytes(again));
      assertEquals(Optional.of(List.of(Ground.AIR)), over(again, FILLED));
    }

    @Test
    void retiredCutUnderTheStructuresStoneOutranksItsRestoration() throws Exception {
      // The cut to Y 2 removes the stone at Y 3, and the structure then builds with stone there.
      var wall = new Position(5, 3, 5);
      world.fitRoadOnly(platform(2));
      var cut = solved(world.solve());
      world.apply(cut).forEach(world::captureBlock);
      world.acceptProposal(cut);
      world.captureBlock(wall, "minecraft:stone");
      fit(Formation.builder().giveBack(5, 5, 3, 3, AIR));

      var retired = solved(world.solve());
      world.acceptProposal(retired);
      var again = solved(world.solve());

      assertArrayEquals(bytes(retired), bytes(again));
      assertEquals("minecraft:stone", world.apply(again).get(wall));
    }

    @Test
    void cellGivenBackIsRestoredWhenItsFitIsRemovedBeforeThePlan() throws Exception {
      var cell = new Position(5, 4, 5);
      fit(platform(3).giveBack(5, 5, 4, 4, DIRT));
      world.captureBlock(cell, BRICKS);
      world.acceptProposal(solved(world.solve()));
      world.fitNothing();

      var removed = solved(world.solve());

      assertEquals(Optional.of(List.of(BRICKS)), over(removed, cell));
      assertEquals("minecraft:dirt", world.apply(removed).get(cell));
    }

    @Test
    void flowingWaterInACellGivenBackStops() throws Exception {
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));
      world.captureState(FILLED, new BlockState("minecraft:water", Map.of("level", "1")));

      var stop = stop(world.solve());

      assertEquals(
          "The planned change cannot replace minecraft:water {level=1} with minecraft:dirt.",
          stop.reason());
    }

    @Test
    void flowingWaterInARetiredCellGivenBackStops() throws Exception {
      world.fitRoadOnly(platform(7));
      world.acceptProposal(solved(world.solve()));
      fit(Formation.builder().giveBack(5, 5, 6, 6, DIRT));
      world.captureState(FILLED, new BlockState("minecraft:water", Map.of("level", "3")));

      var stop = stop(world.solve());

      assertEquals(
          "The planned change cannot replace minecraft:water {level=3} with minecraft:air.",
          stop.reason());
      assertEquals(Ground.cell(5, 6, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("solved"))), stop.subject());
    }

    @Test
    void waterSourceInARetiredCellGivenBackIsRestored() throws Exception {
      world.fitRoadOnly(platform(7));
      world.acceptProposal(solved(world.solve()));
      fit(Formation.builder().giveBack(5, 5, 6, 6, DIRT));
      world.captureState(FILLED, WaterBodies.SOURCE);

      var retired = solved(world.solve());

      assertEquals(Optional.of(List.of("minecraft:water")), over(retired, FILLED));
    }

    @Test
    void waterSourceInACellGivenBackNeedsNoNewerSolution() throws Exception {
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));
      world.captureState(FILLED, WaterBodies.SOURCE);

      var solution = solved(world.solve());

      assertEquals(6, version(solution));
      assertEquals(Optional.of(List.of("minecraft:water")), over(solution, FILLED));
    }
  }

  /// A cell that a structure has let go and left empty, while its history still owes a block there.
  @Nested
  class Owed {
    private static final BlockState LEAVES =
        new BlockState(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "true", "waterlogged", "false"));
    private static final String LEAF_BLOCK = "minecraft:oak_leaves";

    @BeforeEach
    void registerLeaves() {
      world.setDefaultState(LEAVES);
    }

    /// Leaves, a plant and snow, which a survey would otherwise read in three different ways.
    @ParameterizedTest
    @ValueSource(strings = {LEAF_BLOCK, "minecraft:grass", "minecraft:snow"})
    void plannedAndSavedAsACellGivenBackAsAir(String block) throws Exception {
      var saved = block.equals(LEAF_BLOCK) ? LEAVES : originalState(block);
      world.captureBlock(FILLED, BRICKS);
      fit(platform(7).giveBack(5, 5, 6, 6, AIR));
      var givenBack = solved(world.solve());

      fit(platform(7).owe(5, 5, 6, 6, saved));
      var owed = solved(world.solve());

      assertArrayEquals(bytes(givenBack), bytes(owed));
      assertEquals(AIR, savedOriginal(givenBack, FILLED));
      assertEquals(AIR, savedOriginal(owed, FILLED));
    }

    /// The fill over `plant` is in the saved ground, and a structure holds the cell under it.
    private Solution solvedOverAHeldCell(Formation.Holding holding, BlockState above)
        throws Exception {
      var claims = Formation.builder().hold(5, 5, 5, 5, DIRT);
      if (holding == Formation.Holding.OWED) {
        claims.owe(5, 5, 6, 6, above);
      } else {
        claims.giveBack(5, 5, 6, 6, AIR);
      }
      fit(claims);
      return solved(world.solve());
    }

    /// An owed plant is not there, so it is no cover of the structure's ground.
    @Test
    void owedPlantOverAHeldCellCountsAsAir() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.captureBlock(FILLED, Ground.AIR);
      var givenBack = solvedOverAHeldCell(Formation.Holding.GIVING_BACK, AIR);

      var owed = solvedOverAHeldCell(Formation.Holding.OWED, originalState("minecraft:grass"));

      assertArrayEquals(bytes(givenBack), bytes(owed));
      assertArrayEquals(storedBytes(givenBack), storedBytes(owed));
    }

    /// The upper half of a plant could not stand over the held lower one. Where it is owed, its
    /// cell is empty and no structure is about to fill it, so no write empties it.
    @Test
    void owedHalfOfAPlantOverItsHeldHalfTakesNoWrite() throws Exception {
      var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
      var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
      var top = new Position(5, 7, 5);
      world.setDefaultState(lower);
      world.captureState(FILLED, lower);
      world.captureState(top, upper);
      fit(platform(8));
      var filled = solved(world.solve());
      assertEquals(upper, savedOriginal(filled, top));
      world.apply(filled).forEach(world::captureBlock);
      world.captureState(FILLED, DIRT);
      world.captureState(top, AIR);
      world.acceptProposal(filled);
      fit(Formation.builder().hold(5, 5, 6, 6, lower).owe(5, 5, 7, 7, upper));

      var retired = solved(world.solve());

      assertEquals(Optional.empty(), over(retired, top));
    }

    /// The structure's block has yet to go, so the Engine is asked what its going strands.
    @Test
    void cellThatTheEarthworkLeavesAloneCountsAsEmptiedForSupport() throws Exception {
      fit(platform(3).owe(5, 5, 9, 9, LEAVES));
      world.captureBlock(5, 9, 5, BRICKS);

      solved(world.solve());

      assertTrue(world.lastSupportQuery().removed().contains(new Position(5, 9, 5)));
    }

    /// A cell that the earthwork does not survey is never in its history. The plant half is what
    /// the structure keeps for it, and no block that the plan puts.
    @Test
    void owedHalfOfAPlantThatTheEarthworkNeverSurveysIsEmptiedForSupport() throws Exception {
      var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
      world.setDefaultState(lower);
      fit(platform(3).owe(9, 9, 9, 9, lower));
      world.captureBlock(9, 9, 9, BRICKS);

      solved(world.solve());

      var at = new Position(9, 9, 9);
      assertTrue(world.lastSupportQuery().removed().contains(at));
      assertFalse(world.lastSupportQuery().replaced().containsKey(at));
    }

    /// The earthwork fills the owed cell, so the plant is what it saves there and gives back once
    /// both it and the structure let go.
    @Test
    void fillOverAnOwedHalfOfAPlantGivesThePlantBack() throws Exception {
      var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
      var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
      var top = new Position(5, 7, 5);
      world.setDefaultState(lower);
      world.captureBlock(FILLED, Ground.AIR);
      world.captureBlock(top, BRICKS);
      fit(platform(7).owe(5, 5, 6, 6, lower).hold(5, 5, 7, 7, upper));

      var filled = solved(world.solve());

      assertEquals(lower, savedOriginal(filled, FILLED));
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.captureBlock(top, Ground.AIR);
      world.fitNothing();
      var removed = solved(world.solve());
      assertEquals("minecraft:tall_grass", world.apply(removed).get(FILLED));
    }

    /// Somebody's ground stands where the lower half was, and no structure claims that cell any
    /// more. The upper half could not be put back alone, so the earthwork saves air for it and
    /// keeps the ground as it found it.
    @Test
    void halfOfAPlantWithoutItsOtherHalfIsSavedAsAir() throws Exception {
      var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
      var below = new Position(5, 5, 5);
      world.setDefaultState(upper);
      world.captureBlock(below, "minecraft:dirt");
      world.captureBlock(FILLED, BRICKS);
      fit(platform(8).hold(5, 5, 6, 6, upper));

      var filled = solved(world.solve());

      assertEquals(AIR, savedOriginal(filled, FILLED));
      // The held block bears on this ground, so the earthwork lays nothing here.
      assertFalse(tracked(filled, below));
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.captureBlock(FILLED, Ground.AIR);
      world.fitNothing();
      var removed = world.apply(solved(world.solve()));
      assertEquals(Ground.AIR, removed.getOrDefault(FILLED, Ground.AIR));
      assertEquals("minecraft:dirt", removed.getOrDefault(below, world.block(5, 5, 5)));
    }

    /// The same half once more in the other cell is no whole plant.
    @Test
    void halfOfAPlantOverTheSameHalfIsSavedAsAir() throws Exception {
      var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
      var below = new Position(5, 5, 5);
      world.setDefaultState(upper);
      world.captureState(below, upper);
      world.captureBlock(FILLED, BRICKS);
      fit(platform(8).hold(5, 5, 6, 6, upper));

      var filled = solved(world.solve());

      assertEquals(AIR, savedOriginal(filled, FILLED));
    }

    /// A tall plant under the top of the site has no other half to ask about.
    @Test
    void halfWhoseOtherHalfIsPastTheSiteKeepsItsOriginal() throws Exception {
      var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
      var at = new Position(5, 12, 5);
      world.setDefaultState(lower);
      world.captureBlock(at, BRICKS);
      fit(Formation.builder().column(5, 5, 6, 6).hold(5, 5, 12, 12, lower));

      var cut = solved(world.solve());

      assertEquals(lower, savedOriginal(cut, at));
    }

    /// Only a command leaves half a plant standing alone. It is what the earthwork found there, so
    /// it is saved as it is, and stays saved when a later solve sees ground in its place.
    @Test
    void halfThatStandsInItsCellIsSavedAndKept() throws Exception {
      var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
      world.setDefaultState(upper);
      world.captureBlock(new Position(5, 5, 5), "minecraft:dirt");
      world.captureState(FILLED, upper);
      fit(platform(8));
      var filled = solved(world.solve());
      assertEquals(upper, savedOriginal(filled, FILLED));
      var applied = world.apply(filled);
      applied.forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.captureState(FILLED, originalState(applied.get(FILLED)));

      var again = solved(world.solve());

      assertEquals(upper, savedOriginal(again, FILLED));
    }

    private static final BlockState LOWER_GRASS =
        new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    private static final BlockState UPPER_GRASS =
        new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    private static final Position TOP = new Position(5, 7, 5);

    /// Fells an oak beside the column whose leaf hangs over it, so that the saved ground holds the
    /// column with air where the plant grows later.
    private void recordTheColumnBeforeThePlantGrows() throws Exception {
      for (int y = 6; y <= 8; y++) {
        world.captureBlock(3, y, 5, "minecraft:oak_log");
      }
      world.captureBlock(4, 8, 5, "minecraft:oak_leaves");
      world.captureBlock(5, 8, 5, "minecraft:oak_leaves");
      fit(Formation.builder().column(3, 5, 5, 3));
      var felled = solved(world.solve());
      assertFalse(tracked(felled, FILLED));
      assertFalse(tracked(felled, TOP));
      world.apply(felled).forEach(world::captureBlock);
      world.acceptProposal(felled);
    }

    /// The structure's blocks stand where a plant of two blocks did.
    private void standOverAPlant() {
      world.setDefaultState(LOWER_GRASS);
      world.captureState(FILLED, originalState(BRICKS));
      world.captureState(TOP, originalState(BRICKS));
    }

    /// The plant was whole, whichever structure claims which half of it.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void plantThatGrewInASavedColumnIsSavedWhole(boolean isClaimedByTwo) throws Exception {
      recordTheColumnBeforeThePlantGrows();
      standOverAPlant();
      var lower = platform(6).hold(5, 5, 6, 6, LOWER_GRASS);
      if (isClaimedByTwo) {
        var other = Formation.builder().hold(5, 5, 7, 7, UPPER_GRASS);
        world.fitFormations(
            world.registerFormation("pier", lower), world.registerFormation("deck", other));
      } else {
        fit(lower.hold(5, 5, 7, 7, UPPER_GRASS));
      }

      var filled = solved(world.solve());

      assertEquals(LOWER_GRASS, savedOriginal(filled, FILLED));
      assertEquals(UPPER_GRASS, savedOriginal(filled, TOP));
    }

    /// What grew on ground that the earthwork put there is no part of the first ground, halves
    /// claimed or not.
    @Test
    void plantThatGrewOnTheEarthworksGroundIsSavedAsAir() throws Exception {
      var lower = new Position(5, 7, 5);
      var upper = new Position(5, 8, 5);
      fit(Formation.builder().column(5, 5, 6, 0));
      var raised = solved(world.solve());
      var applied = world.apply(raised);
      applied.forEach(world::captureBlock);
      world.acceptProposal(raised);
      assertEquals("minecraft:grass_block", applied.get(FILLED));
      world.setDefaultState(LOWER_GRASS);
      world.captureState(lower, originalState(BRICKS));
      world.captureState(upper, originalState(BRICKS));
      fit(platform(7).hold(5, 5, 7, 7, LOWER_GRASS).hold(5, 5, 8, 8, UPPER_GRASS));

      var taken = solved(world.solve());

      assertEquals(AIR, savedOriginal(taken, lower));
      assertEquals(AIR, savedOriginal(taken, upper));
    }

    @Test
    void fillDoesNotGiveTheOwedBlockBackWhenTheEarthworkLetsGo() throws Exception {
      fit(platform(7).owe(5, 5, 6, 6, LEAVES));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.fitNothing();

      var removed = solved(world.solve());

      assertEquals(Ground.AIR, world.apply(removed).get(FILLED));
    }

    /// The structure's record waits under the first fill, so the second earthwork gets no claim.
    @Test
    void cellThatASecondEarthworkFillsIsLeftEmptyOnceBothLetGo() throws Exception {
      fit(platform(7).owe(5, 5, 6, 6, LEAVES));
      var first = solved(world.solve());
      var firstFill = world.apply(first);
      firstFill.forEach(world::captureBlock);
      world.acceptProposal(first);
      var second = new CapturedWorld();
      second.allowSlopes(1);
      second.setDefaultState(LEAVES);
      firstFill.forEach(second::captureBlock);
      second.fitFormations(second.registerFormation("pier", platform(8)));
      var raised = solved(second.solve());
      second.apply(raised).forEach(second::captureBlock);
      second.acceptProposal(raised);

      second.fitNothing();
      var lowered = solved(second.solve());
      var back = second.apply(lowered);
      back.forEach(world::captureBlock);
      world.fitNothing();
      var removed = solved(world.solve());

      assertEquals("minecraft:dirt", world.block(5, 6, 5));
      assertEquals(Ground.AIR, world.apply(removed).get(FILLED));
    }

    /// A claim that names the original of a record would release it, and the fill would stay.
    @Test
    void recordThatHoldsTheOwedBlockAlreadyIsRestoredAndKept() throws Exception {
      var plant = originalState("minecraft:grass");
      world.captureBlock(5, 6, 5, plant.block());
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      fit(Formation.builder().owe(5, 5, 6, 6, plant));

      var retired = solved(world.solve());

      assertEquals(plant.block(), world.apply(retired).get(FILLED));
      assertEquals(plant, savedOriginal(retired, FILLED));
    }

    @Test
    void recordOfItsOwnKeepsTheOriginalItHas() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      fit(Formation.builder().owe(5, 5, 6, 6, LEAVES));

      var retired = solved(world.solve());

      assertEquals(Ground.AIR, world.apply(retired).get(FILLED));
      assertEquals(AIR, savedOriginal(retired, FILLED));
    }

    /// A leaf that decays without a log, unlike the persistent one of the cases above.
    private static final BlockState DECAYING =
        new BlockState(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "false", "waterlogged", "false"));

    /// The first solve has the claim and a later one its own saved ground, and both find air, also
    /// where a log beside the cell would hold the leaf.
    @ParameterizedTest
    @ValueSource(
        strings = {LEAF_BLOCK, "minecraft:vine", "minecraft:grass", "minecraft:snow", "decaying"})
    void solvingAgainOverTheFillAgreesWithTheFirstSolve(String block) throws Exception {
      var owed =
          block.equals("decaying")
              ? DECAYING
              : block.equals(LEAF_BLOCK) ? LEAVES : originalState(block);
      world.captureBlock(6, 6, 5, "minecraft:oak_log");
      fit(Formation.builder().column(5, 5, 7, 3).owe(5, 5, 6, 6, owed));
      var first = solved(world.solve());
      world.apply(first).forEach(world::captureBlock);
      world.acceptProposal(first);

      var again = solved(world.solve());

      assertEquals(AIR, savedOriginal(first, FILLED));
      assertEquals(AIR, savedOriginal(again, FILLED));
      assertEquals("minecraft:dirt", world.apply(again).getOrDefault(FILLED, world.block(5, 6, 5)));
      world.acceptProposal(again);
      world.fitNothing();
      assertEquals(Ground.AIR, world.apply(solved(world.solve())).get(FILLED));
    }

    /// The earthwork's fill stands in the cell while the structure gives its block back.
    private void fillOver(BlockState original) throws Exception {
      if (original.block().endsWith("_leaves") || original.block().equals("minecraft:vine")) {
        world.captureBlock(6, 6, 5, "minecraft:oak_log");
      }
      world.captureState(FILLED, original);
      fit(platform(7));
      var filled = solved(world.solve());
      assertEquals(original, savedOriginal(filled, FILLED));
      world.apply(filled).forEach(world::captureBlock);
      world.captureState(FILLED, DIRT);
      world.acceptProposal(filled);
      fit(Formation.builder().giveBack(5, 5, 6, 6, original));
    }

    private BlockState named(String block) {
      return switch (block) {
        case LEAF_BLOCK -> LEAVES;
        case "decaying" -> DECAYING;
        default -> originalState(block);
      };
    }

    /// The structure's plan puts the block back. Until the capture shows it, the structure may come
    /// to owe it, and then this element has to restore it, such as where the give-back was solved
    /// and withdrawn.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "decaying",
          "minecraft:vine",
          "minecraft:glow_lichen",
          "minecraft:snow",
          "minecraft:grass"
        })
    void recordOfABlockThatMayBeOwedOutlivesTheGiveBack(String block) throws Exception {
      var original = named(block);
      fillOver(original);

      var givenBack = solved(world.solve());

      assertFalse(world.apply(givenBack).containsKey(FILLED));
      assertEquals(original, savedOriginal(givenBack, FILLED));
      // The Engine is asked about the structure's restoration, as if the record were gone.
      assertEquals(original, world.lastSupportQuery().replaced().get(FILLED));
      world.acceptProposal(givenBack);
      fit(Formation.builder().owe(5, 5, 6, 6, original));
      assertEquals(original.block(), world.apply(solved(world.solve())).get(FILLED));
    }

    @Test
    void recordThatOutlivedAGiveBackGoesOnceTheCaptureShowsItsBlock() throws Exception {
      fillOver(DECAYING);
      var givenBack = solved(world.solve());
      world.acceptProposal(givenBack);
      world.captureState(FILLED, DECAYING);

      assertFalse(tracked(solved(world.solve()), FILLED));
    }

    /// The structure has seen its block come back and claims nothing, while the game has given the
    /// leaf another distance, or somebody has put another block there.
    @ParameterizedTest
    @ValueSource(strings = {"minecraft:oak_leaves", "minecraft:stone"})
    void recordThatOutlivedAGiveBackGoesOnceNoStructureClaimsTheCell(String found)
        throws Exception {
      fillOver(DECAYING);
      world.acceptProposal(solved(world.solve()));
      world.fitNothing();
      world.captureState(
          FILLED,
          new BlockState(
              found,
              found.endsWith("_leaves")
                  ? Map.of("distance", "3", "persistent", "false", "waterlogged", "false")
                  : Map.of()));

      var solution = solved(world.solve());

      assertFalse(world.apply(solution).containsKey(FILLED));
      assertFalse(tracked(solution, FILLED));
    }

    /// A block that is never owed needs no memory.
    @ParameterizedTest
    @ValueSource(strings = {LEAF_BLOCK, "minecraft:oak_log"})
    void recordOfAnotherBlockGoesWithTheGiveBack(String block) throws Exception {
      fillOver(named(block));

      assertFalse(tracked(solved(world.solve()), FILLED));
    }

    /// What a solve plans at the cell and around it, apart from the digests of the fitted files.
    private List<Object> answer(Solution solution) throws Exception {
      var saved =
          tracked(solution, FILLED)
              ? Optional.of(savedOriginal(solution, FILLED))
              : Optional.empty();
      return List.of(world.apply(solution), over(solution, FILLED), saved);
    }

    private void assertCountsInEitherOrder(Formation.Holding holding) throws Exception {
      world.captureBlock(FILLED, BRICKS);
      var other = Formation.builder();
      var both = platform(7);
      if (holding == Formation.Holding.HELD) {
        other.hold(5, 5, 6, 6, DIRT);
        both.hold(5, 5, 6, 6, DIRT);
      } else {
        other.giveBack(5, 5, 6, 6, DIRT);
        both.giveBack(5, 5, 6, 6, DIRT);
      }
      fit(both);
      var alone = answer(solved(world.solve()));
      var owing = world.registerFormation("owing", platform(7).owe(5, 5, 6, 6, LEAVES));
      var counting = world.registerFormation("counting", other);

      world.fitFormations(owing, counting);
      var owedFirst = answer(solved(world.solve()));
      world.fitFormations(counting, owing);
      var owedLast = answer(solved(world.solve()));

      assertEquals(alone, owedFirst);
      assertEquals(alone, owedLast);
    }

    @Test
    void holdOfAnotherFormationCountsInEitherOrder() throws Exception {
      assertCountsInEitherOrder(Formation.Holding.HELD);
    }

    @Test
    void giveBackOfAnotherFormationCountsInEitherOrder() throws Exception {
      assertCountsInEitherOrder(Formation.Holding.GIVING_BACK);
    }

    @Test
    void twoFormationsThatOweDifferentBlocksSaveAirInEitherOrder() throws Exception {
      var one = platform(7).owe(5, 5, 6, 6, LEAVES);
      var other = Formation.builder().owe(5, 5, 6, 6, DIRT);

      world.fitFormations(
          world.registerFormation("first", one), world.registerFormation("second", other));
      var forward = solved(world.solve());
      world.fitFormations(
          world.registerFormation("second", other), world.registerFormation("first", one));
      var backward = solved(world.solve());

      assertArrayEquals(bytes(forward), bytes(backward));
      assertEquals(AIR, savedOriginal(forward, FILLED));
      assertEquals(AIR, savedOriginal(backward, FILLED));
    }
  }

  /// The saved ground keeps the original from before the structure, whatever stands there.
  @Nested
  class SavedGround {
    @Test
    void firstRecordTakesItsOriginalFromTheClaim() throws Exception {
      fit(withPier(platform(7)));
      buildPier();

      var solution = solved(world.solve());

      assertEquals(AIR, savedOriginal(solution, FILLED));
      assertEquals(GRASS, savedOriginal(solution, new Position(5, 5, 5)));
    }

    @Test
    void ownOriginalBeatsAClaimMadeOverTheFill() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);

      // The structure was solved over the fill, so its claim names the dirt there.
      fit(platform(7).hold(5, 5, 6, 6, DIRT));
      world.captureBlock(FILLED, BRICKS);
      var again = solved(world.solve());

      assertArrayEquals(bytes(filled), bytes(again));
      assertEquals(AIR, savedOriginal(again, FILLED));
    }

    @Test
    void heldCellThatIsNoLongerWrittenKeepsItsOriginalWithoutARestoration() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      fit(Formation.builder().hold(5, 5, 6, 6, DIRT));
      world.captureBlock(FILLED, BRICKS);

      var held = solved(world.solve());

      assertEquals(Optional.empty(), over(held, FILLED));
      assertEquals(AIR, savedOriginal(held, FILLED));

      world.acceptProposal(held);
      fit(Formation.builder().giveBack(5, 5, 6, 6, DIRT));
      var givenBack = solved(world.solve());

      assertEquals(Optional.of(List.of(BRICKS)), over(givenBack, FILLED));
    }

    @Test
    void blockStillStandingAfterItsClaimIsGoneStops() throws Exception {
      fit(withPier(platform(7)));
      world.captureBlock(FILLED, BRICKS);
      world.acceptProposal(solved(world.solve()));

      world.fitNothing();
      var stop = stop(world.solve());

      assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    }

    @Test
    void groundItAppliedUnderAHeldClaimStaysItsOwnOnceTheClaimIsGone() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      var top = new Position(5, 7, 5);
      // Raising the platform changes the target there. This proposal is accepted and never applied.
      fit(platform(8).hold(5, 5, 7, 7, GRASS));
      world.acceptProposal(solved(world.solve()));
      fit(platform(8));

      var raised = solved(world.solve());

      assertEquals("minecraft:dirt", world.apply(raised).get(top));
    }

    @Test
    void ownEarlierFillUnderAHeldCellIsWhatStoodThereLast() throws Exception {
      var top = new Position(5, 7, 5);
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      // The structure builds on the fill, and the platform is raised under it. The raise is never
      // planned and the structure's own plan is rolled back.
      fit(platform(7).hold(5, 5, 7, 7, GRASS));
      world.captureBlock(top, BRICKS);
      fit(platform(8).hold(5, 5, 7, 7, GRASS));
      world.acceptProposal(solved(world.solve()));
      world.captureBlock(top, GRASS.block());
      fit(platform(8));

      var raised = solved(world.solve());

      assertEquals("minecraft:dirt", world.apply(raised).get(top));
    }

    @Test
    void claimOriginalThatHistoryCannotAccountForIsNotWitnessed() throws Exception {
      var top = new Position(5, 7, 5);
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      // Stone never stood here as far as this earthwork knows, whatever the structure says.
      fit(platform(7).hold(5, 5, 7, 7, STONE));
      world.captureBlock(top, BRICKS);
      world.acceptProposal(solved(world.solve()));
      world.captureBlock(top, STONE.block());
      fit(platform(7));

      var stop = stop(world.solve());

      assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    }

    @Test
    void heldCellWhoseOriginalNoWriteMayReplaceNeedsNoGuard() throws Exception {
      world.allowShoreChange();
      world.captureBlock(5, 5, 5, "minecraft:kelp");
      fit(platform(7).hold(5, 5, 5, 5, originalState("minecraft:kelp")));

      solved(world.solve());
    }

    @Test
    void originalThatLeavesPropertiesOutTakesTheRegistrysDefaults() throws Exception {
      var bare = new BlockState(GRASS.block(), Map.of());
      var cell = new Position(5, 5, 5);
      fit(platform(7).hold(5, 5, 5, 5, bare));
      world.captureBlock(cell, BRICKS);

      var solution = solved(world.solve());

      assertEquals(GRASS, savedOriginal(solution, cell));
    }

    @Test
    void claimedCellThatHoldsDataStops() throws Exception {
      fit(platform(7).hold(5, 5, 9, 9, AIR));
      world.captureBlock(5, 9, 5, "minecraft:chest");

      var stop = stop(world.solve());

      assertEquals(
          "The survey found a block that can store data in Area 1: minecraft:chest.",
          stop.reason());
      assertEquals(Ground.cell(5, 9, 5), stop.box());
    }

    @Test
    void claimedCellThatHoldsDataStopsAtTheTopOfAnAreaAndNotAboveIt() throws Exception {
      world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(10, 10, 10)));
      fit(platform(7).hold(5, 5, 10, 11, AIR));
      world.captureBlock(5, 11, 5, "minecraft:chest");

      solved(world.solve());

      world.captureBlock(5, 10, 5, "minecraft:chest");
      assertEquals(Ground.cell(5, 10, 5), stop(world.solve()).box());
    }

    @Test
    void claimedCellThatHoldsDataNamesTheAreaThatItsTextNames() throws Exception {
      world.declareAreas(
          List.of(
              new Box(new Position(0, 0, 0), new Position(10, 7, 10)),
              new Box(new Position(0, 8, 0), new Position(10, 12, 10))));
      fit(platform(7).hold(5, 5, 9, 9, AIR));
      world.captureBlock(5, 9, 5, "minecraft:chest");

      var stop = stop(world.solve());

      assertEquals(
          "The survey found a block that can store data in Area 2: minecraft:chest.",
          stop.reason());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("areas"), 1, new Name("box"))),
          stop.subject());
    }

    @Test
    void claimedCellThatHoldsDataInAKeepBoxIsLeftAlone() throws Exception {
      world.keep(new Box(new Position(1, 0, 1), new Position(1, 12, 1)));
      fit(platform(7).hold(1, 1, 9, 9, AIR));
      world.captureBlock(1, 9, 1, "minecraft:chest");

      solved(world.solve());
    }
  }

  /// The support query leaves held cells as captured and empties the cells given back.
  @Nested
  class Support {
    @Test
    void cutAtAHeldCellDoesNotCountAsTakingTheStructuresBlock() throws Exception {
      fit(platform(3).hold(5, 5, 4, 4, DIRT));
      world.captureBlock(5, 4, 5, BRICKS);

      solved(world.solve());

      var query = world.lastSupportQuery();
      assertFalse(query.removed().contains(new Position(5, 4, 5)));
      assertTrue(query.removed().contains(new Position(4, 4, 4)));
    }

    @Test
    void cellGivenBackCountsAsTheEarthworksWriteOrElseAsItsOriginal() throws Exception {
      // The cut to Y 3 writes dirt at Y 2 and nothing at Y 1 or Y 9.
      fit(
          platform(3)
              .giveBack(5, 5, 1, 2, STONE)
              .giveBack(5, 5, 4, 4, DIRT)
              .giveBack(5, 5, 9, 9, AIR));
      for (int y : List.of(1, 2, 4, 9)) {
        world.captureBlock(5, y, 5, BRICKS);
      }

      solved(world.solve());

      var query = world.lastSupportQuery();
      assertEquals(STONE, query.replaced().get(new Position(5, 1, 5)));
      assertEquals(DIRT, query.replaced().get(new Position(5, 2, 5)));
      assertTrue(query.removed().contains(new Position(5, 4, 5)));
      assertTrue(query.removed().contains(new Position(5, 9, 5)));
    }

    @Test
    void plantStrandedInAHeldCellAboveACutIsTheStructuresToSupport() throws Exception {
      fit(platform(3).hold(5, 5, 6, 6, originalState("minecraft:grass")));
      world.captureBlock(FILLED, "minecraft:grass");
      world.strand(FILLED);

      solved(world.solve());
    }

    @Test
    void sandStrandedOverAHeldCellRestsOnTheStructure() throws Exception {
      fit(platform(8).hold(5, 5, 6, 6, AIR));
      world.strand(new Position(5, 7, 5));

      solved(world.solve());
    }

    @Test
    void plantingStrandedOnAHeldTopCellRestsOnTheStructure() throws Exception {
      growPlantsAroundThePlatform();
      fit(platform(7).hold(3, 5, 6, 6, AIR));
      world.strand(new Position(3, 7, 5));

      var solution = solved(world.solve());

      assertEquals("minecraft:grass", world.apply(solution).get(new Position(3, 7, 5)));
    }

    @Test
    void blockStrandedElsewhereStillStopsAfterTheStructuresOwn() throws Exception {
      fit(platform(7).hold(5, 5, 6, 6, AIR));
      var elsewhere = new Position(4, 8, 4);
      world.strand(FILLED, new Position(5, 7, 5), elsewhere);

      var stop = stop(world.solve());

      assertEquals(new Box(elsewhere, elsewhere), stop.box());
    }

    @Test
    void onlyAHeldCellAndTheBlockDirectlyOnItAreExcused() throws Exception {
      fit(platform(7).hold(5, 5, 6, 6, AIR).giveBack(4, 4, 6, 6, AIR));

      for (var cell :
          List.of(
              new Position(5, 8, 5),
              new Position(5, 5, 5),
              new Position(6, 6, 5),
              new Position(4, 6, 4),
              new Position(4, 7, 4))) {
        world.strand(cell);

        assertEquals(new Box(cell, cell), stop(world.solve()).box());
      }
    }
  }

  /// Which claims take effect, and how two of them meet.
  @Nested
  class Claims {
    @Test
    void builtBlockThatNothingClaimsStillStops() throws Exception {
      fit(withPier(platform(7)));
      buildPier();
      world.captureBlock(4, 9, 4, BRICKS);

      var stop = stop(world.solve());

      assertEquals(
          "The survey found a built or unknown block in Area 1: minecraft:stone_bricks.",
          stop.reason());
      assertEquals(Ground.cell(4, 9, 4), stop.box());
    }

    @Test
    void claimInAColumnThatNoAreaCoversHasNoEffect() throws Exception {
      world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(8, 12, 10)));
      var first = world.registerFormation("first", platform(7).hold(9, 5, 6, 6, DIRT));
      var second = world.registerFormation("second", Formation.builder().hold(9, 5, 6, 6, AIR));
      world.captureBlock(9, 6, 5, "minecraft:chest");

      world.fitFormations(first, second);

      solved(world.solve());
    }

    @Test
    void claimTakesEffectInAColumnThatOnlyTheSavedGroundReaches() throws Exception {
      var held = List.of(FILLED, new Position(5, 7, 5));
      fit(platform(7).hold(5, 5, 6, 7, AIR));
      var built = solved(world.solve());
      world.apply(built).forEach(world::captureBlock);
      held.forEach(cell -> world.captureBlock(cell, BRICKS));
      world.acceptProposal(built);
      fit(Formation.builder().hold(5, 5, 6, 7, AIR));
      var retired = solved(world.solve());
      world.apply(retired).forEach(world::captureBlock);
      world.acceptProposal(retired);

      world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(3, 12, 10)));
      var moved = solved(world.solve());

      assertTrue(tracked(moved, FILLED));
      assertEquals(Optional.empty(), over(moved, FILLED));
    }

    /// Fills (5, 5), retires the fill and applies both, then moves the Area away. The saved ground
    /// still writes Y 6 and 7 there, and nothing above them.
    private void retireAFillAndMoveTheAreaAway() throws Exception {
      fit(platform(7));
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.fitNothing();
      var retired = solved(world.solve());
      world.apply(retired).forEach(world::captureBlock);
      world.acceptProposal(retired);
      assertTrue(tracked(retired, FILLED));
      world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(3, 12, 10)));
    }

    @Test
    void claimsThatDisagreeOffTheSavedCellsHaveNoEffectOutsideEveryArea() throws Exception {
      retireAFillAndMoveTheAreaAway();
      var first = world.registerFormation("first", Formation.builder().hold(5, 5, 9, 9, AIR));
      var second = world.registerFormation("second", Formation.builder().hold(5, 5, 9, 9, DIRT));
      world.fitFormations(first, second);

      solved(world.solve());
    }

    @Test
    void claimsThatDisagreeOnASavedCellStillStopOutsideEveryArea() throws Exception {
      retireAFillAndMoveTheAreaAway();
      var first = world.registerFormation("first", Formation.builder().hold(5, 5, 6, 6, AIR));
      var second = world.registerFormation("second", Formation.builder().hold(5, 5, 6, 6, DIRT));
      world.fitFormations(first, second);

      var stop = stop(world.solve());

      assertTrue(stop.reason().startsWith("Two formations in Landforms to fit"), stop::reason);
      assertEquals(Ground.cell(5, 6, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
    }

    @Test
    void cellGivenBackOutsideEveryAreaIsReleasedWithoutPermission() throws Exception {
      retireAFillAndMoveTheAreaAway();
      world.keep(new Box(FILLED, new Position(5, 12, 5)));
      fit(Formation.builder().giveBack(5, 5, 6, 6, AIR));
      world.captureBlock(FILLED, BRICKS);

      var released = solved(world.solve());

      assertFalse(tracked(released, FILLED));
    }

    @Test
    void claimsThatNameOneOriginalMergeAndHeldWins() throws Exception {
      var moved = world.registerFormation("moved", platform(7).giveBack(5, 5, 6, 6, AIR));
      var standing = world.registerFormation("standing", Formation.builder().hold(5, 5, 6, 6, AIR));
      world.fitFormations(moved, standing);
      world.captureBlock(FILLED, BRICKS);

      var solution = solved(world.solve());

      assertFalse(over(solution, FILLED).orElseThrow().contains(BRICKS));
    }

    @Test
    void claimsThatNameTwoOriginalsStopAtTheLaterFit() throws Exception {
      var first = world.registerFormation("first", platform(7).hold(5, 5, 6, 6, AIR));
      var second = world.registerFormation("second", Formation.builder().hold(5, 5, 6, 6, DIRT));
      world.fitFormations(first, second);

      var stop = stop(world.solve());

      assertEquals(
          "Two formations in Landforms to fit claim this block with different originals:"
              + " minecraft:air and minecraft:dirt. Details: conflicting claims.",
          stop.reason());
      assertEquals(Ground.cell(5, 6, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
    }

    /// A second structure drawn into the cell that the first one freed off a plant.
    @Test
    void claimOverAnOwedHalfOfAPlantStopsTheEarthwork() throws Exception {
      var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
      world.setDefaultState(lower);
      var moved = world.registerFormation("first", platform(7).owe(5, 5, 6, 6, lower));
      var drawn = world.registerFormation("second", Formation.builder().hold(5, 5, 6, 6, AIR));
      world.fitFormations(moved, drawn);

      var stop = stop(world.solve());

      assertTrue(
          stop.reason()
              .startsWith(
                  "Two formations in Landforms to fit claim this block with different originals:"),
          stop.reason());
      assertEquals(Ground.cell(5, 6, 5), stop.box());
    }

    @Test
    void claimsThatNameTwoOriginalsStopAtTheFirstCellTheyShare() throws Exception {
      var first = world.registerFormation("first", platform(7).hold(5, 5, 8, 8, AIR));
      var second = world.registerFormation("second", Formation.builder().hold(5, 5, 6, 9, DIRT));
      world.fitFormations(first, second);

      var stop = stop(world.solve());

      assertEquals(Ground.cell(5, 8, 5), stop.box());
    }

    @Test
    void claimsThatDifferOnlyInDefaultPropertiesMerge() throws Exception {
      var full = world.registerFormation("full", platform(7).hold(5, 5, 5, 5, GRASS));
      var bare = new BlockState(GRASS.block(), Map.of());
      var partial = world.registerFormation("short", Formation.builder().hold(5, 5, 5, 5, bare));
      world.fitFormations(full, partial);

      solved(world.solve());
    }

    @Test
    void conflictingOriginalsAreReportedWithTheirProperties() throws Exception {
      var snowy = new BlockState(GRASS.block(), Map.of("snowy", "true"));
      var first = world.registerFormation("first", platform(7).hold(5, 5, 5, 5, GRASS));
      var second = world.registerFormation("second", Formation.builder().hold(5, 5, 5, 5, snowy));
      world.fitFormations(first, second);

      var stop = stop(world.solve());

      assertEquals(
          "Two formations in Landforms to fit claim this block with different originals:"
              + " minecraft:grass_block {snowy=false} and minecraft:grass_block {snowy=true}."
              + " Details: conflicting claims.",
          stop.reason());
    }

    @Test
    void originalWithAPropertyItsBlockLacksStopsAtItsFit() throws Exception {
      var odd = new BlockState(GRASS.block(), Map.of("colour", "red"));
      fit(platform(7).hold(5, 5, 5, 5, odd));

      var stop = stop(world.solve());

      assertEquals("The block minecraft:grass_block has no property colour.", stop.reason());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 0)), stop.subject());
    }

    @Test
    void originalThatTheRegistryLacksStaysAsClaimed() throws Exception {
      world.forgetBlock("mod:lantern");
      world.keep(new Box(new Position(1, 0, 1), new Position(1, 12, 1)));
      var unknown = new BlockState("mod:lantern", Map.of());
      fit(platform(7).hold(1, 1, 6, 6, unknown));

      solved(world.solve());
    }

    @Test
    void claimsAreCutToTheSitesHeight() throws Exception {
      fit(platform(7).giveBack(5, 5, -3, 0, STONE).giveBack(5, 5, 12, 40, AIR));
      for (int y : List.of(-1, 0, 12, 13)) {
        world.captureBlock(5, y, 5, BRICKS);
      }

      solved(world.solve());

      var query = world.lastSupportQuery();
      assertEquals(Set.of(new Position(5, 0, 5)), givenBackIn(query.replaced().keySet()));
      assertEquals(Set.of(new Position(5, 12, 5)), givenBackIn(query.removed()));
    }

    /// The cells of the claimed column below or above the platform's own work.
    private Set<Position> givenBackIn(Collection<Position> cells) {
      return cells.stream()
          .filter(at -> at.x() == 5 && at.z() == 5 && (at.y() < 1 || at.y() > 10))
          .collect(Collectors.toSet());
    }

    @Test
    void unsavedFormationStillWaitsForTheSurveysOwnStops() {
      world.fitFormations(world.registerUnsavedFormation("pier"));
      world.omitCapturedColumn(2, 2);

      var stop = stop(world.solve());

      assertTrue(stop.reason().startsWith("The ground capture is missing"), stop::reason);
    }
  }
}
