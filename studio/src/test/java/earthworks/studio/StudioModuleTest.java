package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.assemblyengine.studio.testkit.StudioModuleChecks;
import org.assemblyengine.studio.testkit.TokenLint;
import org.junit.jupiter.api.Test;

/// Exercises Earthworks as a consumer of the published Studio libraries.
class StudioModuleTest {
  @Test
  void usesStudioDesignTokens() throws IOException {
    TokenLint.assertUsesTokens(Path.of("studio/src/main/java"));
  }

  @Test
  void releasesRegistrationsBeforeTheHostCloses() {
    StudioModuleChecks.assertClosesCleanly(new EarthworksStudio());
  }

  @Test
  void failedStartUnwindsOnlyEarthworksRegistrations() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var host = new FakeStudioContext()) {
        var module = new EarthworksStudio();
        var occupied =
            new Contributions.ShapeTool(
                "pad", "Existing pad", "Draw a pad.", "area", Set.of("earthwork"), "pads");
        host.shapeTool(occupied);

        try {
          assertThrows(IllegalArgumentException.class, () -> module.start(host));
          assertEquals(List.of("shape tool pad"), host.outstandingRegistrations());
        } finally {
          module.close();
        }

        assertEquals(List.of(occupied), host.shapeTools());
      }
    });
  }

  @Test
  void closeRemovesDynamicLayersAndCancelsAnUndeliveredSection() throws Exception {
    var host = solvedWorkspace();
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      assertTrue(host.overlays.containsKey("cut-fill"));
      var profile = host.profiles.get("terrain-section");
      var selected = host.selection().current();
      var points = List.of(new Workspace.Point(4, 0, 5), new Workspace.Point(7, 0, 5));
      host.finish("section", new Viewport.Finished(points, selected, selected, Optional.empty()));
      host.work();

      module.close();
      host.deliver();

      assertTrue(host.overlays.isEmpty());
      assertTrue(host.profiles.isEmpty());
      assertTrue(profile.lines().isEmpty());
    });
  }

  @Test
  void closeCancelsAReceiptReadBeforeItCanOpenTheReceipt() throws Exception {
    var host = solvedWorkspace();
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      host.legacyStore = true;
      host.appliedReceipts.put("grade", new SiteFiles.Applied("receipt-1", Optional.empty()));
      module.start(host);
      host.drain();
      host.actions.get("solve.open-receipt").run().run();
      host.work();

      module.close();
      host.deliver();

      assertTrue(host.openedReceipts.isEmpty());
    });
  }

  @Test
  void aQueuedAcceptanceAndPreviewCannotReopenAClosedModule() throws Exception {
    var host = solvedWorkspace();
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      host.actions.get("solve").run().run();
      host.offer(host.binary.get("data/solved/grade.solved"));
      host.drain();
      var decision = host.reviewDecision();
      var preview = host.review();

      module.close();
      decision.accept("accepted");
      preview.shown().accept(Jobs.PreviewSide.PROPOSED);
      host.drain();

      assertFalse(host.jobOpen());
      assertTrue(host.overlays.isEmpty());
      assertTrue(host.actions.isEmpty());
    });
  }

  @Test
  void cleanupFailuresStillReleaseTheReviewListenersAndUnrelatedContributions() throws Exception {
    var host = solvedWorkspace();
    var module = new EarthworksStudio();
    var toolbarFailure = new IllegalStateException("Toolbar removal failed");
    var decisionFailure = new IllegalStateException("Decision listener removal failed");
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      host.actions.get("solve").run().run();
      host.offer(host.binary.get("data/solved/grade.solved"));
      host.work();
      host.toolbarRemoved =
          () -> {
            throw toolbarFailure;
          };
      host.decisionRemoved =
          () -> {
            throw decisionFailure;
          };

      var failure = assertThrows(IllegalStateException.class, module::close);
      module.close();
      host.deliver();

      assertSame(toolbarFailure, failure);
      assertEquals(List.of(decisionFailure), List.of(failure.getSuppressed()));
      assertFalse(host.jobOpen());
      assertNull(host.review());
      assertTrue(host.actions.isEmpty());
      assertTrue(host.tools.isEmpty());
      assertTrue(host.overlays.isEmpty());
      assertTrue(host.stores.isEmpty());
    });
  }

  @Test
  void closeRetiresAJobBeforeItsDeferredReleaseRuns() throws Exception {
    var host = solvedWorkspace();
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      host.actions.get("solve").run().run();
      host.failed("Solve failed", Optional.empty());
      assertTrue(host.jobOpen());

      module.close();

      assertFalse(host.jobOpen());
    });
  }

  /// Gives each case a current saved surface without invoking the Engine.
  private static ReviewWorkspace solvedWorkspace() throws IOException {
    var host = new ReviewWorkspace(new StudioContributionsTest.TestTokens());
    host.binary.put(
        "data/solved/grade.solved",
        LayeredFixture.solution(2, new FrozenSurface.Column(5, 5, -61, -58)));
    host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
    return host;
  }
}
