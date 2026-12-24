package earthworks.authoring;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    // The cells that each cell feeds, among those on a way up from the asked ones.
    var fed = new HashMap<Cell, List<Cell>>();
    var spills = new ArrayDeque<Cell>();
    var found = new HashSet<>(asked);
    var pending = new ArrayDeque<>(asked);
    while (!pending.isEmpty()) {
      var cell = pending.removeFirst();
      if (isSpill.test(cell)) {
        spills.add(cell);
        continue;
      }
      for (var feeder : feeders(cell, levels, level)) {
        fed.computeIfAbsent(feeder, _ -> new ArrayList<>()).add(cell);
        if (found.add(feeder)) {
          pending.add(feeder);
        }
      }
    }
    return downstream(spills, fed, asked);
  }

  /// The asked cells among those that the spills feed, directly or through other cells.
  private static Set<Cell> downstream(
      ArrayDeque<Cell> spills, Map<Cell, List<Cell>> fed, Set<Cell> asked) {
    var reached = new HashSet<>(spills);
    while (!spills.isEmpty()) {
      for (var cell : fed.getOrDefault(spills.removeFirst(), List.of())) {
        if (reached.add(cell)) {
          spills.add(cell);
        }
      }
    }
    reached.retainAll(asked);
    return reached;
  }

  private static List<Cell> feeders(
      Cell cell, Map<Cell, Integer> levels, ToIntFunction<Cell> level) {
    int own = levels.computeIfAbsent(cell, level::applyAsInt);
    var feeders = new ArrayList<Cell>();
    if (own == SOURCE) {
      return feeders;
    }
    var above = new Cell(cell.x(), cell.z(), cell.y() + 1);
    if (levels.computeIfAbsent(above, level::applyAsInt) != DRY) {
      feeders.add(above);
    }
    for (int i = 0; i < Ground.DX.length; i++) {
      var side = new Cell(cell.x() + Ground.DX[i], cell.z() + Ground.DZ[i], cell.y());
      if (amount(levels.computeIfAbsent(side, level::applyAsInt)) > amount(own)) {
        feeders.add(side);
      }
    }
    return feeders;
  }

  /// How much of its cell the water fills, in eighths.
  private static int amount(int level) {
    if (level == DRY) {
      return 0;
    }
    return level == SOURCE || level >= FULL ? FULL : FULL - level;
  }
}
