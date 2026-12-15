package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercises the Landform finish callback while the host can still join the drawing's undo step.
class FittedDrawingTest {
  private static final String FILE = "grade.ae";
  private static final String GRADE = "earthwork grade { areas = [] fits = [] }";
  private static final String EARTHWORK = GRADE + "\n";
  private static final String APPEND =
      "\nlandform landform_1 {\n  shape = hill\n"
          + "  points = [[0, 0, 0], [3, 0, 4], [4, 0, 2]]\n  height = 1\n}\n";

  @Test
  void aLargePreparedDesignJoinsTheDrawingEvenWhenTheAppendCrossesTheReadLimit() throws Exception {
    String generated = generatedDesign(25_000);
    int padding = SelectedEarthwork.MAX_DESIGN_CHARS - generated.length();
    String original = generated + "#" + " ".repeat(padding - 2) + "\n";
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, original);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        assertEquals(
            Optional.of("Wait for Studio to read the selected design file."),
            host.tools.get("landform").unavailableReason().get());
        host.drain();
        assertTrue(host.tools.get("landform").unavailableReason().get().isEmpty());

        String finished = original + APPEND;
        measureFinish(host, finished);

        assertEquals(1, host.drawingEdits.size());
        var change = host.drawingEdits.getFirst().changes().getFirst();
        var replace = assertInstanceOf(ProposedEdits.Replace.class, change);
        assertEquals(finished, replace.expectedText());
        assertEquals(finished.replace("fits = []", "fits = [landform_1]"), replace.text());
      } finally {
        host.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\n", "\r\n"})
  void aScratchAppendUsesTheEngineGapAfterTheCapturedEndOfFile(String ending) throws Exception {
    String original = GRADE + ending;
    String finished = original + (ending.isEmpty() ? "\n" : "") + APPEND;
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, original);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();

        finishLandform(host, finished);

        assertEquals(1, host.drawingEdits.size());
        var replacement =
            assertInstanceOf(
                ProposedEdits.Replace.class, host.drawingEdits.getFirst().changes().getFirst());
        assertEquals(finished.replace("fits = []", "fits = [landform_1]"), replacement.text());
      } finally {
        host.close();
      }
    });
  }

  @Test
  void closingDropsBothPreparedSpansAndAnUndeliveredSelectionRead() throws Exception {
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      var module = new EarthworksStudio();
      try {
        module.start(host);
        host.drain();
        var before = host.selection().current();
        var finish = host.finishListener("landform").orElseThrow();
        host.siteFilesChanged();
        host.work();

        module.close();
        host.deliver();
        finish.accept(finished(before, EARTHWORK + APPEND));

        assertTrue(host.finishListener("landform").isEmpty());
        assertTrue(host.drawingEdits.isEmpty());
      } finally {
        module.close();
        host.close();
      }
    });
  }

  @Test
  void oversizedDesignRefusesLandformAndItsFinishDoesNotRequestAnEdit() throws Exception {
    String original = generatedDesign(100_000);
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, original);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();
        var refusal = host.tools.get("landform").unavailableReason().get();

        // Simulate an already active drawing completing as the new, oversized text is observed.
        measureFinish(host, original + APPEND);
        assertEquals(
            Optional.of(
                "Studio could not read the selected design file. Check its"
                    + " permissions or use a smaller design file."),
            refusal);
        assertTrue(host.drawingEdits.isEmpty());

        host.buffer(FILE, EARTHWORK);
        host.select("grade", FILE);
        host.drain();
        assertTrue(host.tools.get("landform").unavailableReason().get().isEmpty());
        assertTrue(host.tools.get("grade-area").unavailableReason().get().isEmpty());
      } finally {
        host.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "earthwork grade { areas = [] fits = [berm] }\n" + APPEND,
        EARTHWORK + "\nwater_body landform_1 {\n  shape = lake\n}\n",
        EARTHWORK + APPEND + "\nlandform landform_2 {\n  shape = hill\n}\n"
      })
  void thePreparedSpansCannotEditAChangedPrefixOrADifferentAppend(String finished)
      throws Exception {
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();
        assertTrue(host.tools.get("landform").unavailableReason().get().isEmpty());

        finishLandform(host, finished);

        assertTrue(host.drawingEdits.isEmpty());
        host.drain();
        assertTrue(host.tools.get("landform").unavailableReason().get().isEmpty());
      } finally {
        host.close();
      }
    });
  }

  /// Unrelated blocks force a full parse to do work in proportion to the rest of the design.
  private static String generatedDesign(int blocks) {
    var source = new StringBuilder(EARTHWORK);
    for (int i = 0; i < blocks; i++) {
      source.append("earthwork unused_").append(i).append(" { areas = [] }\n");
    }
    return source.toString();
  }

  private static void measureFinish(ReviewWorkspace host, String text) {
    long elapsed = finishLandform(host, text);
    System.out.printf(
        "Landform finish on EDT: %,d chars, %.3f ms%n", text.length(), elapsed / 1_000_000.0);
  }

  /// The write invalidates the old selection's read. Its replacement can finish background work
  /// before Studio selects the drawing, but the old selection's delivery is then dropped.
  private static long finishLandform(ReviewWorkspace host, String text) {
    var before = host.selection().current();
    host.buffer(FILE, text);
    host.work();
    host.select("landform_1", FILE);
    host.deliver();
    var drawing = finished(before, text);
    long started = System.nanoTime();
    host.finish("landform", drawing);
    return System.nanoTime() - started;
  }

  private static Viewport.Finished finished(Workspace.Selected before, String text) {
    var points =
        List.of(
            new Workspace.Point(0, 0, 0),
            new Workspace.Point(3, 0, 4),
            new Workspace.Point(4, 0, 2));
    var after =
        new Workspace.Selected(List.of(new Workspace.Element("landform_1", Optional.of(FILE))));
    return new Viewport.Finished(
        points, before, after, Optional.of(new Viewport.DesignText(FILE, text)));
  }
}
