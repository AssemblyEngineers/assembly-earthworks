package earthworks.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.Point;

/// Builds immutable drawing layers once per change; repainting never re-reads a design or solution.
final class EarthworkOverlay {
  static final int MAX_PRIMITIVES = 4096;
  private static final int BOX_EDGES = 12;
  private static final int X = 1, Y = 2, Z = 4, CORNERS = 8;
  static final String CUT_LABEL = "Cut";
  static final String FILL_LABEL = "Fill";

  /// One source of presentation truth for cut and fill, counts and Profile.
  enum Terrain {
    CURRENT("", "earth-cut", "earth-fill"),
    LAST_SOLVE("Last solve, before your changes", "earth-cut-muted", "earth-fill-muted"),
    PROPOSED("Proposed", "earth-cut", "earth-fill");

    final String caption;
    final String cut;
    final String fill;
    final List<Viewport.LegendEntry> legend;

    Terrain(String caption, String cut, String fill) {
      this.caption = caption;
      this.cut = cut;
      this.fill = fill;
      legend =
          List.of(
              new Viewport.LegendEntry(CUT_LABEL, cut), new Viewport.LegendEntry(FILL_LABEL, fill));
    }
  }

  private EarthworkOverlay() {}

  /// Each continuous band of cut or fill has one prism. Openings leave a gap between fill bands.
  static Optional<Viewport.Overlay> displacement(FrozenSurface surface, Terrain terrain) {
    var primitives = new ArrayList<Viewport.Primitive>();
    for (var column : surface.columns()) {
      FrozenSurface.checkActive();
      for (var band : column.displacement()) {
        if (primitives.size() == MAX_PRIMITIVES) return Optional.empty();
        var min = new Point(column.x(), band.from(), column.z());
        var max = new Point((double) column.x() + 1, band.to(), (double) column.z() + 1);
        primitives.add(
            new Viewport.ShadedColumn(min, max, column.cutting() ? terrain.cut : terrain.fill));
      }
    }
    return Optional.of(new Viewport.Overlay(primitives, terrain.legend, terrain.caption));
  }

  /// Twelve outside edges keep limits visible without covering terrain or the cut and fill shading.
  static Optional<Viewport.Overlay> boxes(List<SurveyBox> boxes, String token) {
    if (boxes.size() > MAX_PRIMITIVES / BOX_EDGES) return Optional.empty();
    var primitives = new ArrayList<Viewport.Primitive>(boxes.size() * BOX_EDGES);
    for (SurveyBox box : boxes) {
      if (!box.drawable()) return Optional.empty();
      var corners = new Point[CORNERS];
      for (int corner = 0; corner < corners.length; corner++) {
        double x = (corner & X) == 0 ? box.minimum().x() : (double) box.maximum().x() + 1;
        double y = (corner & Y) == 0 ? box.minimum().y() : (double) box.maximum().y() + 1;
        double z = (corner & Z) == 0 ? box.minimum().z() : (double) box.maximum().z() + 1;
        corners[corner] = new Point(x, y, z);
      }
      for (int corner = 0; corner < corners.length; corner++) {
        // A clear axis bit starts the unique edge in that direction.
        for (int axis = X; axis <= Z; axis <<= 1) {
          if ((corner & axis) == 0)
            primitives.add(
                new Viewport.Line(
                    corners[corner], corners[corner | axis], token, "stroke-selection"));
        }
      }
    }
    return Optional.of(new Viewport.Overlay(primitives));
  }
}
