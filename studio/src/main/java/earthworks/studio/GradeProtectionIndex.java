package earthworks.studio;

import static earthworks.studio.GradeSurvey.checkpoint;
import static earthworks.studio.GradeSurvey.covers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.api.Jobs;
import org.jspecify.annotations.Nullable;

/// Indexes inclusive protection boxes for vertical queries at surveyed columns. The tree stores
/// boxes and their enclosing bounds, so neither a wide footprint nor a deep box adds cells.
final class GradeProtectionIndex {
  private final @Nullable Node root;

  GradeProtectionIndex(List<Jobs.Box> protections, int minY, int maxY) throws InterruptedException {
    var boxes = new ArrayList<SurveyBox>();
    int scanned = 0;
    for (var protection : protections) {
      checkpoint(scanned++);
      var box = clip(protection, minY, maxY);
      if (box != null) boxes.add(box);
    }
    root = boxes.isEmpty() ? null : build(boxes);
  }

  boolean isEmpty() {
    return root == null;
  }

  /// Returns the first protected cell in the interval, or an open upper bound.
  long first(int x, int z, long low, long high) {
    return root == null ? Long.MAX_VALUE : root.first(x, z, low, high);
  }

  /// Returns the last protected cell in the interval, or an open lower bound.
  long last(int x, int z, long low, long high) {
    return root == null ? Long.MIN_VALUE : root.last(x, z, low, high);
  }

  /// Clip before choosing an axis so spans and sums of endpoints fit in a long.
  private static @Nullable SurveyBox clip(Jobs.Box box, int minY, int maxY) {
    var min =
        new SurveyBox.Cell(
            Math.max(Integer.MIN_VALUE, box.min().x()),
            Math.max(minY, box.min().y()),
            Math.max(Integer.MIN_VALUE, box.min().z()));
    var max =
        new SurveyBox.Cell(
            Math.min(Integer.MAX_VALUE, box.max().x()),
            Math.min(maxY, box.max().y()),
            Math.min(Integer.MAX_VALUE, box.max().z()));
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) return null;
    return new SurveyBox(min, max);
  }

  /// Median splits keep query depth bounded even when many boxes share the same center.
  private static Node build(List<SurveyBox> boxes) throws InterruptedException {
    checkpoint(0);
    if (boxes.size() == 1) return new Node(boxes.getFirst(), null, null);
    var x = new Extent();
    var y = new Extent();
    var z = new Extent();
    for (int i = 0; i < boxes.size(); i++) {
      checkpoint(i);
      var box = boxes.get(i);
      x.include(box.minimum().x(), box.maximum().x());
      y.include(box.minimum().y(), box.maximum().y());
      z.include(box.minimum().z(), box.maximum().z());
    }
    var bounds =
        new SurveyBox(
            new SurveyBox.Cell(x.minimum, y.minimum, z.minimum),
            new SurveyBox.Cell(x.maximum, y.maximum, z.maximum));
    boxes.sort(splitOrder(x.spread(), y.spread(), z.spread()));
    int middle = boxes.size() / 2;
    return new Node(
        bounds, build(boxes.subList(0, middle)), build(boxes.subList(middle, boxes.size())));
  }

  /// Tracks both the envelope and the spread of centers, in doubled cell coordinates.
  private static final class Extent {
    private long minimum = Long.MAX_VALUE;
    private long maximum = Long.MIN_VALUE;
    private long firstCenter = Long.MAX_VALUE;
    private long lastCenter = Long.MIN_VALUE;

    void include(long low, long high) {
      long center = low + high;
      minimum = Math.min(minimum, low);
      maximum = Math.max(maximum, high);
      firstCenter = Math.min(firstCenter, center);
      lastCenter = Math.max(lastCenter, center);
    }

    long spread() {
      return lastCenter - firstCenter;
    }
  }

  /// Center spread lets long boxes split along the axes on which their positions differ.
  private static Comparator<SurveyBox> splitOrder(long width, long height, long depth) {
    if (width >= depth && width >= height)
      return Comparator.comparingLong(box -> box.minimum().x() + box.maximum().x());
    if (depth >= height)
      return Comparator.comparingLong(box -> box.minimum().z() + box.maximum().z());
    return Comparator.comparingLong(box -> box.minimum().y() + box.maximum().y());
  }

  /// Visit the better envelope first, then prune the other branch using any exact cell found.
  private record Node(SurveyBox bounds, @Nullable Node left, @Nullable Node right) {
    long first(int x, int z, long low, long high) {
      if (!intersects(x, z, low, high)) return Long.MAX_VALUE;
      if (left == null || right == null) return Math.max(low, bounds.minimum().y());
      var earlier = left.bounds.minimum().y() <= right.bounds.minimum().y() ? left : right;
      var later = earlier == left ? right : left;
      long found = earlier.first(x, z, low, high);
      return Math.min(found, later.first(x, z, low, Math.min(high, found - 1)));
    }

    long last(int x, int z, long low, long high) {
      if (!intersects(x, z, low, high)) return Long.MIN_VALUE;
      if (left == null || right == null) return Math.min(high, bounds.maximum().y());
      var later = left.bounds.maximum().y() >= right.bounds.maximum().y() ? left : right;
      var earlier = later == left ? right : left;
      long found = later.last(x, z, low, high);
      return Math.max(found, earlier.last(x, z, Math.max(low, found + 1), high));
    }

    private boolean intersects(int x, int z, long low, long high) {
      return low <= high
          && low <= bounds.maximum().y()
          && high >= bounds.minimum().y()
          && covers(bounds, x, z);
    }
  }
}
