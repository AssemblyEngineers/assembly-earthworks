package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntBinaryOperator;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Checks the width of flats that remain after the terrace's crest and ramp work.
final class TerraceFlatWidthTest {
  private final CapturedWorld world = new CapturedWorld();

  @Test
  void rampsLeaveAnEightByEightDepressionTooNarrow() {
    world.arrangeContourTerrace();
    captureDepression(8);

    var stop = onlyStop();

    assertWidthStop(stop, 2);
    assertEquals(Ground.cell(13, 6, 9), stop.box());
  }

  @ParameterizedTest
  @CsvSource({"8, 2", "10, 4"})
  void aFlatExactlyAsWideAsRequestedSurvives(int depressionWidth, int minWidth) throws Exception {
    world.arrangeTerrace(
        Map.of(
            "edge_smooth", new Rational(0, 1),
            "edge_slope", new Rational(1, 2),
            "min_width", new Rational(minWidth, 1)));
    captureDepression(depressionWidth);

    var solution = assertInstanceOf(Solution.class, world.solve());
    var changed = world.apply(solution);

    for (int x = 10; x < 10 + depressionWidth; x++) {
      for (int z = 6; z < 6 + depressionWidth; z++) {
        boolean insideFlat = inside(x, 13, minWidth) && inside(z, 9, minWidth);
        var aboveFlat = new Position(x, 7, z);
        var block = changed.getOrDefault(aboveFlat, world.block(x, 7, z));
        assertEquals(insideFlat, Ground.air(block), aboveFlat::toString);
      }
    }
  }

  @Test
  void rampsCanSeparateANarrowFlatFromAWiderOneAtTheSameHeight() {
    world.arrangeContourTerrace();
    captureTerrain((x, z) -> {
      boolean wide = inside(x, 5, 10) && inside(z, 5, 10);
      boolean narrow = inside(x, 20, 8) && inside(z, 6, 8);
      boolean bridge = inside(x, 15, 5) && z == 9;
      return wide || narrow || bridge ? 6 : 8;
    });
    var ground = world.survey();
    var grade = world.grading(ground);
    int[] surface = ground.intactTopY.clone();

    var refused =
        assertThrows(Ground.Refusal.class, () -> world.traceTerraces(ground, grade, surface));

    assertWidthStop(refused.stop(), 2);
    assertEquals(Ground.cell(22, 6, 9), refused.stop().box());
    assertArrayEquals(new boolean[ground.columnCount], grade.hasPin);
    assertArrayEquals(ground.intactTopY, surface);
  }

  @Test
  void aRampThatConsumesTheWholeBandStillStopsAtTheSlope() {
    world.arrangeContourTerrace();
    captureDepression(6);

    var stop = onlyStop();

    assertEquals(Optional.of(terraceField("edge_slope")), stop.subject());
    assertTrue(stop.reason().contains("too steep to leave a flat"), stop::reason);
  }

  @Test
  void aRetainingCrestCanMoveFarEnoughToLeaveANarrowFlat() {
    captureStepWithRetainingCrest(5);

    var stop = onlyStop();

    assertWidthStop(stop, 3);
    assertEquals(Ground.cell(2, 6, 2), stop.box());
  }

  @Test
  void aRetainingCrestPinsItsLineBesideAnExactlyWideEnoughFlat() throws Exception {
    captureStepWithRetainingCrest(6);

    var solution = assertInstanceOf(Solution.class, world.solve());
    var changed = world.apply(solution);

    assertEquals(Ground.AIR, changed.getOrDefault(new Position(5, 7, 10), world.block(5, 7, 10)));
    var crest = changed.getOrDefault(new Position(6, 8, 10), world.block(6, 8, 10));
    assertFalse(Ground.air(crest), "the relocated crest rises to Y 8");
  }

  /// Moves a straight retaining crest west of the captured step, leaving its low side at Y 6.
  private void captureStepWithRetainingCrest(int crestX) {
    world.arrangeContourTerrace();
    world.allowSlopes(2);
    captureTerrain((x, _) -> x < 12 ? 6 : 8);
    world.drawRetainingCrest(List.of(new Position(crestX, 0, 2), new Position(crestX, 0, 18)), 8);
  }

  private void captureDepression(int width) {
    captureTerrain((x, z) -> inside(x, 10, width) && inside(z, 6, width) ? 6 : 8);
  }

  private static boolean inside(int coordinate, int start, int width) {
    return coordinate >= start && coordinate < start + width;
  }

  private Stop onlyStop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private static void assertWidthStop(Stop stop, int remaining) {
    assertEquals(Optional.of(terraceField("min_width")), stop.subject());
    assertTrue(stop.reason().contains("Y 6"), stop::reason);
    assertTrue(stop.reason().contains(remaining + " by " + remaining), stop::reason);
  }

  private static StopSubject terraceField(String field) {
    return new StopSubject(new Name("grade"), new Name("terraces"), 0, new Name(field));
  }

  /// Places a grass surface above the captured plain, with dirt between the two heights.
  private void captureTerrain(IntBinaryOperator topAt) {
    for (int x = 0; x <= 35; x++) {
      for (int z = 0; z <= 20; z++) {
        int top = topAt.applyAsInt(x, z);
        world.captureBlock(x, 5, z, "minecraft:dirt");
        for (int y = 6; y < top; y++) {
          world.captureBlock(x, y, z, "minecraft:dirt");
        }
        world.captureBlock(x, top, z, "minecraft:grass_block");
      }
    }
  }
}
