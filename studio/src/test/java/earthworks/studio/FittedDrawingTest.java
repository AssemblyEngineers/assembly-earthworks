package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

  @ParameterizedTest
  @CsvSource({
    "water, water_body", "water-channel, water_body",
    "landform, landform", "landform-line, landform"
  })
  void aDrawingFinishedBeforeItsNewEarthworkIsReadStillJoinsItsFits(String tool, String kind)
      throws Exception {
    String earlier = EARTHWORK + "\nearthwork grade_2 { areas = [] fits = [] }\n";
    String finished = earlier + block(kind, "drawn_1");
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();

        // The grade area that writes grade_2, then the second drawing, with no background work
        // and no delivery between them.
        host.buffer(FILE, earlier);
        host.select("grade_2", FILE);
        var before = host.selection().current();
        host.buffer(FILE, finished);
        host.select("drawn_1", FILE);
        host.finish(tool, drawing(before, "drawn_1", finished));

        assertEquals(1, host.drawingEdits.size());
        var replacement =
            assertInstanceOf(
                ProposedEdits.Replace.class, host.drawingEdits.getFirst().changes().getFirst());
        assertEquals(finished, replacement.expectedText());
        assertEquals(
            finished.replace(
                "grade_2 { areas = [] fits = []", "grade_2 { areas = [] fits = [drawn_1]"),
            replacement.text());
        assertTrue(notices(host).isEmpty());
      } finally {
        host.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "earthwork other { areas = [] fits = [] }\n",
        "earthwork grade { areas = [] fits = [ }\n",
      })
  void aDrawingWhoseEarthworkCannotBeFoundSaysItIsNotInFits(String changed) throws Exception {
    String finished = changed + APPEND;
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        var before = host.selection().current();
        host.buffer(FILE, finished);
        host.select("landform_1", FILE);

        host.finish("landform", finished(before, finished));
        host.drain();

        assertTrue(host.drawingEdits.isEmpty());
        assertEquals(List.of(unlisted("landform_1")), notices(host));
        host.select("grade", FILE);
        host.drain();
        assertTrue(notices(host).isEmpty());
      } finally {
        host.close();
      }
    });
  }

  @Test
  void anEarthworkEditedSinceItWasReadIsLeftAloneAndTheDrawingIsNamed() throws Exception {
    String finished = "earthwork grade { areas = [] fits = [berm] }\n" + APPEND;
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();

        finishLandform(host, finished);
        host.drain();

        assertTrue(host.drawingEdits.isEmpty());
        assertEquals(List.of(unlisted("landform_1")), notices(host));
      } finally {
        host.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "earthwork grade { areas = [] fits = [berm, landform_1] }\n" + APPEND,
        "earthwork grade { areas = [] fits = [berm] }\n",
      })
  void theNoticeGoesOnceTheDrawingIsListedOrGone(String repaired) throws Exception {
    String finished = "earthwork grade { areas = [] fits = [berm] }\n" + APPEND;
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, EARTHWORK);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();
        finishLandform(host, finished);
        host.drain();
        assertEquals(List.of(unlisted("landform_1")), notices(host));

        host.buffer(FILE, finished + "earthwork other { areas = [] fits = [berm] }\n");
        host.siteFilesChanged();
        host.drain();
        assertEquals(List.of(unlisted("landform_1")), notices(host), "an unrelated edit");

        var drawn = host.selection().current();
        host.finish("landform", drawing(drawn, "landform_1", finished));
        host.drain();
        assertEquals(List.of(unlisted("landform_1")), notices(host), "drawn again");

        host.buffer(FILE, repaired);
        host.siteFilesChanged();
        host.drain();
        assertTrue(notices(host).isEmpty());
      } finally {
        host.close();
      }
    });
  }

  @Test
  void aDrawingThatDidNotStartFromAnEarthworkSaysNothing() throws Exception {
    String earlier = EARTHWORK + block("water_body", "water_1");
    String finished = earlier + block("water_body", "water_2");
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, earlier);
      host.select("water_1", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);
        host.drain();
        var before = host.selection().current();
        host.buffer(FILE, finished);
        host.select("water_2", FILE);

        host.finish("water", drawing(before, "water_2", finished));
        host.drain();

        assertTrue(host.drawingEdits.isEmpty());
        assertTrue(notices(host).isEmpty());
      } finally {
        host.close();
      }
    });
  }

  @Test
  void aLargeDesignNotYetReadJoinsTheDrawingWithinTheReadLimit() throws Exception {
    String original = generatedDesign(25_000);
    String finished = original + APPEND;
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    SwingUtilities.invokeAndWait(() -> {
      host.buffer(FILE, original);
      host.select("grade", FILE);
      try (var module = new EarthworksStudio()) {
        module.start(host);

        measureFinish(host, finished);

        assertEquals(1, host.drawingEdits.size());
        var replace =
            assertInstanceOf(
                ProposedEdits.Replace.class, host.drawingEdits.getFirst().changes().getFirst());
        assertEquals(finished.replace("fits = []", "fits = [landform_1]"), replace.text());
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
    return drawing(before, "landform_1", text);
  }

  private static Viewport.Finished drawing(Workspace.Selected before, String name, String text) {
    var points =
        List.of(
            new Workspace.Point(0, 0, 0),
            new Workspace.Point(3, 0, 4),
            new Workspace.Point(4, 0, 2));
    var after = new Workspace.Selected(List.of(new Workspace.Element(name, Optional.of(FILE))));
    return new Viewport.Finished(
        points, before, after, Optional.of(new Viewport.DesignText(FILE, text)));
  }

  private static String block(String kind, String name) {
    return "\n" + kind + " " + name + " {\n  shape = lake\n}\n";
  }

  private static String unlisted(String name) {
    return name + " is not in fits. Add it to fits on the earthwork that should include it.";
  }

  private static List<String> notices(ReviewWorkspace host) {
    return host.sections.stream()
        .filter(section -> section.id().equals("details"))
        .flatMap(section -> textAreas(section.content().get()))
        .map(JTextArea::getText)
        .toList();
  }

  private static Stream<JTextArea> textAreas(Component component) {
    if (component instanceof JTextArea area) return Stream.of(area);
    if (component instanceof Container parent)
      return Stream.of(parent.getComponents()).flatMap(FittedDrawingTest::textAreas);
    return Stream.empty();
  }
}
