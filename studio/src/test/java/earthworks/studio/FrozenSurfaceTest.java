package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import org.junit.jupiter.api.Test;

final class FrozenSurfaceTest {
  @Test
  void cellsKeptOpenCountAsNeitherCutNorFill() throws Exception {
    var surface = FrozenSurface.read(LayeredFixture.keptOpen(-57, -57));

    assertEquals(4, surface.cut());
    assertEquals(2, surface.fill());
  }

  @Test
  void reversedKeptOpenBoundsAreRefused() throws Exception {
    byte[] saved = LayeredFixture.keptOpen(-56, -57);

    var refused = assertThrows(IOException.class, () -> FrozenSurface.read(saved));

    assertEquals("Invalid kept open bounds in the solved file.", refused.getMessage());
  }
}
