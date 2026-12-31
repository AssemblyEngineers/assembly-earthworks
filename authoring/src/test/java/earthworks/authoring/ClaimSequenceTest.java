package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Replays seeded sequences of solving, accepting, applying, rolling back and moving a structure in
/// the column (5, 5). Every plan must give the earthwork's own ground with the structure's blocks
/// in it, except that surveyed ground under a held block stays, or comes back into a cell that the
/// structure gives back there, as does dirt under one where the earthwork had asked for grass, and
/// the earthwork must never stop.
final class ClaimSequenceTest {
  private static final int RUNS = 300;
  private static final int STEPS = 6;
  private static final int INTACT_TOP = 5;
  private static final List<Integer> TOPS = List.of(3, 4, 6, 7, 8, ClaimedCellsTest.NO_PLATFORM);
  private static final List<String> BLOCKS =
      List.of("minecraft:stone_bricks", "minecraft:stone", "minecraft:dirt", Ground.AIR);

  /// What the structure's own history keeps for a cell.
  private record Saved(String original, String target, String witnessed) {
    boolean accounts(String captured) {
      return List.of(original, target, witnessed).contains(captured);
    }
  }

  private final Map<Integer, Map<Position, String>> alone = new HashMap<>();

  @Test
  void everyPlanGivesTheEarthworksGroundWithTheStructureInIt() throws Exception {
    for (int seed = 0; seed < RUNS; seed++) {
      replay(seed);
    }
  }

  private void replay(int seed) throws Exception {
    var random = new Random(seed);
    String block = BLOCKS.get(random.nextInt(BLOCKS.size()));
    var world = new CapturedWorld();
    world.allowSlopes(1);
    var history = new TreeMap<Integer, Saved>();
    Set<Integer> askedForGrass = Set.of();
    for (int step = 0; step < STEPS; step++) {
      int top = TOPS.get(random.nextInt(TOPS.size()));
      var cells = random.ints(random.nextInt(4), 2, 9).distinct().sorted().boxed().toList();
      var next = new TreeMap<>(history);
      var structure = build(world, next, cells, block);
      if (structure == null) {
        return; // The structure's own history stopped, which the reference lists as a limit.
      }
      String context =
          "seed " + seed + ", step " + step + ", top " + top + ", " + cells + ", " + next;
      fit(world, top, next, cells);
      var outcome = world.solve();
      var solution = assertInstanceOf(Solution.class, outcome, () -> context + ": " + outcome);
      history = next;

      // Accepted but never planned, planned and rolled back, or applied.
      int action = random.nextInt(10);
      var earth = action < 3 ? Map.<Position, String>of() : world.apply(solution);
      world.acceptProposal(solution);
      var askedBefore = askedForGrass;
      askedForGrass = grassTargets(solution);
      if (action < 3) {
        continue;
      }
      var planned = merge(structure, cells, earth);
      // Grass under a held block would turn again, so the dirt that stands there stays. Where the
      // first ground at that height was dirt, the record, the capture and the claims are those of a
      // level road that is left as the game turned it, so no rule can ask for grass in one and not
      // in the other.
      var turned =
          askedBefore.stream()
              .filter(y -> !next.containsKey(y) && cells.contains(y + 1))
              .filter(y -> world.block(5, y, 5).equals("minecraft:dirt"))
              .collect(Collectors.toSet());
      verify(world, planned, top, history, cells, turned, block, context);
      if (action >= 5) {
        planned.forEach((y, state) -> world.captureBlock(5, y, 5, state));
      }
    }
  }

  /// Solves the structure over the captured column: updates its history and returns what its plan
  /// writes, or returns null where the history stops it.
  private static Map<Integer, String> build(
      CapturedWorld world, Map<Integer, Saved> history, List<Integer> cells, String block) {
    var writes = new HashMap<Integer, String>();
    var tracked = new TreeSet<>(history.keySet());
    tracked.addAll(cells);
    for (int y : tracked) {
      String captured = world.block(5, y, 5);
      var saved = history.get(y);
      boolean held = cells.contains(y);
      if (saved != null && !held && captured.equals(saved.original())) {
        history.remove(y);
        continue;
      }
      boolean natural = Ground.air(captured) || Ground.naturalGround(List.of()).contains(captured);
      if (saved == null ? !natural && !captured.equals(block) : !saved.accounts(captured)) {
        return null;
      }
      String original = saved == null ? captured : saved.original();
      String target = held ? block : original;
      history.put(y, new Saved(original, target, captured));
      writes.put(y, target);
    }
    return writes;
  }

  private static void fit(
      CapturedWorld world, int top, Map<Integer, Saved> history, List<Integer> cells)
      throws IOException {
    var formation = ClaimedCellsTest.platform(top);
    history.forEach((y, saved) -> {
      var original = originalState(saved.original());
      if (cells.contains(y)) {
        formation.hold(5, 5, y, y, original);
      } else {
        formation.giveBack(5, 5, y, y, original);
      }
    });
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private static Map<Integer, String> column(Map<Position, String> writes) {
    return writes.entrySet().stream()
        .filter(write -> write.getKey().x() == 5 && write.getKey().z() == 5)
        .collect(Collectors.toMap(write -> (int) write.getKey().y(), Map.Entry::getValue));
  }

  /// The Engine's standings: the structure's blocks over the earthwork's firm ground, that over
  /// air, and air over the structure's yielding restorations.
  private static Map<Integer, String> merge(
      Map<Integer, String> structure, List<Integer> held, Map<Position, String> earthwork) {
    var earth = column(earthwork);
    var planned = new HashMap<>(earth);
    structure.forEach((y, state) -> {
      int rank = Ground.air(state) ? 1 : held.contains(y) ? 3 : 0;
      String other = earth.get(y);
      if (other == null || rank >= (Ground.air(other) ? 1 : 2)) {
        planned.put(y, state);
      }
    });
    return planned;
  }

  private void verify(
      CapturedWorld world,
      Map<Integer, String> planned,
      int top,
      Map<Integer, Saved> history,
      List<Integer> cells,
      Set<Integer> turned,
      String block,
      String context)
      throws Exception {
    var ground = column(alone(top));
    for (int y = 0; y <= 12; y++) {
      String earth = ground.getOrDefault(y, CapturedWorld.intactBlock(y));
      boolean comesBack =
          history.containsKey(y) || world.block(5, y, 5).equals(CapturedWorld.intactBlock(y));
      if (comesBack && standsUnderABlock(y, top, cells)) {
        earth = CapturedWorld.intactBlock(y);
      }
      boolean coveredFill = fillsUnderBlock(world, top, history, cells, y, earth);
      if ((coveredFill || turned.contains(y)) && earth.equals("minecraft:grass_block")) {
        earth = "minecraft:dirt";
      }
      // A claim alone does not keep the earthwork's fill out of a cell that is held as air.
      boolean filled = ground.containsKey(y) && !Ground.air(earth) && Ground.air(block);
      String expected = cells.contains(y) && !filled ? block : earth;
      String actual = planned.getOrDefault(y, world.block(5, y, 5));
      assertEquals(expected, actual, context + ", Y " + y);
    }
  }

  /// The earthwork can fill a cell that the structure gives back, except where only the structure
  /// restores its own original. Untouched first ground does not enter the plan.
  private static boolean fillsUnderBlock(
      CapturedWorld world,
      int top,
      Map<Integer, Saved> history,
      List<Integer> cells,
      int y,
      String earth) {
    boolean structureRestores =
        top == ClaimedCellsTest.NO_PLATFORM
            && history.containsKey(y)
            && history.get(y).original().equals(earth);
    return !structureRestores
        && !cells.contains(y)
        && cells.contains(y + 1)
        && (y != INTACT_TOP || !world.block(5, y, 5).equals(CapturedWorld.intactBlock(y)));
  }

  /// The heights at which the earthwork's saved ground asks for grass in the column.
  private static Set<Integer> grassTargets(Solution solution) {
    var store = solution.storeFiles().getFirst().data().duplicate();
    var column = IntactGround.decodeWithoutDigest(store, 0, 12).columns.get(Ground.key(5, 5));
    if (column == null) {
      return Set.of();
    }
    return column.writes().entrySet().stream()
        .filter(write -> write.getValue().target().block().equals("minecraft:grass_block"))
        .map(Map.Entry::getKey)
        .collect(Collectors.toSet());
  }

  /// Whether the surveyed ground belongs at Y `y` under a held block: at most three cells under it,
  /// with only ground between.
  private static boolean standsUnderABlock(int y, int top, List<Integer> cells) {
    int surface = top == ClaimedCellsTest.NO_PLATFORM ? INTACT_TOP : top;
    return y <= Math.min(INTACT_TOP, surface)
        && !cells.contains(y)
        && cells.stream()
            .anyMatch(held -> held > y && held <= y + 3 && (held == y + 1 || held - 1 <= surface));
  }

  /// What the earthwork alone writes for this platform over the untouched plain.
  private Map<Position, String> alone(int top) throws Exception {
    var writes = alone.get(top);
    if (writes == null) {
      var world = new CapturedWorld();
      world.allowSlopes(1);
      world.fitFormations(world.registerFormation("pier", ClaimedCellsTest.platform(top)));
      writes = world.apply(assertInstanceOf(Solution.class, world.solve()));
      alone.put(top, writes);
    }
    return writes;
  }
}
