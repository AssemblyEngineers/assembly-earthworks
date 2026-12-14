package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/// The design reader takes element and choice names as bare words, as the Engine's binder does.
class DesignFileTest {
  @Test
  void aBareFitIsReadAsItsName() {
    var file = DesignFile.read("earthwork grade {\n  fits = [berm]\n}\n");

    var fit = file.earthwork("grade").orElseThrow().body().member("fits").items().get(0);

    assertEquals("berm", fit.word());
  }

  @Test
  void aQuotedFitIsRefusedAsAWord() {
    var file = DesignFile.read("earthwork grade {\n  fits = [\"berm\"]\n}\n");

    var fit = file.earthwork("grade").orElseThrow().body().member("fits").items().get(0);

    assertThrows(IllegalArgumentException.class, fit::word);
  }

  @Test
  void aQuotedChoiceIsRefusedAsAWord() {
    var file = DesignFile.read("earthwork grade {\n  shoreline = \"change\"\n}\n");

    var choice = file.earthwork("grade").orElseThrow().body().member("shoreline");

    assertThrows(IllegalArgumentException.class, choice::word);
  }
}
