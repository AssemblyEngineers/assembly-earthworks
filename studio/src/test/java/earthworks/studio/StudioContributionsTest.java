package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Proves the complete keyboard registration and the report to camera path through the module.
class StudioContributionsTest {
  @Test
  void toolbarIncludesPadAndSevenWorkerTools() throws Exception {
    var module = new EarthworksStudio();
    var host = new ReviewWorkspace(new TestTokens());

    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      try {
        assertWorkerToolbar(host);
        assertEquals(
            List.of(
                "solve",
                "pad",
                "solve.details",
                "solve.show-folder",
                "solve.open-receipt",
                "solve.copy-report"),
            List.copyOf(host.actions.keySet()));
        var pad = host.shapeTools.getFirst();
        assertEquals("pad", pad.id());
        assertEquals("pads", pad.member());
        assertEquals(java.util.Set.of("earthwork"), pad.elementKinds());
        assertEquals("Pad", host.actions.get("pad").title());
        assertEquals(Optional.of("area"), host.actions.get("pad").icon());
        assertTrue(host.actions.get("pad").unavailableReason().get().isEmpty());
        host.actions.get("pad").run().run();
        assertEquals(List.of("pads"), host.drawnMembers);
        assertTrue(host.sections.getFirst().stateLine());
        assertEquals(1, host.controlRows.size());
        assertEquals(Optional.of("solve"), host.actions.get("solve").icon());
        assertEquals("Landform line", host.tools.get("landform-line").title());
        assertEquals("landform_line", host.tools.get("landform-line").workerToolId());
        assertEquals("Add landform", host.tools.get("landform-line").resultLabel());
        assertEquals("Water body channel", host.tools.get("water-channel").title());
        assertEquals("water_line", host.tools.get("water-channel").workerToolId());
        assertEquals("Add water body", host.tools.get("water-channel").resultLabel());
        assertEquals(9, host.tools.size());
        assertTrue(host.actions.get("solve").unavailableReason().get().isPresent());
        host.actions.get("solve").run().run();
        assertTrue(host.requests.isEmpty());
        assertEquals(List.of("data/stores/earthworks"), host.stores);
        assertEquals(
            Map.of(Viewport.CellRole.WRITES, "Fill", Viewport.CellRole.CLEARS, "Cut"),
            host.cellRoleNames);
        assertEquals(2, host.overlays.get("cut-fill").get().primitives().size());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"LANDFORM_LINE", "WATER_CHANNEL"})
  void paletteLineToolsExplainHowToRedrawWithCornerRadii(String command) {
    var tool = TerrainCommand.valueOf(command).tool(Optional::empty);

    assertTrue(
        tool.description().contains("draw one inner corner per entry or remove the list"),
        tool::description);
  }

  /// Pins toolbar order and every worker tool's visible and dispatched identity.
  private static void assertWorkerToolbar(ReviewWorkspace host) {
    assertEquals(
        List.of(
            "grade-area",
            "pad",
            "terrace",
            "landform",
            "water",
            "smooth",
            "keep",
            "section",
            "solve"),
        host.groups.getFirst().actionIds());

    var tools = List.of("grade-area", "terrace", "landform", "water", "smooth", "keep", "section");
    var toolbar = tools.stream().map(host.tools::get).toList();
    assertEquals(
        List.of(
            "Area", "Terrace", "Landform", "Water body", "Smoothing area", "Keep area", "Section"),
        toolbar.stream().map(Viewport.Tool::title).toList());
    assertEquals(
        List.of("area", "terrace", "landform", "water", "smooth", "keep", "section"),
        toolbar.stream().map(Viewport.Tool::icon).toList());
    assertEquals(
        List.of("grade_area", "terrace", "landform", "water", "smooth", "keep", "section"),
        toolbar.stream().map(Viewport.Tool::workerToolId).toList());
    assertTrue(toolbar.stream().allMatch(tool -> tool.unavailableReason().get().isEmpty()));
    assertEquals(
        List.of(
            "Add area",
            "Add terrace",
            "Add landform",
            "Add water body",
            "Add smoothing area",
            "Add keep area",
            "Show section"),
        toolbar.stream().map(Viewport.Tool::resultLabel).toList());
  }

  @Test
  void finishingASectionPublishesTheIntactAndTargetProfileWithoutAnEdit() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    byte[] saved = LayeredFixture.solution(2);

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put("data/solved/grade.solved", saved);
      module.start(host);
      host.drain();
      try {
        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(4, 0, 5), new Workspace.Point(6, 100, 5));
        var drawing = new Viewport.Finished(points, selection, selection, Optional.empty());
        host.finish("section", drawing);
        host.drain();

        var lines = host.profiles.get("terrain-section").lines();
        assertEquals(
            List.of("Intact ground", "Target"),
            lines.stream().map(ProfileSource.Line::label).toList());
        assertEquals(
            List.of(new ProfileSource.Point(0.5, -61), new ProfileSource.Point(1.5, -61)),
            lines.getFirst().points());
        assertEquals(
            List.of(new ProfileSource.Point(0.5, -58), new ProfileSource.Point(1.5, -58)),
            lines.getLast().points());
        assertEquals(1, host.profileOpens());
        assertTrue(host.drawingEdits.isEmpty());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void detailsSectionOnlyExistsWhileThereIsARealNotice() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    byte[] saved = LayeredFixture.solution(2);

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put("data/solved/grade.solved", saved);
      module.start(host);
      host.drain();
      try {
        assertEquals(
            List.of("solve-state", "solve-repair"),
            host.sections.stream().map(section -> section.id()).toList());

        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(0, 0, 0), new Workspace.Point(2, 0, 0));
        host.finish(
            "section", new Viewport.Finished(points, selection, selection, Optional.empty()));
        host.drain();
        var details = host.sections.getLast();
        assertEquals("details", details.id());
        var body = details.content().get();
        assertTrue(
            components(body, JTextArea.class)
                .anyMatch(label -> label.getText().contains("no ground heights")));

        host.select("berm", "grade.ae");
        host.drain();
        assertEquals(
            List.of("solve-state", "solve-repair"),
            host.sections.stream().map(section -> section.id()).toList());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void theLegendCountsAndProfileIdentifyTheSameSolve() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    String path = "data/solved/grade.solved";
    var before = LayeredFixture.solution(2, new FrozenSurface.Column(5, 5, -61, -58));
    var proposed =
        LayeredFixture.solution(
            3, new FrozenSurface.Column(5, 5, -61, -58), new FrozenSurface.Column(6, 5, -48, -60));

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put(path, before);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
      module.start(host);
      host.drain();
      try {
        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(4, 0, 5), new Workspace.Point(7, 0, 5));
        host.finish(
            "section", new Viewport.Finished(points, selection, selection, Optional.empty()));
        host.drain();
        assertTerrain(host, "cut-fill", "", "earth-fill", "0", "3");

        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
        host.drain();
        String past = "Last solve, before your changes";
        assertTerrain(host, "cut-fill", past, "earth-fill-muted", "0", "3");
        assertEquals(
            "earth-fill-muted",
            host.profiles.get("terrain-section").lines().getLast().colorToken());

        host.actions.get("solve").run().run();
        host.offer(proposed);
        host.drain();
        assertTerrain(host, "proposal-preview", "Proposed", "earth-fill", "12", "3");
        assertFalse(host.overlays.containsKey("cut-fill"));
        // The proposal also clears a plant and places one exact block outside the cut.
        assertEquals(
            "Cut 0 → 12 · Clear 0 → 1 · Place 0 → 1 · Fill 3 unchanged", host.review().summary());
        assertEquals("Cut 0 → 12 · Clear 0 → 1 · Place 0 → 1", host.review().compactSummary());

        host.showReviewSide(Jobs.PreviewSide.BEFORE);
        host.drain();
        assertTerrain(host, "proposal-preview", past, "earth-fill-muted", "0", "3");
        host.decide("rejected");
        host.drain();
        assertFalse(host.overlays.containsKey("proposal-preview"));
        assertTerrain(host, "cut-fill", past, "earth-fill-muted", "0", "3");

        host.actions.get("solve").run().run();
        host.offer(proposed);
        host.drain();
        host.showReviewSide(Jobs.PreviewSide.BEFORE);
        host.binary.put(path, proposed);
        host.decide("accepted");
        host.drain();
        assertTerrain(host, "cut-fill", past, "earth-fill-muted", "12", "3");

        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.drain();
        assertFalse(host.overlays.containsKey("proposal-preview"));
        assertTerrain(host, "cut-fill", "", "earth-fill", "12", "3");

        // Studio undo restores the original saved file and the engine rechecks the design.
        host.binary.put(path, before);
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
        host.drain();
        assertTerrain(host, "cut-fill", past, "earth-fill-muted", "0", "3");
        assertEquals(1, host.profileOpens());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void anOpeningRemainsVisibleFromTheSavedOverlayThroughSolveReview() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var opened = LayeredFixture.opened();
    var lower = new Workspace.Point(5, -60, 5);
    var upper = new Workspace.Point(6, -59, 6);

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put("data/solved/grade.solved", opened);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
      module.start(host);
      host.drain();
      try {
        var saved = host.overlays.get("cut-fill").get().primitives();
        assertEquals(3, saved.size());
        assertEquals(new Viewport.ShadedColumn(lower, upper, "earth-fill"), saved.getFirst());

        host.actions.get("solve").run().run();
        host.offer(opened);
        host.drain();
        assertEquals(
            "Same as the saved solve · Cut 2 · Fill 3 · Clear 1 · Place 1",
            host.review().summary());
        assertEquals(saved, host.overlays.get("proposal-preview").get().primitives());

        host.showReviewSide(Jobs.PreviewSide.BEFORE);
        host.drain();
        assertEquals(saved, host.overlays.get("proposal-preview").get().primitives());
      } finally {
        module.close();
      }
    });
  }

  /// An unchanged grading total can conceal a change to the cells the solve targets.
  @Test
  void equalGradingTotalsReportNewlyTargetedCells() throws Exception {
    String path = "data/solved/grade.solved";
    var before = LayeredFixture.solution(2, new FrozenSurface.Column(5, 5, -61, -58));
    var moved =
        LayeredFixture.solution(
            2, new FrozenSurface.Column(5, 5, -61, -59), new FrozenSurface.Column(6, 5, -61, -60));

    var review = reviewAgainst(path, before, moved);
    var same = reviewAgainst(path, before, before);

    assertEquals("Cut or fill at 1 new cell · Cut 0 · Fill 3", review.summary());
    assertEquals("Cut or fill at 1 new cell", review.compactSummary());
    assertEquals("Same as the saved solve · Cut 0 · Fill 3", same.summary());
    assertEquals("Same as the saved solve", same.compactSummary());
  }

  @Test
  void movingARestorationIsVisibleEvenWhenCutAndFillStayTheSame() throws Exception {
    var before = LayeredFixture.restored(1, 3, 7, -59, 0, 1);
    var moved = LayeredFixture.restored(1, 4, 7, -59, 0, 1);
    var review = reviewAgainst("data/solved/grade.solved", before, moved);

    assertEquals("Restore at 1 new cell", review.compactSummary());
    assertEquals("Restore at 1 new cell · Cut 0 · Fill 3", review.summary());
  }

  @Test
  void changingRestorationMaterialsAtTheSameCellStillChangesTheSolve() throws Exception {
    var before = LayeredFixture.restored(1, 3, 7, -59, 0, 1);
    var changed = LayeredFixture.restored(1, 3, 7, -59, 1, 0);

    var review = reviewAgainst("data/solved/grade.solved", before, changed);

    assertEquals("Solution details changed", review.compactSummary());
    assertEquals("Solution details changed · Cut 0 · Fill 3", review.summary());
  }

  private static Jobs.Preview reviewAgainst(String path, byte[] saved, byte[] proposed)
      throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var preview = new AtomicReference<Jobs.Preview>();
    SwingUtilities.invokeAndWait(() -> {
      host.binary.put(path, saved);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
      module.start(host);
      host.drain();
      try {
        host.actions.get("solve").run().run();
        host.offer(proposed);
        host.drain();
        preview.set(host.review());
      } finally {
        module.close();
      }
    });
    return preview.get();
  }

  /// The same surface revision drives the key, count labels and the target trace.
  private static void assertTerrain(
      ReviewWorkspace host,
      String layer,
      String caption,
      String fillToken,
      String cut,
      String fill) {
    var overlay = host.overlays.get(layer).get();
    assertEquals(caption, overlay.caption());
    assertEquals(fillToken, overlay.legend().getLast().colorToken());
    var inspector = host.sections.getFirst().content().get();
    var labels = components(inspector, JLabel.class).toList();
    var counts =
        components(inspector, JPanel.class)
            .filter(panel -> "earthworks-terrain-caption".equals(panel.getName()))
            .findFirst()
            .orElseThrow();
    if (caption.equals("Last solve, before your changes")) {
      assertTrue(counts.getAccessibleContext().getAccessibleName().startsWith(caption + ": "));
      assertTrue(labels.stream().anyMatch(label -> label.getText().equals("· Last solve:")));
    }
    if (caption.equals("Proposed")) {
      assertTrue(labels.stream().anyMatch(label -> label.getText().equals("Proposed:")));
    }
    assertTrue(labels.stream().anyMatch(label -> cut.equals(label.getText())));
    assertTrue(labels.stream().anyMatch(label -> fill.equals(label.getText())));
    var trace = host.profiles.get("terrain-section").lines().getLast();
    assertEquals(caption.isEmpty() ? "Target" : "Target: " + caption, trace.label());
  }

  @ParameterizedTest
  @ValueSource(strings = {"landform", "landform-line", "water", "water-channel"})
  void aNewFittedShapeJoinsItsEarthworkInTheDrawingUndoStep(String toolId) throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    boolean water = toolId.startsWith("water");
    String file = "plots/grade.ae";
    String name = water ? "water_2" : "landform_2";
    String kind = water ? "water_body" : "landform";
    String original = "earthwork grade {\n  areas = []\n  fits = [berm] # preserve\n}\n";
    String finished =
        original
            + "\n"
            + kind
            + " "
            + name
            + " {\n  points = [[0, 0, 0], [3, 0, 4], [4, 0, 2]]\n}\n";

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", file);
      host.buffer(file, original);
      module.start(host);
      host.drain();
      try {
        assertTrue(host.tools.get(toolId).unavailableReason().get().isEmpty());
        var before = host.selection().current();
        host.buffer(file, finished);
        host.select(name, file);
        var after = host.selection().current();
        var snapshot = Optional.of(new Viewport.DesignText(file, finished));
        host.finish(toolId, new Viewport.Finished(List.of(), before, after, snapshot));

        assertEquals(1, host.drawingEdits.size());
        var proposal = host.drawingEdits.getFirst();
        assertEquals(water ? "Add water body" : "Add landform", proposal.title());
        var edit = assertInstanceOf(ProposedEdits.Replace.class, proposal.changes().getFirst());
        assertEquals(file, edit.file());
        assertEquals(finished, edit.expectedText());
        assertEquals(finished.replace("[berm]", "[berm, " + name + "]"), edit.text());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae/libraries/plots/grade.ae", ".ae-world/libraries/plots/grade.ae"})
  void aLockedLibrarysDesignOffersNoDrawing(String file) throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    String design = "earthwork grade {\n  areas = []\n}\n";

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "bay/grade.ae");
      host.buffer("bay/grade.ae", design);
      host.buffer(file, design);
      module.start(host);
      host.drain();
      try {
        var tool = host.tools.get("keep").unavailableReason();
        assertEquals(Optional.empty(), tool.get());
        host.select("grade", file);
        host.drain();
        assertEquals(Optional.of("Select an earthwork in a local design file."), tool.get());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void redrawingASelectionOrDrawingWithoutAnEarthworkAddsNoReference() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var fitted =
        new Workspace.Selected(List.of(new Workspace.Element("berm", Optional.of("grade.ae"))));
    var unselected = new Workspace.Selected(List.of());
    var design =
        Optional.of(
            new Viewport.DesignText(
                "grade.ae", "earthwork grade { areas = [] }\nlandform berm { points = [] }\n"));

    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      try {
        host.finish("landform", new Viewport.Finished(List.of(), fitted, fitted, design));
        host.finish("landform", new Viewport.Finished(List.of(), unselected, fitted, design));

        assertTrue(host.drawingEdits.isEmpty());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void stoppedSolveLeavesTheReportToStudioAndReleasesTheSolveAction() throws Exception {
    var module = new EarthworksStudio();
    var host = new ReviewWorkspace(new TestTokens());
    var box = new Jobs.Box(new Jobs.Cell(2147483648L, 6, -8), new Jobs.Cell(2147483654L, 12, -2));
    byte[] saved = LayeredFixture.solution(2);

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", "earthwork grade { areas = [] }");
      host.binary.put("data/solved/grade.solved", saved);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
      module.start(host);
      host.drain();
      try {
        var state = textArea(host, "earthworks-solve-state");
        assertEquals("Solved", state.getText());
        host.actions.get("solve").run().run();
        assertEquals("Solving", textArea(host, "earthworks-solve-state").getText());
        host.stopped(new Jobs.Stop("collision: minimum Y exceeds maximum Y", box));
        assertEquals("Solve stopped", state.getText());
        assertEquals(host.tokens().color("warning-text"), state.getForeground());
        assertTrue(state.getToolTipText().contains("Last solve, before your changes"));
        assertTrue(solveButton(host).isEnabled());
        assertFalse(outcome(host).isVisible());
        assertEquals("STOPPED", host.solveStatus.orElseThrow().state().name());
        assertEquals("grade", host.solveStatus.orElseThrow().element());
        assertFalse(host.overlays.containsKey("solve-stops"));
        assertTrue(host.moves.isEmpty());
        assertEquals(List.of(Jobs.Request.forElement("earthwork", "grade", true)), host.requests);
        host.buffer("grade.ae", "earthwork grade { areas = [] fits = [] }");
        host.drain();
        assertEquals("Needs solve", state.getText());
        assertEquals(host.tokens().color("text-primary"), state.getForeground());
        assertTrue(state.getToolTipText().contains("Last solve, before your changes"));
        assertEquals("NEEDS_SOLVE", host.solveStatus.orElseThrow().state().name());
        host.actions.get("solve").run().run();
        assertEquals("Solving", state.getText());
        host.stopped();
        assertEquals(2, host.requests.size());
        assertTrue(host.actions.get("solve").unavailableReason().get().isEmpty());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void solveFailuresStayInDetailsUntilTheNextAttempt() throws Exception {
    var module = new EarthworksStudio();
    var host = new ReviewWorkspace(new TestTokens());
    host.appliedReceipts.put("grade", new SiteFiles.NotApplied());
    String refused = "This site has old-format earthworks ground.";
    String finding = "java.lang.IllegalArgumentException: invalid solver store";
    String failed = finding + " The job failed, so there is no result to preview.";

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      host.drain();
      try {
        solveButton(host).doClick();
        host.refuseLegacyStore();
        host.drain();
        var notice = outcome(host);
        assertEquals(refused, notice.getText());
        assertEquals("Solve unavailable", textArea(host, "earthworks-solve-state").getText());
        assertEquals(host.tokens().color("warning-text"), notice.getForeground());
        assertTrue(host.sections.getLast().message());
        assertFalse(solveButton(host).isEnabled());
        assertEquals(refused, solveButton(host).getToolTipText());
        var controls = host.sections.getLast().content().get();
        var folder =
            components(controls, javax.swing.JButton.class)
                .filter(button -> "Show folder".equals(button.getText()))
                .findFirst()
                .orElseThrow();
        assertFalse(folder.isBorderPainted());
        assertTrue(host.actions.get("solve.show-folder").unavailableReason().get().isEmpty());
        folder.doClick();
        assertEquals(1, host.shownLegacyStore);
        var details = textArea(host, "earthworks-solve-details");
        var toggle =
            components(controls, javax.swing.JToggleButton.class).findFirst().orElseThrow();
        assertFalse(toggle.isBorderPainted());
        assertFalse(toggle.isVisible());
        assertTrue(host.solveStatus.orElseThrow().detailAction().isEmpty());
        assertFalse(details.isVisible());
        assertTrue(details.getText().isEmpty());
        host.actions.get("solve.details").run().run();
        assertFalse(details.isVisible());

        host.siteFilesChanged();
        host.drain();
        assertFalse(solveButton(host).isEnabled());
        host.legacyStore = false;
        host.siteFilesChanged();
        host.drain();
        assertTrue(solveButton(host).isEnabled());
        assertFalse(notice.isVisible());

        solveButton(host).doClick();
        assertFalse(notice.isVisible());
        host.failed(failed, Optional.of(new Jobs.Report(finding, List.of())));
        assertTrue(notice.isVisible());
        assertEquals("Solve failed", textArea(host, "earthworks-solve-state").getText());
        assertEquals("Earthworks could not read the files for this solve.", notice.getText());
        assertFalse(details.isVisible());
        toggle.doClick();
        assertTrue(details.isVisible());
        assertEquals(finding, details.getText());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void oneEarthworksReceiptCannotAuthorizeArchivingTheSiteStore() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var copied = new ArrayList<String>();
    var module = new EarthworksStudio(copied::add);
    host.legacyStore = true;
    host.appliedReceipts.put("grade", new SiteFiles.NotApplied());
    host.appliedReceipts.put("bank", new SiteFiles.Applied("receipt-bank", Optional.empty()));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("bank.ae", "earthwork bank { areas = [] }");
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      try {
        host.drain();

        assertFalse(host.actions.containsKey("solve.copy-command"));
        assertFalse(solveButton(host).isEnabled());
        var note = textArea(host, "earthworks-solve-note").getText();
        assertTrue(note.contains("every earthwork with ground in .ae/stores/earthworks"));
        assertTrue(
            note.contains("Roll back all remaining legacy changes before moving the folder"));
        var openReceipt = host.actions.get("solve.open-receipt");
        assertTrue(openReceipt.unavailableReason().get().isPresent());
        openReceipt.run().run();
        host.actions.get("solve.show-folder").run().run();
        host.drain();

        assertEquals(1, host.shownLegacyStore);
        assertTrue(host.openedReceipts.isEmpty());
        assertTrue(copied.isEmpty());

        host.select("bank", "bank.ae", Map.of("solved", Workspace.SolveState.ABSENT));
        host.drain();
        assertFalse(solveButton(host).isEnabled());
        assertTrue(openReceipt.unavailableReason().get().isEmpty());
        openReceipt.run().run();
        host.drain();
        assertEquals(List.of("receipt-bank"), host.openedReceipts);
      } finally {
        module.close();
      }
    });
  }

  @Test
  void appliedEarthworkOffersItsReceiptAndExactRollbackCommand() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var copied = new ArrayList<String>();
    var module = new EarthworksStudio(copied::add);
    var receipt = "r-000000000123";
    var rollback = "ae rollback r-000000000123 --server earthworks";
    host.legacyStore = true;
    host.appliedReceipts.put("grade", new SiteFiles.Applied(receipt, Optional.of(rollback)));

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      host.drain();
      try {
        assertTrue(outcome(host).getText().contains("apply receipt with no verified rollback"));
        assertFalse(solveButton(host).isEnabled());
        assertEquals(Optional.of("solve.details"), host.solveStatus.orElseThrow().detailAction());
        host.actions.get("solve.details").run().run();
        var details = textArea(host, "earthworks-solve-details");
        assertTrue(details.isVisible());
        assertEquals(rollback, details.getText());

        var openReceipt = host.actions.get("solve.open-receipt");
        openReceipt.run().run();
        host.drain();
        assertEquals(List.of(receipt), host.openedReceipts);
        assertEquals(List.of(), copied);

        host.receiptViewAvailable = false;
        openReceipt.run().run();
        host.drain();
        assertEquals(List.of(rollback), copied);

        host.appliedReceipts.put("grade", new SiteFiles.NotApplied());
        openReceipt.run().run();
        host.drain();
        assertEquals("This site has old-format earthworks ground.", outcome(host).getText());
        assertEquals(List.of(receipt, receipt), host.openedReceipts);
        assertEquals(List.of(rollback), copied);
        assertTrue(openReceipt.unavailableReason().get().isPresent());
        assertTrue(host.solveStatus.orElseThrow().detailAction().isEmpty());
        assertFalse(details.isVisible());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void missingReceiptEvidenceDoesNotAssumeTheEarthworkWasNeverApplied() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    host.legacyStore = true;

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      host.drain();
      try {
        assertEquals(
            "Studio cannot verify whether this earthwork's earlier changes are still applied.",
            outcome(host).getText());
        var note = textArea(host, "earthworks-solve-note").getText();
        assertTrue(
            note.contains(
                "If a receipt is unavailable, verify whether those changes are still in the world."));
        assertFalse(solveButton(host).isEnabled());
        assertTrue(host.actions.get("solve.open-receipt").unavailableReason().get().isPresent());
        assertTrue(host.actions.get("solve.show-folder").unavailableReason().get().isEmpty());
        assertTrue(host.solveStatus.orElseThrow().detailAction().isEmpty());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @CsvSource({"bank, bank.ae", "grade, moved.ae"})
  void legacyActionsStayWithTheElementAndFileThatOfferedThem(String element, String file)
      throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    host.legacyStore = true;
    host.appliedReceipts.put("grade", new SiteFiles.Applied("receipt-before", Optional.empty()));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer(file, "earthwork " + element + " { areas = [] }");
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      // Another host listener can activate a command before Earthworks receives the selection.
      var earlier = host.selection().listen(_ -> host.actions.get("solve.show-folder").run().run());
      try {
        module.start(host);
        host.drain();
        var openReceipt = host.actions.get("solve.open-receipt");
        openReceipt.run().run();
        host.work();

        host.appliedReceipts.put(element, new SiteFiles.Applied("receipt-after", Optional.empty()));
        host.select(element, file, Map.of("solved", Workspace.SolveState.ABSENT));
        host.drain();

        assertEquals(0, host.shownLegacyStore);
        assertTrue(host.openedReceipts.isEmpty());
        assertTrue(openReceipt.unavailableReason().get().isEmpty());
        openReceipt.run().run();
        host.drain();
        assertEquals(List.of("receipt-after"), host.openedReceipts);
      } finally {
        earlier.close();
        module.close();
      }
    });
  }

  @Test
  void openingAReceiptUsesFreshEvidenceEvenWhenTheFolderIsOpenedAgain() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    host.legacyStore = true;
    host.appliedReceipts.put("grade", new SiteFiles.Applied("receipt-before", Optional.empty()));

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      try {
        host.drain();
        var showFolder = host.actions.get("solve.show-folder");
        showFolder.run().run();
        host.work();

        host.appliedReceipts.put("grade", new SiteFiles.Applied("receipt-after", Optional.empty()));
        host.actions.get("solve.open-receipt").run().run();
        showFolder.run().run();
        host.drain();

        assertEquals(2, host.shownLegacyStore);
        assertEquals(List.of("receipt-after"), host.openedReceipts);
      } finally {
        module.close();
      }
    });
  }

  @Test
  void legacyGroundKeepsTheAcceptedSurfaceReviewableUntilTheSiteIsMigrated() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var current = LayeredFixture.solution(2);
    var proposed = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));
    var ground = new byte[] {1};
    host.legacyStore = true;
    host.appliedReceipts.put("grade", new SiteFiles.NotApplied());

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put("data/solved/grade.solved", current);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", ground);
      module.start(host);
      try {
        host.drain();
        assertFalse(solveButton(host).isEnabled());
        assertSavedColumnAt(host, 5);
        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(4, 0, 5), new Workspace.Point(7, 0, 5));
        host.finish(
            "section", new Viewport.Finished(points, selection, selection, Optional.empty()));
        host.drain();
        assertEquals("Target", host.profiles.get("terrain-section").lines().getLast().label());

        // The builder has verified all affected earthworks and archived the legacy folder.
        host.legacyStore = false;
        host.actions.get("solve.show-folder").run().run();
        host.drain();

        assertTrue(solveButton(host).isEnabled());
        assertSame(current, host.binary.get("data/solved/grade.solved"));
        assertSame(ground, host.binary.get("data/stores/earthworks/grade/ground.aeground"));
        openSolveReview(host, proposed);
        host.binary.put("data/solved/grade.solved", proposed);
        host.decide("accepted");
        host.drain();
        assertSavedColumnAt(host, 8);
        assertEquals("Solved", textArea(host, "earthworks-solve-state").getText());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void unreadableGroundKeepsTheStateAndDisablesSolveWithASiteRelativeReason() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    String message =
        "Studio cannot read this earthwork's saved ground at "
            + "data/stores/earthworks/grade. Check the folder's permissions.";
    String ground = "data/stores/earthworks/grade/ground.aeground";
    host.binary.put(ground, new byte[] {1});
    host.directoryReadFailure = new IOException("/private/tmp/forbidden");

    SwingUtilities.invokeAndWait(() -> {
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
      module.start(host);
      host.drain();
      try {
        assertEquals("Needs solve", textArea(host, "earthworks-solve-state").getText());
        assertTrue(solveButton(host).isVisible());
        assertFalse(solveButton(host).isEnabled());
        assertEquals(message, solveButton(host).getToolTipText());
        assertEquals(message, outcome(host).getText());

        host.directoryReadFailure = null;
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
        host.drain();
        assertTrue(solveButton(host).isEnabled());
        assertFalse(outcome(host).isVisible());
      } finally {
        module.close();
      }
    });
  }

  private static JTextArea outcome(ReviewWorkspace host) {
    return textArea(host, "earthworks-solve-outcome");
  }

  private static JTextArea textArea(ReviewWorkspace host, String name) {
    return host.sections.stream()
        .flatMap(section -> components(section.content().get(), JTextArea.class))
        .filter(text -> name.equals(text.getName()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void invalidSolvedBytesAndOversizedEffectiveTextNeverPublishPartialGeometry() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      try {
        host.binary.put("data/solved/grade.solved", new byte[] {1, 2, 3});
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.INVALID));
        host.drain();
        assertFalse(host.overlays.containsKey("cut-fill"));
        var panel = host.sections.getFirst().content().get();
        var status = components(panel, JTextArea.class).findFirst().orElseThrow();
        assertEquals("Needs solve", status.getText());
        host.select("grade", "grade.ae");
        host.drain();
        assertEquals("", status.getText());
        assertFalse(solveButton(host).isEnabled());
        assertTrue(host.tools.get("section").unavailableReason().get().isPresent());
        host.buffer("grade.ae", " ".repeat(SelectedEarthwork.MAX_DESIGN_CHARS + 1));
        host.drain();
        assertTrue(host.tools.get("grade-area").unavailableReason().get().isPresent());
        assertTrue(host.actions.get("solve").unavailableReason().get().isPresent());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"accepted", "rejected", "discarded"})
  void reviewDecisionCannotPublishAnOvertakenProposalRead(String outcome) throws Exception {
    var module = new EarthworksStudio();
    var host = new ReviewWorkspace(new TestTokens());
    byte[] newSolution = LayeredFixture.solution(3);
    byte[] otherSolution = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", "earthwork grade { areas = [] }");
      host.buffer("plots/other.ae", "earthwork other { areas = [] }");
      host.binary.put("data/solved/other.solved", otherSolution);
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      assertTrue(host.tools.get("grade-area").unavailableReason().get().isPresent());
      host.drain();
      try {
        host.actions.get("solve").run().run();
        host.offer(newSolution);
        // The comparison completes off the EDT but has not reached the viewport.
        host.work();
        assertFalse(host.overlays.containsKey("proposal-preview"));
        assertTrue(host.actions.get("solve").unavailableReason().get().isPresent());

        host.select("other", "plots/other.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.work();
        if (outcome.equals("accepted")) host.binary.put("data/solved/grade.solved", newSolution);
        host.decide(outcome);

        // The obsolete proposal and the selected design completed in that order.
        host.deliver();
        assertFalse(host.overlays.containsKey("proposal-preview"));
        host.deliver();
        host.work();
        host.deliver();
        assertSavedColumnAt(host, 8);

        host.select(
            "grade",
            "grade.ae",
            Map.of(
                "solved",
                outcome.equals("accepted")
                    ? Workspace.SolveState.CURRENT
                    : Workspace.SolveState.ABSENT));
        host.drain();
        assertEquals(outcome.equals("accepted"), host.overlays.containsKey("cut-fill"));
        assertEquals(
            outcome.equals("accepted"),
            host.actions.get("solve").unavailableReason().get().isPresent());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @CsvSource({"other, grade.ae", "grade, plots/other.ae"})
  void acceptingAnotherEarthworkKeepsItsDeliveredOverlayAndProfile(String name, String file)
      throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var proposed = LayeredFixture.solution(3);
    var other = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", "earthwork grade { areas = [] }\nearthwork other { areas = [] }");
      host.buffer("plots/other.ae", "earthwork grade { areas = [] }");
      host.binary.put("data/solved/" + name + ".solved", other);
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      try {
        openSolveReview(host, proposed);
        host.select(name, file, Map.of("solved", Workspace.SolveState.CURRENT));
        host.drain();
        assertSavedColumnAt(host, 8);

        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(7, 0, 5), new Workspace.Point(10, 0, 5));
        host.finish(
            "section", new Viewport.Finished(points, selection, selection, Optional.empty()));
        host.drain();
        var profile = host.profiles.get("terrain-section");
        var trace = profile.lines();
        assertEquals("Target", trace.getLast().label());
        var overlay = host.overlays.get("cut-fill");

        host.showReviewSide(Jobs.PreviewSide.BEFORE);
        assertSame(overlay, host.overlays.get("cut-fill"));
        assertEquals(trace, profile.lines());

        host.binary.put("data/solved/grade.solved", proposed);
        host.decide("accepted");

        assertFalse(host.overlays.containsKey("proposal-preview"));
        assertSame(overlay, host.overlays.get("cut-fill"));
        assertEquals(trace, profile.lines());
        host.drain();
        assertSame(overlay, host.overlays.get("cut-fill"));

        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.drain();
        assertSavedColumnAt(host, 5);
        assertEquals("", host.overlays.get("cut-fill").get().caption());
        assertTrue(profile.lines().isEmpty());
      } finally {
        module.close();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void acceptingAnotherEarthworkLeavesTheSelectedReadInFlight(boolean designDelivered)
      throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var proposed = LayeredFixture.solution(3);
    var other = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("plots/other.ae", "earthwork other { areas = [] }");
      host.binary.put("data/solved/other.solved", other);
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      try {
        openSolveReview(host, proposed);
        host.select("other", "plots/other.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.work();
        if (designDelivered) {
          host.deliver();
          host.work();
        }
        assertFalse(host.overlays.containsKey("cut-fill"));

        host.binary.put("data/solved/grade.solved", proposed);
        host.decide("accepted");
        host.deliver();
        if (!designDelivered) {
          host.work();
          host.deliver();
        }

        // The queued callbacks are enough to show the selected surface.
        assertSavedColumnAt(host, 8);
        var overlay = host.overlays.get("cut-fill");
        host.drain();
        assertSame(overlay, host.overlays.get("cut-fill"));
      } finally {
        module.close();
      }
    });
  }

  @Test
  void hostDesignInvalidationStillReplacesAnotherEarthworksPendingRead() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var proposed = LayeredFixture.solution(3);
    var other = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));
    var updated = LayeredFixture.solution(3, new FrozenSurface.Column(9, 5, -61, -57));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("plots/other.ae", "earthwork other { areas = [] }");
      host.binary.put("data/solved/other.solved", other);
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      try {
        openSolveReview(host, proposed);
        host.select("other", "plots/other.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.work();
        host.deliver();
        host.work();

        host.binary.put("data/solved/grade.solved", proposed);
        host.decide("accepted");
        host.binary.put("data/solved/other.solved", updated);
        host.siteFilesChanged();
        host.deliver();

        assertFalse(host.overlays.containsKey("cut-fill"));
        host.drain();
        assertSavedColumnAt(host, 9);
      } finally {
        module.close();
      }
    });
  }

  /// The host hands over results it finished before the module cancelled their reads. Neither the
  /// saved terrain nor the section trace of an earlier selection may reach the next one.
  @Test
  void lateResultsOfAnEarlierSelectionNeverReachTheNextOne() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    var current = Map.of("solved", Workspace.SolveState.CURRENT);
    var grade = LayeredFixture.solution(3);
    var other = LayeredFixture.solution(3, new FrozenSurface.Column(8, 5, -61, -57));

    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", "earthwork grade { areas = [] }");
      host.buffer("plots/other.ae", "earthwork other { areas = [] }");
      host.binary.put("data/solved/grade.solved", grade);
      host.binary.put("data/solved/other.solved", other);
      host.deliverCancelledResults();
      host.select("grade", "grade.ae", current);
      module.start(host);
      try {
        host.work();
        host.deliver();
        // The saved terrain of grade is read but still waiting for delivery.
        host.work();
        host.select("other", "plots/other.ae", current);
        host.work();

        host.deliver();

        assertFalse(host.overlays.containsKey("cut-fill"));
        host.drain();
        assertSavedColumnAt(host, 8);

        var selection = host.selection().current();
        var points = List.of(new Workspace.Point(7, 0, 5), new Workspace.Point(10, 0, 5));
        host.finish(
            "section", new Viewport.Finished(points, selection, selection, Optional.empty()));
        // The trace through other is computed but not yet delivered when grade is selected again.
        host.work();
        host.select("grade", "grade.ae", current);
        host.work();

        host.deliver();

        var profile = host.profiles.get("terrain-section");
        assertTrue(profile.lines().isEmpty());
        assertFalse(host.overlays.containsKey("cut-fill"));
        host.drain();
        assertSavedColumnAt(host, 5);
        assertTrue(profile.lines().isEmpty());
      } finally {
        module.close();
      }
    });
  }

  /// Drives the normal action and waits for Studio to show the proposal.
  private static void openSolveReview(ReviewWorkspace host, byte[] proposed) {
    host.drain();
    host.actions.get("solve").run().run();
    host.offer(proposed);
    host.drain();
    assertTrue(host.overlays.containsKey("proposal-preview"));
  }

  private static void assertSavedColumnAt(ReviewWorkspace host, double x) {
    assertTrue(host.overlays.containsKey("cut-fill"));
    var overlay = host.overlays.get("cut-fill").get();
    var column = assertInstanceOf(Viewport.ShadedColumn.class, overlay.primitives().getFirst());
    assertEquals(x, column.minimum().x());
  }

  @Test
  void aSolvedEarthworkCanBeSolvedAgainOnlyWhileItsSavedGroundExists() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    String design = "earthwork grade { areas = [] }";
    String ground = "data/stores/earthworks/grade/ground.aeground";
    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", design);
      module.start(host);
      host.drain();
      try {
        var solve = solveButton(host);
        String missing =
            "This earthwork's saved ground is missing. Copy data/stores/earthworks/grade/ground.aeground"
                + " from the site folder where you accepted its last solve.";
        assertEquals(Optional.of(missing), host.actions.get("solve").unavailableReason().get());
        assertEquals(missing, solve.getToolTipText());
        assertFalse(solve.isEnabled());

        // Another element's ground file is not this earthwork's.
        host.binary.put("data/stores/earthworks/another/ground.aeground", new byte[] {1});
        host.buffer("grade.ae", design + " # edited");
        host.drain();
        assertTrue(host.actions.get("solve").unavailableReason().get().isPresent());

        host.binary.put(ground, new byte[] {1});
        host.buffer("grade.ae", design);
        host.drain();
        assertTrue(host.actions.get("solve").unavailableReason().get().isEmpty());
        assertTrue(solve.isEnabled());
        host.actions.get("solve").run().run();
        assertEquals(List.of(Jobs.Request.forElement("earthwork", "grade", true)), host.requests);
      } finally {
        module.close();
      }
    });
  }

  @Test
  void anEarthworkThatWasNeverSolvedOffersAFirstSolveInTheInspector() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    SwingUtilities.invokeAndWait(() -> {
      host.buffer("grade.ae", "earthwork grade { areas = [] }");
      host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
      module.start(host);
      host.drain();
      try {
        var panel = host.sections.getFirst().content().get();
        assertEquals(
            "Needs solve", components(panel, JTextArea.class).findFirst().orElseThrow().getText());
        solveButton(host).doClick();
        assertEquals(List.of(Jobs.Request.forElement("earthwork", "grade", true)), host.requests);
        assertFalse(solveButton(host).isEnabled());
      } finally {
        module.close();
      }
    });
  }

  @Test
  void acceptedAndOutOfDateCountsShareTheFixedSolveLine() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    byte[] saved = LayeredFixture.solution(2);

    SwingUtilities.invokeAndWait(() -> {
      host.binary.put("data/solved/grade.solved", saved);
      host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
      module.start(host);
      host.drain();
      try {
        var panel = host.sections.getFirst().content().get();
        assertEquals(
            "Solved", components(panel, JTextArea.class).findFirst().orElseThrow().getText());
        assertEquals(
            List.of("Cut", "0", "cells", "·", "Fill", "3", "cells"),
            components(panel, JLabel.class)
                .filter(Component::isVisible)
                .map(JLabel::getText)
                .toList());

        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
        host.drain();
        var state = textArea(host, "earthworks-solve-state");
        assertEquals("Needs solve", state.getText());
        assertEquals(
            "Needs solve. Last solve, before your changes: cut 0 cells, fill 3 cells",
            state.getAccessibleContext().getAccessibleName());
        assertEquals(state.getAccessibleContext().getAccessibleName(), state.getToolTipText());
        assertTrue(solveButton(host).isEnabled());

        // On a line too narrow for the counts they are hidden, and what is hidden says nothing
        // of its own: the status already carries the counts in its name.
        var row = state.getParent();
        row.setSize(600, 30);
        row.doLayout();
        assertEquals(2, row.getAccessibleContext().getAccessibleChildrenCount());
        row.setSize(120, 30);
        row.doLayout();
        assertEquals(1, row.getAccessibleContext().getAccessibleChildrenCount());
        assertEquals(
            List.of(), spoken(row).stream().filter(text -> text.contains("Last solve:")).toList());
      } finally {
        module.close();
      }
    });
  }

  /// Every name a screen reader would reach below a component, through accessible children.
  private static List<String> spoken(Component component) {
    var heard = new ArrayList<String>();
    if (component instanceof javax.accessibility.Accessible accessible) {
      var context = accessible.getAccessibleContext();
      if (context.getAccessibleName() != null) heard.add(context.getAccessibleName());
      for (int i = 0; i < context.getAccessibleChildrenCount(); i++) {
        if (context.getAccessibleChild(i) instanceof Component child) heard.addAll(spoken(child));
      }
    }
    return heard;
  }

  private static JButton solveButton(ReviewWorkspace host) {
    var panel = host.sections.getFirst().content().get();
    return components(panel, JButton.class)
        .filter(button -> button.getActionCommand().equals("solve"))
        .findFirst()
        .orElseThrow();
  }

  private static <T extends Component> Stream<T> components(Component component, Class<T> type) {
    var self = type.isInstance(component) ? Stream.of(type.cast(component)) : Stream.<T>empty();
    if (component instanceof Container parent) {
      return Stream.concat(
          self, Stream.of(parent.getComponents()).flatMap(child -> components(child, type)));
    }
    return self;
  }

  @Test
  void aDesignThatDoesNotParseIsSkippedWithoutAFailureOfItsOwn() throws Exception {
    var host = new ReviewWorkspace(new TestTokens());
    var module = new EarthworksStudio();
    String broken = "earthwork grade { areas = [] max_change = 1bench_every = 2 }";
    host.buffer("grade.ae", broken);

    // A read that throws is reported by the host as failed background work.
    assertEquals(
        Reading.Unseen.UNREADABLE,
        SelectedEarthwork.read(
            host.siteFiles(), "grade.ae", host.selection().current().elements().getFirst()));

    SwingUtilities.invokeAndWait(() -> {
      module.start(host);
      host.drain();
      try {
        String syntax = "This design file has a syntax error. Fix it to use the Earthworks tools.";
        assertEquals(Optional.of(syntax), host.tools.get("terrace").unavailableReason().get());
        assertEquals(Optional.of(syntax), host.actions.get("solve").unavailableReason().get());
        assertEquals(Optional.of(syntax), host.tools.get("grade-area").unavailableReason().get());

        host.buffer("grade.ae", "earthwork grade { areas = [] }");
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
        host.drain();
        assertTrue(host.tools.get("terrace").unavailableReason().get().isEmpty());
        assertTrue(host.actions.get("solve").unavailableReason().get().isEmpty());
      } finally {
        module.close();
      }
    });
  }

  /// Native defaults suffice for nonvisual registration tests; screenshot checks use Studio themes.
  static final class TestTokens implements Tokens {
    @Override
    public Color color(String name) {
      return UIManager.getColor("Label.foreground");
    }

    @Override
    public Font type(String name) {
      return UIManager.getFont("Label.font");
    }

    @Override
    public int size(String name) {
      return UIManager.getInt("Tree.leftChildIndent");
    }

    @Override
    public Registration listen(Runnable changed) {
      return () -> {};
    }
  }
}
