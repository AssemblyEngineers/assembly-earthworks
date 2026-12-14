package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;

/// Runs the picker and the real solver's independent terrain replay on the same saved plain.
class PadPickerTest {
  private static final Path FIXTURE = Path.of("build/fixture");
  private static final Pattern JOB = Pattern.compile("\"job\"\\s*:\\s*\"([0-9a-f]{64})\"");
  private static final Jobs.Subject LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
  private static final String GROUND = SelectedEarthwork.groundPath("grade");
  private static final String SOLVED = "data/solved/grade.solved";
  private static final String GENTLE = "cut_slope = 1/4 fill_slope = 1/4";
  private static final String KEEP_ABOVE = "keep = [{ box = { min = [5, 6, 5] max = [5, 6, 5] } }]";
  private static final Jobs.Subject DRAFT =
      new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));
  private static final Contributions.Footprint EDGE = new Contributions.Footprint(0, 5, 0, 5);

  @TempDir(factory = BuildDirectory.class)
  Path site;

  private String registry;
  private String snapshot;

  /// Uses a one-chunk capture with dirt through Y5, then air. The tested work area is 11 by 11.
  @BeforeEach
  void prepareSite() throws Exception {
    String config = Files.readString(FIXTURE.resolve("site.ae"));
    Files.writeString(site.resolve("site.ae"), config.replace("[15, 8, 15]", "[15, 12, 15]"));
    Files.copy(FIXTURE.resolve("ae.lock"), site.resolve("ae.lock"));
    copyInputs("components");
    registry = copyInputs("registry").getFirst().getFileName().toString().replace(".json", "");
    Path captured;
    try (var snapshots = Files.list(FIXTURE.resolve(".ae/snapshots"))) {
      captured =
          snapshots.filter(path -> path.toString().endsWith(".json")).findFirst().orElseThrow();
    }
    String world =
        Files.readString(captured)
            .replace("\"runs\":[0,256,1,768,2,97280]", "\"runs\":[0,17408,1,512,2,80384]");
    byte[] bytes = world.getBytes(StandardCharsets.UTF_8);
    snapshot = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    write(".ae/snapshots/" + snapshot + ".json", bytes);
  }

  @Test
  void nestedSettingsLetThePickerOfferALevelTheSolverAccepts() throws Exception {
    write("terrain/settings.ae", "settings earthworks { cut_slope = 1 fill_slope = 1 }");
    saveFlatSurvey("");
    assertAccepted(solve(design(8, "")));

    var effective = retainedGradeSettings();
    assertEquals(slopes("1"), effective);
    checkPicker(
        design(8, ""), effective, result -> assertTrue(offers(result, 8), result::toString));
  }

  @Test
  void steepSingleColumnPadCannotClaimTheSolverWillAcceptASpike() throws Exception {
    String steep = "cut_slope = 2 fill_slope = 2";
    saveFlatSurvey(steep);
    assertRefused(solve(design(7, steep)), "a spike");
    assertAccepted(solve(design(6, steep)));

    checkPicker(
        design(7, steep),
        slopes("2"),
        result -> assertInstanceOf(Contributions.UncheckedLevel.class, result));
  }

  @Test
  void aKeepCellAboveThePadPreventsAWriteWithoutHoldingTheIntactTop() throws Exception {
    String settings = GENTLE + " " + KEEP_ABOVE;
    saveFlatSurvey(settings);
    assertRefused(solve(design(6, settings)), "Keep area 1");
    assertAccepted(solve(design(4, settings)));

    checkPicker(
        design(6, settings),
        slopes("1/4"),
        result -> assertEquals(new Contributions.LevelRange(4, 5), result));
  }

  @Test
  void gentlePlainStillOffersExactlyTheLevelsTheSolverAccepts() throws Exception {
    saveFlatSurvey(GENTLE);
    assertAccepted(solve(design(4, GENTLE)));
    assertAccepted(solve(design(6, GENTLE)));
    assertRefused(solve(design(3, GENTLE)));
    assertRefused(solve(design(7, GENTLE)));

    checkPicker(
        design(5, GENTLE),
        slopes("1/4"),
        result -> assertEquals(new Contributions.LevelRange(4, 6), result));
  }

  @Test
  void missingBindingLeavesThePadUncheckedEvenWithASavedSurvey() throws Exception {
    saveFlatSurvey(GENTLE);

    withPicker(
        design(5, GENTLE),
        Optional.empty(),
        host -> {
          assertInstanceOf(Contributions.UncheckedLevel.class, level(host).orElseThrow());
          var otherField = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("box"));
          assertEquals(Optional.empty(), host.levelRanges.levelRange(otherField, Optional.empty()));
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
          ((LevelReach) host.levelRanges).cancelLevelRange(DRAFT, Optional.of(EDGE));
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
  void unloadingTheModuleReleasesTheCallbackAndDiscardsPendingDelivery() throws Exception {
    saveFlatSurvey(GENTLE);
    var host = pickerHost(design(5, GENTLE), Optional.of(slopes("1/4")));
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      var callback = (LevelReach) host.levelRanges;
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
      String design, Map<String, String> bound, Consumer<Contributions.ReachableLevels> check)
      throws Exception {
    withPicker(
        design,
        Optional.of(bound),
        host -> {
          var immediate = level(host);
          host.drain();
          check.accept(immediate.or(() -> level(host)).orElseThrow());
        });
  }

  private void withPicker(
      String design, Optional<Map<String, String>> bound, Consumer<ReviewWorkspace> check)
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
    return ((LevelReach) host.levelRanges)
        .levelRange(address, footprint, host.boundSettings.orElseThrow());
  }

  private ReviewWorkspace pickerHost(String design, Optional<Map<String, String>> bound)
      throws IOException {
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
    host.boundSettings = bound;
    host.buffer("grade.ae", design);
    host.binary.put(SOLVED, Files.readAllBytes(site.resolve(SOLVED)));
    host.binary.put(GROUND, Files.readAllBytes(site.resolve(GROUND)));
    return host;
  }

  private static Map<String, String> slopes(String slope) {
    return Map.of(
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
        "20");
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

  /// Retains the flat proposal pair in this isolated fixture to supply the picker's survey.
  private void saveFlatSurvey(String settings) throws Exception {
    var seed = solve(design(5, settings));
    assertAccepted(seed);
    var job = JOB.matcher(seed.output());
    assertTrue(job.find(), seed::output);
    Path stage = site.resolve(".ae/jobs").resolve(job.group(1));
    write(SOLVED, Files.readAllBytes(stage.resolve("solution")));
    write(GROUND, Files.readAllBytes(stage.resolve("store/grade/ground.aeground")));
  }

  private record Result(int status, String output) {}

  private Result solve(String design) throws Exception {
    write("grade.ae", design);
    return run(
        List.of(
            System.getProperty("earthworks.ae"),
            "--json",
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            "--registry",
            registry,
            "--snapshot",
            snapshot),
        "solve.log");
  }

  /// Reads the real Engine member reply that the host uses for resolved Inspector settings.
  private Map<String, String> retainedGradeSettings() throws Exception {
    var result =
        run(
            List.of(
                "python3",
                "-B",
                "-c",
                """
                import sys
                from pathlib import Path
                sys.path.insert(0, sys.argv[1])
                from fixture import presentation_replies

                replies, settings = presentation_replies(sys.argv[2], Path.cwd(), [('grade.ae', 0)])
                members = {field['name']: field for field in replies['earthwork']['members']}
                for name in ('cut_slope', 'fill_slope', 'bench_every', 'bench_width'):
                    field = members[name]
                    value = field.get('value')
                    print(f"{name}={field['inheritedValue'] if value is None else value}")
                for field in settings['members']:
                    if field['name'] in ('shore_hold', 'shore_blend'):
                        print(f"{field['name']}={field['effectiveValue']}")
                """,
                Path.of("tests").toAbsolutePath().toString(),
                System.getProperty("earthworks.ae")),
            "binding.log");
    assertEquals(0, result.status(), result::output);
    var fields = new Properties();
    fields.load(new StringReader(result.output()));
    return fields.stringPropertyNames().stream()
        .collect(java.util.stream.Collectors.toUnmodifiableMap(name -> name, fields::getProperty));
  }

  private Result run(List<String> command, String logName) throws Exception {
    Path log = site.resolve(logName);
    var process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("The offline Engine command did not finish.");
    }
    return new Result(process.exitValue(), Files.readString(log));
  }

  private static void assertAccepted(Result solve) {
    assertEquals(0, solve.status(), solve::output);
    assertTrue(solve.output().contains("\"outcome\":\"done\""), solve::output);
  }

  private static void assertRefused(Result solve, String reason) {
    assertRefused(solve);
    assertTrue(solve.output().contains(reason), solve::output);
  }

  private static void assertRefused(Result solve) {
    assertTrue(solve.output().contains("\"outcome\":\"stopped\""), solve::output);
  }

  private List<Path> copyInputs(String directory) throws IOException {
    Path input = Path.of(".ae", directory);
    Path target = Files.createDirectories(site.resolve(input));
    var copied = new ArrayList<Path>();
    try (var files = Files.list(FIXTURE.resolve(input))) {
      for (var file : files.sorted().toList())
        copied.add(Files.copy(file, target.resolve(file.getFileName())));
    }
    return copied;
  }

  private void write(String path, String text) throws IOException {
    write(path, text.getBytes(StandardCharsets.UTF_8));
  }

  private void write(String path, byte[] bytes) throws IOException {
    Path target = site.resolve(path);
    Files.createDirectories(target.getParent());
    Files.write(target, bytes);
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
