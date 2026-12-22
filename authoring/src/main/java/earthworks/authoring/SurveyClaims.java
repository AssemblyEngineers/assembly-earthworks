package earthworks.authoring;

import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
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
/// them on its columns. A claim in any other column, or outside the site's height, has no effect.
final class SurveyClaims {
  private final List<FitReader.Saved> fits;
  private final NavigableMap<Long, ClaimColumn> columns = new TreeMap<>();

  SurveyClaims(List<FitReader.Saved> fits) {
    this.fits = List.copyOf(fits);
  }

  /// Merges the claims of all fits over the surveyed columns.
  ///
  /// @throws Refusal at the later `fits` row if two formations name different originals for a cell
  void place(Set<Long> surveyed, int minY, int maxY, Name earthwork) {
    for (var fit : fits) {
      for (var claim : fit.claims()) {
        long column = key(claim.x(), claim.z());
        int fromY = Math.max(claim.fromY(), minY);
        int toY = Math.min(claim.toY(), maxY);
        if (!surveyed.contains(column) || fromY > toY) {
          continue;
        }
        var conflict =
            columns
                .computeIfAbsent(column, _ -> new ClaimColumn())
                .add(fromY, toY, claim.original(), claim.holding());
        if (conflict.isPresent()) {
          throw new Refusal(
                  "Two formations in Landforms to fit claim this block with different originals: "
                      + conflict.get().original().block()
                      + " and "
                      + claim.original().block()
                      + ". Details: conflicting claims.",
                  cell(claim.x(), conflict.get().y(), claim.z()))
              .at(new StopSubject(earthwork, name("fits"), fit.fit().row()));
        }
      }
    }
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

  /// The captured world with each claimed cell showing the block it had before the structure.
  WorldView over(WorldView captured) {
    return (x, y, z) -> {
      var claim = at(x, y, z);
      return claim.isPresent() ? claim.get().original().block() : captured.block(x, y, z);
    };
  }

  /// The cells whose structure blocks still await replacement, ordered by X, Z and Y.
  List<Position> givingBack() {
    var cells = new ArrayList<Position>();
    for (var entry : columns.entrySet()) {
      long column = entry.getKey();
      int x = (int) (column >> 32);
      int z = (int) column ^ Integer.MIN_VALUE;
      for (var run : entry.getValue().claims(x, z)) {
        if (run.holding() != Formation.Holding.GIVING_BACK) {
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
