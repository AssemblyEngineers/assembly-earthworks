package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.GRASS_TOP;
import static earthworks.authoring.CapturedWorld.intactBlock;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Verifies the solver against captured terrain, formations and previous earthwork history.
final class SolverTest {
  private final CapturedWorld world = new CapturedWorld();

  private void stopped(String reason) {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size());
    var actual = stopped.stops().getFirst().reason();
    assertTrue(actual.contains(reason), () -> "Expected " + reason + "; got " + actual);
  }

  /// Locates unsafe edits and checks the final terrain against captured soil and grade.
  @Nested
  class SurveyAndGrade {
    @Test
    void acceptsInteriorPadOnKnownGround() {
      world.raisedPadAt(5);

      assertInstanceOf(Solution.class, world.solve());
    }

    @Test
    void refusesEvenOneSharedCornerOfAnotherEarthwork() {
      world.reservePeerBox(Ground.cell(11, 5, 10));
      world.reservePeerBox(new Box(new Position(10, 12, 10), new Position(11, 13, 11)));

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      assertEquals(1, stopped.stops().size());
      assertEquals(
          "Area 1 overlaps an area in neighbour. Details: Work area overlaps"
              + " neighbour.areas[1].box.",
          stopped.stops().getFirst().reason());
      assertEquals(Ground.cell(10, 12, 10), stopped.stops().getFirst().box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("areas"), 0, new Name("box"))),
          stopped.stops().getFirst().subject());
    }

    @Test
    void allowsWorkAboveTheAreaInTheSameColumn() {
      world.raisedPadAt(5);
      world.reservePeerBox(Ground.cell(5, 13, 5));

      assertInstanceOf(Solution.class, world.solve());
    }

    @Test
    void refusesMissingSurveyColumn() {
      world.raisedPadAt(5);
      world.omitCapturedColumn(6, 4);

      stopped("Intact snapshot has no known block at (6, 12, 4): Unknown cell at 6,12,4");
    }

    @Test
    void protectsCellsInsidePad() {
      var pad = world.raisedPadAt(5);
      world.protect(pad);

      stopped("protection");
    }

    @Test
    void refusesFillAboveChangeLimit() {
      world.raisedPadAt(5);
      world.limitChangeTo(1);

      stopped("Height change limit");
    }

    @Test
    void keepsCapturedHeightInsideKeepBox() {
      world.raisedPadAt(5);
      world.keep(Ground.cell(5, GRASS_TOP, 5));

      stopped("Pad 1's level 7 would move ground in Keep area 1, which must stay at Y 5.");
    }

    @Test
    void keepsCapturedHeightAtSurveyEdge() {
      world.raisedPadAt(0);

      stopped("Pad 1's level 7 would move ground at the edge of Area 1, which must stay at Y 5.");
    }

    @Test
    void namesThePadWhoseLevelIsAboveWhatTheSlopesReach() {
      world.raisedPadAt(5, 8);
      world.allowSlopes(1, 4);

      var stop = onlyStop();

      assertTrue(
          stop.reason()
              .startsWith(
                  "Pad 1's level of 8 is above what Area 1's slopes can reach (highest 6)."),
          stop::reason);
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("pads"), 0, new Name("level"))),
          stop.subject());
    }

    @Test
    void namesThePadWhoseLevelIsBelowWhatTheSlopesReach() {
      world.raisedPadAt(5, 2);
      world.allowSlopes(1, 4);

      var stop = onlyStop();

      assertTrue(
          stop.reason()
              .startsWith("Pad 1's level of 2 is below what Area 1's slopes can reach (lowest 4)."),
          stop::reason);
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("pads"), 0, new Name("level"))),
          stop.subject());
    }

    @Test
    void theNamedLevelsAreReachable() {
      world.raisedPadAt(5, 6);
      world.allowSlopes(1, 4);
      assertInstanceOf(Solution.class, world.solve());

      world.raisedPadAt(5, 4);
      world.allowSlopes(1, 4);
      assertInstanceOf(Solution.class, world.solve());
    }

    private org.assemblyengine.authoring.api.Stop onlyStop() {
      var stopped = assertInstanceOf(Stopped.class, world.solve());
      assertEquals(1, stopped.stops().size());
      return stopped.stops().getFirst();
    }

    @Test
    void refusesUnknownStructure() {
      world.captureBlock(7, 10, 7, "example:machine");

      stopped("example:machine");
    }

    @Test
    void refusesUnattachedDataBlock() {
      world.captureBlock(7, 9, 7, "minecraft:bee_nest");

      stopped("a block that can store data in Area 1: minecraft:bee_nest");
    }

    @Test
    void refusesRequiredClearanceOfTreeWithNest() {
      world.raisedPadAt(5);
      world.captureTreeWithNest();

      stopped("tree contains data");
    }

    @Test
    void optionalClearanceRetainsTreeAndLocatesItsRoot() {
      world.captureTreeWithNest();
      world.clearAllVegetation();

      var solution = assertInstanceOf(Solution.class, world.solve());

      assertEquals(1, solution.stops().size());
      var stop = solution.stops().getFirst();
      assertEquals(
          "Vegetation to clear is set to Clear throughout work areas. Clearing this tree could"
              + " disturb a block that can hold data. Details: tree contains data-capable block.",
          stop.reason());
      assertEquals(Ground.cell(5, 6, 5), stop.box());
      assertTrue(solution.summary().contains("vegetation removed 0"), solution::summary);
    }

    @Test
    void rejectsOutOfRangePadLevelAtItsBox() {
      long padLevel = (long) Integer.MAX_VALUE + 1;
      var pad = world.raisedPadAt(5, padLevel);

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      assertEquals(1, stopped.stops().size());
      var stop = stopped.stops().getFirst();
      assertEquals(pad, stop.box());
      assertEquals(
          "Pad level for Pad 1 is "
              + padLevel
              + ", outside the supported range. Details: expected a signed 32-bit integer; got "
              + padLevel
              + ".",
          stop.reason());
    }

    @Test
    void proposedTerrainOutsideEveryAreaNamesNoRow() {
      var ground = world.survey();
      var check = new TerrainCheck(ground, world.grading(ground));
      var outside = new SolvedWriter.Layered(20, 5, GRASS_TOP, GRASS_TOP + 1, 0, List.of());

      var failure = assertThrows(Refusal.class, () -> check.verify(List.of(outside)));

      assertEquals("No Area covers the terrain change at X 20, Z 5.", failure.getMessage());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("areas"))),
          failure.stop().subject());
    }

    @Test
    void refusesVoidInsideFill() {
      var ground = world.survey();
      var check = new TerrainCheck(ground, world.grading(ground));
      var emptyFill = new SolvedWriter.Layered(5, 5, GRASS_TOP, GRASS_TOP + 1, 0, List.of());

      var failure = assertThrows(Refusal.class, () -> check.verify(List.of(emptyFill)));

      assertTrue(
          failure.getMessage().contains("The fill has a gap below its surface."),
          failure::getMessage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"water", "lava", "ice", "seagrass", "kelp"})
    void refusesCutNextToWetColumn(String wet) {
      world.captureBlock(4, GRASS_TOP, 5, "minecraft:" + wet);
      var ground = world.survey();
      var check = new TerrainCheck(ground, world.grading(ground));
      var dryCut = new SolvedWriter.Layered(5, 5, GRASS_TOP, GRASS_TOP - 1, 0, List.of());

      var failure = assertThrows(Refusal.class, () -> check.verify(List.of(dryCut)));

      assertTrue(
          failure.getMessage().contains("The cut touches water, lava or another wet block."),
          failure::getMessage);
    }

    @Test
    void majorityGrassRimOutvotesLoneSandDonor() {
      world.captureBlock(4, GRASS_TOP, 5, "minecraft:sand");
      world.captureBlock(4, GRASS_TOP - 1, 5, "minecraft:sand");
      var ground = world.survey();
      var grade = world.grading(ground);
      int center = ground.at(5, 5);
      var check = new TerrainCheck(ground, grade);
      int[] target = ground.intactTopY.clone();
      target[center] = 6;
      check.verify(Materials.choose(ground, target, grade));
      var sand = new BlockState("minecraft:sand", Map.of());
      var oldBerm =
          new SolvedWriter.Layered(5, 5, 5, 6, 0, List.of(new SolvedWriter.Run(5, 6, sand)));
      var soilFailure = assertThrows(Refusal.class, () -> check.verify(List.of(oldBerm)));
      assertTrue(
          soilFailure.getMessage().contains("The soil should use minecraft:grass_block"),
          soilFailure.getMessage());
    }

    /// The historical berm's actual captured soil does not match its independently voted rim.
    @Test
    void rejectsHistoricalBermWithMinoritySoil() throws IOException {
      world.prepareHistoricalBermSurvey();
      var oldRows = new ArrayList<SolvedWriter.Layered>();
      var path = Path.of("tests/soil/native-berm.txt");
      for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
        if (line.startsWith("#")) {
          continue;
        }
        String[] row = line.split(" ");
        int x = Integer.parseInt(row[0]);
        int z = Integer.parseInt(row[1]);
        world.captureHistoricalColumn(x, z, row[4]);
        int before = Integer.parseInt(row[2]);
        int after = Integer.parseInt(row[3]);
        if (before != after) {
          oldRows.add(new SolvedWriter.Layered(x, z, before, after, 0, historicalRuns(row[5])));
        }
      }

      var ground = world.survey();
      var check = new TerrainCheck(ground, world.grading(ground));

      var refusal = assertThrows(Refusal.class, () -> check.verify(oldRows));

      assertTrue(refusal.getMessage().startsWith("The soil should use"), refusal.getMessage());
    }

    /// Converts the captured operation list into exact one-cell material runs.
    private static List<SolvedWriter.Run> historicalRuns(String changes) {
      var runs = new ArrayList<SolvedWriter.Run>();
      if (!changes.equals("-")) {
        for (String change : changes.split(",")) {
          String[] pair = change.split(":");
          int y = Integer.parseInt(pair[0]);
          var material = new BlockState("minecraft:" + pair[1], Map.of());
          runs.add(new SolvedWriter.Run(y, y, material));
        }
      }
      return runs;
    }
  }

  /// Preserves formation wire order and the geometry of authored bands and faces.
  @Nested
  class FormationAndTerrace {
    @Test
    void opposingFormationFacesSeverGradeAdjacency() {
      var ground = world.survey();
      var grade = world.grading(ground);
      int center = ground.at(5, 5);
      int west = ground.at(4, 5);

      grade.pin(center, 6, 0, 1);
      grade.pin(west, 4, 0, 2);

      assertFalse(grade.linked(center, west, 0));
    }

    private byte[] twoStationFormation() throws IOException {
      var bytes = new ByteArrayOutputStream();
      Formation.builder()
          .face(2, 3, 9, Formation.Side.WEST)
          .column(2, 3, 9, 2)
          .column(-1, 5, 7, 1)
          .writeTo(bytes);
      return bytes.toByteArray();
    }

    @Test
    void formationSortsStationsAndCombinesFaceWithClearance() throws IOException {
      var bytes = twoStationFormation();

      var rows = Formation.read(ByteBuffer.wrap(bytes));

      assertEquals(
          List.of(new Formation.Row(-1, 5, 7, 1, 0), new Formation.Row(2, 3, 9, 2, 1)), rows);
    }

    @Test
    void rejectsTruncatedFormation() throws IOException {
      var prefix = ByteBuffer.wrap(Arrays.copyOf(twoStationFormation(), 10));

      var refusal = assertThrows(IllegalArgumentException.class, () -> Formation.read(prefix));

      assertTrue(refusal.getMessage().contains("length"), refusal::getMessage);
    }

    @Test
    void refusesConflictingStationAndFaceHeights() {
      var station = Formation.builder().column(0, 0, 1, 0);

      var refusal =
          assertThrows(
              IllegalArgumentException.class, () -> station.face(0, 0, 2, Formation.Side.EAST));

      assertTrue(refusal.getMessage().contains("heights disagree"), refusal::getMessage);
    }

    @Test
    void mergesOnlyNarrowBandsAndLeavesRoomForRamp() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      var surface = terracePatchSurface(ground);

      world.traceTerraces(ground, grade, surface);

      // With a minimum width of four the four-column patch stays high; the two-column patch merges.
      assertEquals(12, grade.pinnedTopY[ground.at(8, 9)]);
      assertEquals(10, grade.pinnedTopY[ground.at(24, 9)]);
      // A two-block rise at 1/2 leaves four ramp columns before the lower flat.
      assertFalse(grade.hasPin[ground.at(5, 9)]);
      assertTrue(grade.hasPin[ground.at(4, 9)]);
      assertEquals(10, grade.pinnedTopY[ground.at(4, 9)]);
    }

    @Test
    void omittedSmoothingUsesTheSiteWidth() {
      world.arrangeTerrace(Map.of());
      var ground = world.survey();
      var grade = world.grading(ground);
      var surface = terracePatchSurface(ground);

      world.traceTerraces(ground, grade, surface);

      // The default eight-column width averages away even the four-column high patch.
      assertTrue(grade.hasPin[ground.at(8, 9)]);
      assertEquals(10, grade.pinnedTopY[ground.at(8, 9)]);
    }

    @Test
    void axisTerraceWithoutAnAxisStopsAtItsBox() {
      var box = world.arrangeTerrace(Map.of("shape", 1));

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      var stop = stopped.stops().getFirst();
      assertEquals(box, stop.box());
      assertEquals(
          "Set Edge direction for Terrace 1 when Terrace shape is Straight edges. Choose East to"
              + " west or North to south.",
          stop.reason());
    }

    @Test
    void fractionalStepCannotPlaceBandsAtWholeBlockHeights() {
      var box = world.arrangeTerrace(Map.of("step", new Rational(3, 2)));

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      var stop = stopped.stops().getFirst();
      assertEquals(box, stop.box());
      assertTrue(
          stop.reason().contains("a positive whole block count for Step height"), stop::reason);
    }

    /// Builds one four-column and one two-column high patch on the same flat candidate.
    private static int[] terracePatchSurface(Ground ground) {
      int[] surface = new int[ground.columnCount];
      Arrays.fill(surface, 10);
      for (int i = 0; i < ground.columnCount; i++) {
        int x = ground.worldX[i];
        int z = ground.worldZ[i];
        if (z >= 6 && z <= 12 && (x >= 8 && x <= 11 || x >= 24 && x <= 25)) {
          surface[i] = 12;
        }
      }
      return surface;
    }

    @Test
    void drawnCrestSeversOnlyItsDownhillFace() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = new int[ground.columnCount];
      for (int i = 0; i < ground.columnCount; i++) {
        surface[i] = ground.worldX[i] >= 18 ? 12 : 10;
      }
      var crest = List.of(new Position(16, 0, 2), new Position(16, 0, 18));
      world.drawRetainingCrest(crest, 12);

      world.traceTerraces(ground, grade, surface);

      for (int z = 2; z <= 18; z++) {
        int crestColumn = ground.at(16, z);
        assertEquals(12, grade.pinnedTopY[crestColumn], "crest at z=" + z);
        assertEquals(1, grade.faceMask[crestColumn], "west face at z=" + z);
        assertEquals(10, grade.pinnedTopY[ground.at(15, z)], "west flat at z=" + z);
      }
    }

    @Test
    void stopsAtTerraceWhenAnEdgeReferencesALandform() {
      var terrace = world.arrangeContourTerrace();
      var points = List.of(new Position(16, 0, 2), new Position(16, 0, 18));
      world.referenceLandformAsEdge("hill", points);

      var stopped = assertInstanceOf(Stopped.class, world.solve());

      assertEquals(1, stopped.stops().size());
      var stop = stopped.stops().getFirst();
      assertEquals(terrace, stop.box());
      assertEquals(
          "Terrace edges must name a terrace edge. Could not read Crest level on 'hill'.",
          stop.reason());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("edges"), 0)), stop.subject());
    }

    /// The checker must retain the terrace grade even if the solver's rules are later changed.
    @Test
    void checkerRetainsFrozenTerraceSlope() {
      world.allowSlopes(2);
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] target = ground.intactTopY.clone();
      for (int i = 0; i < ground.columnCount; i++) {
        int distance = Math.max(Math.abs(ground.worldX[i] - 5), Math.abs(ground.worldZ[i] - 5));
        target[i] += Math.max(0, 3 - distance);
      }
      var rows = Materials.choose(ground, target, grade);
      new TerrainCheck(ground, grade).verify(rows);

      Arrays.fill(grade.terraceSlopeByColumn, new Rational(1, 3));
      var check = new TerrainCheck(ground, grade);
      Arrays.fill(grade.terraceSlopeByColumn, null);
      var refusal = assertThrows(Refusal.class, () -> check.verify(rows));

      assertTrue(
          refusal.getMessage().startsWith("The terrain exceeds the Terrace slope of 1/3."),
          refusal.getMessage());
    }
  }

  /// Requires contained source cells, stable banks and biome evidence for each basin.
  @Nested
  class Basin {
    /// The already lined bank and the solid ground under its sand supply capture evidence.
    @Test
    void containmentObservesAnUntouchedBankAndItsBacking() throws Exception {
      world.fitBasin(BasinShape.LAKE);
      for (int y = 3; y <= 5; y++) {
        world.captureBlock(2, y, 3, "minecraft:sand");
      }
      var warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

      var solution = assertInstanceOf(Solution.class, world.solve(warm));

      var store =
          IntactGround.decode(solution.storeFiles().getFirst().data(), solution.data(), 0, 12);
      assertFalse(store.columns.containsKey(Ground.key(2, 3)));
      var observed = world.exactStateReads();
      for (int y = 2; y <= 5; y++) {
        var cell = new Position(2, y, 3);
        assertTrue(observed.contains(cell), cell::toString);
      }
      assertFalse(observed.contains(new Position(2, 1, 3)));
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void warmBasinLowersToExactRepeatableSourcesAndLinedBed(BasinShape shape) throws Exception {
      world.fitBasin(shape);
      var warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

      var first = assertInstanceOf(Solution.class, world.solve(warm));
      var repeat = assertInstanceOf(Solution.class, world.solve(warm));

      assertEquals(first.data(), repeat.data());
      world.acceptSolution(first);
      verifyWaterForms(world.lowerSolved(), shape);
    }

    /// Checks exact source states, lined beds and nonoverlapping writes over the final footprint.
    private static void verifyWaterForms(List<Form> forms, BasinShape shape) {
      var written = new HashMap<Position, String>();
      var sources = new HashSet<Position>();
      for (var form : forms) {
        Box column;
        String block;
        if (form instanceof Form.GuardedSolid solid) {
          column = solid.box();
          var state = solid.part().content();
          block = state.block();
          if (block.equals("minecraft:water")) {
            assertEquals(Map.of("level", "0"), state.properties());
            assertEquals(column.min(), column.max(), "each water source fills one cell");
            sources.add(column.min());
          }
        } else if (form instanceof Form.Removal removal) {
          column = removal.box();
          block = Ground.AIR;
        } else {
          throw new AssertionError(form);
        }
        for (long y = column.min().y(); y <= column.max().y(); y++) {
          var cell = new Position(column.min().x(), y, column.min().z());
          assertNull(written.put(cell, block), () -> "two forms wrote " + cell);
        }
      }

      // A two-wide channel takes the extra column on the right of its walk; a lake includes its
      // border.
      var expected = new HashSet<Position>();
      // Both shapes have surface Y=5 and depth=2, hence a bed at Y=3 and sources at Y=4,5.
      for (int x = shape.min; x <= shape.maxX; x++) {
        for (int z = shape.min; z <= shape.maxZ; z++) {
          var bed = new Position(x, 3, z);
          assertEquals("minecraft:sand", written.get(bed), () -> "bed lining at " + bed);
          for (int y = 4; y <= 5; y++) {
            expected.add(new Position(x, y, z));
          }
        }
      }
      assertEquals(expected, sources);
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void needsCapturedBiome(BasinShape shape) {
      world.fitBasin(shape);

      stopped("biome cannot be read");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void respectsProtection(BasinShape shape) {
      world.fitBasin(shape);
      world.protect(Ground.cell(4, 5, 4));

      stopped("protection");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void refusesGapInBankBeforeMissingBiome(BasinShape shape) {
      world.fitBasin(shape);
      world.captureBlock(shape.min - 1, 4, 4, Ground.AIR);

      stopped("gap in bank");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void refusesGapUnderBed(BasinShape shape) {
      world.fitBasin(shape);
      world.captureBlock(4, 3, 4, Ground.AIR);

      stopped("gap underneath");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void refusesExistingWaterAtBank(BasinShape shape) {
      world.fitBasin(shape);
      world.captureBlock(shape.min - 1, 4, 4, "minecraft:water");

      stopped("Existing water or lava touches the bank");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void refusesChangingExistingWater(BasinShape shape) {
      world.fitBasin(shape);
      world.captureBlock(4, 4, 4, "minecraft:water");

      stopped("would change existing water");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void refusesUnstableBackingUnderSand(BasinShape shape) {
      world.fitBasin(shape);
      world.captureBlock(4, 2, 4, "minecraft:sand");
      world.captureBlock(4, 1, 4, "minecraft:water");

      stopped("gap underneath");
    }

    @ParameterizedTest
    @EnumSource(BasinShape.class)
    void locatesFreezingSource(BasinShape shape) {
      world.fitBasin(shape);
      var cold =
          new EarthworkSolver((x, _, z) ->
              x == 5 && z == 6 ? WaterBodies.Climate.FREEZES : WaterBodies.Climate.STABLE);

      var result = assertInstanceOf(Stopped.class, world.solve(cold));

      assertEquals(Ground.cell(5, 5, 6), result.stops().getFirst().box());
      assertTrue(result.summary().contains("freezes"), result::summary);
      assertEquals(
          Optional.of(new StopSubject(shape.name, new Name("level"))),
          result.stops().getFirst().subject());
    }

    @Test
    void refusesChannelDammedByRoadStation() {
      var shape = world.fitBasin(BasinShape.CHANNEL);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.water = new WaterBodies(ground);
      grade.formation(List.of(new Formation.Row(5, 5, 5, 1, 0)), ground.subject("fits"));
      var refusal =
          assertThrows(Refusal.class, () -> grade.water.add(shape, 5, grade, ground.intactTopY));
      assertTrue(
          refusal.getMessage().contains("crosses a structure. The structure must hold an opening"),
          refusal.getMessage());
    }

    @Test
    void refusesLakeMissingOneSource() {
      var shape = world.fitBasin(BasinShape.LAKE);
      var ground = world.survey();
      var grade = world.grading(ground);
      grade.water = new WaterBodies(ground);
      grade.water.add(shape, 5, grade, ground.intactTopY);
      var check = new TerrainCheck(ground, grade);
      var rows = Materials.choose(ground, grade.clamp(ground.intactTopY), grade);
      var sources = grade.water.sources();
      sources.removeLast();
      var missing =
          assertThrows(
              Refusal.class,
              () ->
                  check.verify(
                      new TerrainEdits(rows, TerrainEdits.Vegetation.NONE, List.of(), sources),
                      (x, y, z) -> WaterBodies.Climate.STABLE));
      assertTrue(
          missing.getMessage().contains("A water source is missing above the bed"),
          missing.getMessage());
    }

    @Test
    void refusesLakeWhenFinishedRoadBreachesBank() {
      var shape = world.fitBasin(BasinShape.LAKE);
      var ground = world.survey();
      var roadGrade = world.grading(ground);
      roadGrade.formation(List.of(new Formation.Row(2, 4, 3, 1, 0)), ground.subject("fits"));
      roadGrade.water = new WaterBodies(ground);
      roadGrade.water.add(shape, 5, roadGrade, ground.intactTopY);
      int[] target = ground.intactTopY.clone();
      target[ground.at(2, 4)] = 3;
      for (int i = 0; i < ground.columnCount; i++) {
        if (roadGrade.water.isBedColumn(i)) {
          target[i] = 3;
        }
      }
      var loweredBank = Materials.choose(ground, target, roadGrade);
      var gap =
          assertThrows(
              Refusal.class,
              () ->
                  new TerrainCheck(ground, roadGrade)
                      .verify(
                          new TerrainEdits(
                              loweredBank,
                              TerrainEdits.Vegetation.NONE,
                              List.of(),
                              roadGrade.water.sources()),
                          (x, y, z) -> WaterBodies.Climate.STABLE));
      assertTrue(gap.getMessage().contains("gap in bank"), gap::getMessage);
      assertEquals(Ground.cell(2, 4, 4), gap.box);
    }
  }

  /// Keeps proposals separate from accepted history and restores retired writes.
  @Nested
  class History {
    /// Models review without mutating accepted bytes until the fixture explicitly accepts a
    /// proposal.
    private final class HistoryJob implements SolveHistory.StoreJob {
      ByteBuffer accepted;
      ByteBuffer pending;
      final Map<Position, BlockState> properties = new HashMap<>();

      @Override
      public Optional<ByteBuffer> accepted() {
        return Optional.ofNullable(accepted);
      }

      @Override
      public BlockState state(int x, int y, int z) {
        var exact = properties.get(new Position(x, y, z));
        return exact != null ? exact : CapturedWorld.originalState(world.block(x, y, z));
      }

      @Override
      public String block(int x, int y, int z) {
        var exact = properties.get(new Position(x, y, z));
        return exact != null ? exact.block() : world.block(x, y, z);
      }

      @Override
      public boolean hasBlockEntity(int x, int y, int z) {
        return false;
      }

      /// Requires the solver to propose history alongside its frozen solution.
      Solution propose() {
        return propose(new EarthworkSolver());
      }

      Solution propose(EarthworkSolver solver) {
        pending = null;
        var outcome = world.solve(solver, this);
        var solution =
            assertInstanceOf(
                Solution.class,
                outcome,
                () -> outcome instanceof Stopped stop ? stop.summary() : "");
        assertEquals(1, solution.storeFiles().size());
        var companion = solution.storeFiles().getFirst();
        assertEquals("grade/ground.aeground", companion.name().path());
        pending = companion.data();
        return solution;
      }

      /// Advances the fixture's accepted store and solution together, as a review would.
      void accept(Solution solution) {
        assertNotNull(pending, "accepted a solution without a companion proposal");
        accepted = pending;
        pending = null;
        world.acceptSolution(solution);
      }

      /// A stopped solve cannot propose replacement history.
      void requireStop(String reason) {
        pending = null;
        var result = world.solve(this);
        var stop = assertInstanceOf(Stopped.class, result);
        assertTrue(stop.summary().contains(reason), stop::summary);
        assertNull(pending, "stopped solve proposed history");
      }

      /// Replays only the accepted forms, honoring each removal's expected block IDs.
      Set<Position> apply() throws Exception {
        var touched = new HashSet<Position>();
        for (var form : world.lowerSolved()) {
          Box column;
          BlockState target;
          List<String> removable;
          if (form instanceof Form.GuardedSolid solid) {
            column = solid.box();
            target = world.plannedState(solid.part().content());
            removable = solid.over();
          } else if (form instanceof Form.Removal removal) {
            column = removal.box();
            target = new BlockState(Ground.AIR, Map.of());
            removable = removal.blocks();
          } else {
            throw new AssertionError(form);
          }

          int x = (int) column.min().x();
          int z = (int) column.min().z();
          for (int y = (int) column.min().y(); y <= column.max().y(); y++) {
            var cell = new Position(x, y, z);
            assertTrue(touched.add(cell), "overlapping history writes at " + cell);
            if (removable.contains(world.block(x, y, z))) {
              world.captureBlock(cell, target.block());
              properties.put(cell, target);
            }
          }
        }
        return touched;
      }
    }

    /// Moving a road keeps reviewed bytes until acceptance, then restores its retired footprint.
    @Test
    void acceptingMovedRoadRestoresRetiredCellsAndKeepsRepeatSolveByteIdentical() throws Exception {
      var host = new HistoryJob();
      world.fitRaisedRoadAt(3);
      var original = host.propose();
      var originalStore = host.pending;

      assertNull(host.accepted);
      assertEquals(original.data(), host.propose().data());
      assertEquals(originalStore, host.pending);
      host.accept(original);
      var oldWrites = host.apply();
      assertEquals("minecraft:grass_block", world.block(3, 7, 5));
      stopped("matching accepted intact-ground store unavailable");

      world.fitRaisedRoadAt(7);
      var moved = host.propose();
      var movedStore = host.pending;
      assertEquals(originalStore, host.accepted, "proposal replaced accepted bytes before review");
      assertEquals(moved.data(), host.propose().data());
      assertEquals(movedStore, host.pending);
      refusesUnrestorableOrUnpairedHistory(host, original, originalStore);

      host.accept(host.propose());
      var newWrites = host.apply();
      assertTrue(newWrites.containsAll(oldWrites), "retired writes must be restored");
      assertEquals("minecraft:grass_block", world.block(7, 7, 5));
      for (var retired : oldWrites) {
        int y = (int) retired.y();
        var restored = host.state((int) retired.x(), y, (int) retired.z());
        assertEquals(intactBlock(y), restored.block(), () -> "retired cell " + retired);
      }

      assertRepeatedProposal(host, new EarthworkSolver());
    }

    @Test
    void openingAChannelRetiresFormerFillAndKeepsProposalBytes() throws Exception {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((x, y, z) -> WaterBodies.Climate.STABLE);
      var headroom = new Position(4, 6, 5);
      var source = new Position(4, 5, 5);
      world.fitRoadOnly(channelRoad());
      world.allowSlopes(3);
      host.accept(host.propose());
      host.apply();
      assertFalse(Ground.air(host.state(4, 6, 5).block()));

      var openedRoad = channelRoad();
      for (int x = 4; x <= 5; x++) {
        for (int z = 5; z <= 6; z++) {
          openedRoad.opening(x, z, 4, 6);
        }
      }
      world.fitRoadAndChannel(openedRoad);
      var opened = host.propose(warm);
      var proposedStore = host.pending;
      assertEquals(opened.data(), host.propose(warm).data());
      assertEquals(proposedStore, host.pending);
      host.accept(opened);
      var written = host.apply();

      assertTrue(written.contains(headroom));
      assertTrue(written.contains(source));
      assertEquals("minecraft:grass_block", host.state(4, 8, 5).block());
      assertEquals(Ground.AIR, host.state(4, 6, 5).block());
      assertEquals(new BlockState("minecraft:water", Map.of("level", "0")), host.state(4, 5, 5));
      assertRepeatedProposal(host, warm);
    }

    /// Proposal bytes stay stable for the same capture, including after a restoration has applied.
    private void assertRepeatedProposal(HistoryJob host, EarthworkSolver solver) {
      var first = host.propose(solver);
      var store = host.pending;
      assertEquals(first.data(), host.propose(solver).data());
      assertEquals(store, host.pending);
    }

    /// A road strip wide enough for the channel to cross four of its columns.
    private static Formation.Builder channelRoad() {
      var road = Formation.builder();
      for (int x = 2; x <= 7; x++) {
        for (int z = 5; z <= 6; z++) {
          road.column(x, z, 8, 1);
        }
      }
      return road;
    }

    /// A write that stays in the design must still reject an independent world change.
    @Test
    void aChangedCellStillInTheFootprintStopsTheNextSolve() throws Exception {
      var host = new HistoryJob();
      world.fitRaisedRoadAt(3);
      host.accept(host.propose());
      var written = host.apply();
      var changed = new Position(3, 7, 5);
      assertTrue(written.contains(changed));
      host.properties.remove(changed);
      world.captureBlock(changed, "minecraft:bricks");

      var stop = historyStop(host);

      assertTrue(stop.reason().contains("changed since accepted earthwork"), stop::reason);
      assertEquals(Ground.cell(3, 7, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("solved"))), stop.subject());
    }

    /// An unapplied former write must not erase the original when its restoration is applied.
    @Test
    void retiringAnUnappliedRoadLeavesOriginalGroundIntact() throws Exception {
      var host = new HistoryJob();
      world.fitRaisedRoadAt(3);
      host.accept(host.propose());
      world.fitNothing();

      host.accept(host.propose());
      var restored = host.apply();

      assertTrue(restored.isEmpty());
      assertEquals(Ground.AIR, host.state(3, 7, 5).block());
    }

    /// Requires both reviewed files and refuses if an old write cannot be safely restored.
    private void refusesUnrestorableOrUnpairedHistory(
        HistoryJob host, Solution original, ByteBuffer originalStore) {
      var oldTop = new Position(3, 7, 5);
      var former = host.properties.remove(oldTop);
      world.captureBlock(oldTop, "minecraft:bricks");
      host.requireStop("changed since accepted earthwork");
      host.properties.put(oldTop, former);
      world.captureBlock(oldTop, former.block());

      world.protect(Ground.cell(3, 7, 5));
      host.requireStop("protection");
      world.clearProtections();

      host.accepted = null;
      host.requireStop("matching accepted intact-ground store unavailable");
      host.accepted = originalStore;
      world.clearAcceptedSolution();
      host.requireStop("without its solved file");
      world.acceptSolution(original);
    }

    private static final String HISTORY_DETAILS =
        " Details: history write outside areas or inside keep/protection.";

    /// Orders retired cells as the restore visits them: by column key, then by height.
    private static final Comparator<Position> RESTORE_ORDER =
        Comparator.comparingLong(Position::x)
            .thenComparingLong(Position::z)
            .thenComparingLong(Position::y);

    private Stop historyStop(HistoryJob host) {
      return historyStop(host, new EarthworkSolver());
    }

    private Stop historyStop(HistoryJob host, EarthworkSolver solver) {
      host.pending = null;
      var stopped = assertInstanceOf(Stopped.class, world.solve(solver, host));
      assertEquals(1, stopped.stops().size());
      assertNull(host.pending, "stopped solve proposed history");
      return stopped.stops().getFirst();
    }

    /// The Saved solution wrote the road, and the design now fits nothing, so every cell it wrote
    /// must be restored by the next solve.
    private Set<Position> retireTheAcceptedRoad(HistoryJob host) throws Exception {
      world.fitRaisedRoadAt(3);
      host.accept(host.propose());
      var retired = host.apply();
      world.fitNothing();
      return retired;
    }

    /// Raising an Area's floor above a cell the Saved solution wrote stops the restore. The stop
    /// must name that Area and its Box, as it does when the new solution itself writes there.
    @Test
    void anAreaFloorAboveARetiredWriteNamesTheAreaAndItsBox() throws Exception {
      var host = new HistoryJob();
      var retired = retireTheAcceptedRoad(host);
      int floor = retired.stream().mapToInt(cell -> (int) cell.y()).min().orElseThrow() + 1;
      world.limitAreaTo(new Box(new Position(0, floor, 0), new Position(10, 12, 10)));

      var stop = historyStop(host);

      var first =
          retired.stream().filter(cell -> cell.y() < floor).min(RESTORE_ORDER).orElseThrow();
      assertEquals(
          "The terrain change at Y "
              + first.y()
              + " is below Area 1, which starts at Y "
              + floor
              + "."
              + HISTORY_DETAILS,
          stop.reason());
      assertEquals(Ground.cell((int) first.x(), (int) first.y(), (int) first.z()), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("areas"), 0, new Name("box"))),
          stop.subject());
    }

    @Test
    void aPropertyOnlyEditStopsBothRewritingAndRetiringAuthoredGrass() throws Exception {
      var host = new HistoryJob();
      var cell = new Position(3, 7, 5);
      world.fitRaisedRoadAt(3);
      host.accept(host.propose());
      assertTrue(host.apply().contains(cell));
      host.properties.put(cell, new BlockState("minecraft:grass_block", Map.of("snowy", "false")));
      host.accept(host.propose());

      var snowy = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
      host.properties.put(cell, snowy);
      var active = historyStop(host);
      world.fitNothing();
      var retired = historyStop(host);

      assertEquals(Ground.cell(3, 7, 5), active.box());
      assertEquals(active, retired);
      assertTrue(retired.reason().contains("snowy=true"), retired::reason);
      assertEquals(snowy, host.state(3, 7, 5));
    }

    @Test
    void replayUsesTheSavedTerrainDefaultAfterTheRegistryDefaultChanges() throws Exception {
      var host = new HistoryJob();
      var cell = new Position(3, 7, 5);
      var grass = "minecraft:grass_block";
      var snowy = new BlockState(grass, Map.of("snowy", "true"));
      var bareOfSnow = new BlockState(grass, Map.of("snowy", "false"));
      world.fitRaisedRoadAt(3);
      world.setDefaultState(snowy);
      var solution = host.propose();
      var intact = IntactGround.decode(host.pending, solution.data(), 0, 12);
      var column = intact.columns.get(Ground.key(3, 5));
      assertEquals(snowy, column.writes().get(7).target());
      host.accept(solution);
      host.apply();

      world.setDefaultState(bareOfSnow);
      assertEquals(snowy, host.state(3, 7, 5));
      host.propose();
      host.properties.put(cell, bareOfSnow);
      var refused = historyStop(host);

      assertEquals(Ground.cell(3, 7, 5), refused.box());
      assertTrue(refused.reason().contains("changed since accepted earthwork"), refused::reason);
    }

    @Test
    void flowingWaterAtAFormerSourceStopsRestoration() throws Exception {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((x, y, z) -> WaterBodies.Climate.STABLE);
      var cell = new Position(4, 5, 5);
      world.fitBasin(BasinShape.CHANNEL);
      host.accept(host.propose(warm));
      assertTrue(host.apply().contains(cell));
      assertEquals(WaterBodies.SOURCE, host.state(4, 5, 5));
      host.propose(warm);

      var flowing = new BlockState("minecraft:water", Map.of("level", "1"));
      host.properties.put(cell, flowing);
      world.fitNothing();
      var refusal = historyStop(host);

      assertEquals(Ground.cell(4, 5, 5), refusal.box());
      assertTrue(refusal.reason().contains("level=1"), refusal::reason);
      assertEquals(flowing, host.state(4, 5, 5));
    }

    @Test
    void anAcceptedButUnappliedLiningRetainsTheAppliedLiningAsEvidence() throws Exception {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((x, y, z) -> WaterBodies.Climate.STABLE);
      world.captureBlock(4, 3, 5, "minecraft:dirt");
      world.fitBasin(BasinShape.CHANNEL, "minecraft:clay");
      host.accept(host.propose(warm));
      host.apply();
      assertEquals("minecraft:clay", host.state(4, 3, 5).block());

      world.fitBasin(BasinShape.CHANNEL, "minecraft:stone");
      var proposed = host.propose(warm);
      host.accept(proposed);
      var repeated = host.propose(warm);

      assertEquals("minecraft:clay", host.state(4, 3, 5).block());
      assertEquals(proposed.data(), repeated.data());
      host.accept(repeated);
      host.apply();
      assertEquals("minecraft:stone", host.state(4, 3, 5).block());
    }

    @Test
    void aGapInNeverAuthoredBedBackingStopsTheSameSolveWithOrWithoutHistory() {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);
      world.fitBasin(BasinShape.LAKE);
      var solution = host.propose(warm);
      host.accept(solution);
      var column =
          IntactGround.decode(host.accepted, solution.data(), 0, 12).columns.get(Ground.key(3, 3));
      assertEquals(Set.of(3, 4, 5), column.writes().keySet());

      world.captureBlock(3, 2, 3, Ground.AIR);
      var withHistory = historyStop(host, warm);
      world.clearAcceptedSolution();
      var fresh = assertInstanceOf(Stopped.class, world.solve(warm));

      assertEquals(Ground.cell(3, 2, 3), withHistory.box());
      assertTrue(withHistory.reason().contains("gap underneath"), withHistory::reason);
      assertEquals(List.of(withHistory), fresh.stops());
    }

    @Test
    void aNewlyLinedElevationKeepsItsExactOriginalBesideOlderSourceWrites() throws Exception {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);
      var bed = new Position(3, 3, 3);
      var surface = new Position(3, 5, 3);
      var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
      var surfaceGrass = new BlockState(grass.block(), Map.of("snowy", "false"));
      host.properties.put(surface, surfaceGrass);
      world.fitBasin(BasinShape.LAKE, "minecraft:stone");
      host.accept(host.propose(warm));
      assertFalse(host.apply().contains(bed));

      world.captureBlock(bed, grass.block());
      host.properties.put(bed, grass);
      var lined = host.propose(warm);
      var column =
          IntactGround.decode(host.pending, lined.data(), 0, 12).columns.get(Ground.key(3, 3));

      assertEquals(List.of(3, 4, 5), List.copyOf(column.writes().keySet()));
      assertEquals(new BlockState("minecraft:stone", Map.of()), column.writes().get(3).target());
      assertEquals(grass, column.original(3));
      assertEquals(grass, column.writes().get(3).witnessed());
      assertEquals(new BlockState("minecraft:dirt", Map.of()), column.original(4));
      assertEquals(surfaceGrass, column.original(5));
      assertEquals(WaterBodies.SOURCE, column.writes().get(5).witnessed());
      host.accept(lined);
      assertTrue(host.apply().contains(bed));
      world.fitNothing();
      host.accept(host.propose(warm));
      assertTrue(host.apply().contains(bed));
      assertEquals(grass, host.state(3, 3, 3));
    }

    @Test
    void retiringAFittedBasinRestoresEverySourceOverOriginalSolid() throws Exception {
      var host = new HistoryJob();
      var warm = new EarthworkSolver((x, y, z) -> WaterBodies.Climate.STABLE);
      var originalGrass = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
      var dirt = new BlockState("minecraft:dirt", Map.of());
      for (int x = 4; x <= 5; x++) {
        for (int z = 4; z <= 7; z++) {
          host.properties.put(new Position(x, 5, z), originalGrass);
        }
      }
      world.fitBasin(BasinShape.CHANNEL);
      host.accept(host.propose(warm));
      host.apply();
      var sources =
          host.properties.entrySet().stream()
              .filter(entry -> entry.getValue().equals(WaterBodies.SOURCE))
              .map(Map.Entry::getKey)
              .sorted(RESTORE_ORDER)
              .toList();
      assertEquals(16, sources.size());

      world.fitNothing();
      host.accept(host.propose(warm));
      host.apply();

      for (var source : sources) {
        var restored = host.state((int) source.x(), (int) source.y(), (int) source.z());
        assertEquals(source.y() == 5 ? originalGrass : dirt, restored, source::toString);
      }
    }

    /// Narrowing an Area so it no longer covers a retired column leaves no Area row to change.
    @Test
    void aRetiredWriteOutsideEveryAreaNamesOnlyTheAreas() throws Exception {
      var host = new HistoryJob();
      var retired = retireTheAcceptedRoad(host);
      int west = retired.stream().mapToInt(cell -> (int) cell.x()).min().orElseThrow() + 1;
      world.limitAreaTo(new Box(new Position(west, 0, 0), new Position(10, 12, 10)));

      var stop = historyStop(host);

      var first = retired.stream().filter(cell -> cell.x() < west).min(RESTORE_ORDER).orElseThrow();
      assertEquals(
          "No Area covers the terrain change at X "
              + first.x()
              + ", Z "
              + first.z()
              + "."
              + HISTORY_DETAILS,
          stop.reason());
      assertEquals(Ground.cell((int) first.x(), (int) first.y(), (int) first.z()), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("areas"))), stop.subject());
    }

    /// A Keep area drawn over a retired write names the Keep area and its Box.
    @Test
    void aRetiredWriteInsideAKeepAreaNamesTheKeepAreaAndItsBox() throws Exception {
      var host = new HistoryJob();
      var retired = retireTheAcceptedRoad(host);
      var kept = retired.stream().min(RESTORE_ORDER).orElseThrow();
      world.keep(
          new Box(new Position(kept.x(), 0, kept.z()), new Position(kept.x(), 12, kept.z())));

      var stop = historyStop(host);

      var first =
          retired.stream()
              .filter(cell -> cell.x() == kept.x() && cell.z() == kept.z())
              .min(RESTORE_ORDER)
              .orElseThrow();
      assertEquals(
          "The terrain change is blocked by Keep area 1." + HISTORY_DETAILS, stop.reason());
      assertEquals(Ground.cell((int) first.x(), (int) first.y(), (int) first.z()), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("keep"), 0, new Name("box"))),
          stop.subject());
    }

    /// Clearance-only columns retain all original state properties, not just a block ID.
    @Test
    void retiringTreeClearanceRestoresExactTrunkAxis() throws Exception {
      var host = new HistoryJob();
      var cell = new Position(6, 6, 5);
      var trunk = new BlockState("minecraft:oak_log", Map.of("axis", "x"));
      host.properties.put(cell, trunk);
      world.captureBlock(cell, trunk.block());
      world.clearAllVegetation();
      host.accept(host.propose());
      assertEquals(Set.of(cell), host.apply());
      assertEquals(Ground.AIR, world.block(6, 6, 5));

      world.clearOnlyObstructingVegetation();
      host.accept(host.propose());
      assertEquals(Set.of(cell), host.apply());
      assertEquals(trunk, host.state(6, 6, 5));
    }

    /// A proposed store records every column of the area with the intact height the solve read.
    @Test
    void aProposedStoreRecordsTheGroundTheSolveSurveyed() throws Exception {
      var host = new HistoryJob();
      world.fitRaisedRoadAt(3);

      var solution = host.propose();

      var ground = IntactGround.decode(host.pending, solution.data(), 0, 12);
      assertEquals(11 * 11, ground.survey.size());
      for (int x = 0; x <= 10; x++) {
        for (int z = 0; z <= 10; z++) {
          assertEquals(
              new IntactGround.SurveyColumn(
                  CapturedWorld.GRASS_TOP, CapturedWorld.GRASS_TOP, false, false),
              ground.survey.get(Ground.key(x, z)),
              x + ", " + z);
        }
      }
    }

    private byte[] goldenStore() throws IOException {
      return hexStore("tests/store/v4.hex");
    }

    private byte[] hexStore(String path) throws IOException {
      return HexFormat.of()
          .parseHex(Files.readString(Path.of(path), StandardCharsets.UTF_8).strip());
    }

    private ByteBuffer pairedSolution() {
      return ByteBuffer.wrap("solved".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void storeWithoutAnElementNameRetainsOriginalStatesAndRetiredWrites() throws IOException {
      byte[] wire = goldenStore();
      var solved = pairedSolution();

      var ground = IntactGround.decode(ByteBuffer.wrap(wire), solved, -1, 0);
      var column = ground.columns.get(Ground.key(-5, 8));
      var trunk = new BlockState("minecraft:oak_log", Map.of("axis", "x"));

      assertEquals(trunk, column.original(-1));
      assertEquals(Ground.AIR, column.original(0).block());
      assertEquals(Ground.AIR, column.writes().get(-1).target().block());
      assertEquals(trunk, column.writes().get(-1).witnessed());
      assertEquals(
          Map.of(
              Ground.key(-6, 8), new IntactGround.SurveyColumn(-1, 0, true, false),
              Ground.key(-5, 8), new IntactGround.SurveyColumn(-1, -1, false, false)),
          ground.survey);
      assertEquals(ByteBuffer.wrap(wire), ground.encode(solved));
    }

    /// Sites accepted before the survey was recorded keep solving from their history.
    @Test
    void aVersionTwoStoreKeepsItsHistoryWithoutASurvey() throws IOException {
      byte[] wire = hexStore("tests/store/v2.hex");

      var ground = IntactGround.decode(ByteBuffer.wrap(wire), pairedSolution(), -1, 0);

      var column = ground.columns.get(Ground.key(-5, 8));
      assertEquals(Ground.AIR, column.writes().get(-1).target().block());
      assertTrue(ground.survey.isEmpty());
    }

    @Test
    void aVersionThreeStoreKeepsItsHistoryAndIntactTops() throws IOException {
      byte[] wire = hexStore("tests/store/v3.hex");

      var ground = IntactGround.decode(ByteBuffer.wrap(wire), pairedSolution(), -1, 0);

      assertEquals(
          Ground.AIR, ground.columns.get(Ground.key(-5, 8)).writes().get(-1).target().block());
      assertEquals(-1, ground.survey.get(Ground.key(-6, 8)).intact());
    }

    @Test
    void refusesVersionOneEvenWithAValidChecksum() throws IOException {
      byte[] wire = goldenStore();
      wire[4] = 1;
      var checksum = new CRC32();
      checksum.update(wire, 0, wire.length - Integer.BYTES);
      ByteBuffer.wrap(wire).putInt(wire.length - Integer.BYTES, (int) checksum.getValue());

      var refusal =
          assertThrows(
              IllegalArgumentException.class,
              () -> IntactGround.decode(ByteBuffer.wrap(wire), pairedSolution(), -1, 0));
      assertTrue(refusal.getMessage().contains("unsupported header"), refusal::getMessage);
    }

    @Test
    void rejectsEveryTruncatedStorePrefix() throws IOException {
      byte[] wire = goldenStore();
      var solved = pairedSolution();

      for (int length = 0; length < wire.length; length++) {
        var prefix = ByteBuffer.wrap(wire, 0, length);
        var refusal =
            assertThrows(
                IllegalArgumentException.class,
                () -> IntactGround.decode(prefix, solved, -1, 0),
                "prefix of " + length + " bytes");
        assertTrue(refusal.getMessage().contains("store"), refusal::getMessage);
      }
    }

    @Test
    void refusesStorePairedWithDifferentSolution() throws IOException {
      var wire = ByteBuffer.wrap(goldenStore());
      var differentSolution = ByteBuffer.allocate(0);

      var refusal =
          assertThrows(
              IllegalArgumentException.class,
              () -> IntactGround.decode(wire, differentSolution, -1, 0));

      assertTrue(refusal.getMessage().contains("does not match solved"), refusal::getMessage);
    }
  }
}
