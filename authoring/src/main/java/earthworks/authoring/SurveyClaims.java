package earthworks.authoring;

import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Position;

/// The cells that the fitted formations claim, as this earthwork's survey sees them.
///
/// The formations are read before the survey, and their claims take effect once the survey places
/// them: at every height of a surveyed column, and in any other column only at the cells that the
/// saved ground writes. A claim on any other cell, or outside the site's height, has no effect.
final class SurveyClaims {
  private final List<FitReader.Saved> fits;
  private final Map<Long, NavigableSet<Integer>> written;
  private final NavigableMap<Long, ClaimColumn> columns = new TreeMap<>();
  // The Landforms to fit rows, counted from zero, of the formations with a claim that took effect.
  private final Set<Integer> effectiveFits = new HashSet<>();

  /// The claims of `fits`, which also take effect on the `written` cells of the saved ground, given
  /// as the written heights of each column.
  SurveyClaims(List<FitReader.Saved> fits, Map<Long, NavigableSet<Integer>> written) {
    this.fits = List.copyOf(fits);
    this.written = Map.copyOf(written);
  }

  /// Merges the claims of all fits over the surveyed columns and the written cells. An original
  /// that leaves properties out takes the registry's defaults, so that it names the same state as a
  /// captured block.
  ///
  /// @throws Refusal at the later `fits` row if two formations name different originals for a cell,
  ///   or at the claim's row if an original has a property that its block lacks
  void place(Set<Long> surveyed, int minY, int maxY, Name earthwork, DefaultBlockStates defaults) {
    for (var fit : fits) {
      var subject = new StopSubject(earthwork, name("fits"), fit.fit().row());
      for (var claim : fit.claims()) {
        int fromY = Math.max(claim.fromY(), minY);
        int toY = Math.min(claim.toY(), maxY);
        long column = key(claim.x(), claim.z());
        if (fromY > toY) {
          continue;
        }
        try {
          boolean isEffective = true;
          if (surveyed.contains(column)) {
            add(claim, fromY, toY, defaults);
          } else {
            isEffective = addAtWrittenCells(claim, fromY, toY, defaults);
          }
          if (isEffective) {
            effectiveFits.add(fit.fit().row());
          }
        } catch (Refusal refused) {
          throw refused.at(subject);
        }
      }
    }
  }

  /// No Area surveys this column, so only the cells that the saved ground writes take the claim.
  /// Claims that disagree elsewhere in it concern no write of this earthwork. Returns whether the
  /// claim covers a written cell.
  private boolean addAtWrittenCells(
      Formation.Claim claim, int fromY, int toY, DefaultBlockStates defaults) {
    var heights = written.getOrDefault(key(claim.x(), claim.z()), Collections.emptyNavigableSet());
    var covered = heights.subSet(fromY, true, toY, true);
    for (int y : covered) {
      add(claim, y, y, defaults);
    }
    return !covered.isEmpty();
  }

  private void add(Formation.Claim claim, int fromY, int toY, DefaultBlockStates defaults) {
    var at = new Cell(claim.x(), claim.z(), fromY);
    var original = defaults.completeClaimed(claim.original(), at);
    var conflict =
        columns
            .computeIfAbsent(key(claim.x(), claim.z()), _ -> new ClaimColumn())
            .addFitted(fromY, toY, original, claim.holding(), claim.sealing());
    if (conflict.isPresent()) {
      throw new Refusal(
          "Two formations in Landforms to fit claim this block with different originals: "
              + SolveHistory.describe(conflict.get().original())
              + " and "
              + SolveHistory.describe(original)
              + ". Details: conflicting claims.",
          cell(claim.x(), conflict.get().y(), claim.z()));
    }
  }

  /// Whether the formation at `row` in Landforms to fit, counted from zero, has a claim that took
  /// effect when the claims were placed.
  boolean takesEffect(int row) {
    return effectiveFits.contains(row);
  }

  Optional<ClaimColumn.Span> at(int x, int y, int z) {
    var column = columns.get(key(x, z));
    return column == null ? Optional.empty() : column.at(y);
  }

  /// Whether a structure writes this cell, so that its block wins it in the plan.
  boolean holds(int x, int y, int z) {
    var claim = at(x, y, z);
    return claim.isPresent() && claim.get().holding() == Formation.Holding.HELD;
  }

  /// Whether a structure fills this cell with a block that holds water back.
  boolean seals(int x, int y, int z) {
    var claim = at(x, y, z);
    return claim.isPresent() && claim.get().sealing();
  }

  /// The captured world with each claimed cell showing the block that it counts as.
  WorldView over(WorldView captured) {
    return (x, y, z) -> {
      var claim = at(x, y, z);
      return claim.isPresent() ? claim.get().countsAs().block() : captured.block(x, y, z);
    };
  }

  /// The cells whose structure blocks still await replacement, given back or owed, ordered by X, Z
  /// and Y.
  List<Position> givingBack() {
    var cells = new ArrayList<Position>();
    for (var entry : columns.entrySet()) {
      long column = entry.getKey();
      int x = (int) (column >> 32);
      int z = (int) column ^ Integer.MIN_VALUE;
      for (var run : entry.getValue().claims(x, z)) {
        if (run.holding() == Formation.Holding.HELD) {
          continue;
        }
        for (long y = run.fromY(); y <= run.toY(); y++) {
          cells.add(new Position(x, y, z));
        }
      }
    }
    return cells;
  }
}
