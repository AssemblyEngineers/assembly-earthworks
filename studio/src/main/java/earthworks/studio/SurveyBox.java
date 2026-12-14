package earthworks.studio;

import java.util.List;
import org.assemblyengine.studio.api.Workspace;

/// Inclusive cell bounds in a design member or a solver stop.
record SurveyBox(Cell minimum, Cell maximum) {
  SurveyBox {
    if (minimum.x() > maximum.x() || minimum.y() > maximum.y() || minimum.z() > maximum.z()) {
      throw new IllegalArgumentException("The minimum must not exceed the maximum on any axis.");
    }
  }

  static SurveyBox from(DesignFile.Value item) {
    DesignFile.Value box = item.member("box");
    return new SurveyBox(Cell.from(box.member("min")), Cell.from(box.member("max")));
  }

  /// Each outer face must remain distinguishable from the next cell in the viewport's doubles.
  boolean drawable() {
    final long exact = 1L << 53;
    return minimum.x() >= -exact
        && minimum.y() >= -exact
        && minimum.z() >= -exact
        && maximum.x() < exact
        && maximum.y() < exact
        && maximum.z() < exact;
  }

  /// Frames the whole inclusive box, including a stop that names just one cell.
  Workspace.CameraPlace frame() {
    double width = (double) maximum.x() + 1 - minimum.x();
    double height = (double) maximum.y() + 1 - minimum.y();
    double depth = (double) maximum.z() + 1 - minimum.z();
    var target =
        new Workspace.Point(
            minimum.x() + width / 2, minimum.y() + height / 2, minimum.z() + depth / 2);
    double offset = Math.max(4, Math.max(width, Math.max(height, depth)));
    var eye = new Workspace.Point(target.x() + offset, target.y() + offset, target.z() + offset);
    return new Workspace.CameraPlace(eye, target);
  }

  /// Integer XYZ prior to conversion into continuous viewport coordinates.
  record Cell(long x, long y, long z) {
    static Cell from(DesignFile.Value value) {
      List<DesignFile.Value> items = value.items();
      if (items.size() != 3)
        throw new IllegalArgumentException("A position needs three coordinates.");
      return new Cell(
          Long.parseLong(items.get(0).scalar()),
          Long.parseLong(items.get(1).scalar()),
          Long.parseLong(items.get(2).scalar()));
    }

    String design() {
      return "[" + x + ", " + y + ", " + z + "]";
    }
  }
}
