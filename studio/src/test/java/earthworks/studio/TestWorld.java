package earthworks.studio;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// Where a test world keeps its designs and what names it, laid out as the checks' fixture is.
final class TestWorld {
  private TestWorld() {}

  /// The folder of the one assembly, which holds the designs and what was solved from them.
  static Path assembly(Path root) {
    return root.resolve("bay");
  }

  /// Makes `root` a world by copying what names the one at `source`.
  static void declare(Path source, Path root) throws IOException {
    for (String name : List.of("world.ae", "bay/assembly.ae", ".ae-world/format.json")) {
      Path target = root.resolve(name);
      Files.createDirectories(target.getParent());
      Files.copy(source.resolve(name), target, REPLACE_EXISTING);
    }
  }
}
