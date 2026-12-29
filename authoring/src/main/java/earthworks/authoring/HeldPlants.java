package earthworks.authoring;

import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.Objects;
import java.util.function.Function;
import org.assemblyengine.extension.api.space.BlockState;

/// Whether the game could not keep the part of a plant that a restoration would put back, because a
/// structure holds another cell of it and so that cell will not hold its part.
///
/// Either half of a two-block plant needs the other. A part of a column plant needs the cells of
/// its column on the side that it grows from or towards, and stands without the rest.
final class HeldPlants {
  private final HistoryRules rules;
  private final Function<Cell, BlockState> originals;

  /// `originals` gives what a cell held before this element first wrote there.
  HeldPlants(HistoryRules rules, Function<Cell, BlockState> originals) {
    this.rules = rules;
    this.originals = originals;
  }

  /// Whether putting `original` back at this cell would leave a part that cannot stand.
  boolean cutsOff(Cell cell, BlockState original) {
    var other = GroundHistory.otherHalf(cell, original);
    if (other.isPresent()) {
      return held(other.get().y(), cell);
    }

    String id = shortId(original.block());
    return VanillaTraits.NEEDS_COLUMN_BELOW.contains(id) && heldAlongColumn(cell, id, -1)
        || VanillaTraits.NEEDS_COLUMN_ABOVE.contains(id) && heldAlongColumn(cell, id, 1);
  }

  /// Whether the column runs unbroken from the cell, upwards for a `step` of one and downwards for
  /// one of minus one, to a cell that a structure holds. The claims are asked first, so a column
  /// with no held cell on that side reads no more of the ground.
  private boolean heldAlongColumn(Cell cell, String id, int step) {
    int held = cell.y() + step;
    while (held >= rules.minY() && held <= rules.maxY() && !held(held, cell)) {
      held += step;
    }
    if (held < rules.minY() || held > rules.maxY()) {
      return false;
    }

    String plant = Objects.requireNonNull(VanillaTraits.COLUMN_PLANTS.get(id));
    for (int y = cell.y() + step; y != held + step; y += step) {
      var there = originals.apply(new Cell(cell.x(), cell.z(), y));
      if (!plant.equals(VanillaTraits.COLUMN_PLANTS.get(shortId(there.block())))) {
        return false;
      }
    }
    return true;
  }

  private boolean held(int y, Cell column) {
    var claim = rules.claim(column.x(), y, column.z());
    return claim.isPresent() && claim.get().holding() == Formation.Holding.HELD;
  }
}
