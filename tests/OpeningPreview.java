package earthworks.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Runs Studio's shared saved and proposed preview projection without opening the host.
final class OpeningPreview {
  public static void main(String[] arguments) throws IOException {
    var solved = Files.readAllBytes(Path.of(arguments[0]));
    System.out.println(FrozenSurface.read(solved).fill());
  }
}
