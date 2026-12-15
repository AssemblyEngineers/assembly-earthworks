package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import earthworks.authoring.IntactGround.Column;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
    var writes = new HashMap<Cell, Write>();
    for (int x = 2; x <= 6; x++) {
      writes.put(at(x, 7, 2), LOG_WRITE);
    }
    var accepted = predecessors(payload, writes);

    assertEquals(VERTICAL_LOG, accepted.appliedState(4, 7, 2));
    assertNull(accepted.appliedState(2, 7, 2));
    assertNull(accepted.appliedState(3, 7, 2));
    assertNull(accepted.appliedState(5, 7, 2));
    assertNull(accepted.appliedState(6, 7, 2));
    assertNull(accepted.appliedState(4, 7, 3));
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
    var writes = new HashMap<Cell, Write>();
    for (var placement : planting) {
      writes.put(placement.cell(), new Write(placement.material(), AIR));
    }
    var accepted = predecessors(plantingPayload(planting), writes);

    assertEquals(leafAtDistance(1), accepted.appliedState(1, 7, 3));
    assertEquals(leafAtDistance(2), accepted.appliedState(2, 7, 3));
    assertEquals(leafAtDistance(6), accepted.appliedState(6, 7, 3));
    assertNull(accepted.appliedState(7, 7, 3));
    assertNull(accepted.appliedState(2, 6, 4));
  }

  @Test
  void keepsTheSavedLogAxisAndChangesOnlyTheDistanceOfLeavesThatAreNotKept() throws IOException {
    var root = at(4, 7, 2);
    var middle = at(5, 7, 2);
    var outer = at(6, 7, 2);
    var planting =
        List.of(new Placement(root, LOG), new Placement(middle, LEAF), new Placement(outer, LEAF));
    var log = new BlockState(LOG.block(), Map.of("axis", "x"));
    var persistent =
        new BlockState(
            LEAF.block(), Map.of("distance", "7", "persistent", "true", "waterlogged", "false"));
    var wet =
        new BlockState(
            LEAF.block(), Map.of("distance", "7", "persistent", "false", "waterlogged", "true"));
    var accepted =
        predecessors(
            plantingPayload(planting),
            Map.of(
                root,
                new Write(log, VERTICAL_LOG),
                middle,
                new Write(persistent, AIR),
                outer,
                new Write(wet, AIR)));

    assertEquals(log, accepted.appliedState(4, 7, 2));
    assertEquals(persistent, accepted.appliedState(5, 7, 2));
    assertEquals(
        Map.of("distance", "2", "persistent", "false", "waterlogged", "true"),
        accepted.appliedState(6, 7, 2).properties());
  }

  @Test
  void aPlantingWithoutAMatchingHistoryTargetCannotSupplyLeafDistance() throws IOException {
    var root = at(4, 7, 2);
    var leaf = at(5, 7, 2);
    var planting = List.of(new Placement(root, LOG), new Placement(leaf, LEAF));
    var accepted =
        predecessors(
            plantingPayload(planting),
            Map.of(root, new Write(AIR, VERTICAL_LOG), leaf, new Write(LEAF, AIR)));

    assertNull(accepted.appliedState(4, 7, 2));
    assertNull(accepted.appliedState(5, 7, 2));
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

  private static ByteBuffer plantingPayload(List<Placement> plantings) throws IOException {
    return encode(List.of(), List.of(), plantings, List.of(), List.of());
  }

  /// Supplies accepted states independently of the state's authored representation in the payload.
  private static PlantingPredecessors predecessors(ByteBuffer payload, Map<Cell, Write> writes) {
    var history = new IntactGround(0, 12);
    for (var entry : writes.entrySet()) {
      var cell = entry.getKey();
      var column =
          history.columns.computeIfAbsent(
              Ground.key(cell.x(), cell.z()),
              _ -> new Column(List.of(new IntactGround.Run(12, AIR)), new TreeMap<>()));
      column.writes().put(cell.y(), entry.getValue());
    }
    return new PlantingPredecessors(new AcceptedSolution(payload), history);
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
