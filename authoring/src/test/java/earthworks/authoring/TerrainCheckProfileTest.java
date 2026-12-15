package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercises profile order and attribution through the verifier's operation replay.
class TerrainCheckProfileTest {
  private static final int WEST = 0;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void eastWinsAtTheSameOriginButSouthWinsOnceTheEastRunIsBroken(boolean hasFace) {
    var world = capture(new int[][] {{5, 6, 7, 5}, {8, 6, 7, 5}});
    // The row with the earliest origin ends later in survey order than its neighbour.
    world.declareAreas(
        List.of(
            new Box(new Position(0, 0, 0), new Position(3, 10, 0)),
            new Box(new Position(0, 0, 1), new Position(2, 10, 1))));
    world.allowSlopes(1, 2);
    var ground = world.survey();
    var grade = world.grading(ground);
    if (hasFace) {
      grade.addFace(ground.at(1, 0), WEST);
    }
    var rows = Materials.choose(ground, ground.intactTopY, grade);

    var stop =
        assertThrows(Ground.Refusal.class, () -> new TerrainCheck(ground, grade).verify(rows));

    var subject = Optional.of(ground.subject("fill_slope"));
    if (hasFace) {
      assertEquals(
          new Stop(
              "The terrain exceeds the Fill slope of 1/2. The ground goes from Y 5 to Y 8 over 1 columns.",
              Ground.cell(0, 8, 1),
              subject),
          stop.stop());
    } else {
      assertEquals(
          new Stop(
              "The terrain exceeds the Fill slope of 1/2. The ground goes from Y 5 to Y 7 over 2 columns.",
              Ground.cell(2, 7, 0),
              subject),
          stop.stop());
    }
  }

  @Test
  void aFaceAndTwoAdjacentKeptColumnsSplitASteepStripIntoPassingRuns() {
    var world = capture(new int[][] {{5, 6, 7, 8, 9}});
    world.allowSlopes(1, 2);
    world.keep(new Box(new Position(2, 0, 0), new Position(3, 10, 0)));
    var ground = world.survey();
    var grade = world.grading(ground);
    grade.addFace(ground.at(1, 0), WEST);
    var rows = Materials.choose(ground, ground.intactTopY, grade);

    new TerrainCheck(ground, grade).verify(rows);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void equalCutAndFillRatiosShareAPrefixAndBlameTheCutDestination(boolean explicitSlope) {
    var world = capture(new int[][] {{6, 6, 6, 6}, {5, 5, 8, 6}, {6, 6, 6, 6}});
    if (explicitSlope) {
      world.allowSlopes(1, 3);
    }
    var ground = world.survey();
    var grade = world.grading(ground);
    int[] surface = ground.intactTopY.clone();
    surface[ground.at(1, 1)] = 6;
    surface[ground.at(2, 1)] = 7;
    var rows = Materials.choose(ground, surface, grade);

    var stop =
        assertThrows(Ground.Refusal.class, () -> new TerrainCheck(ground, grade).verify(rows));

    assertEquals(
        new Stop(
            "The terrain exceeds the Cut slope of 1/3. The ground goes from Y 5 to Y 7 over 2 columns.",
            Ground.cell(2, 7, 1),
            explicitSlope ? Optional.of(ground.subject("cut_slope")) : Optional.empty()),
        stop.stop());
  }

  @ParameterizedTest
  @ValueSource(ints = {5, 6})
  void equalTerraceRatiosContinueThePrefixButBlameTheFailingEdge(int secondHeight) {
    var world = capture(new int[][] {{5, secondHeight, secondHeight + 1, secondHeight + 2}});
    world.allowSlopes(1, 3);
    var ground = world.survey();
    var grade = world.grading(ground);
    twoTerraces(grade);

    var stop =
        assertThrows(Ground.Refusal.class, () -> new TerrainCheck(ground, grade).verify(List.of()));

    if (secondHeight == 5) {
      assertEquals(
          new Stop(
              "The terrain exceeds the Terrace slope of 1/3. The ground goes from Y 5 to Y 7 over 3 columns.",
              Ground.cell(3, 7, 0),
              Optional.of(ground.subject("terraces", 1, "edge_slope"))),
          stop.stop());
    } else {
      assertEquals(
          new Stop(
              "The terrain exceeds the Fill slope of 1/3. The ground goes from Y 5 to Y 7 over 2 columns.",
              Ground.cell(2, 7, 0),
              Optional.of(ground.subject("fill_slope"))),
          stop.stop());
    }
  }

  @Test
  void theBaseRatioOnATerraceBoundarySeparatesIdenticalTerraceGrades() {
    var world = capture(new int[][] {{5, 6, 7, 8}});
    world.allowSlopes(2, 3);
    var ground = world.survey();
    var grade = world.grading(ground);
    twoTerraces(grade);

    new TerrainCheck(ground, grade).verify(List.of());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 2})
  void theProfileFindingRetainsItsPlaceAmongOtherSurfaceChecks(int pinnedX) {
    var world = capture(new int[][] {{5, 6, 7}});
    world.allowSlopes(1, 2);
    var ground = world.survey();
    var grade = world.grading(ground);
    int pinned = ground.at(pinnedX, 0);
    grade.hasPin[pinned] = true;
    grade.pinnedTopY[pinned] = 4;

    var stop =
        assertThrows(Ground.Refusal.class, () -> new TerrainCheck(ground, grade).verify(List.of()));

    if (pinnedX == 0) {
      assertEquals(
          new Stop(
              "The proposed surface does not keep its required height. It is at Y 5, but must be at Y 4.",
              Ground.cell(0, 5, 0),
              Optional.empty()),
          stop.stop());
    } else {
      assertEquals(
          new Stop(
              "The terrain exceeds the Fill slope of 1/2. The ground goes from Y 5 to Y 7 over 2 columns.",
              Ground.cell(2, 7, 0),
              Optional.of(ground.subject("fill_slope"))),
          stop.stop());
    }
  }

  /// Separate declarations have distinct slope identities even when their ratios are equal.
  private static void twoTerraces(Grade grade) {
    var first = new Rational(1, 3);
    var second = new Rational(1, 3);
    grade.terraceSlopeRows.put(first, 0);
    grade.terraceSlopeRows.put(second, 1);
    grade.overrideTerraceSlope(0, first);
    grade.overrideTerraceSlope(1, first);
    grade.overrideTerraceSlope(2, second);
    grade.overrideTerraceSlope(3, second);
  }

  /// The fixture's plain supplies the first six cells. Higher columns continue with solid backing.
  private static CapturedWorld capture(int[][] heightsByZ) {
    var world = new CapturedWorld();
    int columns = heightsByZ[0].length;
    world.setSiteBounds(
        new Box(new Position(0, 0, 0), new Position(columns - 1, 10, heightsByZ.length - 1)));
    for (int z = 0; z < heightsByZ.length; z++) {
      for (int x = 0; x < columns; x++) {
        for (int y = CapturedWorld.GRASS_TOP + 1; y <= heightsByZ[z][x]; y++) {
          world.captureBlock(x, y, z, "minecraft:stone");
        }
      }
    }
    return world;
  }
}
