package earthworks.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Reads the accepted guarded valley and its surveyed ground with the packaged Studio module.
final class RetainedValleyPreview {
  public static void main(String[] arguments) throws IOException {
    var solved = Files.readAllBytes(Path.of(arguments[0]));
    var ground = Files.readAllBytes(Path.of(arguments[1]));
    var surface = FrozenSurface.read(solved);
    var survey =
        SurveyedGround.read(ground, FrozenSurface.payload(solved))
            .orElseThrow(() -> new AssertionError("The accepted pair has no readable survey"));

    if (surface.cut() != 12 || surface.fill() != 0 || surface.exact().restored().size() == 0) {
      throw new AssertionError("Unexpected cut, fill or restorations in the accepted preview");
    }
    var cutColumn = new FrozenSurface.Column(4, 5, -59, -60);
    var surveyColumn = new SurveyedGround.Column(4, 5, -59, -60, false, false);
    if (!survey.complete()
        || !surface.columns().contains(cutColumn)
        || !survey.columns().contains(surveyColumn)) {
      throw new AssertionError("The preview and survey must include the guarded cut column");
    }
  }
}
