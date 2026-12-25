package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;

/// Headless rendering of just the registered vector layers, without a GL scene or an empty-scene
/// message.
public final class OverlayCapture extends JPanel {
  private static final long serialVersionUID = 1L;
  private final transient ExtensionOverlayLayer layer;
  private final transient Camera camera;
  private final transient AffineTransform top;
  private final int at;

  /// Uses the same registration and perspective projection as the visible host viewport.
  public OverlayCapture(Map<String, Supplier<Viewport.Overlay>> layers, Camera camera) {
    this(layers, camera, null, 0);
  }

  /// Reuses the same slice projection as the host without starting an engine or renderer.
  public static OverlayCapture top(Map<String, Supplier<Viewport.Overlay>> layers, int at) {
    var transform = new AffineTransform();
    return new OverlayCapture(layers, null, transform, at);
  }

  private OverlayCapture(
      Map<String, Supplier<Viewport.Overlay>> layers, Camera camera, AffineTransform top, int at) {
    this.camera = camera;
    this.top = top;
    this.at = at;
    this.layer =
        new ExtensionOverlayLayer(
            this::repaint,
            problem -> {
              throw new AssertionError(problem);
            });
    setBackground(StudioTheme.color("surface-canvas"));
    layers.forEach((id, snapshot) -> layer.register(id, snapshot.get()));
  }

  public boolean hasLegend() {
    return layer.hasKeys();
  }

  /// Paints separated runs with the actual host chart, including its series legend.
  public static JComponent profile(List<ProfileSource.Line> lines) {
    var chart = new ProfileView();
    // The runs alone, as the host reads a source with no bands, markers or selected element.
    chart.show(
        List.of(
            new ProfileData(
                ProfileView.Series.group(lines),
                List.of(),
                List.of(),
                false,
                Optional.empty(),
                OptionalDouble.empty(),
                () -> true,
                _ -> {})));
    if (!"Intact ground, Target".equals(chart.getAccessibleContext().getAccessibleDescription()))
      throw new AssertionError("Profile runs must share one legend entry per terrain series");
    return chart;
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    var g = (Graphics2D) graphics;
    var bounds = getVisibleRect();
    if (top == null) {
      layer.paint(g, camera, false, getWidth(), getHeight(), bounds);
    } else {
      double block = getWidth() / 12.0;
      top.setTransform(block, 0, 0, block, -block, -block * 2);
      layer.paintSlice(g, top, Mode.PLAN, at, bounds);
    }
    layer.paintChrome(
        g,
        bounds,
        new Rectangle(),
        List.of(),
        new Rectangle(),
        new Dimension(getWidth(), getHeight()),
        List.of(),
        false,
        true,
        _ -> {});
  }
}
