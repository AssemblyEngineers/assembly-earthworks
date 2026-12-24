package earthworks.authoring;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/// The flowing water that a spill feeds. A cell that flows is fed by water in the cell above it, or
/// by water beside it that stands higher in its cell, where a source and falling water fill a whole
/// one. A source is fed by nothing, so a path ends at one that is in no spill.
final class RunningWater {
  /// What a cell without water reads as.
  static final int DRY = -1;

  /// The level of a source. A level from 1 to 7 flows and stands lower the higher it is, and from 8
  /// up it falls.
  static final int SOURCE = 0;

  private static final int FULL = 8;

  private RunningWater() {}

  /// The cells of `asked` whose water a path of feeding cells leads back from to a spill. Each cell
  /// on the way is read once however many are asked about, and the order of the cells has no part
  /// in the answer.
  ///
  /// @param asked cells that flow
  /// @param level the water level of a cell, or [#DRY]
  static Set<Cell> fromSpills(Set<Cell> asked, Predicate<Cell> isSpill, ToIntFunction<Cell> level) {
    var levels = new HashMap<Cell, Integer>();
    ToIntFunction<Cell> water = cell -> levels.computeIfAbsent(cell, level::applyAsInt);

    // Up from the asked cells through every cell that feeds one, as far as the spills.
    var found = new HashSet<>(asked);
    var pending = new ArrayDeque<>(asked);
    var spills = new ArrayDeque<Cell>();
    while (!pending.isEmpty()) {
      var cell = pending.removeFirst();
      if (isSpill.test(cell)) {
        spills.add(cell);
        continue;
      }
      for (var other : around(cell, 1)) {
        if (feeds(other, cell, water) && found.add(other)) {
          pending.add(other);
        }
      }
    }

    // Back down the same ways from the spills.
    var reached = new HashSet<>(spills);
    while (!spills.isEmpty()) {
      var feeder = spills.removeFirst();
      for (var cell : around(feeder, -1)) {
        if (found.contains(cell) && feeds(feeder, cell, water) && reached.add(cell)) {
          spills.add(cell);
        }
      }
    }
    reached.retainAll(asked);
    return reached;
  }

  /// The four cells beside a cell, and the one above or below it.
  private static List<Cell> around(Cell cell, int rise) {
    var cells = new ArrayList<Cell>();
    cells.add(new Cell(cell.x(), cell.z(), cell.y() + rise));
    for (int i = 0; i < Ground.DX.length; i++) {
      cells.add(new Cell(cell.x() + Ground.DX[i], cell.z() + Ground.DZ[i], cell.y()));
    }
    return cells;
  }

  /// Whether the water in `feeder`, which is above `cell` or beside it, feeds it.
  private static boolean feeds(Cell feeder, Cell cell, ToIntFunction<Cell> water) {
    int own = water.applyAsInt(cell);
    if (own == SOURCE) {
      return false;
    }
    return feeder.y() > cell.y()
        ? water.applyAsInt(feeder) != DRY
        : amount(water.applyAsInt(feeder)) > amount(own);
  }

  /// How much of its cell the water fills, in eighths.
  private static int amount(int level) {
    if (level == DRY) {
      return 0;
    }
    return level == SOURCE || level >= FULL ? FULL : FULL - level;
  }
}
