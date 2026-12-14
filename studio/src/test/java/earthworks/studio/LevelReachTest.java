package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.junit.jupiter.api.Test;

/// The reach must agree with the solver: the same plain and pad as the authoring `SolverTest`,
/// where level 6 and 4 solve and 8 and 2 stop. Its ground is the whole survey of the areas, as the
/// saved ground records it, not just the columns a solve changed.
class LevelReachTest {
  private static final Jobs.Subject LEVEL = level(0);

  private static Jobs.Subject level(int row) {
    return new Jobs.Subject("grade", "pads", OptionalInt.of(row), Optional.of("level"));
  }

  private static void survey(List<SurveyedGround.Column> columns, int x0, int x1, int z0, int z1) {
    for (int x = x0; x <= x1; x++)
      for (int z = z0; z <= z1; z++)
        columns.add(new SurveyedGround.Column(x, z, 5, 5, false, false));
  }

  private static SurveyedGround plain() {
    var columns = new ArrayList<SurveyedGround.Column>();
    survey(columns, 0, 10, 0, 10);
    return new SurveyedGround(0, 12, true, List.copyOf(columns));
  }

  private static LevelReach reach(String design, SurveyedGround ground) {
    var file = DesignFile.read(design);
    var block = file.earthwork("grade").orElseThrow();
    var reach = new LevelReach();
    reach.design(LevelReach.Design.of(file, block, Map.of()).orElseThrow(), true, false);
    reach.ground(ground);
    return reach;
  }

  private static LevelReach reach(String design) {
    return reach(design, plain());
  }

  private static final String HEAD =
      "earthwork grade {\n areas = [{ box = { min = [0, 0, 0] max = [10, 12, 10] } }]\n"
          + " cut_slope = 1/4\n fill_slope = 1/4\n";

  private static Optional<LevelReach.Design> design(String text) {
    var file = DesignFile.read(text);
    return LevelReach.Design.of(file, file.earthwork("grade").orElseThrow(), Map.of());
  }

  @Test
  void aBareShorelineChangeLiftsTheShoreHold() {
    var design = design(HEAD + " shoreline = change\n}\n").orElseThrow();

    assertEquals(-1, design.shoreHold());
  }

  @Test
  void aQuotedShorelineChoiceIsUnreadable() {
    assertEquals(Optional.empty(), design(HEAD + " shoreline = \"change\"\n}\n"));
  }

  @Test
  void aQuotedFitIsUnreadable() {
    assertEquals(Optional.empty(), design(HEAD + " fits = [\"berm\"]\n}\n"));
  }

  @Test
  void agreesWithTheSolverOnAGentlePlain() {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 8 }]\n}\n");

    assertEquals(
        Optional.of(new Contributions.LevelRange(4, 6)), reach.levelRange(LEVEL, Optional.empty()));
  }

  @Test
  void aNewPadIsJudgedByItsFootprint() {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    var nearEdge = new Contributions.Footprint(1, 5, 1, 5);
    var range =
        (Contributions.LevelRange) reach.levelRange(level(1), Optional.of(nearEdge)).orElseThrow();

    assertEquals(true, range.lowest() > 3 && range.highest() < 7, range::toString);
  }

  @Test
  void aDraftPadAfterAnAcceptedSolveDoesNotUseAnotherPadsWitness() {
    var file =
        DesignFile.read(
            HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n}\n");
    var design =
        LevelReach.Design.of(file, file.earthwork("grade").orElseThrow(), Map.of()).orElseThrow();
    var columns = new ArrayList<SurveyedGround.Column>();
    for (var column : plain().columns())
      columns.add(
          column.x() == 4 && column.z() == 5
              ? new SurveyedGround.Column(4, 5, 5, 5, false, true)
              : column);
    var reach = new LevelReach();
    reach.design(design, true, true);
    reach.ground(new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertInstanceOf(
        Contributions.ReachableLevels.class,
        reach
            .levelRange(level(1), Optional.of(new Contributions.Footprint(4, 5, 5, 6)))
            .orElseThrow());
    assertInstanceOf(
        Contributions.ReachableLevels.class,
        reach
            .levelRange(level(1), Optional.of(new Contributions.Footprint(0, 5, 0, 5)))
            .orElseThrow());
  }

  @Test
  void aNewPadInTheBlindFixtureRejectsAnUnreachableLevelBeforeSolve() {
    // The accepted fixture survey is flat at -61 except for berm's candidate at (6, 5).
    var columns = new ArrayList<SurveyedGround.Column>();
    for (int x = 4; x <= 10; x++)
      for (int z = 4; z <= 10; z++)
        columns.add(
            new SurveyedGround.Column(x, z, -61, x == 6 && z == 5 ? -60 : -61, false, false));
    var ground = new SurveyedGround(-64, 8, true, List.copyOf(columns));
    var design =
        """
        earthwork grade {
          areas = [
            { box = { min = [4, -64, 4] max = [10, -56, 10] } },
            { box = { min = [1, -64, 1] max = [3, -52, 3] } }
          ]
          pads = [
            { box = { min = [6, -64, 6] max = [7, -56, 7] } level = -60 },
            { box = { min = [8, -64, 8] max = [9, -56, 9] } level = -61 }
          ]
          replant = none
          fits = [berm]
        }
        landform berm {
          shape = hill
          points = [[4, 0, 4], [8, 0, 4], [7, 0, 8]]
          height = 1
        }
        """;

    var reach = reach(design, ground);

    assertEquals(
        Optional.of(new Contributions.LevelRange(-61, -60)),
        reach.levelRange(level(1), Optional.empty()));
  }

  @Test
  void aStaleLandformStillNeedsSolveWhenItsCandidateCanAffectReach() {
    var columns = new ArrayList<SurveyedGround.Column>();
    for (var column : plain().columns())
      columns.add(
          column.x() == 1 && column.z() == 1
              ? new SurveyedGround.Column(1, 1, 9, 9, false, false)
              : column);
    var design =
        HEAD
            + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n"
            + " fits = [berm]\n}\n"
            + "landform berm { shape = hill points = [[1, 0, 1], [4, 0, 1], [2, 0, 4]]"
            + " height = 1 }\n";
    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertEquals(
        Optional.of(
            new Contributions.UncheckedLevel(
                "Pad 1 needs an updated ground survey shaped by berm. Solve to check its level.")),
        reach.levelRange(LEVEL, Optional.empty()));
  }

  @Test
  void theRealFixtureChecksTheDrawnPadAfterAddingAnArea() throws Exception {
    String original = new String(fixture("grade.ae"), StandardCharsets.UTF_8);
    var decoder = Base64.getMimeDecoder();
    var ground =
        SurveyedGround.read(
                decoder.decode(fixture("ground.aeground.base64")),
                ByteBuffer.wrap(decoder.decode(fixture("grade.payload.base64"))))
            .orElseThrow();
    String withArea =
        original.replace(
            "[10, -56, 10] } }\n  ]",
            "[10, -56, 10] } },\n    { box = { min = [1, -64, 1] max = [3, -52, 3] } }\n  ]");
    assertNotEquals(original, withArea);

    var draft = reach(withArea, ground);
    var footprint = new Contributions.Footprint(8, 8, 9, 9);
    assertEquals(
        Optional.of(new Contributions.LevelRange(-61, -60)),
        draft.levelRange(level(1), Optional.of(footprint)));
    String withPad =
        withArea.replace(
            "level = -60 }\n  ]",
            "level = -60 },\n    { box = { min = [8, -64, 8] max = [9, -56, 9] } level = -61 }\n  ]");
    assertNotEquals(withArea, withPad);

    var checked = reach(withPad, ground).levelRange(level(1), Optional.empty()).orElseThrow();
    var range = assertInstanceOf(Contributions.LevelRange.class, checked);
    assertEquals(new Contributions.LevelRange(-61, -60), range);
    assertTrue(0 > range.highest());
  }

  private static byte[] fixture(String name) throws IOException {
    String path = "/earthworks/studio/blind-workflow-3/" + name;
    try (var input = Objects.requireNonNull(LevelReachTest.class.getResourceAsStream(path), path)) {
      return input.readAllBytes();
    }
  }

  /// Every column of a two by two area is on its edge, which the solver holds: a pad there keeps
  /// the ground's height, however far the other area's pad sits.
  @Test
  void aPadOnTheEdgeOfASmallAreaKeepsTheGround() {
    var columns = new ArrayList<SurveyedGround.Column>();
    survey(columns, 0, 10, 0, 10);
    survey(columns, 12, 13, 12, 13);
    var design =
        "earthwork grade {\n areas = [{ box = { min = [0, 0, 0] max = [10, 12, 10] } },"
            + " { box = { min = [12, 0, 12] max = [13, 12, 13] } }]\n cut_slope = 1/4\n"
            + " fill_slope = 1/4\n pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6"
            + " }, { box = { min = [12, 0, 12] max = [12, 12, 13] } level = 5 }]\n}\n";

    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertEquals(
        Optional.of(new Contributions.LevelRange(5, 5)),
        reach.levelRange(level(1), Optional.empty()));
  }

  /// A pad the last solve did not survey cannot be checked until a solve includes it.
  @Test
  void aPadOutsideTheSurveyIsNotChecked() {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    var outside = new Contributions.Footprint(20, 20, 21, 21);

    assertEquals(
        Optional.of(
            new Contributions.UncheckedLevel(
                "Pad 2 is outside the work areas. Move it into an area to check its level.")),
        reach.levelRange(level(1), Optional.of(outside)));
  }

  /// A pad that runs from another pad's column to the area's edge must be at both of their heights.
  @Test
  void aPadHeldAtTwoHeightsSaysWhatHoldsIt() {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 },"
                + " { box = { min = [5, 0, 5] max = [10, 12, 5] } level = 6 }]\n}\n");

    assertEquals(
        Optional.of(new Contributions.NoLevel("Pad 2 can't meet both Pad 1 and Area 1's edge.")),
        reach.levelRange(level(1), Optional.empty()));
  }

  /// One edge that holds the pad at two heights names that edge alone.
  @Test
  void aPadAcrossUnevenHeldGroundNamesItsArea() {
    var columns = new ArrayList<SurveyedGround.Column>();
    for (var column : plain().columns())
      columns.add(
          column.x() == 0 && column.z() == 1
              ? new SurveyedGround.Column(0, 1, 6, 6, false, false)
              : column);
    var design = HEAD + " pads = [{ box = { min = [0, 0, 0] max = [0, 12, 1] } level = 5 }]\n}\n";

    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertEquals(
        Optional.of(new Contributions.NoLevel("Pad 1's slopes can't reach Area 1's edge.")),
        reach.levelRange(LEVEL, Optional.empty()));
  }

  /// A conflict between other settings stops the solve whatever this pad's level, so it does not
  /// make this pad's level unreachable. The other pad's slopes still shape what this one can reach.
  @Test
  void anotherPadsConflictDoesNotRefuseThisPad() {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [0, 0, 4] max = [0, 12, 4] } level = 9 },"
                + " { box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    assertInstanceOf(
        Contributions.LevelRange.class, reach.levelRange(level(1), Optional.empty()).orElseThrow());
  }

  @Test
  void namesTheTerraceWhenItCanChangeTheSlopes() {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n"
                + " terraces = [{ box = { min = [2, 0, 2] max = [6, 12, 6] } step = 2 }]\n}\n");

    assertEquals(
        Optional.of(
            new Contributions.UncheckedLevel(
                "Terrace 1 can change the slopes around Pad 1. Solve to check its level.")),
        reach.levelRange(LEVEL, Optional.empty()));
  }

  @Test
  void otherSettingsGiveNoAnswer() {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 8 }]\n}\n");
    var elsewhere = new Jobs.Subject("grade", "areas", OptionalInt.of(0), Optional.of("box"));

    assertEquals(Optional.empty(), reach.levelRange(elsewhere, Optional.empty()));
  }
}
