package earthworks.studio;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.PaletteCapture;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.OverlayCapture;
import org.assemblyengine.studio.workspace.WorkspaceCapture;

/// Paints the real module's grade fixture contributions using Studio's headless viewport and
/// themes.
final class CaptureStudio {
  private static final Path OUTPUT = Path.of("studio/build/screenshots");

  private CaptureStudio() {}

  /// Runs the host's vector renderer on the event thread without starting OpenGL.
  public static void main(String[] args) throws Exception {
    Files.createDirectories(OUTPUT);
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    FixtureDiscovery.verify(new ReviewWorkspace(new StudioTokens()));
    for (Theme theme : Theme.values()) {
      var capture =
          new FutureTask<Void>(() -> {
            render(theme);
            return null;
          });
      SwingUtilities.invokeAndWait(capture);
      capture.get();
    }
  }

  /// The camera frames the checked-in seven-column work limit around its two changed columns.
  private static void render(Theme theme) throws IOException {
    StudioTheme.install(theme);
    var host = new ReviewWorkspace(new StudioTokens());
    var module = new EarthworksStudio();
    var camera = new Camera(7.5, -59.5, 7.5, Math.PI / 4, Math.PI / 7, 24);
    try {
      module.start(host);
      host.drain();
      var view = new OverlayCapture(host.overlays, camera);
      String suffix = theme.name().toLowerCase(Locale.ROOT) + ".png";
      capture(view, 640, 420, "overlay-" + suffix);
      try (var frame =
          new WorkspaceCapture(host.actions, host.tools, host.groups.getFirst(), host.sections)) {
        host.availability = frame::refresh;
        // Use a four-column fill so the compact row shows a two-digit count.
        host.binary.put(
            "data/solved/grade.solved",
            LayeredFixture.solution(
                2,
                new FrozenSurface.Column(6, 6, -61, -56),
                new FrozenSurface.Column(6, 7, -61, -56),
                new FrozenSurface.Column(7, 6, -61, -56),
                new FrozenSurface.Column(7, 7, -61, -56)));
        host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
        host.drain();
        captureSolved(frame.inspector(), suffix);
        host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
        host.drain();
        captureStaleTerrain(new OverlayCapture(host.overlays, camera), "last-solve-3d-" + suffix);
        captureStaleTerrain(OverlayCapture.top(host.overlays, -59), "last-solve-top-" + suffix);
        capture(frame.inspector(), 420, 280, "inspector-last-solve-" + suffix);
        exerciseReview(host, frame, suffix);
      }
      var columns =
          List.of(
              new FrozenSurface.Column(0, 0, 4, 5),
              new FrozenSurface.Column(2, 0, 5, 4),
              new FrozenSurface.Column(4, 0, 3, 4));
      var trace =
          TerrainSection.along(
              new FrozenSurface(columns, 1, 2),
              new SurveyBox.Cell(0, 0, 0),
              new SurveyBox.Cell(4, 0, 0),
              EarthworkOverlay.Terrain.CURRENT);
      var chart = capture(OverlayCapture.profile(trace.lines()), 420, 240, "profile-" + suffix);
      checkProfileInk(chart);
    } finally {
      module.close();
      host.close();
    }
  }

  private static void captureStaleTerrain(OverlayCapture viewport, String filename)
      throws IOException {
    capture(viewport, 480, 360, filename);
    if (!viewport.hasLegend()) {
      throw new AssertionError("No stale shading and legend were painted in " + filename);
    }
  }

  /// Three surveyed intervals have both series colors; the two intervening intervals have neither.
  private static void checkProfileInk(BufferedImage chart) {
    // On this 420-wide chart the plot extends from x=52 to x=396, a distance of four blocks.
    int[] surveyed = {74, 224, 374};
    int[] gaps = {138, 310};
    for (String color : List.of("accent-text", "cad-plan-write")) {
      int rgb = StudioTheme.color(color).getRGB();
      for (int x : surveyed)
        if (!containsInk(chart, x, rgb))
          throw new AssertionError("Missing " + color + " at surveyed x=" + x);
      for (int x : gaps)
        if (containsInk(chart, x, rgb))
          throw new AssertionError("Connected " + color + " across gap at x=" + x);
    }
  }

  private static boolean containsInk(BufferedImage chart, int x, int rgb) {
    for (int y = 36; y < chart.getHeight() - 28; y++) if (chart.getRGB(x, y) == rgb) return true;
    return false;
  }

  /// Covers the docked Inspector and rejects counts pushed away from either operation label.
  private static void captureSolved(JComponent inspector, String suffix) throws IOException {
    capture(inspector, 420, 280, "inspector-" + suffix);
    assertCompactInspector(inspector, "Solved");
    capture(inspector, 1540, 280, "inspector-wide-" + suffix);
    assertCompactInspector(inspector, "Solved");
    capture(inspector, 420, 430, "earthwork-names-" + suffix);
  }

  /// The state and its action stay above the form's scrolling viewport at the docked width.
  private static void assertCompactInspector(JComponent inspector, String expected) {
    var state = find(inspector, JTextArea.class, "earthworks-solve-state");
    var solve = find(inspector, JButton.class, "earthworks-solve");
    var scroll = find(inspector, JScrollPane.class, null);
    if (!state.getText().equals(expected) || scroll.getViewport().getViewPosition().y != 0)
      throw new AssertionError("The Inspector does not start at the expected solve state");
    for (var part : List.of(state, solve)) {
      var laidOut = bounds(part, inspector);
      if (laidOut.isEmpty()
          || !new Rectangle(inspector.getSize()).contains(laidOut)
          || SwingUtilities.getAncestorOfClass(JViewport.class, part) != null)
        throw new AssertionError("The solve line is not fixed or clipped: " + laidOut);
    }
    if (expected.equals("Solved")) {
      assertAdjacent(state.getParent(), "Cut", "0");
      assertAdjacent(state.getParent(), "Fill", "20");
    } else if (label(state.getParent(), "Cut") != null
        || label(state.getParent(), "Fill") != null) {
      throw new AssertionError("An unsolved earthwork must not report zero cells");
    }
  }

  private static void assertAdjacent(Container row, String operation, String count) {
    var key = label(row, operation);
    var value = label(row, count);
    if (key == null
        || value == null
        || !value.getFont().equals(StudioTheme.font("numeric"))
        || bounds(value, row).x - bounds(key, row).getMaxX() != StudioTheme.px("space-4"))
      throw new AssertionError(operation + " should sit beside its tabular count");
    var state = find(row, JTextArea.class, "earthworks-solve-state");
    if (bounds(value, row).y >= state.getY() + state.getHeight())
      throw new AssertionError(operation + " belongs on the same line as the state");
  }

  private static JLabel label(Container parent, String text) {
    for (var child : parent.getComponents()) {
      if (child instanceof JLabel candidate && candidate.getText().equals(text)) return candidate;
      if (child instanceof Container nested) {
        var found = label(nested, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Rectangle bounds(Component control, Component target) {
    return SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), target);
  }

  /// Verifies the Inspector command and palette submission while the host controls read timing.
  private static void exerciseReview(ReviewWorkspace host, WorkspaceCapture frame, String suffix)
      throws IOException {
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.ABSENT));
    host.drain();
    var inspector = frame.inspector();
    capture(inspector, 420, 280, "inspector-not-solved-" + suffix);
    assertCompactInspector(inspector, "Needs solve");
    var solve = find(inspector, JButton.class, "earthworks-solve");
    PaletteCapture.choose(frame, WorkspaceCapture.id("solve"));
    if (host.requests.size() != 1 || !solve.isVisible() || solve.isEnabled())
      throw new AssertionError("Palette Solve did not start the owned job and disable its button");
    host.stopped();
    if (!solve.isEnabled()) throw new AssertionError("No-stop report left Solve disabled");

    PaletteCapture.choose(frame, WorkspaceCapture.id("solve"));
    host.offer(LayeredFixture.solution(3));
    host.drain();
    capture(inspector, 360, 220, "proposal-" + suffix);
    host.decide("rejected");
    host.drain();

    frame.fits(IntStream.range(0, 80).mapToObj(i -> "bank_" + i).toList());
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
    var saved =
        host.binary.put(
            "data/solved/grade.solved", LayeredFixture.solution(2, new FrozenSurface.Column[0]));
    host.buffer("grade.ae", "earthwork grade { areas = [] }");
    host.drain();
    String section = WorkspaceCapture.id("section");
    if (!frame.siteActions().has(section)
        || frame.unavailableReason(section) != null
        || host.overlays.containsKey("cut-fill"))
      throw new AssertionError("Empty solution did not enable Section independently of shading");
    var hostInspector = frame.inspector();
    capture(hostInspector, 360, 300, "long-inspector-" + suffix);
    var scroll = find(hostInspector, JScrollPane.class, null);
    if (scroll.getViewport().getViewSize().height <= scroll.getViewport().getExtentSize().height
        || !scroll.getVerticalScrollBar().isVisible())
      throw new AssertionError("Landforms to fit does not scroll in the host Inspector");
    frame.fits(List.of("berm"));

    host.buffer("grade.ae", "earthwork grade { areas = [] fits = [berm] }");
    host.binary.put("data/solved/grade.solved", saved);
    host.binary.put("data/stores/earthworks/grade/ground.aeground", new byte[] {1});
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
    host.drain();
    capture(hostInspector, 360, 300, "solve-finding-" + suffix);
    assertSolveRowFits(hostInspector);
    capturePadStop(host, frame, suffix);
    captureSolveFailures(host, hostInspector, suffix);
  }

  /// The headline names the Pad level; Details retains the solver's exact cell location.
  private static void capturePadStop(ReviewWorkspace host, WorkspaceCapture frame, String suffix)
      throws IOException {
    String headline =
        "Pad 1's level -60 would move ground at the edge of Area 1, which must stay at Y -61.";
    var inspector = frame.inspector();
    var solve = find(inspector, JButton.class, "earthworks-solve");
    solve.doClick();
    var cell = new Jobs.Cell(4, -60, 6);
    host.stopped(new Jobs.Stop(headline, new Jobs.Box(cell, cell)));
    frame.showStop(headline, host.jobs().latestStop("grade").orElseThrow() == Jobs.StopAge.EARLIER);

    capture(inspector, 420, 280, "earthwork-pad-stop-" + suffix);
    var text = find(inspector, JTextArea.class, "designMessageText");
    var detail = find(inspector, JTextArea.class, "designMessageRaw");
    var action = find(inspector, JButton.class, "designMessageAction");
    var state = find(inspector, JTextArea.class, "earthworks-solve-state");
    if (!state.getText().equals("Solve stopped")
        || !state.getForeground().equals(StudioTheme.color("warning-text"))
        || !text.getText().equals(headline)
        || !SwingUtilities.isDescendingFrom(
            text, find(inspector, JComponent.class, "inspectorElementMessage"))
        || text.getText().contains("(cells ")
        || detail.isVisible()
        || !action.getText().equals("Show in view")) {
      throw new AssertionError(
          "The Pad stop must identify its level and leave the cell box in Details.");
    }

    frame.showStopDetails();
    if (!detail.isVisible() || !detail.getText().contains(headline + " (cells "))
      throw new AssertionError("The Pad stop did not disclose its original reason and cell box.");
    capture(inspector, 420, 325, "earthwork-pad-stop-details-" + suffix);

    host.buffer("grade.ae", "earthwork grade { areas = [] fits = [] }");
    host.drain();
    frame.showStop(headline, host.jobs().latestStop("grade").orElseThrow() == Jobs.StopAge.EARLIER);
    capture(inspector, 420, 280, "earthwork-pad-last-attempt-" + suffix);
    var earlier = find(inspector, JTextArea.class, "designMessageText");
    if (!state.getText().equals("Needs solve")
        || !earlier.getText().equals("Last attempt: " + headline)
        || !earlier.getForeground().equals(StudioTheme.color("text-secondary")))
      throw new AssertionError("The edited design still presents the previous stop as current.");
    frame.clearStop();
  }

  /// Refused admission, failed work and unreadable saved ground stay above the saved details.
  private static void captureSolveFailures(
      ReviewWorkspace host, JComponent inspector, String suffix) throws IOException {
    var button = find(inspector, JButton.class, "earthworks-solve");
    String refusal = "Archive the old-format ground in .ae/stores/earthworks.";
    button.doClick();
    host.refuseLegacyStore();
    host.drain();
    capture(inspector, 420, 280, "solve-refused-" + suffix);
    assertOutcomeFits(inspector, refusal, "Solve unavailable");
    if (button.isEnabled() || !refusal.equals(button.getToolTipText()))
      throw new AssertionError("Solve must be unavailable while the old folder remains.");
    if (!find(inspector, JTextArea.class, "earthworks-solve-note")
        .getText()
        .equals("Keep the saved solution and its current ground in data/ in place."))
      throw new AssertionError("Archived and current ground must be distinct.");
    assertAdjacent(
        find(inspector, JTextArea.class, "earthworks-solve-state").getParent(), "Fill", "20");
    var details =
        find(inspector, javax.swing.JToggleButton.class, "earthworks-solve-details-toggle");
    details.doClick();
    capture(inspector, 420, 295, "solve-refused-details-" + suffix);
    if (!find(inspector, JTextArea.class, "earthworks-solve-details").getText().contains("mv "))
      throw new AssertionError("The disclosed repair does not include the move command.");
    host.legacyStore = false;
    host.siteFilesChanged();
    host.drain();
    if (!button.isEnabled()) throw new AssertionError("Solve did not recheck moved files.");

    String finding = "java.lang.IllegalArgumentException: invalid solver store";
    String failure = finding + " The job failed, so there is no result to preview.";
    button.doClick();
    host.failed(failure, Optional.of(new Jobs.Report(finding, List.of())));
    capture(inspector, 360, 300, "solve-failed-" + suffix);
    assertOutcomeFits(
        inspector, "Earthworks could not read the files for this solve.", "Solve failed");
    var report = find(inspector, JTextArea.class, "earthworks-solve-details");
    if (report.isVisible()) throw new AssertionError("The raw failure is visible without Details.");
    details.doClick();
    if (!report.isVisible() || !finding.equals(report.getText()))
      throw new AssertionError("Details did not disclose the original exception.");
    capture(inspector, 360, 300, "solve-failed-details-" + suffix);

    button.doClick();
    host.offer(LayeredFixture.solution(3));
    host.decide("rejected");
    host.drain();
    host.directoryReadFailure = new IOException("/private/tmp/unreadable");
    host.select("grade", "grade.ae", Map.of("solved", Workspace.SolveState.STALE));
    host.drain();
    String unreadable =
        "Studio cannot read this earthwork's saved ground at "
            + "data/stores/earthworks/grade. Check the folder's permissions.";
    var status = find(inspector, JTextArea.class, "earthworks-solve-state");
    if (!status.getText().equals("Needs solve"))
      throw new AssertionError("Solve state changed after the saved ground read failed");
    capture(inspector, 360, 300, "solve-ground-unreadable-" + suffix);
    assertOutcomeFits(inspector, unreadable, "Needs solve");
    if (button.isEnabled()) throw new AssertionError("Solve enabled without readable saved ground");
  }

  /// The repair is visible in the fixed message slot, outside the form's scrolling viewport.
  private static void assertOutcomeFits(JComponent inspector, String expected, String state) {
    var outcome = find(inspector, JTextArea.class, "earthworks-solve-outcome");
    var bounds = bounds(outcome, inspector);
    if (!outcome.isVisible()
        || !expected.equals(outcome.getText())
        || !state.equals(find(inspector, JTextArea.class, "earthworks-solve-state").getText())
        || !outcome.getForeground().equals(StudioTheme.color("warning-text"))
        || SwingUtilities.getAncestorOfClass(JViewport.class, outcome) != null
        || bounds.isEmpty()
        || !new Rectangle(inspector.getSize()).contains(bounds))
      throw new AssertionError(
          "The Solve outcome is not fully visible under the action: " + bounds);
  }

  /// Width changes never displace the action into the scroll area.
  private static void assertSolveRowFits(JComponent inspector) {
    var state = find(inspector, JTextArea.class, "earthworks-solve-state");
    var button = find(inspector, JButton.class, "earthworks-solve");
    if (!state.getText().equals("Needs solve") || !button.isEnabled())
      throw new AssertionError("The stale element must offer Solve");
    if (!state
        .getToolTipText()
        .contains("Last solve, before your changes: cut 0 cells, fill 20 cells"))
      throw new AssertionError("Hidden counts must remain accessible");
    if (SwingUtilities.getAncestorOfClass(JViewport.class, button) != null)
      throw new AssertionError("The solve line is not fixed");
  }

  private static <T> T find(Container parent, Class<T> type, String name) {
    for (var child : parent.getComponents()) {
      if (type.isInstance(child) && (name == null || name.equals(child.getName())))
        return type.cast(child);
      if (child instanceof Container nested) {
        T found = find(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// Lays out the native component tree before painting, as the Studio headless harness does.
  private static BufferedImage capture(JComponent component, int width, int height, String name)
      throws IOException {
    component.setSize(width, height);
    invalidateTree(component);
    layout(component);
    // Height-for-width components first need an assigned viewport width.
    invalidateTree(component);
    layout(component);
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, width, height);
      component.paint(graphics);
    } finally {
      graphics.dispose();
    }
    ImageIO.write(image, "png", OUTPUT.resolve(name).toFile());
    return image;
  }

  /// Offscreen components have no native validate root to invalidate their cached BoxLayout sizes.
  private static void invalidateTree(Container container) {
    for (var child : container.getComponents())
      if (child instanceof Container nested) invalidateTree(nested);
    container.invalidate();
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  /// Reads the same live design tokens exposed to a loaded Studio module.
  private static final class StudioTokens implements Tokens {
    @Override
    public Color color(String name) {
      return StudioTheme.color(name);
    }

    @Override
    public Font type(String name) {
      return StudioTheme.font(name);
    }

    @Override
    public int size(String name) {
      return StudioTheme.px(name);
    }

    @Override
    public Registration listen(Runnable changed) {
      return StudioTheme.onSwitch(changed)::run;
    }
  }
}
