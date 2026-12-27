package earthworks.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;

/// The fitted rows that count as not given.
///
/// Two structures can state different heights for one column, as where a wall's footing runs under
/// the edge of a road: the road asks for the ground under its deck, and the wall, which only passes
/// below, for the ground that it found. Where one of the two holds blocks in the column only below
/// the height that the other states, and the other holds some at or above the first one's height or
/// none at all, the other's height counts. The buried blocks stay covered that way.
///
/// A row that asks for clear blocks above it never gives way, and nothing does where either
/// structure has an opening, a sealing cell or a spill in the column. A column where that does not
/// leave one height stops the solve, naming two structures that disagree there.
final class RowsGivingWay {
  /// One row's place: the `fits` row of its structure, counted from zero, and its column.
  private record Place(int fit, long column) {}

  /// The stop at a column whose rows disagree.
  ///
  /// @param fit the `fits` row, counted from zero, of the structure with the higher row, which owns
  ///   the stop
  /// @param height the higher of the two heights
  record Clash(String reason, int fit, int height) {}

  /// What one structure says of one column that it has a row in.
  ///
  /// @param rowNumber the row's place in that structure's formation, counted from one
  /// @param highestHeld the highest block that the structure holds there, if it holds any
  /// @param marked whether it has an opening, a sealing cell or a spill there
  private record Stated(
      Name name,
      int fit,
      int rowNumber,
      Formation.Row row,
      OptionalInt highestHeld,
      boolean marked) {
    /// Whether all that the structure holds here stays covered by ground at `height`.
    boolean canGiveWay(int height) {
      return row.clearAbove() == 0 && highestHeld.isPresent() && highestHeld.getAsInt() < height;
    }
  }

  private static final Comparator<Stated> HIGHEST_FIRST =
      Comparator.<Stated>comparingInt(one -> one.row().topY())
          .reversed()
          .thenComparing(one -> one.name().text());

  private final Set<Place> given = new HashSet<>();
  private final Map<Long, Clash> clashes = new HashMap<>();

  private RowsGivingWay() {}

  /// Judges every column that the formations of an earthwork's fits state a height for. A fit
  /// without a usable formation has no rows to judge.
  static RowsGivingWay among(List<FitReader.Saved> fits) {
    var columns = new TreeMap<Long, List<Stated>>();
    for (var saved : fits) {
      saved.formation().ifPresent(decoded -> state(columns, saved.fit(), decoded));
    }
    var rows = new RowsGivingWay();
    rows.judge(columns);
    return rows;
  }

  private static void state(
      NavigableMap<Long, List<Stated>> columns, FitReader fit, Formation.Decoded formation) {
    var highestHeld = new HashMap<Long, Integer>();
    var marked = new HashSet<Long>();
    for (var claim : formation.claims()) {
      long column = Ground.key(claim.x(), claim.z());
      if (claim.holding() == Formation.Holding.HELD) {
        highestHeld.merge(column, claim.toY(), Math::max);
      }
      if (claim.sealing() || claim.spill()) {
        marked.add(column);
      }
    }
    for (var opening : formation.openings()) {
      marked.add(Ground.key(opening.x(), opening.z()));
    }

    int rowNumber = 0;
    for (var row : formation.rows()) {
      rowNumber++;
      long column = Ground.key(row.x(), row.z());
      var held = highestHeld.get(column);
      var highest = held == null ? OptionalInt.empty() : OptionalInt.of(held);
      columns
          .computeIfAbsent(column, _ -> new ArrayList<>())
          .add(
              new Stated(
                  fit.element().name(),
                  fit.row(),
                  rowNumber,
                  row,
                  highest,
                  marked.contains(column)));
    }
  }

  private void judge(NavigableMap<Long, List<Stated>> columns) {
    for (var column : columns.entrySet()) {
      var stated = column.getValue();
      if (!isSettled(stated)) {
        clashes.put(column.getKey(), clash(stated));
        continue;
      }
      for (var one : stated) {
        boolean givesWay =
            stated.stream()
                .anyMatch(other ->
                    other.row().topY() != one.row().topY() && one.canGiveWay(other.row().topY()));
        if (givesWay) {
          given.add(new Place(one.fit(), column.getKey()));
        }
      }
    }
  }

  /// Whether exactly one of each two rows that disagree can give way. Where both or neither of some
  /// two can, the column keeps all its rows and the solve stops at it.
  private static boolean isSettled(List<Stated> stated) {
    for (var one : stated) {
      for (var other : stated) {
        boolean disagree = one.row().topY() != other.row().topY();
        if (disagree
            && (one.marked()
                || other.marked()
                || one.canGiveWay(other.row().topY()) == other.canGiveWay(one.row().topY()))) {
          return false;
        }
      }
    }
    return true;
  }

  /// Names the highest and the lowest of a column's rows, whatever the order of Landforms to fit.
  private static Clash clash(List<Stated> stated) {
    var sorted = stated.stream().sorted(HIGHEST_FIRST).toList();
    var higher = sorted.getFirst();
    var lower = sorted.getLast();
    String reason =
        "The fitted height Y "
            + higher.row().topY()
            + " of "
            + higher.name().text()
            + " conflicts with the fitted height Y "
            + lower.row().topY()
            + " of "
            + lower.name().text()
            + ". See fitted surface row "
            + higher.rowNumber()
            + " of "
            + higher.name().text()
            + " and row "
            + lower.rowNumber()
            + " of "
            + lower.name().text()
            + " under Landforms to fit.";
    return new Clash(reason, higher.fit(), higher.row().topY());
  }

  /// The stop for a column where two rows that did not give way state different heights.
  Clash clashAt(int x, int z) {
    return clashes.get(Ground.key(x, z));
  }

  /// Whether the row of the fit at `fit` in Landforms to fit, counted from zero, gives way at this
  /// column.
  boolean contains(int fit, int x, int z) {
    return given.contains(new Place(fit, Ground.key(x, z)));
  }
}
