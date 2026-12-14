package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/// A [Line] gives the cells of the Engine's walked path band for its corners, with an even width's
/// extra line on the right of the walk, and channels, ridges and terrace edges take their cells
/// from it.
final class LineTest {
  /// A sharp turn where the offset lines of a walked path at width 3 leave (6, 5) unset.
  private static final List<Position> SHARP_TURN =
      List.of(new Position(0, 0, 0), new Position(6, 0, 6), new Position(12, 0, 0));

  /// The same turn moved into the captured survey, which spans x and z 0 to 10, and shrunk.
  private static final List<Position> SURVEYED_TURN =
      List.of(new Position(1, 0, 1), new Position(5, 0, 5), new Position(9, 0, 1));

  private static final StopSubject CREST_POINTS =
      new StopSubject(new Name("crest"), new Name("points"));

  private final CapturedWorld world = new CapturedWorld();

  /// The cells of a line, as the Engine lays them.
  @Nested
  class Cells {
    @Test
    void curvedLineGivesTheEnginesBandForTheSameCorners() {
      var corners =
          List.of(
              new Position(0, 0, 0),
              new Position(20, 0, 0),
              new Position(20, 0, 20),
              new Position(40, 0, 20),
              new Position(40, 0, 40));
      var radii = List.of(0L, 6L, 4L, 9L, 0L);
      var path = new Path(corners, radii, Path.Laying.WALKED);
      // Width to the offsets of its outermost lines, worked out from the rule by hand.
      long[][] offsets = {{1, 0, 0}, {2, 0, 1}, {3, -1, 1}, {4, -1, 2}, {5, -2, 2}};

      var line = new Line(corners, radii);

      for (long[] width : offsets) {
        assertEquals(path.band(width[1], width[2]), line.cells(width[0]), "width " + width[0]);
      }
      assertEquals(path.band(-3, 3), line.reach(3));
    }

    @Test
    void stationsAreTheEnginesWalkNumberedFromTheFirstCorner() {
      var corners = List.of(new Position(0, 0, 0), new Position(30, 0, 0), new Position(30, 0, 30));
      var radii = List.of(0L, 10L, 0L);
      var walk = new Path(corners, radii, Path.Laying.WALKED).cells(0);

      var stations = new Line(corners, radii).stations();

      assertEquals(walk, stations);
      assertEquals(new Position(0, 0, 0), stations.getFirst().at());
      assertEquals(new Position(30, 0, 30), stations.getLast().at());
      for (int station = 1; station < stations.size(); station++) {
        var step = stations.get(station).at();
        var previous = stations.get(station - 1).at();
        long blocks = Math.abs(step.x() - previous.x()) + Math.abs(step.z() - previous.z());
        assertEquals(1, blocks, "station " + station + " is one block on from the last");
      }
    }

    @Test
    void cornersCountOnlyInPlan() {
      var raised = List.of(new Position(0, 40, 0), new Position(6, -9, 6), new Position(12, 3, 0));

      var line = Line.sharp(raised);

      assertEquals(Line.sharp(SHARP_TURN).cells(3), line.cells(3));
    }

    @Test
    void sharpCornerHasNoHoleWhereItsOffsetLinesLeaveOne() {
      var path = Line.sharp(SHARP_TURN).path();
      var offsetCells = new HashSet<Position>();
      for (long across = -1; across <= 1; across++) {
        for (var cell : path.cells(across)) {
          offsetCells.add(cell.at());
        }
      }

      var cells = plan(Line.sharp(SHARP_TURN).cells(3));

      assertFalse(offsetCells.contains(new Position(6, 0, 5)));
      assertTrue(cells.contains(new Position(6, 0, 5)));
      assertTrue(cells.containsAll(offsetCells));
      assertEquals(Set.of(), holes(cells));
    }

    @Test
    void evenWidthTakesItsExtraLineOnTheRightOfTheWalk() {
      var south = List.of(new Position(5, 0, 4), new Position(5, 0, 7));

      var southward = Line.sharp(south).cells(2);
      var northward = Line.sharp(south.reversed()).cells(2);

      // Walking south, the right is west; walking north, it is east.
      assertEquals(strip(4, 5, 4, 7), plan(southward));
      assertEquals(strip(5, 6, 4, 7), plan(northward));
      for (var cell : southward) {
        assertEquals(cell.at().x() == 4 ? 1 : 0, cell.across(), cell.toString());
      }
    }

    @Test
    void walkThatComesBackToACellCrossesItself() {
      var loop =
          List.of(
              new Position(0, 0, 0),
              new Position(6, 0, 0),
              new Position(6, 0, 6),
              new Position(3, 0, 6),
              new Position(3, 0, -3));
      var closed =
          List.of(
              new Position(0, 0, 0),
              new Position(6, 0, 0),
              new Position(6, 0, 6),
              new Position(0, 0, 6),
              new Position(0, 0, 0));

      var crossing = Line.sharp(loop).crossing();

      assertEquals(new Position(3, 0, 0), crossing.orElseThrow());
      assertTrue(Line.sharp(closed).crossing().isEmpty());
    }
  }

  /// Channels take their footprint from the line.
  @Nested
  class Channel {
    @Test
    void oneWideDiagonalChannelIsTheEnginesFaceConnectedWalk() {
      var ground = world.survey();
      var diagonal = List.of(new Position(2, 0, 2), new Position(7, 0, 7));

      var footprint = BasinFootprint.channel(ground, "channel", diagonal, CornerRadii.sharp(2), 1);

      // Five diagonal steps take five face steps besides the six cells on the diagonal.
      assertEquals(11, footprint.cardinality());
      assertEquals(columns(ground, Line.sharp(diagonal).path().band(0, 0)), footprint);
      for (int i = 2; i < 7; i++) {
        assertTrue(footprint.get(ground.at(i, i + 1)), "the walk steps south before east");
      }
    }

    @Test
    void evenWidthChannelTakesItsExtraColumnOnTheRightOfTheWalk() {
      var ground = world.survey();
      var south = List.of(new Position(5, 0, 4), new Position(5, 0, 7));

      var southward = BasinFootprint.channel(ground, "channel", south, CornerRadii.sharp(2), 2);
      var northward =
          BasinFootprint.channel(ground, "channel", south.reversed(), CornerRadii.sharp(2), 2);

      assertEquals(columns(ground, strip(4, 5, 4, 7)), southward);
      assertEquals(columns(ground, strip(5, 6, 4, 7)), northward);
    }

    @Test
    void channelAtASharpCornerCoversTheEnginesBandWithoutAHole() {
      var ground = world.survey();
      var path = Line.sharp(SURVEYED_TURN).path();
      var offsetCells = new HashSet<Position>();
      for (long across = -1; across <= 1; across++) {
        for (var cell : path.cells(across)) {
          offsetCells.add(cell.at());
        }
      }

      var footprint =
          BasinFootprint.channel(ground, "channel", SURVEYED_TURN, CornerRadii.sharp(3), 3);

      assertEquals(columns(ground, path.band(-1, 1)), footprint);
      // The three offset lines leave (5, 4) inside the corner unset; the band fills it.
      assertFalse(offsetCells.contains(new Position(5, 0, 4)));
      assertTrue(footprint.get(ground.at(5, 4)));
      assertEquals(Set.of(), holes(plan(path.band(-1, 1))));
    }
  }

  /// A ridge tapers by the whole-cell offset of each cell of its line's band.
  @Nested
  class Ridge {
    @Test
    void ridgeRisesByItsWidthLessTheOffsetOfEachCellOfItsBand() {
      world.allowSlopes(1);
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = ground.intactTopY.clone();
      var band = Line.sharp(SURVEYED_TURN).path().band(-2, 2);
      int[] expected = ground.intactTopY.clone();
      for (var cell : band) {
        int column = ground.at(cell.at().x(), cell.at().z());
        if (column >= 0) {
          expected[column] += (int) (2 - Math.abs(cell.across()));
        }
      }

      Surface.landform(ground, CapturedWorld.ridge(SURVEYED_TURN, 2, 2), 0, surface, grade);

      for (int column = 0; column < ground.columnCount; column++) {
        assertEquals(
            expected[column],
            surface[column],
            "column " + ground.worldX[column] + ", " + ground.worldZ[column]);
      }
      // The corner's line cell rises by the full width, and the cells beside its sides by one less.
      assertEquals(ground.intactTopY[ground.at(5, 5)] + 2, surface[ground.at(5, 5)]);
      assertEquals(ground.intactTopY[ground.at(5, 3)] + 1, surface[ground.at(5, 3)]);
    }
  }

  /// A drawn terrace edge is the one-wide line through its points.
  @Nested
  class TerraceEdge {
    @Test
    void diagonalDrawnCrestPinsTheEnginesWalkAtItsLevel() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = new int[ground.columnCount];
      for (int i = 0; i < ground.columnCount; i++) {
        surface[i] = ground.worldX[i] >= 18 ? 12 : 10;
      }
      var crest = List.of(new Position(14, 0, 2), new Position(18, 0, 18));
      world.drawRetainingCrest(crest, 12);

      world.traceTerraces(ground, grade, surface);

      var walk = Line.sharp(crest).cells(1);
      for (var cell : walk) {
        int column = ground.at(cell.at().x(), cell.at().z());
        assertEquals(12, grade.pinnedTopY[column], cell.toString());
      }
      for (int column = 0; column < ground.columnCount; column++) {
        var at = new Position(ground.worldX[column], 0, ground.worldZ[column]);
        if (grade.faceMask[column] != 0) {
          assertTrue(plan(walk).contains(at), "a face off the line at " + at);
        }
      }
    }

    @Test
    void solveStopsAtThePointsOfACrestThatCrossesItself() {
      raiseGroundFrom(18);
      var crossing =
          List.of(
              new Position(16, 0, 2),
              new Position(16, 0, 18),
              new Position(12, 0, 10),
              new Position(20, 0, 10));
      world.drawRetainingCrest(crossing, 8);

      var stop = onlyStop(world.solve());

      assertTrue(stop.reason().contains("crosses itself"), stop.reason());
      assertEquals(Optional.of(CREST_POINTS), stop.subject());
    }

    @Test
    void solveStopsAtThePointsOfACrestWithTwoPointsInOneColumn() {
      raiseGroundFrom(18);
      var repeated =
          List.of(new Position(16, 0, 2), new Position(16, 0, 2), new Position(16, 0, 18));
      world.drawRetainingCrest(repeated, 8);

      var stop = onlyStop(world.solve());

      assertEquals("Point 1 and Point 2 in Crest points share a column.", stop.reason());
      assertEquals(Optional.of(CREST_POINTS), stop.subject());
    }

    @Test
    void crestThatLeavesItsTwoStepsStopsAtTheColumnWhereItLeaves() {
      world.arrangeContourTerrace();
      var ground = world.survey();
      var grade = world.grading(ground);
      int[] surface = new int[ground.columnCount];
      for (int i = 0; i < ground.columnCount; i++) {
        int x = ground.worldX[i];
        surface[i] = x >= 26 ? 14 : x >= 18 ? 12 : 10;
      }
      var intoTheThirdStep = List.of(new Position(16, 0, 2), new Position(28, 0, 18));
      world.drawRetainingCrest(intoTheThirdStep, 12);

      var refusal =
          assertThrows(Ground.Refusal.class, () -> world.traceTerraces(ground, grade, surface));

      var stop = refusal.stop();
      assertTrue(stop.reason().contains("leaves its two steps"), stop.reason());
      assertTrue(stop.reason().endsWith("found Y 14."), stop.reason());
      assertEquals(stop.box().min(), stop.box().max());
      assertTrue(stop.box().min().x() >= 26, stop.box().toString());
      assertEquals(Optional.of(CREST_POINTS), stop.subject());
    }

    /// Steps the captured plain up two blocks from `x` eastward, to grass at Y 7, so a contour
    /// terrace traces an edge there.
    private void raiseGroundFrom(int x) {
      world.arrangeContourTerrace();
      for (int column = x; column <= 35; column++) {
        for (int z = 0; z <= 20; z++) {
          world.captureBlock(column, 5, z, "minecraft:dirt");
          world.captureBlock(column, 6, z, "minecraft:dirt");
          world.captureBlock(column, 7, z, "minecraft:grass_block");
        }
      }
    }

    private static Stop onlyStop(Outcome outcome) {
      var stopped = assertInstanceOf(Stopped.class, outcome);
      assertEquals(1, stopped.stops().size(), stopped.stops().toString());
      return stopped.stops().getFirst();
    }
  }

  /// The cells of a band in plan, at y 0.
  private static Set<Position> plan(List<BandCell> band) {
    var cells = new HashSet<Position>();
    for (var cell : band) {
      cells.add(new Position(cell.at().x(), 0, cell.at().z()));
    }
    return cells;
  }

  private static Set<Position> strip(int minX, int maxX, int minZ, int maxZ) {
    var cells = new HashSet<Position>();
    for (int x = minX; x <= maxX; x++) {
      for (int z = minZ; z <= maxZ; z++) {
        cells.add(new Position(x, 0, z));
      }
    }
    return cells;
  }

  private static BitSet columns(Ground ground, Set<Position> cells) {
    var columns = new BitSet(ground.columnCount);
    for (var cell : cells) {
      columns.set(ground.at(cell.x(), cell.z()));
    }
    return columns;
  }

  private static BitSet columns(Ground ground, List<BandCell> band) {
    return columns(ground, plan(band));
  }

  /// The cells outside a set that no face step through such cells connects to the edge of the box
  /// one cell around the set.
  private static Set<Position> holes(Set<Position> cells) {
    long minX = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE;
    long minZ = Long.MAX_VALUE;
    long maxZ = Long.MIN_VALUE;
    for (var cell : cells) {
      minX = Math.min(minX, cell.x() - 1);
      maxX = Math.max(maxX, cell.x() + 1);
      minZ = Math.min(minZ, cell.z() - 1);
      maxZ = Math.max(maxZ, cell.z() + 1);
    }

    var outside = new HashSet<Position>();
    var queue = new ArrayDeque<Position>();
    var corner = new Position(minX, 0, minZ);
    outside.add(corner);
    queue.add(corner);
    while (!queue.isEmpty()) {
      var cell = queue.remove();
      for (long[] step : new long[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
        var next = new Position(cell.x() + step[0], 0, cell.z() + step[1]);
        boolean inBox =
            next.x() >= minX && next.x() <= maxX && next.z() >= minZ && next.z() <= maxZ;
        if (inBox && !cells.contains(next) && outside.add(next)) {
          queue.add(next);
        }
      }
    }

    var holes = new HashSet<Position>();
    for (long x = minX; x <= maxX; x++) {
      for (long z = minZ; z <= maxZ; z++) {
        var cell = new Position(x, 0, z);
        if (!cells.contains(cell) && !outside.contains(cell)) {
          holes.add(cell);
        }
      }
    }
    return holes;
  }
}
