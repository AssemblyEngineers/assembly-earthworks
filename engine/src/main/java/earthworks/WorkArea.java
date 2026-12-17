package earthworks;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Checks each proposed vertical interval against the work union, with keep boxes taking precedence
/// even when a work box covers the same cells.
final class WorkArea {
  private final Box[] allowed;
  private final Box[] keeps;

  WorkArea(Element element) {
    allowed = boxes(element, Engine.AREAS);
    keeps = element.has(Engine.KEEP) ? boxes(element, Engine.KEEP) : new Box[0];
  }

  /// Declaration order is retained; no sorting of the work or keep volumes is necessary.
  private static Box[] boxes(Element element, Name member) {
    var boxes = new Box[element.count(member)];
    for (int i = 0; i < boxes.length; i++) {
      boxes[i] = element.record(member, i).box(Engine.BOX_FIELD);
    }
    return boxes;
  }

  static boolean coversColumn(Box box, long x, long z) {
    return x >= box.min().x() && x <= box.max().x() && z >= box.min().z() && z <= box.max().z();
  }

  /// A column is kept when a Keep area contains its intact top. A grade profile does not link two
  /// kept columns, and a terrace override does not apply to an edge that touches one.
  boolean keepsIntactTop(int x, int z, int intactY) {
    for (Box keep : keeps) {
      if (coversColumn(keep, x, z) && keep.min().y() <= intactY && intactY <= keep.max().y()) {
        return true;
      }
    }
    return false;
  }

  /// Keeps take precedence even where another work box covers the same cells.
  Box checkedBox(int x, int z, int low, int high) throws LoweringRefusal {
    for (int i = 0; i < keeps.length; i++) {
      Box keep = keeps[i];
      if (coversColumn(keep, x, z) && low <= keep.max().y() && high >= keep.min().y()) {
        throw new LoweringRefusal(
            "Saved solution would change blocks in the Box for Keep area "
                + (i + 1)
                + ", from "
                + coordinates(keep.min())
                + " to "
                + coordinates(keep.max())
                + " (inclusive). Proposed edit: "
                + columnInterval(x, z, low, high)
                + ".");
      }
    }

    // Advance past the highest work box covering the next required cell. This accepts touching
    // boxes without sorting while still detecting even a single uncovered cell.
    long nextY = low;
    while (nextY <= high) {
      long coveredThrough = nextY - 1;
      for (Box box : allowed) {
        if (coversColumn(box, x, z) && box.min().y() <= nextY) {
          coveredThrough = StrictMath.max(coveredThrough, box.max().y());
        }
      }
      if (coveredThrough < nextY) {
        throw new LoweringRefusal(
            "Saved solution would change blocks outside Areas: "
                + columnInterval(x, z, low, high)
                + ". The first uncovered block is at y="
                + nextY
                + ".");
      }
      if (coveredThrough >= high) break;
      nextY = coveredThrough + 1;
    }
    return new Box(new Position(x, low, z), new Position(x, high, z));
  }

  private static String coordinates(Position point) {
    return "[" + point.x() + ", " + point.y() + ", " + point.z() + "]";
  }

  private static String columnInterval(int x, int z, int low, int high) {
    return "x=" + x + ", z=" + z + ", y=" + low + ".." + high + " (inclusive)";
  }
}
