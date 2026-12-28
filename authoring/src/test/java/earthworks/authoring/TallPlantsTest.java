package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Cuts a channel through plants of two blocks.
///
/// The ground is the control plain: grass at Y 5 over dirt. The channel runs from x 2 to 8 over z 4
/// to 6 with its water at Y 5 over a bed at Y 3, so the columns at z 3 and 7 are its banks, whose
/// grass it replaces with sand.
final class TallPlantsTest {
  private static final Position BANK_LOWER = new Position(5, 6, 3);
  private static final Position BANK_UPPER = new Position(5, 7, 3);
  private static final Position BED_LOWER = new Position(5, 6, 5);
  private static final Position BED_UPPER = new Position(5, 7, 5);

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver solver =
      new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  private void fitChannel(Name... structures) {
    fitChannel(5, structures);
  }

  private void fitChannel(int water, Name... structures) {
    var points = List.of(new Position(2, 0, 5), new Position(8, 0, 5));
    var canal =
        world.registerBody("canal", BasinShape.CHANNEL, points, 3, water, 2, "minecraft:sand");
    var fits = new ArrayList<>(List.of(structures));
    fits.add(canal);
    world.fitFormations(fits.toArray(Name[]::new));
  }

  private static BlockState half(String plant, String half) {
    return new BlockState("minecraft:" + plant, Map.of("half", half));
  }

  private void grow(String plant, Position lower) {
    world.setDefaultState(half(plant, "lower"));
    world.captureState(lower, half(plant, "lower"));
    world.captureState(new Position(lower.x(), lower.y() + 1, lower.z()), half(plant, "upper"));
  }

  private Solution solved() {
    Outcome outcome = world.solve(solver);
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve(solver));
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  /// Plans and applies the solve, and returns it as the accepted one.
  private Solution build() throws Exception {
    var solution = solved();
    world.acceptProposal(solution);
    world.build();
    return solution;
  }

  @ParameterizedTest
  @ValueSource(strings = {"tall_grass", "large_fern", "lilac", "rose_bush", "peony", "sunflower"})
  void channelTakesBothHalvesAndGivesThemBack(String plant) throws Exception {
    fitChannel();
    grow(plant, BANK_LOWER);
    grow(plant, BED_LOWER);

    build();

    for (var cell : List.of(BANK_LOWER, BANK_UPPER, BED_UPPER)) {
      assertEquals(Ground.AIR, world.block(cell.x(), cell.y(), cell.z()), cell::toString);
    }

    world.fitNothing();
    build();

    assertEquals(half(plant, "lower"), world.state(BANK_LOWER));
    assertEquals(half(plant, "upper"), world.state(BANK_UPPER));
    assertEquals(half(plant, "lower"), world.state(BED_LOWER));
    assertEquals(half(plant, "upper"), world.state(BED_UPPER));
  }

  /// Water one deep over the grass leaves the upper half of a plant in the air above it.
  @Test
  void plantThatReachesAboveTheWaterIsTakenWhole() throws Exception {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        if (x < 2 || x > 8 || z < 4 || z > 6) {
          world.captureBlock(x, 6, z, "minecraft:dirt");
        }
      }
    }
    fitChannel(6);
    grow("lilac", BED_LOWER);

    build();

    assertEquals(Ground.AIR, world.block(5, 7, 5));
    world.fitNothing();
    build();
    assertEquals(half("lilac", "lower"), world.state(BED_LOWER));
    assertEquals(half("lilac", "upper"), world.state(BED_UPPER));
  }

  /// A formation of one layer away from the water records only the lower half, and the water body
  /// changes nothing about that.
  @Test
  void plantAwayFromTheWaterIsLeftToTheRulesForDryGround() throws Exception {
    var lower = new Position(5, 6, 1);
    var upper = new Position(5, 7, 1);
    var pier = world.registerFormation("pier", Formation.builder().column(5, 1, 5, 1));
    fitChannel(pier);
    grow("tall_grass", lower);
    build();
    world.captureState(upper, new BlockState(Ground.AIR, Map.of()));
    fitChannel();
    build();
    world.captureState(lower, new BlockState("minecraft:poppy", Map.of()));

    build();

    assertEquals("minecraft:poppy", world.block(5, 6, 1));
    assertEquals(Ground.AIR, world.block(5, 7, 1));
  }

  /// An earlier release cut the lower half alone, and the upper one still stands over nothing.
  @Test
  void upperHalfThatAnEarlierSolveLeftIsTakenToo() throws Exception {
    fitChannel();
    world.setDefaultState(half("tall_grass", "lower"));
    world.captureState(BANK_LOWER, half("tall_grass", "lower"));
    build();
    world.captureState(BANK_UPPER, half("tall_grass", "upper"));

    build();

    assertEquals(Ground.AIR, world.block(5, 7, 3));
    world.fitNothing();
    build();
    assertEquals(half("tall_grass", "lower"), world.state(BANK_LOWER));
    assertEquals(half("tall_grass", "upper"), world.state(BANK_UPPER));
  }

  /// A structure that holds the upper cell writes its own block there, so no half is left.
  @Test
  void upperHalfInACellThatAStructureHoldsIsLeftToIt() throws Exception {
    fitChannel(
        world.registerFormation(
            "rail", Formation.builder().hold(5, 3, 7, 7, half("tall_grass", "upper"))));
    grow("tall_grass", BANK_LOWER);

    var changed = world.apply(solved());

    assertEquals(Ground.AIR, changed.get(BANK_LOWER));
    assertFalse(changed.containsKey(BANK_UPPER));
  }

  @Test
  void plantWithAHalfThatCannotBeRemovedStopsTheSolve() throws IOException {
    fitChannel();
    grow("lilac", BANK_LOWER);
    world.limitAreaTo(new Box(new Position(0, 0, 0), new Position(10, 6, 10)));

    var stop = stop();

    assertTrue(stop.reason().contains("The work takes minecraft:lilac whole"), stop::reason);
    assertEquals(Ground.cell(5, 7, 3), stop.box());
  }
}
