package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Column;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;

/// Pins the saved ownership rules and whole-payload requirement independently of a new design.
final class AcceptedSolutionTest {
  private static final long COLUMN = Ground.key(-3, -2);
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState LOG = new BlockState("minecraft:oak_log", Map.of());
  private static final IntactGround.Write NO_OP = new IntactGround.Write(DIRT, DIRT);

  @Test
  void versionOneClaimsUniformCutsAndExactCellsWithoutPlantingProvenance() throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.write(
        bytes,
        design(),
        List.of(new Column(-3, -2, Integer.MAX_VALUE, 1, DIRT)),
        List.of(new Cell(-3, -2, 0)),
        List.of(new Placement(new Cell(-3, -2, -1), LOG)));
    var ground = candidates(-1, 0, 1, 2, 3);
    // Data file slices may have a prefix and a different byte order from the wire.
    var input = ByteBuffer.allocate(1 + bytes.size()).order(ByteOrder.LITTLE_ENDIAN);
    input.put((byte) 0).put(bytes.toByteArray()).flip().position(1);
    var accepted = new AcceptedSolution(input);

    accepted.releaseCompletedRetirements(ground, List.of());

    assertEquals(Set.of(-1, 0, 2, 3), ground.columns.get(COLUMN).writes().keySet());
    assertEquals(Map.of(), accepted.plantingPlacements());
    assertEquals(1, input.position());
  }

  @Test
  void versionTwoClaimsCutsAndMaterialRunsAndEndsAfterColumns() {
    // One column (-3, -2), cut from Y 3 to 1 with a dirt run from 0 through 1.
    var payload =
        HexFormat.of()
            .parseHex(
                """
                4145575302000000000000000000000000000000000000000000000000000000
                00000000000000000000000000000000010e6d696e6563726166743a64697274
                0000000000000001fffffffdfffffffe00000003000000010000000000000001
                000000000000000100000000f248b97a
                """
                    .replace("\n", ""));
    var ground = candidates(-1, 0, 1, 2, 3, 4);
    var accepted = new AcceptedSolution(ByteBuffer.wrap(payload));

    accepted.releaseCompletedRetirements(ground, List.of());

    assertEquals(Set.of(0, 1, 2, 3), ground.columns.get(COLUMN).writes().keySet());
    assertEquals(Map.of(), accepted.plantingPlacements());
  }

  @Test
  void versionNineClaimsACutApartFromTheGapThatItKeepsOpen() throws IOException {
    var bytes = new ByteArrayOutputStream();
    // Cut from Y 1 through 3 around the kept cell at Y 2, over a dirt run at Y 0.
    var column =
        new Layered(-3, -2, 3, 0, 0, List.of(new SolvedWriter.Run(0, 0, DIRT)))
            .keeping(List.of(new SolvedWriter.Gap(2, 2)));
    SolvedWriter.layered(
        bytes, design(), List.of(column), List.of(), List.of(), List.of(), List.of());
    var ground = candidates(-1, 0, 1, 2, 3, 4);
    var accepted = new AcceptedSolution(ByteBuffer.wrap(bytes.toByteArray()));

    accepted.releaseCompletedRetirements(ground, List.of());

    assertEquals(9, bytes.toByteArray()[4]);
    assertEquals(Set.of(0, 1, 3), ground.columns.get(COLUMN).writes().keySet());
  }

  @Test
  void versionSixSharesPlacementEvidenceWithOwnershipWithoutClaimingRetirements()
      throws IOException {
    var ground = candidates(0, 1, 2, 3, 4);
    var accepted = new AcceptedSolution(guardedPayload());

    accepted.releaseCompletedRetirements(ground, List.of());

    assertEquals(Set.of(1, 2), ground.columns.get(COLUMN).writes().keySet());
    assertEquals(Map.of(new ForestCell(-3, 2, -2), LOG.block()), accepted.plantingPlacements());
  }

  @Test
  void anInvalidLateReferencePublishesNeitherOwnershipNorPlantingEvidence() throws IOException {
    var payload = guardedPayload();
    int checksumOffset = payload.limit() - Integer.BYTES;
    payload.putInt(checksumOffset - Integer.BYTES, Integer.MAX_VALUE);
    var body = payload.duplicate().limit(checksumOffset);
    var checksum = new CRC32();
    checksum.update(body);
    payload.putInt(checksumOffset, (int) checksum.getValue());
    var accepted = new AcceptedSolution(payload);
    var ground = candidates(0, 1, 2, 3, 4);

    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> accepted.releaseCompletedRetirements(ground, List.of()));

    assertTrue(failure.getMessage().contains("material index out of range"), failure::getMessage);
    assertEquals(Set.of(0, 1, 2, 3, 4), ground.columns.get(COLUMN).writes().keySet());
    assertEquals(Map.of(), accepted.plantingPlacements());
  }

  /// The placement consumes Y 2 of the cut, leaving Y 1 as the cut with a former-water guard.
  private static ByteBuffer guardedPayload() throws IOException {
    var bytes = new ByteArrayOutputStream();
    var cut = new Layered(-3, -2, 2, 0, 0, List.of());
    var plant = new Placement(new Cell(-3, -2, 2), LOG);
    var restore = new Restoration(new Cell(-3, -2, 3), LOG, DIRT);
    var guard = new SourceGuard(new Cell(-3, -2, 1), WaterBodies.SOURCE);
    SolvedWriter.layered(
        bytes, design(), List.of(cut), List.of(), List.of(plant), List.of(restore), List.of(guard));
    return ByteBuffer.wrap(bytes.toByteArray());
  }

  private static Element design() {
    var world = new CapturedWorld();
    return world.grading(world.survey()).design;
  }

  private static IntactGround candidates(int... heights) {
    var ground = new IntactGround(-1, 4);
    var writes = new TreeMap<Integer, IntactGround.Write>();
    for (int y : heights) writes.put(y, NO_OP);
    ground.columns.put(
        COLUMN, new IntactGround.Column(List.of(new IntactGround.Run(4, DIRT)), writes));
    return ground;
  }
}
