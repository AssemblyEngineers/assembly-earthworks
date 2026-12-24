package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Which doubtful sources the game makes again. Cells are at Y 1 over ground at Y 0.
final class RefilledSpillsTest {
  private static final int LONG = 1000;

  private static Cell at(int x, int z) {
    return new Cell(x, z, 1);
  }

  private static Set<Cell> among(Set<Cell> doubtful, Set<Cell> sources) {
    var ordered = new TreeSet<>(SolvedWriter.CELL_ORDER);
    ordered.addAll(doubtful);
    return RefilledSpills.among(ordered, sources::contains, cell -> cell.y() == 0);
  }

  @Test
  void aCellNeedsSourcesOnTwoSides() {
    var doubtful = Set.of(at(0, 0), at(10, 0));

    var refilled = among(doubtful, Set.of(at(-1, 0), at(1, 0), at(9, 0)));

    assertEquals(Set.of(at(0, 0)), refilled);
  }

  /// The cell that comes first in order needs the one that comes after it.
  @Test
  void aCellThatAnotherRefillsMakesASide() {
    var doubtful = Set.of(at(0, 0), at(1, 0));

    var refilled = among(doubtful, Set.of(at(0, 1), at(1, -1), at(1, 1)));

    assertEquals(doubtful, refilled);
  }

  @Test
  void cellsThatOnlyHaveEachOtherDoNotRefill() {
    var doubtful = Set.of(at(0, 0), at(1, 0));

    var refilled = among(doubtful, Set.of(at(-1, 0), at(2, 0)));

    assertEquals(Set.of(), refilled);
  }

  @Test
  void aCellOverACellThatWillBeClearedHasNothingUnderIt() {
    var low = at(0, 0);
    var high = new Cell(0, 0, 2);
    var sides = Set.of(new Cell(-1, 0, 2), new Cell(1, 0, 2));
    var ordered = new TreeSet<>(SolvedWriter.CELL_ORDER);
    ordered.add(low);
    ordered.add(high);

    var refilled = RefilledSpills.among(ordered, sides::contains, _ -> true);

    assertEquals(Set.of(), refilled);
  }

  /// A line beside a row of sources, fed from its far end. The cells are listed from the other end,
  /// so each one can refill only after the one that is listed after it.
  @ParameterizedTest
  @CsvSource({"1, 0", "-1, 0", "0, 1", "0, -1"})
  void aRowFilledAgainstItsOrderIsLookedAtAFewTimesPerCell(int dx, int dz) {
    var row = new LinkedHashSet<Cell>();
    var sources = new HashSet<Cell>();
    for (int i = 0; i < LONG; i++) {
      row.add(at(i * dx, i * dz));
      sources.add(at(i * dx + dz, i * dz + dx));
    }
    sources.add(at(LONG * dx, LONG * dz));

    assertFilledInFewLooks(row, sources);
  }

  /// The column fills from the ground up and is listed from the top down.
  @Test
  void aColumnFilledAgainstItsOrderIsLookedAtAFewTimesPerCell() {
    var column = new LinkedHashSet<Cell>();
    var sources = new HashSet<Cell>();
    for (int y = LONG; y >= 1; y--) {
      column.add(new Cell(0, 0, y));
      sources.add(new Cell(-1, 0, y));
      sources.add(new Cell(1, 0, y));
    }

    assertFilledInFewLooks(column, sources);
  }

  /// Fills over ground at Y 0, and counts how often a cell outside the line is looked at.
  private static void assertFilledInFewLooks(Set<Cell> line, Set<Cell> sources) {
    var looks = new AtomicInteger();
    Predicate<Cell> isSource =
        cell -> {
          looks.incrementAndGet();
          return sources.contains(cell);
        };

    var refilled = RefilledSpills.among(line, isSource, cell -> cell.y() == 0);

    assertEquals(line, refilled);
    assertTrue(looks.get() < 20 * LONG, () -> "looked " + looks.get() + " times");
  }

  @ParameterizedTest
  @CsvSource({
    "minecraft:seagrass, , , true",
    "minecraft:tall_seagrass, half, lower, true",
    "minecraft:kelp, age, 3, true",
    "minecraft:kelp_plant, , , true",
    "minecraft:bubble_column, , , true",
    "minecraft:sea_pickle, waterlogged, true, true",
    "minecraft:oak_slab, waterlogged, true, true",
    "minecraft:oak_slab, waterlogged, false, false",
    "minecraft:water, level, 0, true",
    "minecraft:water, level, 1, false",
    "minecraft:lava, level, 0, false",
    "minecraft:ice, , , false",
    "minecraft:stone, , , false"
  })
  void whatHoldsAWaterSource(String block, String property, String value, boolean isSource) {
    Map<String, String> properties = property == null ? Map.of() : Map.of(property, value);

    assertEquals(isSource, RefilledSpills.holdsSource(new BlockState(block, properties)));
  }

  @ParameterizedTest
  @CsvSource({
    "minecraft:stone, true",
    "minecraft:stone_bricks, true",
    "minecraft:oak_leaves, true",
    "another:block, true",
    "minecraft:air, false",
    "minecraft:cave_air, false",
    "minecraft:water, false",
    "minecraft:lava, false",
    "minecraft:vine, false",
    "minecraft:grass, false",
    "minecraft:poppy, false",
    "minecraft:snow, false"
  })
  void onlyWhatWaterStandsOnCountsAsSolid(String block, boolean isSolid) {
    assertEquals(isSolid, RefilledSpills.solid(block));
  }
}
