package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntBinaryOperator;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks which traced crest a closed replacement may displace before any grade is proposed.
final class TerraceReplacementTest {
  private final CapturedWorld world = new CapturedWorld();

  @Test
  void closedReplacementRefusesTheOpenCrestOfAStraightTerrace() {
    terraceOn((x, z) -> x >= 20 ? 8 : 6);
    world.acceptProposal(solved(world.solve()));
    world.drawRetainingCrest(rectangle(22, 6, 29, 14), 8);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertEquals(1, stopped.stops().size());
    var stop = stopped.stops().getFirst();
    assertEquals(Ground.cell(20, 8, 6), stop.box());
    assertEquals(
        Optional.of(new StopSubject(new Name("crest"), new Name("points"))), stop.subject());
    assertTrue(stop.reason().contains("closed traced crest"), stop::reason);
  }

  @Test
  void closedReplacementMovesTheClosedCrestBesideAnOpenCrest() throws Exception {
    terraceOn((x, z) -> {
      boolean island = x >= 12 && x <= 23 && z >= 6 && z <= 14 && (x < 21 || z < 12);
      return island || x >= 29 ? 8 : 6;
    });
    world.drawRetainingCrest(rectangle(11, 5, 24, 15), 8);

    var solution = solved(world.solve());
    var changed = world.apply(solution);

    assertEquals(1, solution.storeFiles().size());
    assertFalse(Ground.air(blockAfter(changed, 11, 8, 10)), "new crest has risen to Y 8");
    assertFalse(Ground.air(blockAfter(changed, 17, 8, 10)), "enclosed high ground remains");
    assertEquals(Ground.AIR, blockAfter(changed, 10, 7, 10), "outside stays at Y 6");
    assertFalse(Ground.air(blockAfter(changed, 29, 8, 10)), "the open crest remains at Y 8");
  }

  /// Captures two rock-backed levels with a grass surface and no smoothing of the traced bands.
  private void terraceOn(IntBinaryOperator topAt) {
    world.arrangeContourTerrace();
    world.allowSlopes(2);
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

  /// Repeats the first column to close the drawn path.
  private static List<Position> rectangle(int minX, int minZ, int maxX, int maxZ) {
    var start = new Position(minX, 0, minZ);
    return List.of(
        start,
        new Position(maxX, 0, minZ),
        new Position(maxX, 0, maxZ),
        new Position(minX, 0, maxZ),
        start);
  }

  private String blockAfter(Map<Position, String> changed, int x, int y, int z) {
    return changed.getOrDefault(new Position(x, y, z), world.block(x, y, z));
  }

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class, outcome, () -> outcome instanceof Stopped stop ? stop.summary() : "");
  }
}
