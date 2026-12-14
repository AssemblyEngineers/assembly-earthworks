package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An attached fit preserves surrounding source and uses the design formatter's name-list layout.
class DesignLayoutTest {
  @TempDir Path site;

  @Test
  void aTrailingCommentAndCrLfLineEndingsStayInPlace() {
    String source =
        """
        earthwork grade {
          fits = [
            berm # first
            # reserved
          ]
        }
        """
            .replace("\n", "\r\n");

    String edited = insertFit(source, "water_1").orElseThrow();

    assertEquals(
        source.replace("berm # first", "berm, # first").replace("  ]", "    water_1\r\n  ]"),
        edited);
    assertFalse(edited.replace("\r\n", "").contains("\n"));
  }

  @Test
  void aNameStaysOnTheFitsLineUpToTheLimitAndWrapsPastIt() throws Exception {
    String ten = appendFit(fits(9), 9);
    String eleven = appendFit(ten, 10);

    assertEquals(fits(10), ten);
    assertEquals(wrappedFits(11), eleven);
    assertCanonical(ten);
    assertCanonical(eleven);
  }

  private static String appendFit(String source, int number) {
    String name = String.format(Locale.ROOT, "fitted_%02d", number);
    return insertFit(source, name).orElseThrow();
  }

  /// Applies the prepared spans directly so this suite can pin layout independently of the host.
  static Optional<String> insertFit(String source, String name) {
    var document = DesignFile.read(source);
    var block = document.earthwork("grade").orElseThrow();
    var fits = block.body().values().get("fits");
    var names =
        fits == null
            ? List.<String>of()
            : fits.items().stream().map(DesignFile.Value::word).toList();
    return document.fitInsertion(block, names).insert(source, name);
  }

  /// The line ` fits = [...]` is 119 code points for ten names and 130 for eleven.
  private static String fits(int count) {
    var names = new ArrayList<String>();
    for (int i = 0; i < count; i++) names.add(String.format(Locale.ROOT, "fitted_%02d", i));
    return "earthwork grade {\n  fits = [" + String.join(", ", names) + "]\n}\n";
  }

  private static String wrappedFits(int count) {
    var names = new ArrayList<String>();
    for (int i = 0; i < count; i++) names.add(String.format(Locale.ROOT, "    fitted_%02d", i));
    return "earthwork grade {\n  fits = [\n" + String.join(",\n", names) + "\n  ]\n}\n";
  }

  /// `ae fmt --check` is the engine's own judgement of canonical form.
  private void assertCanonical(String text) throws Exception {
    Files.copy(
        Path.of("fixture/site.ae"), site.resolve("site.ae"), StandardCopyOption.REPLACE_EXISTING);
    run("fmt");
    Files.writeString(site.resolve("edited.ae"), text, StandardCharsets.UTF_8);
    var result = run("--json", "fmt", "--check");
    assertEquals(0, result.status(), result.output());
  }

  private record Result(int status, String output) {}

  private Result run(String... arguments) throws Exception {
    var command = new ArrayList<String>();
    command.add(System.getProperty("earthworks.ae"));
    command.addAll(List.of(arguments));
    var process =
        new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Result(process.waitFor(), output);
  }
}
