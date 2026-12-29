package earthworks.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Indexes the first covering Area at each elevation of one surveyed column.
sealed interface AreaCoverage {
  /// Returns the zero-based declaration row at Y, or -1 outside all its intervals.
  int rowAt(int y);

  /// A single declaration needs only its inclusive endpoints and can be shared across columns.
  record Interval(int minY, int maxY, int row) implements AreaCoverage {
    @Override
    public int rowAt(int y) {
      return y >= minY && y <= maxY ? row : -1;
    }
  }

  /// Collects memberships in declaration order during footprint expansion.
  final class Memberships {
    private @Nullable Interval first;
    private @Nullable List<Interval> shared;

    /// Allocates a list only when a second declaration reaches the column.
    void add(Interval interval) {
      if (first == null) {
        first = interval;
        return;
      }
      if (shared == null) {
        shared = new ArrayList<>();
        shared.add(first);
      }
      shared.add(interval);
    }

    /// The first declaration over the footprint owns column-level diagnostics at any Y.
    int firstRow() {
      return Objects.requireNonNull(first).row();
    }

    /// Freezes the winning intervals without retaining mutable membership state.
    AreaCoverage index() {
      return shared == null ? Objects.requireNonNull(first) : Spans.index(shared);
    }
  }

  /// Within a span the earliest covering declaration is constant. Spans are disjoint and sorted by
  /// Y. Even with deeply stacked declarations, each boundary can contribute at most one span.
  final class Spans implements AreaCoverage {
    /// A long endpoint can represent the first uncovered Y above Integer.MAX_VALUE.
    private record Boundary(long y, int row, boolean starts) {}

    private final Interval[] intervals;

    private Spans(Interval[] intervals) {
      this.intervals = intervals;
    }

    /// Visits inclusive starts and exclusive ends, keeping the lowest active declaration row.
    private static Spans index(List<Interval> declarations) {
      var boundaries = new ArrayList<Boundary>();
      for (var declaration : declarations) {
        boundaries.add(new Boundary(declaration.minY(), declaration.row(), true));
        boundaries.add(new Boundary((long) declaration.maxY() + 1, declaration.row(), false));
      }
      boundaries.sort(Comparator.comparingLong(Boundary::y));

      var spans = new ArrayList<Interval>();
      var active = new TreeSet<Integer>();
      long previousY = boundaries.getFirst().y();
      for (var boundary : boundaries) {
        // At a shared endpoint, apply every start and end before opening the next span.
        if (previousY < boundary.y() && !active.isEmpty()) {
          spans.add(new Interval((int) previousY, (int) (boundary.y() - 1), active.first()));
        }
        if (boundary.starts()) {
          active.add(boundary.row());
        } else {
          active.remove(boundary.row());
        }
        previousY = boundary.y();
      }
      return new Spans(spans.toArray(Interval[]::new));
    }

    @Override
    public int rowAt(int y) {
      int low = 0;
      int high = intervals.length - 1;
      while (low <= high) {
        int middle = (low + high) >>> 1;
        var interval = intervals[middle];
        if (y < interval.minY()) {
          high = middle - 1;
        } else if (y > interval.maxY()) {
          low = middle + 1;
        } else {
          return interval.row();
        }
      }
      return -1;
    }
  }
}
