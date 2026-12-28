package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Run;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/// Verifies that the solver fills around openings and lets a channel cross a road only through one.
///
/// The natural ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The channel
/// of the basin fixture has its bed at Y 3 and water at Y 4 and 5, over the columns x 4 to 5 and z
/// 4 to 7. Each road here is a strip of columns at one height that the channel runs under.
final class OpeningTest {
  private static final String WATER = "minecraft:water";
  private static final int ROAD_TOP = 8;
  private static final int BED_Y = 3;
  private static final int LEVEL = 5;
  private static final int[][] CROSSING = {{4, 5}, {5, 5}, {4, 6}, {5, 6}};

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver solver =
      new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  /// A road strip across x 2 to 7 and z 5 to 6, so the channel passes under four of its columns.
  private static Formation.Builder roadStrip() {
    var road = Formation.builder();
    for (int x = 2; x <= 7; x++) {
      for (int z = 5; z <= 6; z++) {
        road.column(x, z, ROAD_TOP, 1);
      }
    }
    return road;
  }

  private static Formation.Builder roadStripOpenAt(int fromY, int toY, int[]... columns) {
    var road = roadStrip();
    for (int[] column : columns) {
      road.opening(column[0], column[1], fromY, toY);
    }
    return road;
  }

  /// A block of nine columns at Y 10 whose centre, (5, 5), may hold an opening.
  private static Formation.Builder roadBlock() {
    var road = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        road.column(x, z, 10, 1);
      }
    }
    return road;
  }

  private Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private String stopReason(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst().reason();
  }

  private String at(Map<Position, String> changed, int x, int y, int z) {
    var cell = new Position(x, y, z);
    return changed.containsKey(cell) ? changed.get(cell) : world.block(x, y, z);
  }

  private static boolean isSolid(String block) {
    return !Ground.air(block) && !block.equals(WATER);
  }

  /// The channel's water, and every face of it, in the finished plain.
  private void assertWatertight(Map<Position, String> changed) {
    int[][] sides = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};
    for (int x = 4; x <= 5; x++) {
      for (int z = 4; z <= 7; z++) {
        for (int y = BED_Y + 1; y <= LEVEL; y++) {
          assertEquals(WATER, at(changed, x, y, z), "water at " + x + "," + y + "," + z);
          for (int[] side : sides) {
            String next = at(changed, x + side[0], y + side[1], z + side[2]);
            assertTrue(
                next.equals(WATER) || isSolid(next),
                "water at " + x + "," + y + "," + z + " leaks into " + next);
          }
          if (y < LEVEL) {
            assertEquals(WATER, at(changed, x, y + 1, z));
          }
        }
      }
    }
  }

  /// A channel passes under a road through a hand-written opening.
  @Nested
  class ChannelCrossing {
    @Test
    void aChannelSourceOwnsItsOpeningCellWithoutAnExactClear() throws Exception {
      var channel = world.fitBasin(BasinShape.CHANNEL);
      world.allowSlopes(3);
      var saved = new ByteArrayOutputStream();
      roadStripOpenAt(BED_Y + 1, LEVEL + 1, CROSSING).writeTo(saved);
      var road = Formation.decode(ByteBuffer.wrap(saved.toByteArray()));
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.formation(road.rows(), road.openings(), ground.subject("fits"));
      grade.water = new WaterBodies(ground);
      grade.water.add(channel, LEVEL, grade, ground.intactTopY);
      var check = new TerrainCheck(ground, grade);
      var target = grade.clamp(ground.intactTopY);
      var rows = Materials.choose(ground, target, grade);
      var planned = TerrainEdits.capture(ground, grade, rows, new Landscape(ground, grade, target));
      var cell = Cell.fromWorldCoordinates(4, BED_Y + 1, 5);
      var duplicate = new Placement(cell, new BlockState("minecraft:dirt", Map.of()));
      var edits =
          new TerrainEdits(rows, planned.vegetation(), List.of(duplicate), planned.sources());

      check.verify(planned, (x, y, z) -> WaterBodies.Climate.STABLE);
      var refusal =
          assertThrows(
              Refusal.class, () -> check.verify(edits, (x, y, z) -> WaterBodies.Climate.STABLE));

      assertTrue(refusal.getMessage().contains("conflicting edits"), refusal::getMessage);
      assertEquals(Ground.cell(4, BED_Y + 1, 5), refusal.box);
    }

    @Test
    void channelCrossesTheRoadThroughItsOpeningAndTheBasinStaysWatertight() throws Exception {
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y + 1, LEVEL + 1, CROSSING));
      world.allowSlopes(3);

      var changed = world.apply(solved(world.solve(solver)));

      assertWatertight(changed);
      for (int[] column : CROSSING) {
        int x = column[0];
        int z = column[1];
        assertEquals("minecraft:sand", at(changed, x, BED_Y, z), "bed under the road");
        assertEquals(Ground.AIR, at(changed, x, LEVEL + 1, z), "headroom in the opening");
        assertTrue(isSolid(at(changed, x, LEVEL + 2, z)), "roof of the opening");
        assertTrue(isSolid(at(changed, x, ROAD_TOP, z)), "road surface");
      }
    }

    @Test
    void aChannelDoesNotSplitTheSoilVoteOfARaisedRoad() throws Exception {
      for (int x = 6; x <= 10; x++) {
        for (int z = 0; z <= 10; z++) {
          world.captureBlock(x, 5, z, "minecraft:stone");
          world.captureBlock(x, 4, z, "minecraft:stone");
        }
      }
      var road = roadStripOpenAt(BED_Y + 1, LEVEL + 1, CROSSING);
      world.allowSlopes(3);
      world.fitRoadOnly(road);
      var roadOnly = world.apply(solved(world.solve(solver)));

      world.fitRoadAndChannel(road);
      var crossing = world.apply(solved(world.solve(solver)));

      assertWatertight(crossing);
      for (int x = 2; x <= 7; x++) {
        assertEquals("minecraft:grass_block", at(roadOnly, x, ROAD_TOP, 5));
        assertEquals(at(roadOnly, x, ROAD_TOP, 5), at(crossing, x, ROAD_TOP, 5));
        assertEquals(at(roadOnly, x, ROAD_TOP - 1, 5), at(crossing, x, ROAD_TOP - 1, 5));
      }
      assertEquals("minecraft:sand", at(crossing, 4, BED_Y, 5), "bed beneath the roof");
      assertEquals("minecraft:sand", at(crossing, 4, BED_Y, 4), "standalone bed");
    }

    @Test
    void openingMayEndAtTheWaterLevel() throws Exception {
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y + 1, LEVEL, CROSSING));
      world.allowSlopes(3);

      var changed = world.apply(solved(world.solve(solver)));

      assertWatertight(changed);
      assertTrue(isSolid(at(changed, 4, LEVEL + 1, 5)), "the roof rests on the water");
    }

    @Test
    void refusesAChannelUnderARoadWithNoOpening() throws Exception {
      world.fitRoadAndChannel(roadStrip());
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(reason.contains("crosses the structure road"), reason);
      assertTrue(reason.contains("must hold an opening where the channel crosses it"), reason);
      assertTrue(reason.contains("canal"), reason);
    }

    @Test
    void refusesAnOpeningTooNarrowForTheChannel() throws Exception {
      world.fitRoadAndChannel(
          roadStripOpenAt(BED_Y + 1, LEVEL + 1, new int[] {4, 5}, new int[] {4, 6}));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(
          reason.contains("crosses the structure road where the opening is too narrow"), reason);
      assertTrue(reason.contains("canal"), reason);
    }

    @Test
    void doesNotCallACrossingTooNarrowBecauseOfAnUnrelatedOpeningNearby() throws Exception {
      var besideTheChannel = new int[][] {{3, 5}, {3, 6}, {6, 5}, {6, 6}};
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y + 1, LEVEL + 1, besideTheChannel));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(
          reason.contains("crosses the structure road. The structure must hold an opening"),
          reason);
      assertFalse(reason.contains("too narrow"), reason);
    }

    @Test
    void refusesAnOpeningTooLowForTheWater() throws Exception {
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y, LEVEL - 1, CROSSING));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(reason.contains("crosses the structure road where the opening"), reason);
      assertTrue(reason.contains("is too low"), reason);
      assertTrue(reason.contains("Water level Y " + LEVEL), reason);
    }

    @Test
    void refusesAnOpeningThatBeginsAboveTheBed() throws Exception {
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y + 2, LEVEL + 1, CROSSING));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(reason.contains("crosses the structure road where the opening"), reason);
      assertTrue(reason.contains("is misplaced"), reason);
      assertTrue(reason.contains("begin at Y " + (BED_Y + 1)), reason);
    }

    @Test
    void refusesAnOpeningThatBeginsBelowTheBed() throws Exception {
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y, LEVEL + 1, CROSSING));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(reason.contains("is misplaced"), reason);
    }

    @Test
    void refusesAnOpeningWiderThanTheChannelBecauseTheBankLeaks() throws Exception {
      var wider = new int[][] {{3, 5}, {4, 5}, {5, 5}, {4, 6}, {5, 6}};
      world.fitRoadAndChannel(roadStripOpenAt(BED_Y + 1, LEVEL + 1, wider));
      world.allowSlopes(3);

      String reason = stopReason(world.solve(solver));

      assertTrue(reason.contains("gap in bank containment"), reason);
    }

    /// An opening that starts at the bed but ends under the water level cannot hold the channel.
    @Test
    void refusesAnOpeningThatStartsRightButEndsBelowTheWaterLevel() {
      var channel = world.fitBasin(BasinShape.CHANNEL);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.water = new WaterBodies(ground);
      grade.formation(
          List.of(new Formation.Row(4, 5, 8, 1, 0)),
          List.of(new Formation.Opening(4, 5, BED_Y + 1, BED_Y + 1)),
          ground.subject("fits"));

      var refusal =
          assertThrows(Refusal.class, () -> grade.water.add(channel, 5, grade, ground.intactTopY));

      assertTrue(refusal.getMessage().contains("is too low"), refusal::getMessage);
    }

    @Test
    void refusesALakeOverARoadEvenWithAnOpening() throws Exception {
      var ground = world.survey();
      var grade = world.grading(ground);
      var lake = world.fitBasin(BasinShape.LAKE);
      grade.water = new WaterBodies(ground);
      grade.formation(
          List.of(new Formation.Row(4, 4, 8, 1, 0)),
          List.of(new Formation.Opening(4, 4, BED_Y + 1, LEVEL + 1)),
          ground.subject("fits"));

      var refusal =
          assertThrows(Refusal.class, () -> grade.water.add(lake, 5, grade, ground.intactTopY));

      assertTrue(refusal.getMessage().contains("overlaps a structure"), refusal::getMessage);
    }
  }

  /// The solver fills around an opening and never into it.
  @Nested
  class FillAround {
    private final int[] centre = {5, 5};

    @Test
    void checkerRequiresTheCapturedClearForNaturalGroundInAnOpening() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 4, 6));
      world.allowSlopes(5);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.formation(
          List.of(new Formation.Row(5, 5, 10, 1, 0)),
          List.of(new Formation.Opening(5, 5, 4, 6)),
          ground.subject("fits"));
      var check = new TerrainCheck(ground, grade);
      var rows = Materials.choose(ground, grade.clamp(ground.intactTopY), grade);

      var refusal = assertThrows(Refusal.class, () -> check.verify(rows));

      assertTrue(refusal.getMessage().contains("opening clear is missing"), refusal::getMessage);
      assertEquals(Ground.cell(5, 4, 5), refusal.box);
    }

    @Test
    void leavesAnOpeningAboveTheNaturalGroundUnwritten() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.allowSlopes(5);

      var solution = solved(world.solve());
      var changed = world.apply(solution);

      for (int y = 6; y <= 8; y++) {
        assertEquals(Ground.AIR, at(changed, 5, y, 5), "opening cell at Y " + y);
        assertFalse(changed.containsKey(new Position(5, y, 5)), "nothing is written at Y " + y);
      }
      assertEquals("minecraft:dirt", at(changed, 5, 9, 5));
      assertEquals("minecraft:grass_block", at(changed, 5, 10, 5));
      assertEquals("minecraft:grass_block", at(changed, 4, 10, 5));
      assertTrue(isSolid(at(changed, 4, 6, 5)), "the road beside it is filled solid");
      assertFillMatchesNewSolidCells(solution, changed);
    }

    @Test
    void clearsNaturalGroundThatStandsInsideAnOpening() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 4, 6));
      world.allowSlopes(5);

      var solution = solved(world.solve());
      var changed = world.apply(solution);

      for (int y = 4; y <= 6; y++) {
        assertEquals(Ground.AIR, at(changed, 5, y, 5), "opening cell at Y " + y);
      }
      assertEquals("minecraft:stone", at(changed, 5, 3, 5), "the ground under it stays");
      assertTrue(isSolid(at(changed, 5, 7, 5)), "the roof is filled");
      assertEquals("minecraft:grass_block", at(changed, 5, 10, 5));
      assertFillMatchesNewSolidCells(solution, changed);
    }

    /// Counts the lowered terrain on the control plain independently of the reported volume.
    private void assertFillMatchesNewSolidCells(Solution solution, Map<Position, String> changed) {
      long fill =
          changed.entrySet().stream()
              .filter(
                  cell -> cell.getKey().y() > CapturedWorld.GRASS_TOP && isSolid(cell.getValue()))
              .count();
      assertTrue(solution.summary().contains(", fill " + fill + ","), solution::summary);
    }

    @Test
    void anOpeningNeverChangesTheColumnsAroundIt() throws Exception {
      world.fitRoadOnly(roadBlock());
      world.allowSlopes(5);
      var without = world.apply(solved(world.solve()));
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      var with = world.apply(solved(world.solve()));

      for (var entry : without.entrySet()) {
        var cell = entry.getKey();
        if (cell.x() != centre[0] || cell.z() != centre[1]) {
          assertEquals(entry.getValue(), with.get(cell), "cell " + cell);
        }
      }
    }

    @Test
    void refusesAnOpeningThatLeavesARoofOneCellThick() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 9));
      world.allowSlopes(5);

      String reason = stopReason(world.solve());

      assertTrue(reason.contains("opening from Y 6 to Y 9"), reason);
      assertTrue(reason.contains("roof one cell thick"), reason);
    }

    @Test
    void refusesAnOpeningThatHoldsAFoundBlock() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.captureBlock(5, 7, 5, "minecraft:oak_planks");
      world.allowSlopes(5);

      String reason = stopReason(world.solve());

      assertTrue(reason.contains("holds minecraft:oak_planks at Y 7"), reason);
    }

    /// Every log is part of a tree, so a log on its own is a tree of one block, as in a fill.
    @Test
    void fellsALoneLogInAnOpeningAsATree() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.captureBlock(5, 7, 5, "minecraft:oak_log");
      world.allowSlopes(5);

      var changed = world.apply(solved(world.solve()));

      assertEquals(Ground.AIR, at(changed, 5, 7, 5));
    }

    @Test
    void refusesAnOpeningThatNeedsToClearProtectedGround() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 4, 6));
      world.protect(Ground.cell(5, 4, 5));
      world.allowSlopes(5);

      String reason = stopReason(world.solve());

      assertTrue(reason.contains("protection"), reason);
    }

    @Test
    void refusesToOpenAFaceOfWaterBelowIntactGround() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 3, 4));
      world.captureBlock(6, 3, 5, WATER);
      world.allowSlopes(5);

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      assertEquals(1, stopped.stops().size());
      var stop = stopped.stops().getFirst();
      assertEquals(Ground.cell(5, 3, 5), stop.box());
      assertTrue(stop.reason().contains("The opening touches water"), stop::reason);
    }

    @Test
    void checkRefusesARowThatWritesIntoItsOpening() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.allowSlopes(5);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.formation(
          List.of(new Formation.Row(5, 5, 10, 1, 0)),
          List.of(new Formation.Opening(5, 5, 6, 8)),
          ground.subject("fits"));
      var dirt = new BlockState("minecraft:dirt", Map.of());
      var filled = new Layered(5, 5, 5, 10, 0, 6, 8, List.of(new Run(6, 10, dirt)));
      var check = new TerrainCheck(ground, grade);

      var refusal = assertThrows(Refusal.class, () -> check.verify(List.of(filled)));

      assertTrue(refusal.getMessage().contains("into an opening"), refusal::getMessage);
    }

    @Test
    void checkRefusesARowThatRecordsADifferentOpening() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.allowSlopes(5);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.formation(
          List.of(new Formation.Row(5, 5, 10, 1, 0)),
          List.of(new Formation.Opening(5, 5, 6, 8)),
          ground.subject("fits"));
      var dirt = new BlockState("minecraft:dirt", Map.of());
      var shifted = new Layered(5, 5, 5, 10, 0, 6, 7, List.of(new Run(8, 10, dirt)));
      var check = new TerrainCheck(ground, grade);

      var refusal = assertThrows(Refusal.class, () -> check.verify(List.of(shifted)));

      assertTrue(refusal.getMessage().contains("different opening"), refusal::getMessage);
    }

    @Test
    void checkRefusesAFillThatLeavesAGapBesideItsOpening() throws Exception {
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      world.allowSlopes(5);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.formation(
          List.of(new Formation.Row(5, 5, 10, 1, 0)),
          List.of(new Formation.Opening(5, 5, 6, 8)),
          ground.subject("fits"));
      var dirt = new BlockState("minecraft:dirt", Map.of());
      var gapped = new Layered(5, 5, 5, 10, 0, 6, 8, List.of(new Run(10, 10, dirt)));
      var check = new TerrainCheck(ground, grade);

      var refusal = assertThrows(Refusal.class, () -> check.verify(List.of(gapped)));

      assertTrue(refusal.getMessage().contains("gap below its surface"), refusal::getMessage);
    }

    @Test
    void writerUsesVersionFourOnlyWhenARowHasAnOpening() throws Exception {
      world.fitRoadOnly(roadBlock());
      world.allowSlopes(5);
      var plain = solved(world.solve());
      world.fitRoadOnly(roadBlock().opening(5, 5, 6, 8));
      var opened = solved(world.solve());

      assertEquals(3, versionOf(plain));
      assertEquals(4, versionOf(opened));
    }

    private int versionOf(Solution solution) {
      return solution.data().get(solution.data().position() + 4);
    }
  }
}
