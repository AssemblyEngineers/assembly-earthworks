package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.IntactGround.Write;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.Run;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercises cases that need to distinguish planting provenance from other accepted writes.
final class PlantingPredecessorsTest {
  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());
  private static final BlockState LOG = new BlockState("minecraft:oak_log", Map.of());
  private static final BlockState LEAF = new BlockState("minecraft:oak_leaves", Map.of());
  private static final BlockState VERTICAL_LOG = new BlockState(LOG.block(), Map.of("axis", "y"));
  private static final Write LOG_WRITE = new Write(LOG, AIR);
  private static final Write LEAF_WRITE = new Write(LEAF, AIR);

  @ParameterizedTest
  @ValueSource(ints = {3, 4, 5, 6})
  void findsOnlyBareTreePlacementsInEverySolverLayoutWithExactEdits(int version)
      throws IOException {
    var runs = List.of(new Run(7, 7, LOG));
    var terrain =
        version == 3 ? new Layered(2, 2, 6, 7, 0, runs) : new Layered(2, 2, 5, 7, 0, 6, 6, runs);
    var cleared = new Placement(at(3, 7, 2), LOG);
    var planted = new Placement(at(4, 7, 2), LOG);
    var explicit = new Placement(at(5, 7, 2), new BlockState(LOG.block(), Map.of("axis", "z")));
    var retired = new Restoration(at(6, 7, 2), LOG, AIR);
    var guard = new SourceGuard(at(2, 7, 2), WaterBodies.SOURCE);
    var payload =
        encode(
            List.of(terrain),
            List.of(cleared),
            List.of(planted, explicit),
            version >= 5 ? List.of(retired) : List.of(),
            version == 6 ? List.of(guard) : List.of());
    assertEquals(version, payload.get(4));
    var accepted = new PlantingPredecessors(new AcceptedSolution(payload));

    assertTrue(accepted.matches(4, 7, 2, VERTICAL_LOG, AIR, LOG_WRITE));
    assertFalse(accepted.matches(2, 7, 2, VERTICAL_LOG, AIR, LOG_WRITE));
    assertFalse(accepted.matches(3, 7, 2, VERTICAL_LOG, AIR, LOG_WRITE));
    assertFalse(accepted.matches(5, 7, 2, VERTICAL_LOG, AIR, LOG_WRITE));
    assertFalse(accepted.matches(6, 7, 2, VERTICAL_LOG, AIR, LOG_WRITE));
    assertFalse(accepted.matches(4, 7, 3, VERTICAL_LOG, AIR, LOG_WRITE));
    assertTrue(accepted.retainsTrunk(new ForestCell(4, 7, 2), LOG.block(), LOG));
    assertFalse(accepted.retainsTrunk(new ForestCell(2, 7, 2), LOG.block(), LOG));
  }

  @Test
  void usesTheShortestFacePathThroughAcceptedLeavesAndStopsAfterSixSteps() throws IOException {
    var planting = new ArrayList<Placement>();
    planting.add(new Placement(at(1, 6, 3), LOG));
    planting.add(new Placement(at(1, 7, 1), LOG));
    planting.add(new Placement(at(1, 7, 2), LEAF));
    for (int x = 1; x <= 8; x++) {
      planting.add(new Placement(at(x, 7, 3), LEAF));
    }
    planting.add(new Placement(at(2, 6, 4), LEAF));
    var accepted = history(List.of(), List.of(), planting, List.of());

    assertTrue(accepted.matches(1, 7, 3, leafAtDistance(1), AIR, LEAF_WRITE));
    assertTrue(accepted.matches(2, 7, 3, leafAtDistance(2), AIR, LEAF_WRITE));
    assertTrue(accepted.matches(6, 7, 3, leafAtDistance(6), AIR, LEAF_WRITE));
    assertFalse(accepted.matches(7, 7, 3, leafAtDistance(7), AIR, LEAF_WRITE));
    assertFalse(accepted.matches(2, 6, 4, leafAtDistance(2), AIR, LEAF_WRITE));
  }

  @Test
  void requiresAnActiveBareHistoryTargetAndAnExactPropertyMap() throws IOException {
    var accepted =
        history(List.of(), List.of(), List.of(new Placement(at(4, 7, 2), LOG)), List.of());
    var explicitTarget = new Write(new BlockState(LOG.block(), Map.of("axis", "x")), AIR);
    var extraProperty = new BlockState(LOG.block(), Map.of("axis", "y", "unknown", "true"));

    assertFalse(accepted.matches(4, 7, 2, VERTICAL_LOG, LOG, LOG_WRITE));
    assertFalse(accepted.matches(4, 7, 2, VERTICAL_LOG, AIR, explicitTarget));
    assertFalse(accepted.matches(4, 7, 2, extraProperty, AIR, LOG_WRITE));
  }

  private static BlockState leafAtDistance(int distance) {
    return new BlockState(
        LEAF.block(),
        Map.of(
            "distance", Integer.toString(distance), "persistent", "false", "waterlogged", "false"));
  }

  private static Cell at(int x, int y, int z) {
    return Cell.fromWorldCoordinates(x, y, z);
  }

  /// Uses the ordinary writer so every tested section has its real layout and checksum.
  private static PlantingPredecessors history(
      List<Layered> rows,
      List<Placement> clears,
      List<Placement> placements,
      List<Restoration> restorations)
      throws IOException {
    return new PlantingPredecessors(
        new AcceptedSolution(encode(rows, clears, placements, restorations, List.of())));
  }

  private static ByteBuffer encode(
      List<Layered> rows,
      List<Placement> clears,
      List<Placement> placements,
      List<Restoration> restorations,
      List<SourceGuard> guards)
      throws IOException {
    var world = new CapturedWorld();
    var payload = new ByteArrayOutputStream();
    SolvedWriter.layered(
        payload,
        world.grading(world.survey()).design,
        rows,
        clears,
        placements,
        restorations,
        guards);
    return ByteBuffer.wrap(payload.toByteArray());
  }
}
