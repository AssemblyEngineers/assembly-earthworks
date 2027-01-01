package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;

/// Runs the picker and the real solver's independent terrain replay on the same saved plain.
class PadPickerTest {
  private static final Jobs.Subject LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
  private static final String GROUND = SelectedEarthwork.groundPath("grade");
  private static final String SOLVED = "data/solved/grade.solved";
  private static final String GENTLE = "cut_slope = 1/4 fill_slope = 1/4";
  private static final String ONE_TO_ONE = "cut_slope = 1 fill_slope = 1";
  private static final String KEEP_ABOVE = "keep = [{ box = { min = [5, 6, 5] max = [5, 6, 5] } }]";
  private static final Jobs.Subject DRAFT =
      new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));
  private static final Contributions.Footprint CENTER = new Contributions.Footprint(5, 5, 5, 5);
  private static final Contributions.Footprint EDGE = new Contributions.Footprint(0, 5, 0, 5);
  private static final Contributions.UncheckedLevel UNKNOWN_PROTECTIONS =
      new Contributions.UncheckedLevel(
          "Site protections are unavailable. Solve to check this pad level.");

  @TempDir(factory = BuildDirectory.class)
  Path site;

  @Test
  void nestedSettingsLetThePickerOfferALevelTheSolverAccepts() throws Exception {
    write("terrain/settings.ae", "settings earthworks { cut_slope = 1 fill_slope = 1 }");
    saveFlatSurvey("");
    expectSolution(design(8, ""));

    var effective = retainedGradeSettings();
    assertEquals(slopes("1"), effective);
    checkPicker(
        design(8, ""), effective, result -> assertTrue(offers(result, 8), result::toString));
  }

  @Test
  void steepSingleColumnPadCannotClaimTheSolverWillAcceptASpike() throws Exception {
    String steep = "cut_slope = 2 fill_slope = 2";
    saveFlatSurvey(steep);
    assertTrue(expectStop(design(7, steep)).contains("a spike"));
    expectSolution(design(6, steep));

    checkPicker(
        design(7, steep),
        slopes("2"),
        result -> assertInstanceOf(Contributions.UncheckedLevel.class, result));
  }

  @Test
  void aKeepCellAboveThePadPreventsAWriteWithoutHoldingTheIntactTop() throws Exception {
    String settings = GENTLE + " " + KEEP_ABOVE;
    saveFlatSurvey(settings);
    assertTrue(expectStop(design(6, settings)).contains("Keep area 1"));
    expectSolution(design(4, settings));

    checkPicker(
        design(6, settings),
        slopes("1/4"),
        result -> assertEquals(new Contributions.LevelRange(4, 5), result));
  }

  @Test
  void gentlePlainStillOffersExactlyTheLevelsTheSolverAccepts() throws Exception {
    saveFlatSurvey(GENTLE);
    expectSolution(design(4, GENTLE));
    expectSolution(design(6, GENTLE));
    expectStop(design(3, GENTLE));
    expectStop(design(7, GENTLE));

    checkPicker(
        design(5, GENTLE),
        slopes("1/4"),
        result -> assertEquals(new Contributions.LevelRange(4, 6), result));
  }

  @Test
  void roundedFillNeedsRoomBeyondThePadColumn() throws Exception {
    String mainArea = "{ box = { min = [0, -64, 0] max = [10, %d, 10] } }";
    String capped = mainArea.formatted(5);
    String raised = mainArea.formatted(6);
    saveFlatSurvey(GENTLE);

    expectSolution(designWithCenterArea(4, GENTLE, capped));
    expectSolution(designWithCenterArea(5, GENTLE, capped));
    String stop = expectStop(designWithCenterArea(6, GENTLE, capped));
    expectSolution(designWithCenterArea(6, GENTLE, raised));

    assertTrue(stop.contains("The terrain change at Y 6 is above Area 1"), stop);
    assertPickerRange(designWithCenterArea(6, GENTLE, capped), "1/4", 4, 5);
    assertPickerRange(designWithCenterArea(5, GENTLE, raised), "1/4", 4, 6);
  }

  @Test
  void oneToOneSlopesCanUseTheCeilingButCannotFillAboveIt() throws Exception {
    String capped = "{ box = { min = [2, -64, 2] max = [8, 5, 8] } }";
    saveFlatSurvey(ONE_TO_ONE);

    expectSolution(designWithCenterArea(2, ONE_TO_ONE, capped));
    expectSolution(designWithCenterArea(6, ONE_TO_ONE, capped));
    String stop = expectStop(designWithCenterArea(7, ONE_TO_ONE, capped));

    assertTrue(stop.contains("The terrain change at Y 6 is above Area 1"), stop);
    assertPickerRange(designWithCenterArea(5, ONE_TO_ONE, capped), "1", 2, 6);
  }

  @Test
  void aCutCanRetainTheCellBelowTheFloorButNeitherWriteCanCrossAGap() throws Exception {
    String separated =
        """
        { box = { min = [2, 5, 2] max = [8, 5, 8] } },
        { box = { min = [2, -64, 2] max = [8, 3, 8] } },
        { box = { min = [2, 7, 2] max = [8, 12, 8] } },
        { box = { min = [12, 9, 12] max = [14, 10, 14] } }
        """;
    String seed = designWithCenterArea(5, ONE_TO_ONE, separated);
    String joined = separated.strip() + ", { box = { min = [2, 4, 2] max = [8, 6, 8] } }";
    String terrain = "bare_stone";
    solve("accept", seed, terrain);

    // Stone needs no soil replacement at the retained cut surface at Y4.
    solve("done", designWithCenterArea(3, ONE_TO_ONE, separated), terrain);
    solve("done", designWithCenterArea(6, ONE_TO_ONE, separated), terrain);
    String cut = solve("stopped", designWithCenterArea(2, ONE_TO_ONE, separated), terrain);
    String fill = solve("stopped", designWithCenterArea(8, ONE_TO_ONE, separated), terrain);
    solve("done", designWithCenterArea(2, ONE_TO_ONE, joined), terrain);
    solve("done", designWithCenterArea(8, ONE_TO_ONE, joined), terrain);

    assertTrue(cut.contains("The terrain change at Y 4 is below Area 1"), cut);
    assertTrue(fill.contains("The terrain change at Y 6 is above Area 1"), fill);
    assertPickerRange(seed, "1", 3, 6);
    assertPickerRange(designWithCenterArea(5, ONE_TO_ONE, joined), "1", 2, 8);
  }

  @Test
  void anAdjacentConflictSplitsTheReachableLevelsOnUnevenGround() throws Exception {
    write("grade.ae", unevenDesign(6));
    run("accept", "recess");
    write("grade.ae", unevenDesign(3));
    run("done", "recess");
    write("grade.ae", unevenDesign(5));
    assertTrue(run("stopped", "recess").contains("Y 6 to Y 4 over 1 columns"));

    checkPicker(
        unevenDesign(5),
        slopes("1"),
        result ->
            assertEquals(
                new Contributions.UncheckedLevel(
                    "Pad 1 has separate bands of reachable levels in Area 1. Solve to check a level."),
                result));
  }

  @Test
  void aShallowStepKeepsTheExactContiguousRangeFromTheSolver() throws Exception {
    write("grade.ae", unevenDesign(6));
    run("accept", "step");
    write("grade.ae", unevenDesign(2));
    run("done", "step");
    write("grade.ae", unevenDesign(10));
    run("done", "step");
    write("grade.ae", unevenDesign(1));
    assertTrue(run("stopped", "step").contains("Y 6 to Y 1 over 4 columns"));
    write("grade.ae", unevenDesign(11));
    assertTrue(run("stopped", "step").contains("Y 6 to Y 8 over 1 columns"));

    checkPicker(
        unevenDesign(6),
        slopes("1"),
        result -> assertEquals(new Contributions.LevelRange(2, 10), result));
  }

  @Test
  void aDraftOnTenThousandSurveyedColumnsAgreesWithTheSolver() throws Exception {
    write("grade.ae", wideDesign(6));
    run("accept", "wide_step");
    write("grade.ae", wideDesign(-6));
    run("done", "wide_step");
    write("grade.ae", wideDesign(18));
    run("done", "wide_step");
    write("grade.ae", wideDesign(-7));
    assertTrue(run("stopped", "wide_step").contains("lowest -6"));
    write("grade.ae", wideDesign(19));
    assertTrue(run("stopped", "wide_step").contains("highest 18"));

    var draft = Optional.of(new Contributions.Footprint(48, 50, 48, 50));
    var beforePad = wideDesign(6).replaceFirst("(?m)^  pads = .*\\R", "");
    withPicker(
        beforePad,
        Optional.of(slopes("1/4")),
        host -> assertEquals(new Contributions.LevelRange(-6, 18), answer(host, LEVEL, draft)));
  }

  @Test
  void aProtectedCenterRequiresCheckingMaterialWritesForBothPadPickers() throws Exception {
    var cell = new Jobs.Cell(5, 5, 5);
    var bound = protect(cell, cell);
    saveFlatSurvey(GENTLE);
    assertTrue(expectStop(design(4, GENTLE)).contains("Site protection"));
    expectSolution(design(5, GENTLE));
    expectSolution(design(6, GENTLE));

    withPicker(
        design(5, GENTLE),
        Optional.of(bound),
        host -> {
          host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
          host.drain();
          var existing = answer(host, LEVEL, Optional.empty());
          host.buffer("grade.ae", design(5, GENTLE).replaceFirst("(?m)^  pads = .*\\R", ""));
          host.drain();
          var drawn = answer(host, LEVEL, Optional.of(CENTER));

          assertAll(
              () -> assertProtectionNeedsSolve(existing), () -> assertProtectionNeedsSolve(drawn));
        });
  }

  @Test
  void aProtectedCellInTheSlopeCorridorBlocksADefiniteFill() throws Exception {
    var cell = new Jobs.Cell(4, 6, 5);
    var bound = protect(cell, cell);
    saveFlatSurvey(GENTLE);

    expectSolution(design(4, GENTLE));
    expectSolution(design(5, GENTLE));
    assertTrue(expectStop(design(6, GENTLE)).contains("Site protection"));
    checkPicker(
        design(5, GENTLE),
        bound,
        result -> assertEquals(new Contributions.LevelRange(4, 5), result));
  }

  @Test
  void aProtectedCellBelowTheTopMayBeReplacedByAFill() throws Exception {
    var cell = new Jobs.Cell(5, 4, 5);
    var bound = protect(cell, cell);
    saveFlatSurvey(GENTLE);

    expectSolution(design(4, GENTLE));
    expectSolution(design(5, GENTLE));
    assertTrue(expectStop(design(6, GENTLE)).contains("Site protection"));
    checkPicker(design(5, GENTLE), bound, PadPickerTest::assertProtectionNeedsSolve);
  }

  @Test
  void theEarthworkOverridesTheSiteSlopeWithoutTakingOverItsShorePolicy() throws Exception {
    saveFlatSurvey(GENTLE);
    var settings =
        new Contributions.LevelSettings(
            Map.of("cut_slope", "1/4", "fill_slope", "1/4", "shore_hold", "invalid"),
            Map.of(
                "earthworks", slopes("1").groups().get("earthworks"),
                "unrelated", Map.of("shore_blend", "invalid")),
            Optional.of(List.of()));

    checkPicker(
        design(5, GENTLE),
        settings,
        result -> assertEquals(new Contributions.LevelRange(4, 6), result));
  }

  @Test
  void incompleteSiteSettingsCannotBeReplacedByValuesFromAnotherGroup() throws Exception {
    saveFlatSurvey(GENTLE);
    var settings =
        new Contributions.LevelSettings(
            Map.of("cut_slope", "1/4", "fill_slope", "1/4"),
            Map.of("other", slopes("1").groups().get("earthworks")),
            Optional.of(List.of()));
    checkPicker(
        design(5, GENTLE),
        settings,
        result ->
            assertEquals(
                new Contributions.UncheckedLevel(
                    "Studio needs the effective grade settings to check this pad level."),
                result));
  }

  @Test
  void missingBindingLeavesThePadUncheckedEvenWithASavedSurvey() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.empty(),
        host -> {
          assertEquals(Optional.of(UNKNOWN_PROTECTIONS), level(host));
          var otherField = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("box"));
          assertEquals(Optional.empty(), host.levelRanges.levelRange(otherField, Optional.empty()));
        });
  }

  @Test
  void theTwoArgumentSettingsConstructorLeavesBothPickerPathsUnchecked() throws Exception {
    saveFlatSurvey(GENTLE);
    var grades = slopes("1/4");
    var unknown = new Contributions.LevelSettings(grades.members(), grades.groups());

    withPicker(
        design(5, GENTLE),
        Optional.of(unknown),
        host -> {
          assertEquals(Optional.of(UNKNOWN_PROTECTIONS), level(host));
          assertEquals(Optional.of(UNKNOWN_PROTECTIONS), draft(host));
        });
  }

  @Test
  void theColdPickerReturnsWhileTheHostHasYetToRunItsBackgroundWork() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.of(slopes("1/4")),
        host -> {
          assertEquals(Optional.empty(), level(host));
          host.work();
          assertEquals(Optional.empty(), level(host));

          host.deliver();
          assertEquals(Optional.of(new Contributions.LevelRange(4, 6)), level(host));
        });
  }

  @Test
  void aRevisionChangeDiscardsAnAnswerAlreadyWaitingForDelivery() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.of(slopes("1/4")),
        host -> {
          assertEquals(Optional.empty(), level(host));
          host.work();
          host.buffer("grade.ae", design(5, GENTLE + " " + KEEP_ABOVE));
          host.deliver();
          host.drain();
          assertEquals(Optional.empty(), level(host));

          host.drain();
          assertEquals(Optional.of(new Contributions.LevelRange(4, 5)), level(host));
        });
  }

  @Test
  void refreshingTwoInspectorRowsCompletesBothWithoutRestartingEither() throws Exception {
    saveFlatSurvey(GENTLE);
    var twoPads =
        design(5, GENTLE)
            .replace(
                "level = 5 }]",
                "level = 5 }, { box = { min = [9, -64, 5] max = [9, 12, 5] } level = 5 }]");
    withPicker(
        twoPads,
        Optional.of(slopes("1/4")),
        host -> {
          var answers = new java.util.HashMap<Jobs.Subject, Contributions.ReachableLevels>();
          host.availability =
              () -> {
                for (var row : java.util.List.of(LEVEL, DRAFT)) {
                  query(host, row, Optional.empty()).ifPresent(result -> answers.put(row, result));
                }
              };
          host.availability.run();
          host.work();
          host.availability.run();
          host.deliver();
          host.drain();
          assertEquals(java.util.Set.of(LEVEL, DRAFT), answers.keySet());
          assertTrue(offers(answers.get(LEVEL), 5));
          assertTrue(offers(answers.get(DRAFT), 5));
        });
  }

  @Test
  void aDraftRequestSupersedesAnUndeliveredAnswerForTheExistingPad() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.of(slopes("1/4")),
        host -> {
          assertEquals(Optional.empty(), level(host));
          host.work();
          assertEquals(Optional.empty(), draft(host));
          host.deliver();
          host.drain();

          assertEquals(Optional.of(new Contributions.LevelRange(5, 5)), draft(host));
          assertEquals(Optional.empty(), level(host));
        });
  }

  @Test
  void dismissingThePickerCancelsItsUndeliveredAnswer() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.of(slopes("1/4")),
        host -> {
          assertEquals(Optional.empty(), draft(host));
          host.work();
          host.levelRanges.cancelLevelRange(DRAFT, Optional.of(EDGE));
          host.deliver();
          assertEquals(Optional.empty(), draft(host));

          host.drain();
          assertEquals(Optional.of(new Contributions.LevelRange(5, 5)), draft(host));
        });
  }

  @Test
  void aNewBindingInvalidatesAnAnswerEvenWhenTheFootprintIsIdentical() throws Exception {
    saveFlatSurvey("");

    withPicker(
        design(5, ""),
        Optional.of(slopes("1")),
        host -> {
          assertEquals(Optional.empty(), level(host));
          host.work();
          host.boundSettings = Optional.of(slopes("1/4"));
          assertEquals(Optional.empty(), level(host));
          host.deliver();
          host.drain();

          assertEquals(Optional.of(new Contributions.LevelRange(4, 6)), level(host));
        });
  }

  @Test
  void protectionChangesDiscardBothCachedAnswersAndAnUndeliveredResult() throws Exception {
    saveFlatSurvey(GENTLE);
    var empty = slopes("1/4");
    var above = new Jobs.Cell(5, 6, 5);
    var protectedSite = withProtections(new Jobs.Box(above, above));

    withPicker(
        design(5, GENTLE),
        Optional.of(empty),
        host -> {
          assertEquals(new Contributions.LevelRange(4, 6), answer(host, LEVEL, Optional.empty()));
          assertEquals(Optional.empty(), draft(host));
          host.work();

          host.boundSettings = Optional.of(protectedSite);
          assertEquals(Optional.empty(), level(host));
          host.deliver();
          assertEquals(Optional.empty(), level(host));
          assertEquals(Optional.empty(), draft(host));
          host.drain();
          assertEquals(new Contributions.LevelRange(4, 5), answer(host, LEVEL, Optional.empty()));

          host.boundSettings = Optional.empty();
          assertEquals(Optional.of(UNKNOWN_PROTECTIONS), level(host));
          host.boundSettings = Optional.of(empty);
          assertEquals(Optional.empty(), level(host));
          assertEquals(new Contributions.LevelRange(4, 6), answer(host, LEVEL, Optional.empty()));
        });
  }

  @Test
  void unloadingTheModuleReleasesTheCallbackAndDiscardsPendingDelivery() throws Exception {
    saveFlatSurvey(GENTLE);
    var host = pickerHost(design(5, GENTLE), Optional.of(slopes("1/4")));
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      var callback = host.levelRanges;
      try {
        host.drain();
        assertEquals(Optional.empty(), level(host));
        host.work();
      } finally {
        module.close();
      }
      host.deliver();
      assertNull(host.levelRanges);
      assertEquals(Optional.empty(), callback.levelRange(LEVEL, Optional.empty(), slopes("1/4")));
    });
  }

  private void checkPicker(
      String design,
      Contributions.LevelSettings bound,
      Consumer<Contributions.ReachableLevels> check)
      throws Exception {
    withPicker(
        design, Optional.of(bound), host -> check.accept(answer(host, LEVEL, Optional.empty())));
  }

  private void assertPickerRange(String design, String slope, int lowest, int highest)
      throws Exception {
    var expected = new Contributions.LevelRange(lowest, highest);
    withPicker(
        design,
        Optional.of(slopes(slope)),
        host -> {
          var existing = answer(host, LEVEL, Optional.empty());
          host.buffer("grade.ae", design.replaceFirst("(?m)^  pads = .*\\R", ""));
          host.drain();
          var drawn = answer(host, LEVEL, Optional.of(CENTER));

          assertAll(() -> assertEquals(expected, existing), () -> assertEquals(expected, drawn));
        });
  }

  private static Contributions.ReachableLevels answer(
      ReviewWorkspace host, Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    var immediate = query(host, address, footprint);
    host.drain();
    return immediate.or(() -> query(host, address, footprint)).orElseThrow();
  }

  private void withPicker(
      String design, Optional<Contributions.LevelSettings> bound, Consumer<ReviewWorkspace> check)
      throws Exception {
    var host = pickerHost(design, bound);
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      try {
        host.drain();
        check.accept(host);
      } finally {
        module.close();
      }
    });
  }

  private static Optional<Contributions.ReachableLevels> level(ReviewWorkspace host) {
    return query(host, LEVEL, Optional.empty());
  }

  private static Optional<Contributions.ReachableLevels> draft(ReviewWorkspace host) {
    return query(host, DRAFT, Optional.of(EDGE));
  }

  /// Emulates the host sending the settings retained with the queried element.
  private static Optional<Contributions.ReachableLevels> query(
      ReviewWorkspace host, Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    if (host.boundSettings.isEmpty()) return host.levelRanges.levelRange(address, footprint);
    return host.levelRanges.levelRange(address, footprint, host.boundSettings.orElseThrow());
  }

  private ReviewWorkspace pickerHost(String design, Optional<Contributions.LevelSettings> bound)
      throws IOException {
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
    host.boundSettings = bound;
    host.buffer("grade.ae", design);
    host.binary.put(SOLVED, Files.readAllBytes(TestWorld.assembly(site).resolve(SOLVED)));
    host.binary.put(GROUND, Files.readAllBytes(TestWorld.assembly(site).resolve(GROUND)));
    return host;
  }

  private static Contributions.LevelSettings slopes(String slope) {
    return siteGrades(
        Map.of(
            "cut_slope",
            slope,
            "fill_slope",
            slope,
            "bench_every",
            "0",
            "bench_width",
            "3",
            "shore_hold",
            "12",
            "shore_blend",
            "20"));
  }

  private static Contributions.LevelSettings siteGrades(Map<String, String> grades) {
    return new Contributions.LevelSettings(
        Map.of(), Map.of("earthworks", grades), Optional.of(List.of()));
  }

  private static Contributions.LevelSettings withProtections(Jobs.Box box) {
    var grades = slopes("1/4");
    return new Contributions.LevelSettings(
        grades.members(), grades.groups(), Optional.of(List.of(box)));
  }

  /// Give the Engine and the picker the same inclusive protection in the disposable site.
  private Contributions.LevelSettings protect(Jobs.Cell min, Jobs.Cell max) throws IOException {
    write(
        "protections.ae",
        "protection test_box { box = { min = [%d, %d, %d] max = [%d, %d, %d] } }\n"
            .formatted(min.x(), min.y(), min.z(), max.x(), max.y(), max.z()));
    return withProtections(new Jobs.Box(min, max));
  }

  private static void assertProtectionNeedsSolve(Contributions.ReachableLevels result) {
    var unchecked = assertInstanceOf(Contributions.UncheckedLevel.class, result, result::toString);
    assertTrue(unchecked.reason().contains("site protection"), unchecked::reason);
    assertTrue(unchecked.reason().contains("Solve"), unchecked::reason);
  }

  private static boolean offers(Contributions.ReachableLevels result, int level) {
    return result instanceof Contributions.LevelRange range
        && range.lowest() <= level
        && level <= range.highest();
  }

  private static String design(int level, String settings) {
    return """
    earthwork grade {
      areas = [{ box = { min = [0, -64, 0] max = [10, 12, 10] } }]
      pads = [{ box = { min = [5, -64, 5] max = [5, 12, 5] } level = %d }]
      replant = none
      %s
    }
    """
        .formatted(level, settings);
  }

  private static String unevenDesign(int level) {
    return design(level, "cut_slope = 1 fill_slope = 1")
        .replace("[5, -64, 5]", "[4, -64, 5]")
        .replace("[5, 12, 5]", "[4, 12, 5]");
  }

  /// The center can move independently of the vertical limits under its surrounding slopes.
  private static String designWithCenterArea(int level, String settings, String surroundingAreas) {
    return """
    earthwork grade {
      areas = [%s, { box = { min = [5, -64, 5] max = [5, 12, 5] } }]
      pads = [{ box = { min = [5, -64, 5] max = [5, 12, 5] } level = %d }]
      replant = none
      %s
    }
    """
        .formatted(surroundingAreas.strip(), level, settings);
  }

  private static String wideDesign(int level) {
    return """
    earthwork grade {
      areas = [{ box = { min = [0, -64, 0] max = [99, 24, 99] } }]
      pads = [{ box = { min = [48, -64, 50] max = [48, 24, 50] } level = %d }]
      cut_slope = 1/4 fill_slope = 1/4 replant = none
    }
    """
        .formatted(level);
  }

  /// Accept a level pad on dirt through Y5. The picker and solver then see the same ground.
  private void saveFlatSurvey(String settings) throws Exception {
    solve("accept", design(5, settings), "flat");
  }

  private void expectSolution(String text) throws Exception {
    solve("done", text, "flat");
  }

  private String expectStop(String text) throws Exception {
    return solve("stopped", text, "flat");
  }

  private String solve(String operation, String text, String terrain) throws Exception {
    write("grade.ae", text);
    return run(operation, terrain);
  }

  /// Read the effective grade scalars from the same Engine session.
  private Contributions.LevelSettings retainedGradeSettings() throws Exception {
    var fields = new Properties();
    fields.load(new StringReader(run("settings")));
    return siteGrades(
        fields.stringPropertyNames().stream()
            .collect(
                java.util.stream.Collectors.toUnmodifiableMap(name -> name, fields::getProperty)));
  }

  private String run(String operation) throws Exception {
    return run(operation, "flat");
  }

  private String run(String operation, String terrain) throws Exception {
    var script = Path.of("tests/pad_fixture.py").toAbsolutePath().toString();
    Path log = site.resolve(operation + ".log");
    var process =
        new ProcessBuilder(
                "python3", "-B", script, operation, System.getProperty("earthworks.ae"), terrain)
            .directory(site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      // Leave enough time for the fixture client's own deadline and diagnostics.
      if (!process.waitFor(150, TimeUnit.SECONDS))
        throw new AssertionError("The offline Engine command did not finish.");
      String output = Files.readString(log);
      assertEquals(0, process.exitValue(), output);
      return output;
    } finally {
      if (process.isAlive()) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
      }
    }
  }

  private void write(String path, String text) throws IOException {
    Path target = TestWorld.assembly(site).resolve(path);
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }

  /// Keeps every test site inside the checkout's disposable build directory.
  static final class BuildDirectory implements TempDirFactory {
    @Override
    public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context)
        throws IOException {
      return Files.createTempDirectory(Path.of("build"), "pad-picker-");
    }
  }
}
