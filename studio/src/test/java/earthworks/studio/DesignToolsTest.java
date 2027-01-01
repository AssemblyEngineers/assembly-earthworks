package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The design reader supports fitted references and inclusive work limits.
class DesignToolsTest {
  @TempDir Path site;

  @Test
  void selectedEarthworkShowsTheNamedFitsAndInclusiveLimitsInTheRealSite() throws Exception {
    String text = Files.readString(Path.of("fixture/bay/grade.ae"), StandardCharsets.UTF_8);
    var file = DesignFile.read(text);
    var block = file.earthwork("grade").orElseThrow();

    var earthwork =
        SelectedEarthwork.from(block, Optional.empty(), SelectedEarthwork.GroundRead.MISSING);

    assertEquals(List.of("berm"), earthwork.fits());
    assertEquals(4, earthwork.limits().getFirst().minimum().x());
    assertEquals(-56, earthwork.limits().getFirst().maximum().y());
    assertTrue(file.earthwork("berm").isEmpty());
  }

  @Test
  void aNewFitCreatesTheMemberWithoutReprintingTheFittedBlock() {
    String source =
        """
        earthwork grade { areas = [] }

        landform landform_1 { shape = hill points = [] height = 1 }
        """;
    String edited = DesignLayoutTest.insertFit(source, "landform_1").orElseThrow();

    assertEquals(
        """
        earthwork grade { areas = []
          fits = [landform_1]
        }

        landform landform_1 { shape = hill points = [] height = 1 }
        """,
        edited);
  }

  @Test
  void aFitAlreadyInTheListDoesNotRequestAnotherEdit() {
    String source = "earthwork grade { areas = [] fits = [water_1] }";
    var edit = DesignLayoutTest.insertFit(source, "water_1");

    assertTrue(edit.isEmpty());
  }

  @Test
  void missingMemberSeparatorIsRejectedByBothReaders() throws Exception {
    String missing = "earthwork grade { areas = [] max_change = 1bench_every = 2 }";
    installSite();
    Files.writeString(
        TestWorld.assembly(site).resolve("grade.ae"), missing, StandardCharsets.UTF_8);
    assertThrows(IllegalArgumentException.class, () -> DesignFile.read(missing));
    var result = format();
    assertTrue(result.output().contains("AE1001"), result.output());
  }

  /// The exact result of the independent engine grammar check.
  private record Format(int status, String output) {}

  /// Runs `ae fmt --check`, which refuses a file that is not in canonical form.
  private Format format() throws Exception {
    return ae("--json", "fmt", "--check");
  }

  private Format ae(String... arguments) throws Exception {
    var command = new ArrayList<String>();
    command.add(System.getProperty("earthworks.ae"));
    command.addAll(List.of(arguments));
    var process =
        new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Format(process.waitFor(), output);
  }

  /// Installs a canonical world around the design so only the malformed design is refused.
  private void installSite() throws Exception {
    TestWorld.declare(Path.of("fixture"), site);
    assertEquals(0, ae("fmt").status());
  }
}
