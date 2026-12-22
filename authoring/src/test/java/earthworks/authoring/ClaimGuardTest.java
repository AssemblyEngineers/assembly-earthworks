package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Run;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;

/// Pins version 8 of the solved payload, whose guards name the block that a structure gives back.
final class ClaimGuardTest {
  private static final BlockState BRICKS = new BlockState("minecraft:stone_bricks", Map.of());
  private static final BlockState LOG = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState GRASS =
      new BlockState("minecraft:grass_block", Map.of("snowy", "false"));

  private final CapturedWorld world = new CapturedWorld();

  /// A dirt run from Y 3 to 5 with bricks guarded at Y 4, and a clear at Y 7 guarded by a log.
  private static byte[] golden() {
    return HexFormat.of()
        .parseHex(
            """
            4145575308000000000000000000000000000000000000000000000000000000
            0000000000000000000000000000000004166d696e6563726166743a73746f6e
            655f627269636b7300000000116d696e6563726166743a6f616b5f6c6f670000
            0001046178697301790e6d696e6563726166743a6469727400000000156d696e
            6563726166743a67726173735f626c6f636b0000000105736e6f77790566616c
            7365000000020000000400000005000000040000000000000004000000050000
            0007000000010000000100000004000000050000000500000005000000000000
            0000000000010000000300000005000000020000000100000004000000050000
            000700000003000000000000000057120bb2
            """
                .replace("\n", ""));
  }

  private byte[] encode(List<Layered> rows, List<Placement> clears, List<SourceGuard> guards)
      throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.layered(
        bytes, world.grading(world.survey()).design, rows, clears, List.of(), List.of(), guards);
    return bytes.toByteArray();
  }

  private List<Form> lower(byte[] payload) throws Exception {
    world.acceptSolution(new Solution(new Name("solved"), ByteBuffer.wrap(payload), "", List.of()));
    return world.lowerSolved();
  }

  private static byte[] asVersion(byte[] payload, int version) {
    var changed = payload.clone();
    changed[4] = (byte) version;
    var checksum = new CRC32();
    checksum.update(changed, 0, changed.length - Integer.BYTES);
    ByteBuffer.wrap(changed).putInt(changed.length - Integer.BYTES, (int) checksum.getValue());
    return changed;
  }

  @Test
  void guardsForGivenBackCellsAreWrittenInVersionEight() throws IOException {
    var rows = List.of(new Layered(4, 5, 5, 5, 0, List.of(new Run(3, 5, DIRT))));
    var clears = List.of(new Placement(new Cell(4, 5, 7), GRASS));
    var guards =
        List.of(
            new SourceGuard(new Cell(4, 5, 7), LOG, true),
            new SourceGuard(new Cell(4, 5, 4), BRICKS, true));

    assertArrayEquals(golden(), encode(rows, clears, guards));
  }

  @Test
  void versionEightGuardsAnyWriteWithTheBlockThatStands() throws Exception {
    var forms = lower(golden());

    assertEquals(4, forms.size());
    var guarded = assertInstanceOf(Form.GuardedSolid.class, forms.get(1));
    assertEquals(Ground.cell(4, 4, 5), guarded.box());
    assertEquals(List.of(BRICKS.block()), guarded.over());
    assertEquals(new Form.Removal(Ground.cell(4, 7, 5), List.of(LOG.block())), forms.get(3));
  }

  @Test
  void earlierVersionsRefuseSuchAGuard() {
    for (int version : List.of(6, 7)) {
      var payload = asVersion(golden(), version);

      assertThrows(LoweringRefusal.class, () -> lower(payload));
    }
  }

  @Test
  void waterThatIsNotASourceStillCannotGuard() throws IOException {
    var flowing = new BlockState("minecraft:water", new TreeMap<>(Map.of("level", "1")));
    var cut = new Layered(4, 5, 5, 4, 0, List.of());
    var payload =
        encode(List.of(cut), List.of(), List.of(new SourceGuard(new Cell(4, 5, 5), flowing, true)));

    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));

    assertTrue(failure.getMessage().contains("not a water source"), failure::getMessage);
  }

  @Test
  void waterSourceThatIsGivenBackStaysAVersionSixGuard() throws IOException {
    var cut = new Layered(4, 5, 5, 4, 0, List.of());
    var guard = new SourceGuard(new Cell(4, 5, 5), WaterBodies.SOURCE, true);

    var payload = encode(List.of(cut), List.of(), List.of(guard));

    assertEquals(6, payload[4]);
  }

  @Test
  void savedHistoryReadsAVersionEightPayload() {
    var accepted = new AcceptedSolution(ByteBuffer.wrap(golden()));
    var ground = new IntactGround(0, 12);
    var writes = new TreeMap<>(Map.of(9, new IntactGround.Write(GRASS, GRASS)));
    ground.columns.put(
        Ground.key(4, 5),
        new IntactGround.Column(List.of(new IntactGround.Run(12, GRASS)), writes));

    assertDoesNotThrow(() -> accepted.releaseCompletedRetirements(ground, List.of()));

    assertTrue(ground.columns.isEmpty(), "a write outside the payload is retired");
  }
}
