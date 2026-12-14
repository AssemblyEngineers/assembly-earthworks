package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Each line kind rounds its corners by its `radius`, one entry for each corner between its first
/// and last point, and lays the cells the Engine's walked path lays for the same corners. A radius
/// list it cannot use stops the solve at the member, never trimmed, padded or clamped.
final class RadiusTest {
  private static final String WATER = "minecraft:water";
  private static final int BED_Y = 3;
  private static final int LEVEL = 5;

  /// A quarter turn inside the captured plain, which spans x and z 0 to 10, with room for banks.
  private static final List<Position> QUARTER_TURN =
      List.of(new Position(1, 0, 2), new Position(8, 0, 2), new Position(8, 0, 9));

  /// Two turns inside the captured plain, so two corners each take their own radius.
  private static final List<Position> U_TURN =
      List.of(
          new Position(1, 0, 2),
          new Position(8, 0, 2),
          new Position(8, 0, 8),
          new Position(2, 0, 8));

  /// A turn in the captured plain for a ridge or valley that tapers two cells each side.
  private static final List<Position> SURVEYED_TURN =
      List.of(new Position(1, 0, 1), new Position(5, 0, 5), new Position(9, 0, 1));

  private static final Name RADIUS = new Name("radius");

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  /// The Engine's walked path through the corners, with these radii at the corners between the
  /// ends.
  private static Path enginePath(List<Position> corners, long... inner) {
    var radii = new ArrayList<Long>();
    radii.add(0L);
    for (long radius : inner) {
      radii.add(radius);
    }
    radii.add(0L);
    return new Path(corners, radii, Path.Laying.WALKED);
  }

  /// A curved channel's water lies on the Engine's band and is held on every side.
  @Nested
  class CurvedChannel {
    @Test
    void curvedChannelHoldsWaterOnTheEnginesBandForTheSameCorners() throws Exception {
      world.fitChannel(QUARTER_TURN, 3, List.of(4L));
      world.allowSlopes(3);
      var band = plan(enginePath(QUARTER_TURN, 4).band(-1, 1));

      var changed = world.apply(solved(world.solve(warm)));

      assertNotEquals(band, plan(Line.sharp(QUARTER_TURN).cells(3)), "the radius rounds");
      assertEquals(water(band), waterCells(changed));
      assertWatertight(changed, band);
    }

    @Test
    void eachRadiusRoundsItsOwnCornerInOrder() throws Exception {
      world.fitChannel(U_TURN, 3, List.of(3L, 1L));
      world.allowSlopes(3);
      var band = plan(enginePath(U_TURN, 3, 1).band(-1, 1));

      var changed = world.apply(solved(world.solve(warm)));

      assertNotEquals(band, plan(enginePath(U_TURN, 1, 3).band(-1, 1)), "the order matters");
      assertEquals(water(band), waterCells(changed));
      assertWatertight(changed, band);
    }

    @Test
    void zeroRadiiLayTheSameChannelAsNoRadius() throws Exception {
      world.fitChannel(QUARTER_TURN, 3, null);
      world.allowSlopes(3);
      var sharp = world.apply(solved(world.solve(warm)));
      world.fitChannel(QUARTER_TURN, 3, List.of(0L));

      var zero = world.apply(solved(world.solve(warm)));

      assertEquals(sharp, zero);
    }

    /// The cells of the band's columns from above the bed to the water level.
    private static Set<Position> water(Set<Position> band) {
      var cells = new HashSet<Position>();
      for (var column : band) {
        for (int y = BED_Y + 1; y <= LEVEL; y++) {
          cells.add(new Position(column.x(), y, column.z()));
        }
      }
      return cells;
    }

    /// Every cell the solution fills with water, at any height.
    private static Set<Position> waterCells(Map<Position, String> changed) {
      var cells = new HashSet<Position>();
      for (var cell : changed.entrySet()) {
        if (cell.getValue().equals(WATER)) {
          cells.add(cell.getKey());
        }
      }
      return cells;
    }

    /// Every cell of the band holds water from the bed to the level, and each face of that water
    /// meets water or a solid block.
    private void assertWatertight(Map<Position, String> changed, Set<Position> band) {
      int[][] sides = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};
      for (var column : band) {
        int x = (int) column.x();
        int z = (int) column.z();
        assertTrue(isSolid(at(changed, x, BED_Y, z)), "bed under " + column);
        for (int y = BED_Y + 1; y <= LEVEL; y++) {
          assertEquals(WATER, at(changed, x, y, z), "water at " + x + "," + y + "," + z);
          for (int[] side : sides) {
            String next = at(changed, x + side[0], y + side[1], z + side[2]);
            assertTrue(
                next.equals(WATER) || isSolid(next),
                "water at " + x + "," + y + "," + z + " leaks into " + next);
          }
        }
      }
    }

    private String at(Map<Position, String> changed, int x, int y, int z) {
      var cell = new Position(x, y, z);
      return changed.containsKey(cell) ? changed.get(cell) : world.block(x, y, z);
    }

    private static boolean isSolid(String block) {
      return !Ground.air(block) && !block.equals(WATER);
    }
  }

  /// A curved ridge or valley tapers over the Engine's band for the same corners.
  @Nested
  class CurvedLandform {
    @Test
    void curvedRidgeRisesOverTheEnginesBandForTheSameCorners() {
      assertTapersOverTheEnginesBand(CapturedWorld.RIDGE, 1);
    }

    @Test
    void curvedValleyFallsOverTheEnginesBandForTheSameCorners() {
      assertTapersOverTheEnginesBand(CapturedWorld.VALLEY, -1);
    }

    /// Lays a ridge or valley two cells wide around a radius-3 turn and compares each column with
    /// the taper over the Engine's band.
    private void assertTapersOverTheEnginesBand(int shape, int direction) {
      world.allowSlopes(1);
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = ground.intactTopY.clone();
      int[] expected = taper(ground, enginePath(SURVEYED_TURN, 3).band(-2, 2), direction);
      int[] sharp = taper(ground, Line.sharp(SURVEYED_TURN).reach(2), direction);
      var form = CapturedWorld.lineLandform(shape, SURVEYED_TURN, List.of(3L), 2, 2);

      Surface.landform(ground, form, 0, surface, grade);

      assertNotEquals(List.of(sharp), List.of(expected), "the radius rounds");
      for (int column = 0; column < ground.columnCount; column++) {
        assertEquals(
            expected[column],
            surface[column],
            "column " + ground.worldX[column] + ", " + ground.worldZ[column]);
      }
    }

    /// The intact ground moved by `2 - abs(across)` at each cell of a band, up or down.
    private static int[] taper(Ground ground, List<BandCell> band, int direction) {
      int[] heights = ground.intactTopY.clone();
      for (var cell : band) {
        int column = ground.at(cell.at().x(), cell.at().z());
        if (column >= 0) {
          heights[column] =
              ground.intactTopY[column] + direction * (int) (2 - Math.abs(cell.across()));
        }
      }
      return heights;
    }
  }

  /// A curved drawn crest pins the Engine's walk for the same corners.
  @Nested
  class CurvedTerraceEdge {
    @Test
    void curvedDrawnCrestPinsTheEnginesWalkForTheSameCorners() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = new int[ground.columnCount];
      for (int i = 0; i < ground.columnCount; i++) {
        surface[i] = ground.worldX[i] >= 18 ? 12 : 10;
      }
      var crest = List.of(new Position(14, 0, 2), new Position(14, 0, 12), new Position(20, 0, 18));
      world.drawRetainingCrest(crest, List.of(5L), 12);
      var walk = plan(enginePath(crest, 5).band(0, 0));

      world.traceTerraces(ground, grade, surface);

      assertNotEquals(walk, plan(Line.sharp(crest).cells(1)), "the radius rounds");
      var pinned = new HashSet<Position>();
      var faces = new HashSet<Position>();
      for (int column = 0; column < ground.columnCount; column++) {
        var at = new Position(ground.worldX[column], 0, ground.worldZ[column]);
        if (walk.contains(at)) {
          assertEquals(12, grade.pinnedTopY[column], at.toString());
          pinned.add(at);
        }
        if (grade.faceMask[column] != 0) {
          faces.add(at);
        }
      }
      assertEquals(walk, pinned);
      assertTrue(walk.containsAll(faces), "a face off the line: " + faces);
    }
  }

  /// A radius list a line cannot use stops the solve at the member.
  @Nested
  class Findings {
    @Test
    void channelWithMoreRadiiThanInnerCornersStopsAtItsRadius() {
      world.fitChannel(QUARTER_TURN, 2, List.of(3L, 1L));

      var stop = onlyStop(world.solve(warm));

      assertEquals(
          "Corner radii for canal hold 2 entries, but its 3 Water body points have 1 corner"
              + " between the first and the last. Give one radius for each, or leave Corner radii"
              + " blank.",
          stop.reason());
      assertEquals(Optional.of(member("canal")), stop.subject());
    }

    @Test
    void ridgeWithNoRadiusForItsCornerStopsAtItsRadius() {
      var ground = world.survey();
      var grade = world.grading(ground);
      var form = CapturedWorld.lineLandform(CapturedWorld.RIDGE, SURVEYED_TURN, List.of(), 1, 2);

      var stop = refusal(() -> Surface.landform(ground, form, 0, ground.intactTopY.clone(), grade));

      assertTrue(
          stop.reason().contains("hold 0 entries, but its 3 Landform points"), stop.reason());
      assertEquals(Optional.of(member("ridge")), stop.subject());
    }

    @Test
    void crestWithTooManyRadiiStopsAtItsRadius() {
      world.arrangeContourTerrace();
      var straight = List.of(new Position(16, 0, 2), new Position(16, 0, 18));
      world.drawRetainingCrest(straight, List.of(2L), 8);

      var stop = onlyStop(world.solve());

      assertTrue(
          stop.reason().contains("hold 1 entry, but its 2 Crest points have 0 corners"),
          stop.reason());
      assertEquals(Optional.of(member("crest")), stop.subject());
    }

    @Test
    void negativeRadiusStopsAtItsEntry() {
      world.fitChannel(QUARTER_TURN, 2, List.of(-3L));

      var stop = onlyStop(world.solve(warm));

      assertEquals(
          "Corner radius 1 for canal is -3 blocks. Use 0 for a sharp corner or a positive radius.",
          stop.reason());
      assertEquals(Optional.of(entry("canal", 0)), stop.subject());
    }

    @Test
    void radiusPastTheEnginesBoundStopsAtItsEntryWithoutClamping() {
      var corners =
          List.of(
              new Position(1, 0, 2),
              new Position(8, 0, 2),
              new Position(8, 0, 9),
              new Position(2, 0, 9));
      world.fitChannel(corners, 1, List.of(0L, CornerRadii.MAX_RADIUS + 1));

      var stop = onlyStop(world.solve(warm));

      assertEquals(
          "Corner radius 2 for canal is 33554433 blocks, above the 33554432 blocks a line can be"
              + " rounded by.",
          stop.reason());
      assertEquals(Optional.of(entry("canal", 1)), stop.subject());
    }

    @Test
    void radiusAtTheEnginesBoundReachesThePathUnchanged() {
      var channel = world.fitChannel(U_TURN, 1, List.of(0L, CornerRadii.MAX_RADIUS));
      var where = world.survey().bounds;

      var radii = CornerRadii.read(channel, U_TURN.size(), "Water body points", where);

      assertEquals(List.of(0L, 0L, CornerRadii.MAX_RADIUS, 0L), radii);
    }

    @Test
    void ridgeRadiusTooLargeForItsLegsStopsAtTheRadiiNotThePoints() {
      var ground = world.survey();
      var grade = world.grading(ground);
      var form = CapturedWorld.lineLandform(CapturedWorld.RIDGE, SURVEYED_TURN, List.of(50L), 1, 2);

      var stop = refusal(() -> Surface.landform(ground, form, 0, ground.intactTopY.clone(), grade));

      assertEquals(
          "The line through Landform points for ridge with its Corner radii cannot be laid with"
              + " Taper distance 2 blocks for Landform shape Ridge.",
          stop.reason());
      assertEquals(Optional.of(member("ridge")), stop.subject());
    }

    @Test
    void crestRadiusTooLargeForItsLegsStopsAtTheRadiiNotThePoints() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = new int[ground.columnCount];
      for (int i = 0; i < ground.columnCount; i++) {
        surface[i] = ground.worldX[i] >= 18 ? 12 : 10;
      }
      var crest = List.of(new Position(14, 0, 2), new Position(14, 0, 12), new Position(20, 0, 18));
      world.drawRetainingCrest(crest, List.of(50L), 12);

      var stop = refusal(() -> world.traceTerraces(ground, grade, surface));

      assertEquals(
          "The path through Crest points with its Corner radii cannot be laid as a line.",
          stop.reason());
      assertEquals(Optional.of(member("crest")), stop.subject());
    }

    @Test
    void radiusTooLargeForItsLegsStopsAtTheRadiiNotThePoints() {
      world.fitChannel(QUARTER_TURN, 2, List.of(20L));

      var stop = onlyStop(world.solve(warm));

      assertEquals(
          "The channel line through Water body points for canal with its Corner radii cannot be"
              + " laid 2 columns wide.",
          stop.reason());
      assertEquals(Optional.of(member("canal")), stop.subject());
    }

    @Test
    void lakeWithRadiiStopsAtItsRadius() {
      world.fitLake(List.of());

      var stop = onlyStop(world.solve(warm));

      assertEquals(
          "Corner radii for pond must be left blank for Water body shape Lake or pond, whose"
              + " outline has no corners to round.",
          stop.reason());
      assertEquals(Optional.of(member("pond")), stop.subject());
    }

    @ParameterizedTest
    @CsvSource({"0, hill, Hill", "2, bowl, Bowl"})
    void outlineLandformWithRadiiStopsAtItsRadius(int shape, String name, String label) {
      var ground = world.survey();
      var grade = world.grading(ground);
      var outline = List.of(new Position(2, 0, 2), new Position(8, 0, 2), new Position(5, 0, 8));
      var form = CapturedWorld.outlineLandform(shape, outline, List.of(2L));

      var stop = refusal(() -> Surface.landform(ground, form, 0, ground.intactTopY.clone(), grade));

      assertEquals(
          "Corner radii for "
              + name
              + " must be left blank for Landform shape "
              + label
              + ", whose outline has no corners to round.",
          stop.reason());
      assertEquals(Optional.of(member(name)), stop.subject());
    }

    private static StopSubject member(String element) {
      return new StopSubject(new Name(element), RADIUS);
    }

    private static StopSubject entry(String element, int row) {
      return new StopSubject(new Name(element), RADIUS, row);
    }

    private static Stop refusal(Runnable solve) {
      return assertThrows(Ground.Refusal.class, solve::run).stop();
    }
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static Stop onlyStop(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size(), stopped.stops().toString());
    return stopped.stops().getFirst();
  }

  /// The cells of a band in plan, at y 0.
  private static Set<Position> plan(List<BandCell> band) {
    var cells = new HashSet<Position>();
    for (var cell : band) {
      cells.add(new Position(cell.at().x(), 0, cell.at().z()));
    }
    return cells;
  }
}
