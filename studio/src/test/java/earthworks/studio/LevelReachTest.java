package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.junit.jupiter.api.Test;

/// The reach must agree with the solver: the same plain and pad as the authoring `SolverTest`,
/// where level 6 and 4 solve and 8 and 2 stop. Its ground is the whole survey of the areas, as the
/// saved ground records it, not just the columns a solve changed.
class LevelReachTest {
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

  /// Checks the exact existing footprint, or the one newly drawn for that pad row.
  private record Check(PadDesign design, PadGrade grade) {
    Contributions.ReachableLevels existing(int row) throws InterruptedException {
      return grade.range(design.pads().get(row).box(), row);
    }

    Contributions.ReachableLevels drawn(int row, Contributions.Footprint corners)
        throws InterruptedException {
      var box =
          new SurveyBox(
              new SurveyBox.Cell(corners.minX(), Integer.MIN_VALUE, corners.minZ()),
              new SurveyBox.Cell(corners.maxX(), Integer.MAX_VALUE, corners.maxZ()));
      return grade.range(box, row);
    }
  }

  private static Check reach(String text, SurveyedGround ground, boolean current)
      throws InterruptedException {
    return reach(text, ground, current, List.of());
  }

  private static Check reach(
      String text, SurveyedGround ground, boolean current, List<Jobs.Box> protections)
      throws InterruptedException {
    var design = design(text).orElseThrow();
    var block = DesignFile.read(text).earthwork("grade").orElseThrow();
    var settings = PadDesign.Settings.read(boundSettings(block), design.changeShore());
    return new Check(design, new PadGrade(design, settings, ground, current, protections));
  }

  private static Check reach(String text, SurveyedGround ground) throws InterruptedException {
    return reach(text, ground, false);
  }

  private static Check reach(String text) throws InterruptedException {
    return reach(text, plain());
  }

  private static final String HEAD =
      "earthwork grade {\n areas = [{ box = { min = [0, 0, 0] max = [10, 12, 10] } }]\n"
          + " cut_slope = 1/4\n fill_slope = 1/4\n";

  private static Map<String, String> boundSettings(DesignFile.Block block) {
    var settings =
        new HashMap<>(
            Map.of(
                "cut_slope",
                "1/3",
                "fill_slope",
                "1/3",
                "bench_every",
                "0",
                "bench_width",
                "3",
                "shore_hold",
                "12",
                "shore_blend",
                "20"));
    for (String name : List.of("cut_slope", "fill_slope", "bench_every", "bench_width")) {
      var value = block.body().values().get(name);
      if (value != null) settings.put(name, value.scalar());
    }
    return settings;
  }

  private static Optional<PadDesign> design(String text) {
    var file = DesignFile.read(text);
    var block = file.earthwork("grade").orElseThrow();
    try {
      var terrain =
          SelectedEarthwork.from(block, Optional.empty(), SelectedEarthwork.GroundRead.MISSING);
      return PadDesign.read(
          file.blocks(), block, terrain.limits(), terrain.keeps(), terrain.fits());
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  @Test
  void aBareShorelineChangeLiftsTheShoreHold() {
    var design = design(HEAD + " shoreline = change\n}\n").orElseThrow();

    assertTrue(design.changeShore());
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
  void agreesWithTheSolverOnAGentlePlain() throws InterruptedException {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 8 }]\n}\n");

    assertEquals(new Contributions.LevelRange(4, 6), reach.existing(0));
  }

  @Test
  void cuttingAndFillingAcrossProtectionStillAllowsTheIntactLevel() throws InterruptedException {
    var site = new Jobs.Box(new Jobs.Cell(5, 5, 5), new Jobs.Cell(5, 6, 5));
    var center = new Contributions.Footprint(5, 5, 5, 5);
    var pad = " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n";
    var existing = reach(HEAD + pad + "}\n", plain(), true, List.of(site));
    var drawn = reach(HEAD + "}\n", plain(), true, List.of(site));

    assertEquals(new Contributions.LevelRange(5, 5), existing.existing(0));
    assertEquals(new Contributions.LevelRange(5, 5), drawn.drawn(0, center));
  }

  @Test
  void aProtectionOnUnmovedGroundDoesNotHoldTheWholeCorridor() throws InterruptedException {
    var unchanged = new Jobs.Cell(1, 5, 5);
    var pad = HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n}\n";
    var protectedSite = reach(pad, plain(), true, List.of(new Jobs.Box(unchanged, unchanged)));

    assertEquals(new Contributions.LevelRange(4, 6), protectedSite.existing(0));
  }

  @Test
  void aRoundedTieCanReachProtectionAboveItsUnroundedTarget() throws InterruptedException {
    var columns =
        plain().columns().stream()
            .map(column -> {
              int height = 6;
              if (column.x() == 5 && column.z() == 5) height = 5;
              if (column.x() == 5 && Math.abs(column.z() - 5) == 1) height = 7;
              return new SurveyedGround.Column(
                  column.x(), column.z(), height, height, false, false);
            })
            .toList();
    var ground = new SurveyedGround(0, 12, true, columns);
    var design =
        HEAD.replace("1/4", "1")
            + " pads = [{ box = { min = [4, 0, 5] max = [4, 12, 5] } level = 6 },"
            + " { box = { min = [5, 0, 4] max = [5, 12, 4] } level = 7 }]\n}\n";
    var tie = new Jobs.Cell(5, 7, 5);
    var ordinary = reach(design, ground, true);
    var protectedSite = reach(design, ground, true, List.of(new Jobs.Box(tie, tie)));

    var unprotected = assertInstanceOf(Contributions.LevelRange.class, ordinary.existing(0));
    var protectedRange =
        assertInstanceOf(Contributions.LevelRange.class, protectedSite.existing(0));
    assertTrue(unprotected.highest() >= 7);
    assertEquals(6, protectedRange.highest());
  }

  @Test
  void anchorLimitsBoundTheProtectedSearchInATallSite() throws InterruptedException {
    var ground = new SurveyedGround(-2048, 2048, true, plain().columns());
    var box = "{ min = [0, -2048, 0] max = [10, 2048, 10] }";
    var design =
        "earthwork grade { areas = [{ box = "
            + box
            + " }] cut_slope = 1/4 fill_slope = 1/4"
            + " pads = [{ box = { min = [5, -2048, 5] max = [5, 2048, 5] } level = 5 }] }";
    var cell = new Jobs.Cell(5, 6, 5);
    var protectedSite = reach(design, ground, true, List.of(new Jobs.Box(cell, cell)));

    assertEquals(new Contributions.LevelRange(4, 5), protectedSite.existing(0));
  }

  @Test
  void aKeepThatAlreadyHoldsTheProtectedColumnAddsNoGradeWrites() throws InterruptedException {
    var pad =
        HEAD
            + " keep = [{ box = { min = [4, 5, 5] max = [4, 5, 5] } }]\n"
            + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n}\n";
    var site = new Jobs.Box(new Jobs.Cell(4, 0, 5), new Jobs.Cell(4, 12, 5));
    var ordinary = reach(pad, plain(), true);
    var protectedSite = reach(pad, plain(), true, List.of(site));

    assertInstanceOf(Contributions.LevelRange.class, ordinary.existing(0));
    assertEquals(ordinary.existing(0), protectedSite.existing(0));
  }

  @Test
  void protectionInADisjointWorkAreaDoesNotAffectThePickedPad() throws InterruptedException {
    var columns = new ArrayList<>(plain().columns());
    survey(columns, 20, 22, 0, 2);
    var ground = new SurveyedGround(0, 12, true, List.copyOf(columns));
    var design =
        """
        earthwork grade {
          areas = [{ box = { min = [0, 0, 0] max = [10, 12, 10] } },
                   { box = { min = [20, 0, 0] max = [22, 12, 2] } }]
          cut_slope = 1/4
          fill_slope = 1/4
          pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]
        }
        """;
    var site = new Jobs.Box(new Jobs.Cell(20, 0, 0), new Jobs.Cell(22, 12, 2));

    assertEquals(
        new Contributions.LevelRange(4, 6), reach(design, ground, true, List.of(site)).existing(0));
  }

  @Test
  void anAcceptedPinCannotWitnessAWriteBlockedByNewProtection() throws InterruptedException {
    var pad =
        HEAD
            + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 },"
            + " { box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n";
    var cell = new Jobs.Cell(5, 6, 5);
    var accepted = reach(pad, plain(), true);
    var protectedSite = reach(pad, plain(), true, List.of(new Jobs.Box(cell, cell)));

    assertEquals(new Contributions.LevelRange(6, 6), accepted.existing(1));
    var stopped = assertInstanceOf(Contributions.NoLevel.class, protectedSite.existing(1));
    assertTrue(stopped.reason().contains("site protection"), stopped::reason);
  }

  @Test
  void theShoreHoldExtendsToAConnectedPad() throws InterruptedException {
    var columns =
        plain().columns().stream()
            .map(column ->
                column.x() == 4 && column.z() == 5
                    ? new SurveyedGround.Column(4, 5, 5, 5, true, false)
                    : column)
            .toList();
    var ground = new SurveyedGround(0, 12, true, columns);
    var pad = HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n";

    assertEquals(new Contributions.LevelRange(5, 5), reach(pad + "}\n", ground).existing(0));
  }

  @Test
  void anInterruptedWorkerStopsBeforeReturningARange() throws Exception {
    var pad =
        reach(HEAD + "pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n}\n");
    var work =
        new FutureTask<>(() -> {
          Thread.currentThread().interrupt();
          return pad.existing(0);
        });

    Thread.startVirtualThread(work).join();

    var failure = assertThrows(ExecutionException.class, work::get);
    assertInstanceOf(InterruptedException.class, failure.getCause());
  }

  @Test
  void anOversizedDraftGetsASolveMessageAndASmallerNearbyDraftCanStillBeChecked() throws Exception {
    var columns = new ArrayList<SurveyedGround.Column>();
    survey(columns, 0, 199, 0, 199);
    survey(columns, 220, 230, 0, 10);
    var ground = new SurveyedGround(-128, 144, true, List.copyOf(columns));
    var text =
        """
        earthwork grade {
          areas = [{ box = { min = [0, -128, 0] max = [199, 144, 199] } },
                   { box = { min = [220, -128, 0] max = [230, 144, 10] } }]
          cut_slope = 1
          fill_slope = 1
          shoreline = change
        }
        """;
    var block = DesignFile.read(text).earthwork("grade").orElseThrow();
    var settings =
        new Contributions.LevelSettings(
            Map.of(), Map.of("earthworks", boundSettings(block)), Optional.of(List.of()));
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    var pad = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
    var broad = Optional.of(new Contributions.Footprint(98, 100, 98, 100));
    var local = Optional.of(new Contributions.Footprint(225, 5, 225, 5));

    SwingUtilities.invokeAndWait(() -> {
      int[] refreshes = {0};
      try (var lifetime = new StudioLifetime();
          var reach = new LevelReach(host.background(), () -> refreshes[0]++, lifetime)) {
        reach.select("grade", design(text), false, true);
        reach.ground(ground);

        assertEquals(Optional.empty(), reach.levelRange(pad, broad, settings));
        host.work();
        reach.cancelLevelRange(pad, broad);
        host.deliver();
        assertEquals(0, refreshes[0]);

        assertEquals(Optional.empty(), reach.levelRange(pad, broad, settings));
        host.drain();
        var unchecked =
            new Contributions.UncheckedLevel(
                "Pad 1's slopes span too much ground for Studio to check. Solve to check its level.");
        assertEquals(Optional.of(unchecked), reach.levelRange(pad, broad, settings));
        assertEquals(1, refreshes[0]);

        assertEquals(Optional.empty(), reach.levelRange(pad, local, settings));
        host.drain();
        assertEquals(
            Optional.of(new Contributions.LevelRange(0, 10)),
            reach.levelRange(pad, local, settings));
        assertEquals(2, refreshes[0]);
      }
    });
  }

  @Test
  void aSmallHeightChangeLimitKeepsALargeDraftCheckable() throws InterruptedException {
    var columns = new ArrayList<SurveyedGround.Column>();
    survey(columns, 0, 199, 0, 199);
    var ground = new SurveyedGround(-128, 144, true, List.copyOf(columns));
    var design =
        """
        earthwork grade {
          areas = [{ box = { min = [0, -128, 0] max = [199, 144, 199] } }]
          cut_slope = 1 fill_slope = 1 max_change = 1
        }
        """;
    var center = new Contributions.Footprint(98, 100, 98, 100);

    assertEquals(new Contributions.LevelRange(4, 6), reach(design, ground, true).drawn(0, center));
  }

  @Test
  void aNewPadIsJudgedByItsFootprint() throws InterruptedException {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    var nearEdge = new Contributions.Footprint(1, 5, 1, 5);
    var range = (Contributions.LevelRange) reach.drawn(1, nearEdge);

    assertEquals(true, range.lowest() > 3 && range.highest() < 7, range::toString);
  }

  @Test
  void aDraftPadAfterAnAcceptedSolveDoesNotUseAnotherPadsWitness() throws InterruptedException {
    String design =
        HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 5 }]\n}\n";
    var columns = new ArrayList<SurveyedGround.Column>();
    for (var column : plain().columns())
      columns.add(
          column.x() == 4 && column.z() == 5
              ? new SurveyedGround.Column(4, 5, 5, 5, false, true)
              : column);
    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)), true);

    assertInstanceOf(
        Contributions.ReachableLevels.class,
        reach.drawn(1, new Contributions.Footprint(4, 5, 5, 6)));
    assertInstanceOf(
        Contributions.ReachableLevels.class,
        reach.drawn(1, new Contributions.Footprint(0, 5, 0, 5)));
  }

  @Test
  void aNewPadInTheBlindFixtureRejectsAnUnreachableLevelBeforeSolve() throws InterruptedException {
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

    assertEquals(new Contributions.LevelRange(-61, -60), reach.existing(1));
  }

  @Test
  void aStaleLandformStillNeedsSolveWhenItsCandidateCanAffectReach() throws InterruptedException {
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
        new Contributions.UncheckedLevel(
            "Pad 1 needs an updated ground survey shaped by berm. Solve to check its level."),
        reach.existing(0));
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
    assertEquals(new Contributions.LevelRange(-61, -60), draft.drawn(1, footprint));
    String withPad =
        withArea.replace(
            "level = -60 }\n  ]",
            "level = -60 },\n    { box = { min = [8, -64, 8] max = [9, -56, 9] } level = -61 }\n  ]");
    assertNotEquals(withArea, withPad);

    var checked = reach(withPad, ground).existing(1);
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
  void aPadOnTheEdgeOfASmallAreaKeepsTheGround() throws InterruptedException {
    var columns = new ArrayList<SurveyedGround.Column>();
    survey(columns, 0, 10, 0, 10);
    survey(columns, 12, 13, 12, 13);
    var design =
        "earthwork grade {\n areas = [{ box = { min = [0, 0, 0] max = [10, 12, 10] } },"
            + " { box = { min = [12, 0, 12] max = [13, 12, 13] } }]\n cut_slope = 1/4\n"
            + " fill_slope = 1/4\n pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6"
            + " }, { box = { min = [12, 0, 12] max = [12, 12, 13] } level = 5 }]\n}\n";

    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertEquals(new Contributions.LevelRange(5, 5), reach.existing(1));
  }

  /// A pad the last solve did not survey cannot be checked until a solve includes it.
  @Test
  void aPadOutsideTheSurveyIsNotChecked() throws InterruptedException {
    var reach =
        reach(HEAD + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    var outside = new Contributions.Footprint(20, 20, 21, 21);

    assertEquals(
        new Contributions.UncheckedLevel(
            "Pad 2 is outside the work areas. Move it into an area to check its level."),
        reach.drawn(1, outside));
  }

  /// A pad that runs from another pad's column to the area's edge must be at both of their heights.
  @Test
  void aPadHeldAtTwoHeightsSaysWhatHoldsIt() throws InterruptedException {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 },"
                + " { box = { min = [5, 0, 5] max = [10, 12, 5] } level = 6 }]\n}\n");

    assertEquals(
        new Contributions.NoLevel("Pad 2 can't meet both Pad 1 and Area 1's edge."),
        reach.existing(1));
  }

  /// One edge that holds the pad at two heights names that edge alone.
  @Test
  void aPadAcrossUnevenHeldGroundNamesItsArea() throws InterruptedException {
    var columns = new ArrayList<SurveyedGround.Column>();
    for (var column : plain().columns())
      columns.add(
          column.x() == 0 && column.z() == 1
              ? new SurveyedGround.Column(0, 1, 6, 6, false, false)
              : column);
    var design = HEAD + " pads = [{ box = { min = [0, 0, 0] max = [0, 12, 1] } level = 5 }]\n}\n";

    var reach = reach(design, new SurveyedGround(0, 12, true, List.copyOf(columns)));

    assertEquals(
        new Contributions.NoLevel("Pad 1's slopes can't reach Area 1's edge."), reach.existing(0));
  }

  /// An existing conflict leaves no final profile, and the picker can still allow level edits.
  @Test
  void anotherPadsConflictLeavesTheFinalProfileUnchecked() throws InterruptedException {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [0, 0, 4] max = [0, 12, 4] } level = 9 },"
                + " { box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n}\n");

    assertEquals(
        new Contributions.UncheckedLevel(
            "Existing grade constraints conflict around Pad 2. Solve to check its level."),
        reach.existing(1));
  }

  @Test
  void namesTheTerraceWhenItCanChangeTheSlopes() throws InterruptedException {
    var reach =
        reach(
            HEAD
                + " pads = [{ box = { min = [5, 0, 5] max = [5, 12, 5] } level = 6 }]\n"
                + " terraces = [{ box = { min = [2, 0, 2] max = [6, 12, 6] } step = 2 }]\n}\n");

    assertEquals(
        new Contributions.UncheckedLevel(
            "Terrace 1 can change the slopes around Pad 1. Solve to check its level."),
        reach.existing(0));
  }
}
