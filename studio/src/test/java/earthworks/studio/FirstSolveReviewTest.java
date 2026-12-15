package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Drives the Solve action and Review callback without a server or a desktop host.
class FirstSolveReviewTest {
  private static final String ELEMENT = "grade";
  private static final String DESIGN = "grade.ae";
  private static final String SOLVED = "data/solved/grade.solved";

  @ParameterizedTest
  @CsvSource({
    "true, false, false, Cut 0 · Fill 0 · Clear 1",
    "false, true, false, Cut 0 · Fill 0 · Place 1",
    "false, false, false, Cut 0 · Fill 0",
    "true, true, true, Cut 0 · Fill 0 · Clear 1 · Place 1 · Restore 1"
  })
  void firstReviewReportsExactEditsAndComparesTheAcceptedReadback(
      boolean opening, boolean placement, boolean restoration, String totals) throws Exception {
    byte[] proposed = LayeredFixture.exactOnly(opening, placement, restoration);
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    var module = new EarthworksStudio();

    SwingUtilities.invokeAndWait(() -> {
      host.buffer(DESIGN, "earthwork grade { areas = [] }");
      host.select(ELEMENT, DESIGN, Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      host.drain();
      try {
        review(host, proposed);
        assertEquals(totals, host.review().summary());
        assertEquals(totals, host.review().compactSummary());
        assertTrue(host.review().before().primitives().isEmpty());
        assertTrue(host.review().proposed().primitives().isEmpty());
        assertFalse(host.binary.containsKey(SOLVED));

        host.binary.put(SelectedEarthwork.groundPath(ELEMENT), new byte[] {1});
        host.accept(SOLVED);
        host.select(ELEMENT, DESIGN, Map.of("solved", Workspace.SolveState.CURRENT));
        host.drain();

        review(host, proposed);
        assertEquals("Same as the saved solve · " + totals, host.review().summary());
        assertEquals("Same as the saved solve", host.review().compactSummary());
        assertEquals("", host.review().before().caption());
        assertTrue(host.review().before().primitives().isEmpty());
      } finally {
        module.close();
      }
    });

    byte[] saved = host.siteFiles().readBytes(SOLVED, proposed.length);
    assertArrayEquals(proposed, saved);
    var surface = FrozenSurface.read(saved);
    assertEquals(0, surface.cut());
    assertEquals(0, surface.fill());
    assertEquals(opening ? 1 : 0, surface.exact().cleared().size());
    assertEquals(placement ? 1 : 0, surface.exact().placed().size());
    assertEquals(restoration ? 1 : 0, surface.exact().restored().size());
    if (opening) {
      var column =
          new FrozenSurface.Column(5, 5, -57, -57, Optional.of(new FrozenSurface.Band(-60, -58)));
      assertEquals(column, surface.columns().getFirst());
    }
  }

  private static void review(ReviewWorkspace host, byte[] proposed) {
    var solve = host.actions.get("solve");
    assertEquals(Optional.empty(), solve.unavailableReason().get());
    solve.run().run();
    host.offer(proposed);
    host.drain();
  }
}
