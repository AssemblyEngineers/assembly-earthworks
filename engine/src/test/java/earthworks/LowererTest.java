package earthworks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Column;
import earthworks.authoring.SolvedWriter.Placement;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Pins the legacy layouts and payload refusals without a world.
final class LowererTest {
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState PLANT =
      new BlockState("minecraft:oak_leaves", Map.of("persistent", "true", "distance", "1"));
  private static final Role EARTH =
      new Role(new RoleName("earthworks:ground"), SpatialClass.EARTH, Scope.UNSCOPED);
  private static final int DIRT_ENTRY = 0;
  private static final int NO_FACES = 0;
  private static final int EAST_FACE = 2;
  private static final int UNKNOWN_FACE_BIT = 16;
  private static final int AEWS_MAGIC = 0x41455753;
  private static final String CLEAR_ADVICE =
      " Restore both files of the last applied plan, or delete both and solve again.";
  private static final Design SITE =
      new Design(
          Fingerprints.CURRENT,
          List.of(new Box(new Position(-20, -20, -20), new Position(20, 20, 20))),
          List.of(),
          List.of());
  private static final WireColumn FILL = filledColumn(0, 0, 3);
  private static final WireColumn CUT = new WireColumn(0, 0, 5, 1, NO_FACES, List.of());
  private static final WireColumn ADJACENT_WITNESS =
      new WireColumn(1, 0, 0, 0, NO_FACES, List.of());
  private final Terrain terrain = new Terrain(EARTH);

  @Test
  void refusesUnsolvedEarthworkAsMissingItsSolution() {
    Element unsolved = SITE.element(null);

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(unsolved));

    assertEquals("missing_solution", refusal.getMessage());
  }

  /// Reversing the declared rows does not affect the canonical bytes.
  @Test
  void versionOneWriterCanonicalizesColumnOrder() throws IOException {
    var reordered = List.of(uniformColumn(0, 0, 2), uniformColumn(8, 9, -3));
    byte[] canonical = canonicalVersionOne();

    byte[] bytes = versionOne(reordered, List.of(new Cell(1, 2, 3)), List.of(plantPlacement()));

    assertArrayEquals(canonical, bytes);
  }

  /// The intact top is excluded from fill and included in a natural-only cut.
  @Test
  void versionOneLowersExactFillCutClearAndPlantInOrder() throws IOException, LoweringRefusal {
    Element solved = SITE.element(canonicalVersionOne());

    List<Form> forms = terrain.lower(solved);

    assertEquals(4, forms.size());
    assertEquals(solid(0, 0, 1, 2, DIRT), forms.get(0));
    assertNaturalCut(forms.get(1), columnBox(8, 9, -2, 0));
    assertEquals(new Form.Clear(columnBox(1, 2, 3, 3)), forms.get(2));
    assertEquals(solid(3, 4, 5, 5, PLANT), forms.get(3));
  }

  /// Each fingerprint failure compares the unchanged payload against just one changed input.
  @ParameterizedTest(name = "{0}")
  @EnumSource(value = Fingerprints.class, names = "CURRENT", mode = EnumSource.Mode.EXCLUDE)
  void refusesEachStaleInputFingerprint(Fingerprints stale) throws IOException {
    var design = new Design(stale, SITE.areas(), SITE.keeps(), SITE.terraces());
    Element solved = design.element(canonicalVersionOne());

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals("stale_solution", refusal.getMessage());
  }

  /// Keeps override permissions from a work box covering the same cells.
  @Test
  void refusesProtectedWrites() throws IOException {
    Box keep = columnBox(0, 0, 1, 1);
    var design = new Design(SITE.fingerprints(), SITE.areas(), List.of(keep), SITE.terraces());
    Element solved = design.element(canonicalVersionOne());

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(
        "Saved solution would change blocks in the Box for Keep area 1, from [0, 1, 0] to"
            + " [0, 1, 0] (inclusive). Proposed edit: x=0, z=0, y=1..2 (inclusive).",
        refusal.getMessage());
  }

  /// A two-cell rise or fall in two columns exceeds the rounded one-third grade.
  @ParameterizedTest(name = "{0} axis from y={1}")
  @CsvSource({"X,2", "X,-2", "Z,2", "Z,-2"})
  void refusesCumulativeGradeViolation(ProfileAxis axis, int startY) throws IOException {
    int step = Integer.signum(startY);
    int targetY = startY + 2 * step;
    var rows =
        List.of(
            axis.columnAt(0, startY), axis.columnAt(1, startY + step), axis.columnAt(2, targetY));
    Element solved = SITE.element(versionOne(rows, List.of(), List.of()));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    String slopeLabel = startY < 0 ? "Cut slope" : "Fill slope";
    assertEquals(axis.expectedRefusal(0, startY, 2, targetY, slopeLabel), refusal.getMessage());
  }

  /// Each pair rises by at most the ceiling of one third of its separation.
  @ParameterizedTest(name = "{0} axis")
  @EnumSource(ProfileAxis.class)
  void acceptsLegalRoundingAlongBothAxes(ProfileAxis axis) throws IOException, LoweringRefusal {
    var rows =
        List.of(
            axis.columnAt(0, 1),
            axis.columnAt(1, 2),
            axis.columnAt(2, 2),
            axis.columnAt(3, 2),
            axis.columnAt(4, 3));
    Element solved = SITE.element(versionOne(rows, List.of(), List.of()));

    List<Form> forms = terrain.lower(solved);

    assertEquals(5, forms.size());
  }

  /// Touching boxes can cover a write regardless of their declaration order.
  @Test
  void acceptsAdjacentWorkBoxesCoveringOneWrite() throws IOException, LoweringRefusal {
    var areas = List.of(columnBox(0, 0, 2, 3), columnBox(0, 0, 1, 1));
    var design = new Design(SITE.fingerprints(), areas, List.of(), List.of());
    Element solved = design.element(versionTwo(FILL));

    List<Form> forms = terrain.lower(solved);

    assertEquals(List.of(solid(0, 0, 1, 3, DIRT)), forms);
  }

  /// Reports the first uncovered cell when a proposed write crosses a gap.
  @Test
  void refusesAWriteAcrossGapInWorkBoxes() throws IOException {
    var areas = List.of(columnBox(0, 0, 3, 3), columnBox(0, 0, 1, 1));
    var design = new Design(SITE.fingerprints(), areas, List.of(), List.of());
    Element solved = design.element(versionTwo(FILL));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(
        "Saved solution would change blocks outside Areas: x=0, z=0, y=1..3 (inclusive)."
            + " The first uncovered block is at y=2.",
        refusal.getMessage());
  }

  /// The complete material run lands above the intact top through the target.
  @Test
  void versionTwoLowersTheExactMaterialInterval() throws IOException, LoweringRefusal {
    Element solved = SITE.element(versionTwo(FILL));

    List<Form> forms = terrain.lower(solved);

    assertEquals(List.of(solid(0, 0, 1, 3, DIRT)), forms);
  }

  /// The east face permits a steep step without also adding a wall write.
  @Test
  void versionTwoFaceSeparatesAdjacentProfiles() throws IOException, LoweringRefusal {
    Element solved = SITE.element(versionTwo(FILL.withFaces(EAST_FACE), ADJACENT_WITNESS));

    List<Form> forms = terrain.lower(solved);

    assertEquals(List.of(solid(0, 0, 1, 3, DIRT)), forms);
  }

  /// A declaration boundary alone does not reset rounding: equal ratios form one run.
  @Test
  void equalValuedGradesOfDifferentTerracesShareOneRun() throws IOException {
    var design = designWithTerraces(terrace(0, 1), terrace(1, 2));
    Element solved =
        design.element(
            versionTwo(filledColumn(0, 0, 1), filledColumn(1, 0, 2), filledColumn(2, 0, 3)));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(ProfileAxis.X.expectedRefusal(0, 1, 2, 3, "Terrace slope"), refusal.getMessage());
  }

  /// The same two rises are too steep when joined by one terrace grade.
  @Test
  void equalValuedEdgesOfOneTerraceShareWitnesses() throws IOException {
    var design = designWithTerraces(terrace(0, 2));
    Element solved =
        design.element(
            versionTwo(filledColumn(0, 0, 1), filledColumn(1, 0, 2), filledColumn(2, 0, 3)));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(ProfileAxis.X.expectedRefusal(0, 1, 2, 3, "Terrace slope"), refusal.getMessage());
  }

  /// A change of ratio forgets older witnesses, but still checks the new incoming edge.
  @Test
  void gradeBoundaryRetainsImmediatelyPrecedingSample() throws IOException {
    var steeper = new TerraceGrade(terrace(0, 1).box(), Optional.of(new Rational(1, 2)));
    var design = designWithTerraces(steeper, terrace(1, 2));
    Element solved =
        design.element(
            versionTwo(filledColumn(0, 0, 1), filledColumn(1, 0, 2), filledColumn(2, 0, 4)));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(ProfileAxis.X.expectedRefusal(1, 2, 2, 4, "Terrace slope"), refusal.getMessage());
  }

  @Test
  void omittedTerraceSlopeRetainsTheBaseGrade() throws IOException {
    var declared = new TerraceGrade(terrace(0, 2).box(), Optional.empty());
    var design = designWithTerraces(declared);
    Element solved =
        design.element(
            versionTwo(filledColumn(0, 0, 1), filledColumn(1, 0, 2), filledColumn(2, 0, 3)));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(ProfileAxis.X.expectedRefusal(0, 1, 2, 3, "Fill slope"), refusal.getMessage());
  }

  @Test
  void explicitZeroTerraceSlopeDoesNotInheritTheBaseGrade() throws IOException {
    var declared = new TerraceGrade(terrace(0, 1).box(), Optional.of(new Rational(0, 1)));
    Element solved = designWithTerraces(declared).element(versionTwo(FILL));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals("Terrace slope must be greater than 0. Got 0/1.", refusal.getMessage());
  }

  /// Exact removals match only their expected block ID, unlike natural cuts.
  @Test
  void versionThreeLowersExactRemovalAndPlacement() throws IOException, LoweringRefusal {
    var edits = ExactEdits.removalAndPlacement(dirtCell(1, 0, 3), dirtCell(1, 0, 4));
    Element solved = SITE.element(versionThree(FILL, edits));

    List<Form> forms = terrain.lower(solved);

    assertEquals(
        List.of(
            solid(0, 0, 1, 3, DIRT),
            new Form.Removal(columnBox(1, 0, 3, 3), List.of("minecraft:dirt")),
            solid(1, 0, 4, 4, DIRT)),
        forms);
  }

  /// The placement takes y=3 out of an otherwise continuous cut from y=2 through y=5.
  @Test
  void versionThreeExactPlacementSplitsTheNaturalCut() throws IOException, LoweringRefusal {
    Element solved = SITE.element(versionThree(CUT, ExactEdits.place(dirtCell(0, 0, 3))));

    List<Form> forms = terrain.lower(solved);

    assertEquals(3, forms.size());
    assertNaturalCut(forms.get(0), columnBox(0, 0, 2, 2));
    assertEquals(solid(0, 0, 3, 3, DIRT), forms.get(1));
    assertNaturalCut(forms.get(2), columnBox(0, 0, 4, 5));
  }

  /// Fill skips the opening above intact ground, so no run covers y=3 through y=5.
  @Test
  void versionFourLeavesTheOpeningUnwrittenAboveIntactGround() throws IOException, LoweringRefusal {
    var row = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 2), dirtRun(6, 9)));
    Element solved = SITE.element(versionFour(OpenedColumn.opening(row, 3, 5), ExactEdits.NONE));

    List<Form> forms = terrain.lower(solved);

    assertEquals(List.of(solid(0, 0, 1, 2, DIRT), solid(0, 0, 6, 9, DIRT)), forms);
  }

  /// Natural ground already inside the opening goes by exact removals, and fill starts above it.
  @Test
  void versionFourClearsNaturalGroundInTheOpeningWithExactRemovals()
      throws IOException, LoweringRefusal {
    var row = new WireColumn(0, 0, 5, 9, NO_FACES, List.of(dirtRun(6, 9)));
    var edits = ExactEdits.remove(dirtCell(0, 0, 3), dirtCell(0, 0, 4), dirtCell(0, 0, 5));
    Element solved = SITE.element(versionFour(OpenedColumn.opening(row, 3, 5), edits));

    List<Form> forms = terrain.lower(solved);

    assertEquals(
        List.of(
            solid(0, 0, 6, 9, DIRT),
            new Form.Removal(columnBox(0, 0, 3, 3), List.of("minecraft:dirt")),
            new Form.Removal(columnBox(0, 0, 4, 4), List.of("minecraft:dirt")),
            new Form.Removal(columnBox(0, 0, 5, 5), List.of("minecraft:dirt"))),
        forms);
  }

  @Test
  void versionFourColumnWithoutOpeningLowersLikeVersionThree() throws IOException, LoweringRefusal {
    Element solved = SITE.element(versionFour(OpenedColumn.none(FILL), ExactEdits.NONE));

    List<Form> forms = terrain.lower(solved);

    assertEquals(List.of(solid(0, 0, 1, 3, DIRT)), forms);
  }

  /// A fill leaves out its gap, and a cut passes over each of its gaps.
  @Test
  void versionNineWritesNothingInAGap() throws IOException, LoweringRefusal {
    var filled = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 2), dirtRun(5, 9)));
    var cut = new WireColumn(3, 0, 9, 2, NO_FACES, List.of());
    Element solved = SITE.element(versionNine(gaps(filled, 3, 4), gaps(cut, 4, 5, 8, 8)));

    List<Form> forms = terrain.lower(solved);

    assertEquals(5, forms.size());
    assertEquals(solid(0, 0, 1, 2, DIRT), forms.get(0));
    assertEquals(solid(0, 0, 5, 9, DIRT), forms.get(1));
    assertNaturalCut(forms.get(2), columnBox(3, 0, 3, 3));
    assertNaturalCut(forms.get(3), columnBox(3, 0, 6, 7));
    assertNaturalCut(forms.get(4), columnBox(3, 0, 9, 9));
  }

  @Test
  void versionNineFillsAroundAGapAndAnOpeningThatMeet() throws IOException, LoweringRefusal {
    var column = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(8, 9)));
    var row = new GappedColumn(OpenedColumn.opening(column, 3, 5), 1, 2, 6, 7);

    List<Form> forms = terrain.lower(SITE.element(versionNine(row)));

    assertEquals(List.of(solid(0, 0, 8, 9, DIRT)), forms);
  }

  @Test
  void versionNineRefusesAMisplacedGapOrAWriteInOne() throws IOException {
    var filled = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 2), dirtRun(5, 9)));
    var cut = new WireColumn(0, 0, 9, 2, NO_FACES, List.of());

    assertRefused("is kept open", versionNine(gaps(filled, 2, 4)));
    assertRefused("is kept open", versionNine(gaps(filled, 3, 5)));
    assertRefused("fill leaves a gap", versionNine(gaps(filled, 3, 3)));
    assertRefused("is misplaced", versionNine(gaps(filled, 3, 9)));
    assertRefused("is misplaced", versionNine(gaps(filled, 0, 4)));
    assertRefused("is misplaced", versionNine(gaps(cut, 2, 4)));
    assertRefused("is misplaced", versionNine(gaps(cut, 4, 10)));
    assertRefused("is misplaced", versionNine(gaps(cut, 5, 4)));
    assertRefused("is misplaced", versionNine(gaps(cut, 4, 5, 6, 7)));
    assertRefused("is misplaced", versionNine(gaps(cut, 6, 7, 4, 4)));
    assertRefused(
        "enters cells kept open",
        versionNine(ExactEdits.place(dirtCell(0, 0, 5)), gaps(cut, 5, 5)));
    assertRefused(
        "enters cells kept open",
        versionNine(ExactEdits.remove(dirtCell(0, 0, 5)), gaps(cut, 5, 5)));
  }

  private void assertRefused(String reason, byte[] payload) {
    var refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(SITE.element(payload)));
    assertTrue(refusal.getMessage().contains(reason), refusal::getMessage);
  }

  private static GappedColumn gaps(WireColumn column, int... bounds) {
    return new GappedColumn(OpenedColumn.none(column), bounds);
  }

  /// The v9 wire is the v8 wire, here with no guards or restorations, with the gaps of each column
  /// after its opening.
  private static byte[] versionNine(ExactEdits edits, GappedColumn... rows) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    writeLayeredHeader(data, 9);
    data.writeInt(0);
    data.writeInt(rows.length);
    for (GappedColumn row : rows) {
      row.writeTo(data);
    }

    writeExactSection(data, edits.removals());
    writeExactSection(data, edits.placements());
    data.writeInt(0);
    return appendChecksum(bytes, data);
  }

  private static byte[] versionNine(GappedColumn... rows) throws IOException {
    return versionNine(ExactEdits.NONE, rows);
  }

  /// Each malformed case builds its own bytes before calling the real lowerer.
  @ParameterizedTest(name = "{0}")
  @MethodSource({
    "damagedVersionOne",
    "malformedVersionTwo",
    "malformedVersionThree",
    "malformedVersionFour"
  })
  void refusesMalformedPayload(MalformedPayload malformed) throws IOException {
    Element solved = SITE.element(malformed.payload().bytes());

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(malformed.expectedRefusal(), refusal.getMessage(), malformed.label());
  }

  /// A refusal holds 200 code points, and a right checksum lets a broken file state any heights.
  @Test
  void leavesTheAdviceOffASentenceThatHasNoRoomForIt() throws IOException {
    int low = Integer.MIN_VALUE;
    var row = new WireColumn(low, low, 0, low, NO_FACES, List.of());
    Element solved =
        SITE.element(versionFour(OpenedColumn.opening(row, low, low), ExactEdits.NONE));

    LoweringRefusal refusal = assertThrows(LoweringRefusal.class, () -> terrain.lower(solved));

    assertEquals(
        "Saved solution is damaged: an opening from y=-2147483648 to y=-2147483648 is not below"
            + " target y=-2147483648 at x=-2147483648, z=-2147483648.",
        refusal.getMessage());
  }

  /// Covers header damage, write permissions and overlaps in the uniform format.
  private static Stream<MalformedPayload> damagedVersionOne() {
    var clear = new Cell(1, 2, 3);
    return Stream.of(
        new MalformedPayload(
            "v1 checksum mismatch", LowererTest::damagedChecksum, "stale_solution"),
        new MalformedPayload("v1 truncated header", () -> new byte[2], "stale_solution"),
        new MalformedPayload(
            "a checksum after less than a header",
            () -> checksummed(new byte[8]),
            "stale_solution"),
        new MalformedPayload("another file type", LowererTest::anotherFileType, "stale_solution"),
        new MalformedPayload(
            "v1 out-of-area column",
            () -> versionOne(List.of(uniformColumn(100, 0, 1)), List.of(), List.of()),
            "Saved solution would change blocks outside Areas: x=100, z=0, y=1..1 (inclusive)."
                + " The first uncovered block is at y=1."),
        new MalformedPayload(
            "v1 clear overlaps terrain",
            () ->
                versionOne(List.of(uniformColumn(0, 0, 1)), List.of(new Cell(0, 0, 1)), List.of()),
            "Saved solution is damaged: version 1 block removals overlap a terrain column at"
                + " x=0, z=0, y=1."),
        new MalformedPayload(
            "v1 duplicate clears",
            () -> duplicateClear(clear),
            "Saved solution is damaged: version 1 block removals are out of order or repeated at"
                + " x=1, z=2, y=3."),
        new MalformedPayload(
            "v1 placement overlaps clear",
            () -> versionOne(List.of(), List.of(clear), List.of(new Placement(clear, DIRT))),
            "Saved solution is damaged: version 1 block placements overlap a block removal at"
                + " x=1, z=2, y=3."));
  }

  /// Covers separate violations of the layered column, material and profile rules.
  private static Stream<MalformedPayload> malformedVersionTwo() {
    return Stream.of(
        new MalformedPayload(
            "v2 fill gap",
            () -> versionTwo(FILL.withRuns(dirtRun(2, 3))),
            "Saved solution is damaged: fill leaves a gap at x=0, z=0; first missing y=1."),
        new MalformedPayload(
            "v2 unknown face bit",
            () -> versionTwo(FILL.withFaces(UNKNOWN_FACE_BIT)),
            "Saved solution is damaged: unrecognized step boundary flags (16) at x=0, z=0."),
        new MalformedPayload(
            "v2 unmarked steep step",
            () -> versionTwo(FILL, ADJACENT_WITNESS),
            ProfileAxis.X.expectedRefusal(0, 3, 1, 0, "Fill slope")),
        new MalformedPayload(
            "v2 reversed columns",
            () -> versionTwo(ADJACENT_WITNESS, FILL),
            "Saved solution is damaged: a layered column at x=0, z=0 is out of order or repeated."),
        new MalformedPayload(
            "v2 overlapping material runs",
            () -> versionTwo(FILL.withRuns(dirtRun(1, 2), dirtRun(2, 3))),
            "Saved solution is damaged: a material run overlaps another run or is out of order"
                + " at x=0, z=0, y=2."));
  }

  /// Keeps invalid exact operations in wire order so the decoder has to reject them.
  private static Stream<MalformedPayload> malformedVersionThree() {
    var cell = dirtCell(1, 0, 3);
    var missingMaterial = new ExactCell(1, 0, 3, 7);
    return Stream.of(
        new MalformedPayload(
            "v3 exact removal overlaps a material run",
            () -> versionThree(FILL, ExactEdits.remove(dirtCell(0, 0, 2))),
            "Saved solution is damaged: a version 3 removal overlaps a material run or another"
                + " block edit at x=0, z=0, y=2."),
        new MalformedPayload(
            "v3 exact placement overlaps an exact removal",
            () -> versionThree(FILL, ExactEdits.removalAndPlacement(cell, cell)),
            "Saved solution is damaged: a version 3 placement overlaps a material run or another"
                + " block edit at x=1, z=0, y=3."),
        new MalformedPayload(
            "v3 reversed removals",
            () -> versionThree(FILL, ExactEdits.remove(dirtCell(2, 0, 3), cell)),
            "Saved solution is damaged: version 3 block removals are out of order or repeated at"
                + " x=1, z=0, y=3."),
        new MalformedPayload(
            "v3 placement refers to a missing palette entry",
            () -> versionThree(FILL, ExactEdits.place(missingMaterial)),
            "Saved solution is damaged: material index 7 is out of range"
                + " (version 3 block placements)."),
        new MalformedPayload(
            "v3 exact removal overlaps natural excavation",
            () -> versionThree(CUT, ExactEdits.remove(dirtCell(0, 0, 3))),
            "Saved solution is damaged: a version 3 removal overlaps a ground cut at"
                + " x=0, z=0, y=3."));
  }

  /// Covers the opening's bounds and the single gap that it licenses in the fill.
  private static Stream<MalformedPayload> malformedVersionFour() {
    var below = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 4), dirtRun(6, 9)));
    var gapAbove = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 2), dirtRun(7, 9)));
    var gapBelow = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 1), dirtRun(7, 9)));
    var base = new WireColumn(0, 0, 0, 9, NO_FACES, List.of(dirtRun(1, 2), dirtRun(6, 9)));
    return Stream.of(
        new MalformedPayload(
            "v4 run enters the opening",
            () -> versionFour(OpenedColumn.opening(below, 3, 5), ExactEdits.NONE),
            "Saved solution is damaged: a material run from y=1 to y=4 enters the opening from"
                + " y=3 to y=5 at x=0, z=0."),
        new MalformedPayload(
            "v4 gap above the opening",
            () -> versionFour(OpenedColumn.opening(gapAbove, 3, 5), ExactEdits.NONE),
            "Saved solution is damaged: fill leaves a gap at x=0, z=0; first missing y=3."),
        new MalformedPayload(
            "v4 gap below the opening",
            () -> versionFour(OpenedColumn.opening(gapBelow, 4, 6), ExactEdits.NONE),
            "Saved solution is damaged: fill leaves a gap at x=0, z=0; first missing y=2."),
        new MalformedPayload(
            "v4 opening reaches the target",
            () -> versionFour(OpenedColumn.opening(base, 3, 9), ExactEdits.NONE),
            "Saved solution is damaged: an opening from y=3 to y=9 is not below target y=9"
                + " at x=0, z=0."),
        new MalformedPayload(
            "v4 reversed opening",
            () -> versionFour(OpenedColumn.opening(base, 5, 3), ExactEdits.NONE),
            "Saved solution is damaged: an opening from y=5 to y=3 is not below target y=9"
                + " at x=0, z=0."),
        new MalformedPayload(
            "v4 two openings in one column",
            () -> versionFour(new OpenedColumn(base, 2, 3, 5), ExactEdits.NONE),
            "Saved solution is damaged: a column opening count of 2 at x=0, z=0."),
        new MalformedPayload(
            "v10 is not supported", () -> versionWithNumber(10, FILL), "stale_solution"),
        new MalformedPayload(
            "v0 is not supported", () -> versionWithNumber(0, FILL), "stale_solution"));
  }

  private static Design designWithTerraces(TerraceGrade... terraces) {
    return new Design(SITE.fingerprints(), SITE.areas(), List.of(), List.of(terraces));
  }

  private static TerraceGrade terrace(int west, int east) {
    var box = new Box(new Position(west, 0, 0), new Position(east, 4, 0));
    return new TerraceGrade(box, Optional.of(new Rational(1, 3)));
  }

  private static Box columnBox(int x, int z, int lowY, int highY) {
    return new Box(new Position(x, lowY, z), new Position(x, highY, z));
  }

  private static Form.GuardedSolid solid(int x, int z, int lowY, int highY, BlockState state) {
    var part = Part.earth(EARTH, "ground", state, Firmness.FIRM);
    return new Form.GuardedSolid(columnBox(x, z, lowY, highY), part, Terrain.FILLABLE);
  }

  private static void assertNaturalCut(Form form, Box box) {
    var cut = assertInstanceOf(Form.Removal.class, form);
    assertEquals(box, cut.box());
    assertTrue(cut.blocks().contains("minecraft:dirt"), "cut must match natural dirt");
    assertFalse(cut.blocks().contains("minecraft:bricks"), "cut must not match built bricks");
    assertFalse(cut.blocks().contains("minecraft:oak_log"), "excavation is not a tree clearance");
  }

  private static Column uniformColumn(int x, int z, int targetY) {
    return new Column(x, z, 0, targetY, DIRT);
  }

  private static Placement plantPlacement() {
    return new Placement(new Cell(3, 4, 5), PLANT);
  }

  private static byte[] canonicalVersionOne() throws IOException {
    var reversedColumns = List.of(uniformColumn(8, 9, -3), uniformColumn(0, 0, 2));
    return versionOne(reversedColumns, List.of(new Cell(1, 2, 3)), List.of(plantPlacement()));
  }

  private static byte[] damagedChecksum() throws IOException {
    byte[] bytes = canonicalVersionOne();
    bytes[12] ^= 1;
    return bytes;
  }

  private static byte[] anotherFileType() throws IOException {
    byte[] bytes = canonicalVersionOne();
    bytes[0] ^= 1;
    return checksummed(bytes);
  }

  /// Replaces the last four bytes with the checksum of those before them.
  private static byte[] checksummed(byte[] bytes) {
    int checksumOffset = bytes.length - Integer.BYTES;
    var crc = new CRC32();
    crc.update(bytes, 0, checksumOffset);
    ByteBuffer.wrap(bytes).putInt(checksumOffset, (int) crc.getValue());
    return bytes;
  }

  /// Mutates the second clear's height in the wire so the writer cannot reject the duplicate.
  private static byte[] duplicateClear(Cell clear) throws IOException {
    var above = new Cell(clear.x(), clear.z(), clear.y() + 1);
    byte[] bytes = versionOne(List.of(), List.of(clear, above), List.of());
    int checksumOffset = bytes.length - Integer.BYTES;
    int secondClearY = checksumOffset - 2 * Integer.BYTES; // The placement count follows the Y.

    ByteBuffer wire = ByteBuffer.wrap(bytes);
    wire.putInt(secondClearY, clear.y());
    var crc = new CRC32();
    crc.update(bytes, 0, checksumOffset);
    wire.putInt(checksumOffset, (int) crc.getValue());
    return bytes;
  }

  private static byte[] versionOne(
      List<Column> columns, List<Cell> clears, List<Placement> placements) throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.write(bytes, SITE.element(null), columns, clears, placements);
    return bytes.toByteArray();
  }

  private static WireColumn filledColumn(int x, int z, int targetY) {
    return new WireColumn(x, z, 0, targetY, NO_FACES, List.of(dirtRun(1, targetY)));
  }

  private static WireRun dirtRun(int lowY, int highY) {
    return new WireRun(lowY, highY, DIRT_ENTRY);
  }

  private static ExactCell dirtCell(int x, int z, int y) {
    return new ExactCell(x, z, y, DIRT_ENTRY);
  }

  /// The v2 wire ends after the ordered column rows.
  private static byte[] versionTwo(WireColumn... rows) throws IOException {
    int version = 2;
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    writeLayeredBody(data, version, rows);

    return appendChecksum(bytes, data);
  }

  /// The v3 wire appends independently ordered removal and placement sections.
  private static byte[] versionThree(WireColumn row, ExactEdits edits) throws IOException {
    int version = 3;
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    writeLayeredBody(data, version, row);

    writeExactSection(data, edits.removals());
    writeExactSection(data, edits.placements());
    return appendChecksum(bytes, data);
  }

  /// The v4 wire is the v3 wire with an opening between each row's faces and runs.
  private static byte[] versionFour(OpenedColumn row, ExactEdits edits) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    writeLayeredHeader(data, 4);
    data.writeInt(1);
    row.writeTo(data);

    writeExactSection(data, edits.removals());
    writeExactSection(data, edits.placements());
    return appendChecksum(bytes, data);
  }

  /// A file whose version no reader knows yet, with an otherwise valid v2 body.
  private static byte[] versionWithNumber(int version, WireColumn row) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    writeLayeredBody(data, version, row);

    return appendChecksum(bytes, data);
  }

  /// Encodes a single dirt entry and writes the supplied columns without sorting or validation.
  private static void writeLayeredBody(DataOutputStream data, int version, WireColumn... rows)
      throws IOException {
    writeLayeredHeader(data, version);
    data.writeInt(rows.length);
    for (WireColumn row : rows) {
      row.writeTo(data);
    }
  }

  /// Writes the magic, version, fingerprints and the one-entry dirt palette.
  private static void writeLayeredHeader(DataOutputStream data, int version) throws IOException {
    data.writeInt(AEWS_MAGIC);
    data.writeByte(version);
    Fingerprints fingerprints = SITE.fingerprints();
    data.write(digest(fingerprints.own).array());
    data.writeInt(1);
    data.write(digest(fingerprints.fits).array());
    data.writeInt(1);
    data.write(digest(fingerprints.edges).array());

    byte[] block = DIRT.block().getBytes(StandardCharsets.US_ASCII);
    data.writeInt(1);
    data.writeByte(block.length);
    data.write(block);
    data.writeInt(0);
  }

  /// Keeps supplied exact operations in their original order even when that order is invalid.
  private static void writeExactSection(DataOutputStream data, List<ExactCell> cells)
      throws IOException {
    data.writeInt(cells.size());
    for (ExactCell cell : cells) {
      data.writeInt(cell.x());
      data.writeInt(cell.z());
      data.writeInt(cell.y());
      data.writeInt(cell.paletteIndex());
    }
  }

  private static byte[] appendChecksum(ByteArrayOutputStream bytes, DataOutputStream data)
      throws IOException {
    var crc = new CRC32();
    crc.update(bytes.toByteArray());
    data.writeInt((int) crc.getValue());
    return bytes.toByteArray();
  }

  private static ByteBuffer digest(int first) {
    byte[] bytes = new byte[32];
    bytes[0] = (byte) first;
    return ByteBuffer.wrap(bytes);
  }

  private static String member(Object[] arguments) {
    return assertInstanceOf(Name.class, arguments[0]).text();
  }

  private static int index(Object[] arguments) {
    return assertInstanceOf(Integer.class, arguments[1]);
  }

  private static <T> T proxy(Class<T> type, Callback callback) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> callback.read(method.getName(), arguments)));
  }

  /// The two independent cardinal axes covered by the same grading rules.
  private enum ProfileAxis {
    X("x", "z"),
    Z("z", "x");

    private final String label;
    private final String fixedAxis;

    ProfileAxis(String label, String fixedAxis) {
      this.label = label;
      this.fixedAxis = fixedAxis;
    }

    Column columnAt(int position, int targetY) {
      return this == X ? uniformColumn(position, 0, targetY) : uniformColumn(0, position, targetY);
    }

    /// The fixed coordinate is zero and all test slopes are one third.
    String expectedRefusal(int from, int fromY, int to, int toY, String slopeLabel) {
      return "Saved solution is too steep along "
          + label
          + " at "
          + fixedAxis
          + "=0"
          + ": from "
          + label
          + "="
          + from
          + ", y="
          + fromY
          + " to "
          + label
          + "="
          + to
          + ", y="
          + toY
          + ". "
          + slopeLabel
          + ": 1/3 (rise rounded up).";
    }
  }

  /// Changes at most one fingerprint relative to the canonical payload.
  private enum Fingerprints {
    CURRENT(0, 7, 11),
    STALE_OWN(1, 7, 11),
    STALE_FITS(0, 8, 11),
    STALE_EDGES(0, 7, 12);

    private final int own;
    private final int fits;
    private final int edges;

    Fingerprints(int own, int fits, int edges) {
      this.own = own;
      this.fits = fits;
      this.edges = edges;
    }
  }

  /// Captured design members and settings available to the lowerer.
  private record Design(
      Fingerprints fingerprints, List<Box> areas, List<Box> keeps, List<TerraceGrade> terraces) {
    Element element(byte[] payload) {
      return proxy(Element.class, (method, args) -> readElement(method, args, payload));
    }

    /// Rejects every Engine callback outside the fixture's input contract.
    private Object readElement(String method, Object[] args, byte[] payload) {
      return switch (method) {
        case "name" -> new Name("grade");
        case "has" ->
            switch (member(args)) {
              case "fits", "edges" -> true;
              case "solved" -> payload != null;
              case "keep" -> !keeps.isEmpty();
              case "terraces" -> !terraces.isEmpty();
              default -> throw new AssertionError(args[0]);
            };
        case "numberOrSetting" -> {
          assertTrue(List.of(Engine.CUT, Engine.FILL).contains((Member) args[0]));
          yield new Rational(1, 3);
        }
        case "count" ->
            switch (member(args)) {
              case "fits", "edges" -> 1;
              case "areas" -> areas.size();
              case "keep" -> keeps.size();
              case "terraces" -> terraces.size();
              default -> throw new AssertionError(args[0]);
            };
        case "digest" -> digest(fingerprints.own);
        case "digestOf" -> {
          assertEquals(0, index(args));
          yield switch (member(args)) {
            case "fits" -> digest(fingerprints.fits);
            case "edges" -> digest(fingerprints.edges);
            default -> throw new AssertionError(args[0]);
          };
        }
        case "dataFile" -> {
          assertEquals("solved", member(args));
          yield ByteBuffer.wrap(payload).asReadOnlyBuffer();
        }
        case "record" ->
            switch (member(args)) {
              case "areas" -> boxRecord(areas.get(index(args)));
              case "keep" -> boxRecord(keeps.get(index(args)));
              case "terraces" -> terraces.get(index(args)).record();
              default -> throw new AssertionError(args[0]);
            };
        case "setting" ->
            switch (member(args)) {
              case "extra_natural" ->
                  proxy(
                      Setting.class,
                      (read, _) -> {
                        assertEquals("has", read);
                        return false;
                      });
              default -> throw new AssertionError(args[0]);
            };
        default -> throw new AssertionError(method);
      };
    }

    /// Supplies a work or keep box without allowing access to other record members.
    private static RecordValue boxRecord(Box box) {
      return proxy(
          RecordValue.class,
          (method, args) -> {
            assertEquals("box", method);
            assertEquals("box", member(args));
            return box;
          });
    }
  }

  /// One declared terrace grade supplied to the production profile validator.
  private record TerraceGrade(Box box, Optional<Rational> slope) {
    /// Checks the exact member names expected from the declared schema.
    RecordValue record() {
      return proxy(
          RecordValue.class,
          (method, args) ->
              switch (method) {
                case "box" -> {
                  assertEquals("box", member(args));
                  yield box;
                }
                case "has" -> {
                  assertEquals("edge_slope", member(args));
                  yield slope.isPresent();
                }
                case "number" -> {
                  assertEquals("edge_slope", member(args));
                  yield slope.orElseThrow();
                }
                default -> throw new AssertionError(method);
              });
    }
  }

  /// A v2 or v3 column exactly as serialized, including intentionally invalid faces or runs.
  private record WireColumn(
      int x, int z, int intactY, int targetY, int faceMask, List<WireRun> runs) {
    WireColumn withFaces(int faces) {
      return new WireColumn(x, z, intactY, targetY, faces, runs);
    }

    WireColumn withRuns(WireRun... replacement) {
      return new WireColumn(x, z, intactY, targetY, faceMask, List.of(replacement));
    }

    /// Writes the column header and then its inclusive material runs.
    void writeTo(DataOutputStream data) throws IOException {
      data.writeInt(x);
      data.writeInt(z);
      data.writeInt(intactY);
      data.writeInt(targetY);
      data.writeInt(faceMask);
      data.writeInt(runs.size());

      for (WireRun run : runs) {
        data.writeInt(run.lowY());
        data.writeInt(run.highY());
        data.writeInt(run.paletteIndex());
      }
    }
  }

  /// A v4 column exactly as serialized: the row header, its opening count and pair, then the runs.
  private record OpenedColumn(WireColumn column, int count, int fromY, int toY) {
    static OpenedColumn opening(WireColumn column, int fromY, int toY) {
      return new OpenedColumn(column, 1, fromY, toY);
    }

    static OpenedColumn none(WireColumn column) {
      return new OpenedColumn(column, 0, 0, 0);
    }

    void writeTo(DataOutputStream data) throws IOException {
      data.writeInt(column.x());
      data.writeInt(column.z());
      data.writeInt(column.intactY());
      data.writeInt(column.targetY());
      data.writeInt(column.faceMask());
      data.writeInt(count);
      if (count > 0) {
        data.writeInt(fromY);
        data.writeInt(toY);
      }
      data.writeInt(column.runs().size());

      for (WireRun run : column.runs()) {
        data.writeInt(run.lowY());
        data.writeInt(run.highY());
        data.writeInt(run.paletteIndex());
      }
    }
  }

  /// A v9 column exactly as serialized: a v4 column with its gaps' count and bounds after the
  /// opening.
  private record GappedColumn(OpenedColumn row, int... bounds) {
    void writeTo(DataOutputStream data) throws IOException {
      var column = row.column();
      data.writeInt(column.x());
      data.writeInt(column.z());
      data.writeInt(column.intactY());
      data.writeInt(column.targetY());
      data.writeInt(column.faceMask());
      data.writeInt(row.count());
      if (row.count() > 0) {
        data.writeInt(row.fromY());
        data.writeInt(row.toY());
      }
      data.writeInt(bounds.length / 2);
      for (int bound : bounds) data.writeInt(bound);
      data.writeInt(column.runs().size());

      for (WireRun run : column.runs()) {
        data.writeInt(run.lowY());
        data.writeInt(run.highY());
        data.writeInt(run.paletteIndex());
      }
    }
  }

  /// One inclusive material run in a layered column.
  private record WireRun(int lowY, int highY, int paletteIndex) {}

  /// One version-three cell, with coordinates in wire order.
  private record ExactCell(int x, int z, int y, int paletteIndex) {}

  /// The two version-three exact operation sections, in declared order.
  private record ExactEdits(List<ExactCell> removals, List<ExactCell> placements) {
    static final ExactEdits NONE = new ExactEdits(List.of(), List.of());

    static ExactEdits remove(ExactCell... removals) {
      return new ExactEdits(List.of(removals), List.of());
    }

    static ExactEdits place(ExactCell placement) {
      return new ExactEdits(List.of(), List.of(placement));
    }

    static ExactEdits removalAndPlacement(ExactCell removal, ExactCell placement) {
      return new ExactEdits(List.of(removal), List.of(placement));
    }
  }

  /// Arranges fresh bytes during each named invocation, not during parameter discovery.
  private record MalformedPayload(String label, WireFixture payload, String expectedMessage) {
    /// A broken format adds advice to its sentence, which each case states without it.
    String expectedRefusal() {
      return expectedMessage.startsWith("Saved solution is damaged: ")
          ? expectedMessage + CLEAR_ADVICE
          : expectedMessage;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  /// Builds fresh bytes for one wire fixture.
  private interface WireFixture {
    byte[] bytes() throws IOException;
  }

  /// Dispatches only the API calls expected from the reader and writer.
  private interface Callback {
    Object read(String method, Object[] arguments);
  }
}
