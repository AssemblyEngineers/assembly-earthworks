package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Gap;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.Run;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercises restoration ownership and the independent guarded payload and history layouts.
final class RestorationTest {
  private static final Cell FORMER_SOURCE = new Cell(4, 5, 5);
  private static final BlockState GRASS =
      new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final Restoration RESTORE_GRASS =
      new Restoration(FORMER_SOURCE, WaterBodies.SOURCE, GRASS);
  private final CapturedWorld world = new CapturedWorld();

  @Test
  void versionFiveRestorationCarriesThePredecessorAndOriginalPaletteReferences() throws Exception {
    // AEWS v5: zero design digest, no fits or edges, water and grass, no authored writes, one
    // restoration (x=4, z=5, y=5) guarded by palette entry 0 and returning entry 1.
    byte[] golden =
        hex(
            """
            4145575305000000000000000000000000000000000000000000000000000000
            00000000000000000000000000000000020f6d696e6563726166743a77617465
            7200000001056c6576656c0130156d696e6563726166743a67726173735f626c
            6f636b0000000105736e6f777904747275650000000000000000000000000000
            00010000000400000005000000050000000000000001786e9c08
            """);
    assertArrayEquals(golden, encode(List.of(), List.of(), List.of(RESTORE_GRASS)));

    var solid = assertInstanceOf(Form.GuardedSolid.class, lower(golden).getFirst());

    assertEquals(Ground.cell(4, 5, 5), solid.box());
    assertEquals(GRASS, solid.part().content());
    assertEquals(List.of("minecraft:water"), solid.over());
  }

  @Test
  void versionNineCarriesTheGapsThatAColumnKeepsOpen() throws Exception {
    // AEWS v9: zero design digest, no fits or edges, dirt, and one column at (4, 5) filled from
    // Y 0 to 8 that keeps Y 3 to 4 and Y 6 open.
    byte[] golden = hex(Files.readString(Path.of("tests/store/solved-v9.hex")).strip());
    var row =
        new Layered(
                4,
                5,
                0,
                8,
                0,
                List.of(new Run(1, 2, DIRT), new Run(5, 5, DIRT), new Run(7, 8, DIRT)))
            .keeping(List.of(new Gap(3, 4), new Gap(6, 6)));
    assertArrayEquals(golden, encode(List.of(row), List.of(), List.of()));

    var written = lower(golden).stream().map(RestorationTest::heights).toList();

    assertEquals(List.of("1..2", "5..5", "7..8"), written);
  }

  private static String heights(Form form) {
    var solid = assertInstanceOf(Form.GuardedSolid.class, form);
    return solid.box().min().y() + ".." + solid.box().max().y();
  }

  @Test
  void versionFiveHistorySeparatesTheProposedTargetFromTheExactCapture() throws IOException {
    // AEGS v5: SHA-256 of "solved", survey of (-5, 8), intact dirt and air, then a proposed
    // stone write at Y -1 with a grass block witnessed there, including its snowy property.
    byte[] golden =
        hex(
            """
            4145475305ca7b7333032bd3997d54309f7ec80433afa74d2b8ad4cd27ff3f2e
            d87311aa83ffffffff0000000000000001fffffffb00000008ffffffff000000
            0003000000040e6d696e6563726166743a64697274000000000d6d696e656372
            6166743a616972000000000f6d696e6563726166743a73746f6e650000000015
            6d696e6563726166743a67726173735f626c6f636b0000000105736e6f777905
            66616c736500000001fffffffb00000008000000020000000100000000000000
            010000000100000001ffffffff0000000200000003b762341c
            """);
    var solved = ByteBuffer.wrap("solved".getBytes(StandardCharsets.US_ASCII));
    var store = IntactGround.decode(ByteBuffer.wrap(golden), solved, -1, 0);
    var column = store.columns.get(Ground.key(-5, 8));

    assertEquals(DIRT, column.original(-1));
    assertEquals(new BlockState("minecraft:stone", Map.of()), column.writes().get(-1).target());
    assertEquals(
        new BlockState("minecraft:grass_block", Map.of("snowy", "false")),
        column.writes().get(-1).witnessed());
    assertEquals(ByteBuffer.wrap(golden), store.encode(solved));
  }

  @Test
  void legacyHistoryReleasesOnlyNoOpsOutsideThePairedAuthoredFootprint() throws IOException {
    var row = new Layered(4, 5, 5, 5, 0, List.of(new Run(5, 5, GRASS)));
    var pending = new Restoration(new Cell(4, 5, 7), WaterBodies.SOURCE, GRASS);
    var payload = ByteBuffer.wrap(encode(List.of(row), List.of(), List.of(pending)));
    var ground = new IntactGround(0, 12);
    var original = List.of(new IntactGround.Run(12, GRASS));
    var noOp = new IntactGround.Write(GRASS, GRASS);
    var awaitingRestore = new IntactGround.Write(GRASS, WaterBodies.SOURCE);
    long activeColumn = Ground.key(4, 5);
    long retiredColumn = Ground.key(5, 5);
    ground.columns.put(
        activeColumn,
        new IntactGround.Column(
            original, new TreeMap<>(Map.of(5, noOp, 6, noOp, 7, awaitingRestore))));
    ground.columns.put(
        retiredColumn, new IntactGround.Column(original, new TreeMap<>(Map.of(5, noOp))));
    var legacy = IntactGround.decode(ground.encode(payload), payload, 0, 12);

    new AcceptedSolution(payload).releaseCompletedRetirements(legacy, List.of());

    assertEquals(Map.of(5, noOp, 7, awaitingRestore), legacy.columns.get(activeColumn).writes());
    assertFalse(legacy.columns.containsKey(retiredColumn));
  }

  @Test
  void versionSixSplitsAMaterialRunAroundOnlyTheWitnessedSource() throws Exception {
    // AEWS v6: water and dirt palette, a guard at (4, 5, 4), then a dirt run from Y 3 to 5.
    byte[] golden =
        hex(
            """
            41455753060000000000000000000000000000000000000000000000000000
            0000000000000000000000000000000000020f6d696e6563726166743a7761
            74657200000001056c6576656c01300e6d696e6563726166743a6469727400
            00000000000001000000040000000500000004000000000000000100000004
            00000005000000050000000500000000000000000000000100000003000000
            05000000010000000000000000000000000cd67c6b
            """);
    var row = new Layered(4, 5, 5, 5, 0, List.of(new Run(3, 5, DIRT)));
    var guard = new SourceGuard(new Cell(4, 5, 4), WaterBodies.SOURCE);
    assertArrayEquals(golden, encode(List.of(row), List.of(), List.of(), List.of(guard)));

    var forms = lower(golden);

    assertEquals(3, forms.size());
    for (int i = 0; i < forms.size(); i++) {
      var solid = assertInstanceOf(Form.GuardedSolid.class, forms.get(i));
      assertEquals(Ground.cell(4, i + 3, 5), solid.box());
      assertEquals(DIRT, solid.part().content());
      if (i == 1) assertEquals(List.of(WaterBodies.SOURCE.block()), solid.over());
      else {
        assertTrue(solid.over().contains(Ground.AIR));
        assertFalse(solid.over().contains(WaterBodies.SOURCE.block()));
      }
    }
  }

  @Test
  void sourceGuardCannotCreateAnUnownedWrite() throws IOException {
    var guard = new SourceGuard(FORMER_SOURCE, WaterBodies.SOURCE);
    byte[] payload = encode(List.of(), List.of(), List.of(), List.of(guard));

    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));

    assertTrue(failure.getMessage().contains("source guard has no authored write"));
  }

  @Test
  void loweringRefusesFlowingWaterAsEvidenceForAnActiveWrite() throws IOException {
    var cut = new Layered(4, 5, 5, 4, 0, List.of());
    var flowing = new BlockState(WaterBodies.SOURCE.block(), Map.of("level", "1"));
    var guard = new SourceGuard(FORMER_SOURCE, flowing);
    byte[] payload = encode(List.of(cut), List.of(), List.of(), List.of(guard));

    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));

    assertTrue(failure.getMessage().contains("source guard predecessor is not a water source"));
  }

  @Test
  void ordinaryPlacementBesideARestorationKeepsTheGeneralFillGuard() throws Exception {
    var placement = new Placement(new Cell(5, 5, 5), DIRT);
    var air = new BlockState(Ground.AIR, Map.of());
    var restoreAir = new Restoration(new Cell(3, 5, 6), DIRT, air);

    var forms = lower(encode(List.of(), List.of(placement), List.of(RESTORE_GRASS, restoreAir)));

    assertEquals(3, forms.size());
    var fill = assertInstanceOf(Form.GuardedSolid.class, forms.get(0));
    assertEquals(Ground.cell(5, 5, 5), fill.box());
    assertTrue(fill.over().contains(Ground.AIR));
    assertFalse(fill.over().contains(WaterBodies.SOURCE.block()));
    assertEquals(new Form.Removal(Ground.cell(3, 6, 5), List.of(DIRT.block())), forms.get(1));
    assertEquals(
        List.of(WaterBodies.SOURCE.block()),
        assertInstanceOf(Form.GuardedSolid.class, forms.get(2)).over());
  }

  @Test
  void loweringRefusesFlowingWaterAsRestorationEvidence() throws IOException {
    var flowing = new BlockState(WaterBodies.SOURCE.block(), Map.of("level", "1"));
    byte[] payload =
        encode(List.of(), List.of(), List.of(new Restoration(FORMER_SOURCE, flowing, GRASS)));

    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));

    assertTrue(failure.getMessage().contains("restoration predecessor is not a source"));
  }

  @Test
  void loweringRefusesARestorationInThePartOfACutAlreadySplitByAPlacement() throws IOException {
    var cut = new Layered(4, 5, 6, 3, 0, List.of());
    var placement = new Placement(new Cell(4, 5, 6), DIRT);
    byte[] payload = encode(List.of(cut), List.of(placement), List.of(RESTORE_GRASS));

    var failure = assertThrows(LoweringRefusal.class, () -> lower(payload));

    assertTrue(failure.getMessage().contains("a restoration overlaps"), failure::getMessage);
  }

  @Test
  void finalWriteCheckRefusesToRestoreACellTheTerrainAlreadyClaims() {
    var ground = world.survey();
    var check = new TerrainCheck(ground, world.grading(ground));
    var resurfacing = new Layered(4, 5, 5, 5, 0, List.of(new Run(5, 5, GRASS)));
    var edits =
        new TerrainEdits(List.of(resurfacing), TerrainEdits.Vegetation.NONE, List.of(), List.of());
    var footprint = check.verify(edits, (x, y, z) -> WaterBodies.Climate.STABLE);

    var failure =
        assertThrows(
            Refusal.class,
            () -> check.verifyRestorations(footprint, List.of(RESTORE_GRASS), Set.of()));

    assertEquals(Ground.cell(4, 5, 5), failure.box);
    assertTrue(failure.getMessage().contains("conflicting edits"), failure::getMessage);
  }

  /// A cell that waits for a structure is emptied. That admits no restoration elsewhere to differ
  /// from the ground that was there.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void finalWriteCheckRefusesToRestoreAnotherBlockThanTheOriginal(boolean anotherCellWaits) {
    var ground = world.survey();
    var check = new TerrainCheck(ground, world.grading(ground));
    var edits = new TerrainEdits(List.of(), TerrainEdits.Vegetation.NONE, List.of(), List.of());
    var footprint = check.verify(edits, (x, y, z) -> WaterBodies.Climate.STABLE);
    var waiting = anotherCellWaits ? Set.of(new Cell(4, 7, 5)) : Set.<Cell>of();
    var emptied = new Restoration(FORMER_SOURCE, WaterBodies.SOURCE, originalState(Ground.AIR));

    var failure =
        assertThrows(
            Refusal.class, () -> check.verifyRestorations(footprint, List.of(emptied), waiting));

    assertEquals(Ground.cell(4, 5, 5), failure.box);
    assertTrue(failure.getMessage().contains("does not match"), failure::getMessage);
  }

  private byte[] encode(List<Layered> rows, List<Placement> placements, List<Restoration> retired)
      throws IOException {
    return encode(rows, placements, retired, List.of());
  }

  private byte[] encode(
      List<Layered> rows,
      List<Placement> placements,
      List<Restoration> retired,
      List<SourceGuard> guards)
      throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.layered(
        bytes, world.grading(world.survey()).design, rows, List.of(), placements, retired, guards);
    return bytes.toByteArray();
  }

  private List<Form> lower(byte[] payload) throws Exception {
    world.acceptSolution(new Solution(new Name("solved"), ByteBuffer.wrap(payload), "", List.of()));
    return world.lowerSolved();
  }

  private static byte[] hex(String content) {
    return HexFormat.of().parseHex(content.replace("\n", ""));
  }
}
