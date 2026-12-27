package earthworks.authoring;

import static earthworks.authoring.Ground.key;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.BlockState;

/// The sources in spills that the game makes again once a solve is applied. Water is a source by
/// itself where two of its horizontal neighbors are sources and a solid block or a source is under
/// it, as in an open gate between two pools on one level. Clearing such a cell lasts only until the
/// next tick.
final class RefilledSpills {
  private RefilledSpills() {}

  /// The cells of `doubtful` that the water around them refills, out of the sources that would be
  /// cleared otherwise. A cell that refills can let its four sides and the cell above it refill, so
  /// only those are looked at again, and the order of the cells has no part in the answer.
  ///
  /// @param isSourceLeft whether a cell outside `doubtful` holds a source after the solve
  /// @param isSolidLeft whether a cell outside `doubtful` holds a solid block after the solve
  static Set<Cell> among(
      Set<Cell> doubtful, Predicate<Cell> isSourceLeft, Predicate<Cell> isSolidLeft) {
    var refilled = new HashSet<Cell>();
    Predicate<Cell> isSource =
        cell -> doubtful.contains(cell) ? refilled.contains(cell) : isSourceLeft.test(cell);
    var pending = new ArrayDeque<>(doubtful);
    while (!pending.isEmpty()) {
      var cell = pending.removeFirst();
      if (refilled.contains(cell) || !isBetweenSources(cell, isSource)) {
        continue;
      }
      var below = new Cell(cell.x(), cell.z(), cell.y() - 1);
      if (isSource.test(below) || !doubtful.contains(below) && isSolidLeft.test(below)) {
        refilled.add(cell);
        for (int i = 0; i < Ground.DX.length; i++) {
          var side = new Cell(cell.x() + Ground.DX[i], cell.z() + Ground.DZ[i], cell.y());
          if (doubtful.contains(side)) {
            pending.add(side);
          }
        }
        var above = new Cell(cell.x(), cell.z(), cell.y() + 1);
        if (doubtful.contains(above)) {
          pending.add(above);
        }
      }
    }
    return refilled;
  }

  private static boolean isBetweenSources(Cell cell, Predicate<Cell> isSource) {
    int sides = 0;
    for (int i = 0; i < Ground.DX.length; i++) {
      var side = new Cell(cell.x() + Ground.DX[i], cell.z() + Ground.DZ[i], cell.y());
      if (isSource.test(side)) {
        sides++;
      }
    }
    return sides >= 2;
  }

  /// Whether the block holds a water source: plain water at level 0, the plants and columns that
  /// only grow in one, and any waterlogged block.
  static boolean holdsSource(BlockState block) {
    return switch (block.block()) {
      case "minecraft:seagrass",
          "minecraft:tall_seagrass",
          "minecraft:kelp",
          "minecraft:kelp_plant",
          "minecraft:bubble_column" ->
          true;
      default ->
          WaterBodies.SOURCE.equals(block) || "true".equals(block.properties().get("waterlogged"));
    };
  }

  /// Whether the game counts the block as solid under water. Air, fluids and the plants that water
  /// washes away are not. A block that none of the tables knows is, since a structure's floor is
  /// often one.
  static boolean solid(String block) {
    return !Ground.air(block)
        && !block.equals(WaterBodies.SOURCE.block())
        && !block.equals("minecraft:lava")
        && !block.equals("minecraft:vine")
        && !Forest.foliage(block);
  }

  /// What a solve writes, by cell.
  static final class Written {
    private final Map<Long, Layered> rows = new HashMap<>();
    private final Map<Cell, BlockState> exact = new HashMap<>();

    /// A placement replaces a removal at its cell, and either one replaces a row there.
    Written(List<Layered> rows, List<Placement> removals, List<Placement> placements) {
      for (var row : rows) {
        this.rows.put(key(row.x(), row.z()), row);
      }
      var air = new BlockState(Ground.AIR, Map.of());
      for (var removal : removals) {
        exact.put(removal.cell(), air);
      }
      for (var placement : placements) {
        exact.put(placement.cell(), placement.material());
      }
    }

    /// The block that the solve leaves at a cell that it writes, or empty at any other.
    Optional<BlockState> at(Cell cell) {
      var written = exact.get(cell);
      if (written != null) {
        return Optional.of(written);
      }
      var row = rows.get(key(cell.x(), cell.z()));
      if (row == null) {
        return Optional.empty();
      }
      for (var run : row.runs()) {
        if (cell.y() >= run.low() && cell.y() <= run.high()) {
          return Optional.of(run.material());
        }
      }
      boolean isCut =
          cell.y() > row.targetY() && cell.y() <= row.intactY() && !row.keepsOpen(cell.y());
      return isCut ? Optional.of(new BlockState(Ground.AIR, Map.of())) : Optional.empty();
    }
  }
}
