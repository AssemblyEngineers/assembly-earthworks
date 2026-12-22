package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// A formation raised above the ground takes the plants and trees in the space that it fills.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A top at Y 6 is one
/// block of fill and a top at Y 8 is three.
final class RaisedFormationPlantsTest {
  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void allowSteepSides() {
    world.allowSlopes(1);
  }

  /// Nine columns around (5, 5).
  private static Formation.Builder platform(int top, int clearance) {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, clearance);
      }
    }
    return formation;
  }

  private void fit(CapturedWorld target, Formation.Builder formation) throws Exception {
    target.fitFormations(target.registerFormation("pier", formation));
  }

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class,
        outcome,
        () -> outcome instanceof Stopped stopped ? stopped.stops().toString() : "");
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  /// Ground up to the formation's top and air above it.
  private static void assertVacated(Map<Position, String> changes, Position cell, int top) {
    var block = changes.get(cell);
    assertTrue(block != null && !Forest.organism(block), () -> cell + " holds " + block);
    assertEquals(cell.y() > top, Ground.air(block), () -> cell + " holds " + block);
  }

  @ParameterizedTest
  @CsvSource({"6, 0", "6, 3", "8, 0", "8, 3"})
  void plantsInTheFillAreRemoved(int top, int clearance) throws Exception {
    var grass = new Position(4, 6, 4);
    var lower = new Position(5, 6, 5);
    var upper = new Position(5, 7, 5);
    world.captureBlock(grass, "minecraft:grass");
    world.captureBlock(lower, "minecraft:tall_grass");
    world.captureBlock(upper, "minecraft:tall_grass");
    fit(world, platform(top, clearance));

    var changes = world.apply(solved(world.solve()));

    assertVacated(changes, grass, top);
    assertVacated(changes, lower, top);
    assertVacated(changes, upper, top);
  }

  @ParameterizedTest
  @CsvSource({"6, 0", "6, 3", "8, 0", "8, 3"})
  void treeInTheFillIsFelledWhole(int top, int clearance) throws Exception {
    var logs = List.of(new Position(5, 6, 5), new Position(5, 7, 5), new Position(5, 8, 5));
    // The last leaf is outside the formation's columns.
    var leaves = List.of(new Position(5, 9, 5), new Position(4, 8, 5), new Position(3, 8, 5));
    logs.forEach(log -> world.captureBlock(log, "minecraft:oak_log"));
    leaves.forEach(leaf -> world.captureBlock(leaf, "minecraft:oak_leaves"));
    fit(world, platform(top, clearance));

    var changes = world.apply(solved(world.solve()));

    var tree = new ArrayList<>(logs);
    tree.addAll(leaves);
    for (var cell : tree) {
      var block = changes.get(cell);
      assertTrue(block != null && !Forest.organism(block), () -> cell + " holds " + block);
    }
  }

  /// The same tree under one column that a formation raises and under one that a pad raises.
  private List<Object> underAFormationAndAPad(int top, Consumer<CapturedWorld> site)
      throws Exception {
    var outcomes = new ArrayList<Object>();
    for (boolean formation : new boolean[] {true, false}) {
      var target = new CapturedWorld();
      site.accept(target);
      if (formation) {
        target.allowSlopes(1);
        fit(target, Formation.builder().column(5, 5, top, 0));
      } else {
        target.raisedPadAt(5, top);
      }
      var outcome = target.solve();
      outcomes.add(
          outcome instanceof Stopped stopped
              ? stopped.stops().getFirst().reason()
              : target.apply(solved(outcome)));
    }
    return outcomes;
  }

  private static void trunk(CapturedWorld target, int x, int fromY, int toY) {
    for (int y = fromY; y <= toY; y++) {
      target.captureBlock(x, y, 5, "minecraft:oak_log");
    }
  }

  /// A neighboring trunk supports the two leaves, so they stay. At Y 7 one of them is on the
  /// formation, where the fill cannot replace it.
  @ParameterizedTest
  @ValueSource(ints = {6, 7})
  void crownThatANeighboringTrunkSupportsIsTreatedAsInAnyFill(int top) throws Exception {
    var outcomes =
        underAFormationAndAPad(
            top,
            target -> {
              trunk(target, 5, 6, 6);
              trunk(target, 7, 6, 7);
              target.captureBlock(5, 7, 5, "minecraft:oak_leaves");
              target.captureBlock(6, 7, 5, "minecraft:oak_leaves");
            });

    assertEquals(outcomes.get(1), outcomes.get(0));
    if (top == 6) {
      var changes = assertInstanceOf(Map.class, outcomes.get(0));
      assertTrue(changes.containsKey(new Position(5, 6, 5)), changes::toString);
      assertFalse(changes.containsKey(new Position(5, 7, 5)), changes::toString);
    } else {
      var reason = assertInstanceOf(String.class, outcomes.get(0));
      assertTrue(reason.contains("minecraft:oak_leaves"), reason);
    }
  }

  @Test
  void treeThatReachesOutsideTheAreaStopsAsInAnyFill() throws Exception {
    var outcomes =
        underAFormationAndAPad(
            7,
            target -> {
              target.limitAreaTo(new Box(new Position(0, 0, 0), new Position(7, 12, 10)));
              trunk(target, 5, 6, 7);
              for (int x = 6; x <= 8; x++) {
                target.captureBlock(x, 7, 5, "minecraft:oak_leaves");
              }
            });

    assertEquals(outcomes.get(1), outcomes.get(0));
    var reason = assertInstanceOf(String.class, outcomes.get(0));
    assertTrue(reason.contains("tree crosses capture or areas edge"), reason);
  }

  @Test
  void treeThatTouchesKeepStopsAsInAnyFill() throws Exception {
    var outcomes =
        underAFormationAndAPad(
            7,
            target -> {
              target.keep(Ground.cell(6, 7, 5));
              trunk(target, 5, 6, 7);
              target.captureBlock(6, 7, 5, "minecraft:oak_leaves");
            });

    assertEquals(outcomes.get(1), outcomes.get(0));
    var reason = assertInstanceOf(String.class, outcomes.get(0));
    assertTrue(reason.contains("touch Keep areas"), reason);
  }

  /// A log in the ground between the cut surface and the old one is above the formation, so it is
  /// not fitted ground. The solve stops all the same, on the two removals of its cell.
  @Test
  void logBuriedAboveTheFormationOfACutIsNotFittedGround() throws Exception {
    world.captureBlock(5, 4, 5, "minecraft:oak_log");
    fit(world, Formation.builder().column(5, 5, 3, 3));

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    var reason = stopped.stops().getFirst().reason();
    assertFalse(reason.contains("fitted ground"), reason);
  }

  /// A root in the ground under a level formation keeps its tree from an optional clearing. The
  /// ground is two blocks higher over that root, and the trunk stands one column to the west.
  @Test
  void treeWithARootUnderALevelFormationIsLeftStanding() throws Exception {
    world.allowSlopes(2);
    world.clearAllVegetation();
    var root = new Position(7, 6, 5);
    world.captureBlock(root, "minecraft:oak_log");
    world.captureBlock(7, 6, 6, "minecraft:dirt");
    world.captureBlock(7, 7, 5, "minecraft:grass_block");
    world.captureBlock(7, 7, 6, "minecraft:grass_block");
    trunk(world, 6, 6, 8);
    fit(world, Formation.builder().column(7, 5, 7, 0).column(7, 6, 7, 0));

    var changes = world.apply(solved(world.solve()));

    assertFalse(changes.containsKey(root), changes::toString);
    assertFalse(changes.containsKey(new Position(6, 8, 5)), changes::toString);
  }

  /// The pier stands where grass grew, with its own timber and leaves in the fill and its own
  /// planting above it.
  @Test
  void structureKeepsTheLogsLeavesAndPlantsInTheCellsThatItHolds() throws Exception {
    var cells = List.of(new Position(5, 6, 5), new Position(5, 7, 5), new Position(5, 8, 5));
    var grass = originalState("minecraft:grass");
    var air = originalState(Ground.AIR);
    world.captureBlock(cells.get(0), "minecraft:grass");
    fit(world, platform(7, 3).hold(5, 5, 6, 6, grass).hold(5, 5, 7, 8, air));
    var before = solved(world.solve());

    world.captureBlock(cells.get(0), "minecraft:oak_log");
    world.captureBlock(cells.get(1), "minecraft:oak_leaves");
    world.captureBlock(cells.get(2), "minecraft:grass");
    var after = solved(world.solve());

    assertArrayEquals(bytes(before), bytes(after));
    world.acceptSolution(after);
    var removed =
        world.lowerSolved().stream()
            .filter(Form.Removal.class::isInstance)
            .map(form -> ((Form.Removal) form).box())
            .filter(
                box -> cells.stream().anyMatch(at -> Ground.contains(box, at.x(), at.y(), at.z())))
            .toList();
    assertEquals(List.of(), removed);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void clearSettingStillDecidesThePlantsOnUnchangedLand(boolean all) throws Exception {
    var under = new Position(5, 6, 5);
    var away = new Position(0, 6, 0);
    world.captureBlock(under, "minecraft:grass");
    world.captureBlock(away, "minecraft:grass");
    if (all) {
      world.clearAllVegetation();
    }
    fit(world, platform(7, 3));

    var changes = world.apply(solved(world.solve()));

    assertVacated(changes, under, 7);
    assertEquals(all, changes.containsKey(away), changes::toString);
  }

  @Test
  void replantingPutsNothingOnARaisedFormation() throws Exception {
    world.allowSlopes(1, 2);
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        world.captureBlock(x, 6, z, "minecraft:grass");
      }
    }
    world.replantMatching();
    // No clearance, which would keep plants off the formation by itself.
    fit(world, platform(7, 0));

    var changes = world.apply(solved(world.solve()));

    var planted =
        changes.entrySet().stream()
            .filter(change -> Forest.organism(change.getValue()))
            .map(Map.Entry::getKey)
            .toList();
    assertFalse(planted.isEmpty(), changes::toString);
    assertTrue(
        planted.stream().noneMatch(at -> at.x() >= 4 && at.x() <= 6 && at.z() >= 4 && at.z() <= 6),
        planted::toString);
  }
}
