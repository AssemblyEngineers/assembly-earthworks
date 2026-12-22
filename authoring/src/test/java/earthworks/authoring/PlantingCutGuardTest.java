package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.Run;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;

/// Pins planting guard bytes, their cut ownership and their limits during replay.
final class PlantingCutGuardTest {
  private static final Name SOLVED = new Name("solved");
  private static final Name GRADE = new Name("grade");
  private static final BlockState TRUNK = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
  private static final BlockState BARE_LOG = new BlockState(TRUNK.block(), Map.of());
  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());
  private static final BlockState GRASS =
      new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
  private static final Cell PLANTED_CELL = new Cell(4, 5, 5);
  private static final Layered CUT = new Layered(4, 5, 5, 4, 0, List.of());
  private static final SourceGuard PLANTING_GUARD = new SourceGuard(PLANTED_CELL, TRUNK);
  private final CapturedWorld world = new CapturedWorld();

  @Test
  void versionSevenKeepsTheOrdinaryGuardAtEveryOtherCutCell() throws Exception {
    // Water at Y 5 and the exact log at Y 7 refine a single cut through Y 4 to 8.
    byte[] golden =
        HexFormat.of()
            .parseHex(
                """
                4145575307000000000000000000000000000000000000000000000000000000
                00000000000000000000000000000000020f6d696e6563726166743a77617465
                7200000001056c6576656c0130116d696e6563726166743a6f616b5f6c6f6700
                0000010461786973017900000002000000040000000500000005000000000000
                0004000000050000000700000001000000010000000400000005000000080000
                0003000000000000000000000000000000000000000000000000fc83a079
                """
                    .replace("\n", ""));
    var rows = List.of(new Layered(4, 5, 8, 3, 0, List.of()));
    var water = new SourceGuard(new Cell(4, 5, 5), WaterBodies.SOURCE);
    var planting = new SourceGuard(new Cell(4, 5, 7), TRUNK);
    assertArrayEquals(
        golden, encode(rows, List.of(), List.of(), List.of(), List.of(planting, water)));
    var ordinary =
        assertInstanceOf(
            Form.Removal.class,
            lower(encode(rows, List.of(), List.of(), List.of(), List.of())).getFirst());

    var forms = lower(golden);

    assertEquals(
        List.of(
            new Form.Removal(Ground.cell(4, 4, 5), ordinary.blocks()),
            new Form.Removal(Ground.cell(4, 5, 5), List.of(WaterBodies.SOURCE.block())),
            new Form.Removal(Ground.cell(4, 6, 5), ordinary.blocks()),
            new Form.Removal(Ground.cell(4, 7, 5), List.of(TRUNK.block())),
            new Form.Removal(Ground.cell(4, 8, 5), ordinary.blocks())),
        forms);

    golden[4] = 6;
    var checksum = new CRC32();
    checksum.update(golden, 0, golden.length - Integer.BYTES);
    ByteBuffer.wrap(golden).putInt(golden.length - Integer.BYTES, (int) checksum.getValue());
    assertLoweringRefusal(golden, "a source guard predecessor is not a water source");

    var accepted = new AcceptedSolution(ByteBuffer.wrap(golden));
    var ground = storedWrites(Map.of(5, new IntactGround.Write(GRASS, GRASS)));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> accepted.releaseCompletedRetirements(ground, List.of()));
    assertTrue(
        failure.getMessage().contains("a source guard predecessor is not a water source"),
        failure::getMessage);
  }

  @Test
  void plantingGuardCannotRefineAFillOrAnExactEdit() throws IOException {
    var filled = new Layered(4, 5, 4, 5, 0, List.of(new Run(5, 5, GRASS)));
    var exact = new Placement(PLANTED_CELL, BARE_LOG);
    var guard = List.of(PLANTING_GUARD);

    for (byte[] payload :
        List.of(
            encode(List.of(filled), List.of(), List.of(), List.of(), guard),
            encode(List.of(CUT), List.of(), List.of(exact), List.of(), guard),
            encode(List.of(), List.of(exact), List.of(), List.of(), guard))) {
      assertLoweringRefusal(payload, "a planting guard must belong to a ground cut");
    }
    assertLoweringRefusal(
        encode(List.of(), List.of(), List.of(), List.of(), guard),
        "a source guard has no authored write");
  }

  @Test
  void bareTreeIdCannotBeAPlantingGuardPredecessor() throws IOException {
    var bare = new SourceGuard(PLANTED_CELL, BARE_LOG);
    byte[] payload = encode(List.of(CUT), List.of(), List.of(), List.of(), List.of(bare));

    assertLoweringRefusal(
        payload, "a source guard predecessor must be a water source or a planting state");
  }

  @Test
  void readerUsesTheVersionSevenCutAndReleasesUnclaimedNoOps() throws IOException {
    var restored = new Restoration(new Cell(4, 5, 6), TRUNK, GRASS);
    var payload =
        encode(List.of(CUT), List.of(), List.of(), List.of(restored), List.of(PLANTING_GUARD));
    var noOp = new IntactGround.Write(GRASS, GRASS);
    var ground = storedWrites(Map.of(5, noOp, 6, noOp));
    var accepted = new AcceptedSolution(ByteBuffer.wrap(payload));

    accepted.releaseCompletedRetirements(ground, List.of());

    assertEquals(Set.of(5), ground.columns.get(Ground.key(4, 5)).writes().keySet());
    assertEquals(TRUNK, accepted.plantingCutPredecessor(PLANTED_CELL));
    assertEquals(Map.of(), accepted.plantingPlacements());
  }

  @Test
  void heldCellTakesNoPlantingGuardSoTheAnswerStaysOnceTheStructureStands() throws Exception {
    world.raisedPadAt(4, 4);
    world.captureBlock(4, 5, 5, TRUNK.block());
    var planting = new Placement(PLANTED_CELL, BARE_LOG);
    var payload =
        ByteBuffer.wrap(encode(List.of(CUT), List.of(), List.of(planting), List.of(), List.of()));
    accept(payload, Map.of(5, new IntactGround.Write(TRUNK, GRASS)));
    var pier = Formation.builder().hold(4, 5, 5, 5, GRASS);
    world.fitFormations(world.registerFormation("pier", pier));
    var standing = assertInstanceOf(Solution.class, world.solve());

    world.captureBlock(4, 5, 5, "minecraft:stone_bricks");
    var built = assertInstanceOf(Solution.class, world.solve());

    assertEquals(standing.data(), built.data());
  }

  /// Accepts a payload together with the saved ground that binds to it.
  private void accept(ByteBuffer payload, Map<Integer, IntactGround.Write> writes)
      throws IOException {
    var store = storedWrites(writes).encode(payload);
    world.acceptProposal(
        new Solution(
            SOLVED,
            payload,
            "",
            List.of(),
            List.of(new StoreFile(CapturedStore.ground(GRADE), store))));
  }

  @Test
  void verifiedWitnessWithoutPlantingOwnershipCannotGrantAnException() throws IOException {
    verifyRetirementRefusal(List.of(CUT), List.of(), new IntactGround.Write(AIR, TRUNK));
  }

  @Test
  void savedPredictionWithoutPairedPlantingCannotGrantAnException() throws IOException {
    var previous = new IntactGround.Write(TRUNK, GRASS).withApplied(TRUNK);

    verifyRetirementRefusal(List.of(CUT), List.of(), previous);
  }

  @Test
  void verifiedPlantingOutsideTheEarlierCutCannotGrantAnException() throws IOException {
    verifyRetirementRefusal(
        List.of(),
        List.of(new Placement(PLANTED_CELL, BARE_LOG)),
        new IntactGround.Write(TRUNK, GRASS));
  }

  private void verifyRetirementRefusal(
      List<Layered> rows, List<Placement> placements, IntactGround.Write previous)
      throws IOException {
    world.raisedPadAt(4, 4);
    world.captureBlock(4, 5, 5, TRUNK.block());
    var payload = ByteBuffer.wrap(encode(rows, List.of(), placements, List.of(), List.of()));
    accept(payload, Map.of(5, previous));

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertTrue(
        stopped.summary().contains("The planned change cannot replace minecraft:oak_log"),
        stopped::summary);
  }

  private static IntactGround storedWrites(Map<Integer, IntactGround.Write> writes) {
    var ground = new IntactGround(0, 12);
    ground.columns.put(
        Ground.key(4, 5),
        new IntactGround.Column(List.of(new IntactGround.Run(12, GRASS)), new TreeMap<>(writes)));
    return ground;
  }

  private byte[] encode(
      List<Layered> rows,
      List<Placement> clears,
      List<Placement> placements,
      List<Restoration> restorations,
      List<SourceGuard> guards)
      throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.layered(
        bytes,
        world.grading(world.survey()).design,
        rows,
        clears,
        placements,
        restorations,
        guards);
    return bytes.toByteArray();
  }

  private List<Form> lower(byte[] payload) throws Exception {
    world.acceptSolution(new Solution(SOLVED, ByteBuffer.wrap(payload), "", List.of()));
    return world.lowerSolved();
  }

  private void assertLoweringRefusal(byte[] payload, String reason) {
    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));
    assertTrue(failure.getMessage().contains(reason), failure::getMessage);
  }
}
