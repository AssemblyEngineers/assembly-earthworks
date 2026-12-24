package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Which flowing cells a path of feeding water leads back from to a spill. The spill is the cell at
/// x 0, y 5, and cells are in the plane of z 0 unless a test says otherwise.
final class RunningWaterTest {
  private static final Cell SPILL = at(0, 5);

  private final Map<Cell, Integer> water = new HashMap<>();
  private final Map<Cell, Integer> reads = new HashMap<>();

  private static Cell at(int x, int y) {
    return new Cell(x, 0, y);
  }

  private void put(Cell cell, int level) {
    water.put(cell, level);
  }

  private Set<Cell> fromSpill(Set<Cell> asked) {
    return RunningWater.fromSpills(
        asked,
        SPILL::equals,
        cell -> {
          reads.merge(cell, 1, Integer::sum);
          return water.getOrDefault(cell, RunningWater.DRY);
        });
  }

  private Set<Cell> flowing() {
    var cells = new LinkedHashSet<Cell>();
    water.forEach((cell, level) -> {
      if (level != RunningWater.SOURCE) {
        cells.add(cell);
      }
    });
    return cells;
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 3})
  void waterThatStandsHigherBesideACellFeedsIt(int spillLevel) {
    put(SPILL, spillLevel);
    put(at(1, 5), 4);
    put(at(2, 5), 5);
    put(at(3, 5), 7);

    assertEquals(
        Set.of(at(1, 5), at(2, 5), at(3, 5)), fromSpill(Set.of(at(1, 5), at(2, 5), at(3, 5))));
  }

  @Test
  void eachSideFeeds() {
    put(SPILL, RunningWater.SOURCE);
    var sides =
        Set.of(new Cell(1, 0, 5), new Cell(-1, 0, 5), new Cell(0, 1, 5), new Cell(0, -1, 5));
    sides.forEach(cell -> put(cell, 1));

    assertEquals(sides, fromSpill(sides));
  }

  /// A cell that is no stronger beside another feeds it nothing, so a ring of one level is fed by
  /// none of its own cells.
  @ParameterizedTest
  @ValueSource(ints = {1, 4, 7})
  void cellsOfOneLevelFeedEachOtherNothing(int level) {
    put(SPILL, level);
    var ring = Set.of(at(1, 5), at(2, 5), new Cell(1, 1, 5), new Cell(2, 1, 5));
    ring.forEach(cell -> put(cell, level));

    assertEquals(Set.of(), fromSpill(ring));
  }

  @Test
  void weakerWaterFeedsNothing() {
    put(SPILL, 5);
    put(at(1, 5), 2);

    assertEquals(Set.of(), fromSpill(Set.of(at(1, 5))));
  }

  /// Water above feeds a cell whatever their levels, and it falls a column at a time.
  @Test
  void waterAboveACellFeedsIt() {
    put(SPILL, 6);
    put(at(0, 4), 8);
    put(at(0, 3), 8);
    put(at(1, 3), 1);
    put(at(0, 2), 2);

    var fallen = Set.of(at(0, 4), at(0, 3), at(1, 3), at(0, 2));

    assertEquals(fallen, fromSpill(fallen));
  }

  @Test
  void waterBelowACellFeedsItNothing() {
    put(SPILL, RunningWater.SOURCE);
    put(at(0, 6), 1);

    assertEquals(Set.of(), fromSpill(Set.of(at(0, 6))));
  }

  /// Falling water fills its cell, so nothing beside it stands higher.
  @ParameterizedTest
  @ValueSource(ints = {8, 15})
  void fallingWaterWithNothingAboveIsFedByNoSide(int level) {
    put(SPILL, RunningWater.SOURCE);
    put(at(1, 5), level);

    assertEquals(Set.of(), fromSpill(Set.of(at(1, 5))));
  }

  @ParameterizedTest
  @ValueSource(ints = {8, 11})
  void fallingWaterFeedsTheCellBesideItAsASourceDoes(int level) {
    put(SPILL, 2);
    put(at(0, 4), level);
    put(at(1, 4), 1);

    assertEquals(Set.of(at(1, 4)), fromSpill(Set.of(at(1, 4))));
  }

  /// A source in no spill is water of its own, and what it feeds does not come from further back.
  @Test
  void aPathEndsAtASourceThatIsInNoSpill() {
    put(SPILL, RunningWater.SOURCE);
    put(at(0, 4), 8);
    put(at(1, 4), RunningWater.SOURCE);
    // Water over that source changes nothing: a source is fed by nothing.
    put(at(1, 5), 1);
    put(at(1, 3), 8);
    put(at(2, 4), 1);

    assertEquals(Set.of(at(0, 4)), fromSpill(Set.of(at(0, 4), at(1, 3), at(2, 4))));
  }

  @Test
  void onlyTheAskedCellsAreAnswered() {
    put(SPILL, RunningWater.SOURCE);
    put(at(1, 5), 1);
    put(at(2, 5), 2);

    assertEquals(Set.of(at(2, 5)), fromSpill(Set.of(at(2, 5))));
  }

  @Test
  void nothingIsFedWithoutASpill() {
    put(at(1, 5), 1);
    put(at(2, 5), 2);

    assertEquals(Set.of(), fromSpill(Set.of(at(1, 5), at(2, 5))));
  }

  /// A block of water with falls, side steps and dead ends, asked about in shuffled orders.
  @Test
  void theOrderOfTheCellsHasNoPartInTheAnswer() {
    var random = new Random(308);
    for (int x = 0; x < 12; x++) {
      for (int z = 0; z < 6; z++) {
        for (int y = 1; y <= 5; y++) {
          if (random.nextInt(4) > 0) {
            put(new Cell(x, z, y), 1 + random.nextInt(9));
          }
        }
      }
    }
    put(SPILL, RunningWater.SOURCE);
    var cells = new ArrayList<>(flowing());
    var expected = fromSpill(new LinkedHashSet<>(cells));

    for (int round = 0; round < 8; round++) {
      Collections.shuffle(cells, random);
      assertEquals(expected, fromSpill(new LinkedHashSet<>(cells)), "round " + round);
    }
    // The block is worth asking about: some of it is fed and some is not.
    assertTrue(!expected.isEmpty() && expected.size() < cells.size(), expected::toString);
  }

  /// A long line that is asked about cell by cell, and every cell is still read once.
  @Test
  void eachCellIsReadOnce() {
    var line = new LinkedHashSet<Cell>();
    put(SPILL, RunningWater.SOURCE);
    for (int y = 4; y >= -200; y--) {
      put(at(0, y), 8);
      line.add(at(0, y));
    }

    assertEquals(line, fromSpill(line));
    assertEquals(List.of(1), reads.values().stream().distinct().toList());
  }
}
