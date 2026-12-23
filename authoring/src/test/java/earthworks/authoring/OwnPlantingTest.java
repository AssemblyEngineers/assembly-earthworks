package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// An earthwork plants grass and flowers on the ground it shapes. A later design removes them as it
/// removes its own ground.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone.
final class OwnPlantingTest {
  private static final int STANDING = CapturedWorld.GRASS_TOP + 1;
  private static final Position PLANTED = new Position(4, 5, 5);

  private final CapturedWorld world = new CapturedWorld();
  // What every cell that a plan changed held before the first plan.
  private final Map<Position, BlockState> first = new LinkedHashMap<>();

  /// A state that a capture can hold, so that a later change of the cell replaces it too.
  private void set(Position cell, String block) {
    world.captureState(cell, originalState(block));
  }

  private String at(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
  }

  /// One plant of the kind on every column of the plain. A two-block plant takes two cells.
  private void cover(String plant) {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        if (plant.equals("tall_grass")) {
          tall(x, z);
        } else {
          set(new Position(x, STANDING, z), "minecraft:" + plant);
        }
      }
    }
  }

  private void tall(int x, int z) {
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    world.captureState(new Position(x, STANDING, z), lower);
    world.captureState(new Position(x, STANDING + 1, z), upper);
  }

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class,
        outcome,
        () -> outcome instanceof Stopped stopped ? stopped.stops().toString() : "");
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  /// Solves, accepts and applies, returning what each changed cell held before.
  private Map<Position, BlockState> plan() throws Exception {
    var solution = solved(world.solve());
    var changes = world.apply(solution);
    var before = new HashMap<Position, BlockState>();
    changes.forEach((cell, block) -> {
      var held = world.state(cell);
      before.put(cell, held);
      first.putIfAbsent(cell, held);
      // A plan leaves a block that it only writes again in its own state.
      if (!block.equals(held.block())) {
        set(cell, block);
      }
    });
    world.acceptProposal(solution);
    return before;
  }

  /// Rolls the plans back, the newest first, and finds the ground as it was.
  private void assertRollsBack(List<Map<Position, BlockState>> plans) {
    for (var before : plans.reversed()) {
      before.forEach(world::captureState);
    }
    first.forEach((cell, state) -> assertEquals(state, world.state(cell), cell::toString));
  }

  /// The plants that stand on the excavation, where the survey finds the removed ground.
  private long plantsBelowTheFirstSurface(String plant) {
    return first.keySet().stream()
        .filter(cell -> cell.y() <= CapturedWorld.GRASS_TOP)
        .filter(cell -> at(cell).equals("minecraft:" + plant))
        .count();
  }

  private void pad(int level) {
    world.raisedPadAt(5, level);
    world.replantMatching();
  }

  private static boolean replanted(String plant) {
    return plant.equals("grass") || plant.equals("poppy");
  }

  @ParameterizedTest
  @ValueSource(strings = {"grass", "poppy", "tall_grass", "oak_sapling"})
  void loweringThePadRemovesWhatItReplanted(String plant) throws Exception {
    cover(plant);
    pad(3);
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    assertEquals(replanted(plant), at(PLANTED).equals("minecraft:" + plant), () -> at(PLANTED));

    pad(2);
    plans.add(plan());

    assertNotEquals("minecraft:" + plant, at(PLANTED));
    assertRollsBack(plans);
  }

  @ParameterizedTest
  @ValueSource(strings = {"grass", "poppy", "tall_grass", "oak_sapling"})
  void turningReplantingOffRemovesWhatWasReplanted(String plant) throws Exception {
    cover(plant);
    pad(3);
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    assertEquals(replanted(plant), plantsBelowTheFirstSurface(plant) > 0);

    world.replantNothing();
    plans.add(plan());

    assertEquals(0, plantsBelowTheFirstSurface(plant));
    assertRollsBack(plans);
  }

  @ParameterizedTest
  @ValueSource(strings = {"grass", "poppy"})
  void removalStaysSolvableUntilItsPlanTakesEffect(String plant) throws Exception {
    cover(plant);
    pad(3);
    plan();
    world.replantNothing();
    var accepted = solved(world.solve());
    world.acceptProposal(accepted);

    var again = solved(world.solve());

    assertArrayEquals(bytes(accepted), bytes(again));
    world.acceptProposal(again);
    pad(2);
    world.replantNothing();
    plan();
    assertEquals(Ground.AIR, at(PLANTED));
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  /// A poppy, a log or bricks are not what was planted, so they are not taken for it.
  @ParameterizedTest
  @CsvSource({
    "grass, minecraft:poppy",
    "grass, minecraft:oak_log",
    "grass, minecraft:stone_bricks",
    "poppy, minecraft:grass",
  })
  void blockPutWhereThePlantStoodStopsTheCut(String plant, String placed) throws Exception {
    cover(plant);
    pad(3);
    plan();
    set(PLANTED, placed);

    world.replantNothing();
    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertTrue(stop.reason().contains("captured " + placed), stop::reason);
    assertEquals(Ground.cell(4, 5, 5), stop.box());
  }

  /// The same, put there while the removal waits for its plan.
  @Test
  void blockPutWhereThePlantStoodStopsThePendingRemoval() throws Exception {
    cover("grass");
    pad(3);
    plan();
    world.replantNothing();
    world.acceptProposal(solved(world.solve()));
    set(PLANTED, "minecraft:poppy");

    var stop = stop();

    assertTrue(stop.reason().contains("captured minecraft:poppy"), stop::reason);
  }

  /// The history of the raised column: fill over the lower half of a tall plant, a planting where
  /// the upper half stood, and a design that then cuts below both.
  private List<Map<Position, BlockState>> plantedOnATallPlant(String donor) throws Exception {
    tall(4, 4);
    set(new Position(9, STANDING, 4), "minecraft:" + donor);
    world.allowSlopes(1);
    platform(7);
    world.replantMatching();
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    assertEquals("minecraft:" + donor, at(new Position(4, 7, 4)));
    return plans;
  }

  private void platform(int top) throws Exception {
    var formation = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      formation.column(5, z, top, 0);
    }
    world.fitFormations(world.registerFormation("pier", formation));
  }

  @ParameterizedTest
  @CsvSource({
    "grass, true",
    "grass, false",
    "poppy, true",
    "poppy, false",
    "oak_log, true",
    "oak_log, false",
  })
  void loweringThePlatformRemovesThePlantingOnATallPlant(String donor, boolean replant)
      throws Exception {
    var plans = plantedOnATallPlant(donor);
    platform(3);
    if (!replant) {
      world.replantNothing();
    }

    plans.add(plan());

    assertNotEquals("minecraft:" + donor, at(new Position(4, 7, 4)));
    assertRollsBack(plans);
  }

  /// The planted block in another state is not what the solve placed.
  @Test
  void plantedLogTurnedOnItsSideStopsTheCut() throws Exception {
    plantedOnATallPlant("oak_log");
    var planted = new Position(4, 7, 4);
    world.captureState(planted, new BlockState("minecraft:oak_log", Map.of("axis", "x")));

    platform(3);
    world.replantNothing();
    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertEquals(Ground.cell(4, 7, 4), stop.box());
  }

  /// A solve whose plan never ran would have turned the log. The log still stands as it was
  /// planted, which history accepts, but that is no longer what the accepted solve places.
  @Test
  void plantedLogInAnEarlierStateThanTheAcceptedOneStopsTheCut() throws Exception {
    plantedOnATallPlant("oak_log");
    world.setDefaultState(new BlockState("minecraft:oak_log", Map.of("axis", "x")));
    world.acceptProposal(solved(world.solve()));

    platform(3);
    world.replantNothing();
    var stop = stop();

    assertTrue(stop.reason().contains("cannot replace minecraft:oak_log {axis=y}"), stop::reason);
    assertEquals(Ground.cell(4, 7, 4), stop.box());
  }

  /// Leaves stand where the trunk of the first tree did.
  @Test
  void loweringThePlatformRemovesLeavesPlantedWhereALogStood() throws Exception {
    for (int y = STANDING; y <= STANDING + 2; y++) {
      set(new Position(4, y, 4), "minecraft:oak_log");
    }
    set(new Position(9, STANDING, 4), "minecraft:oak_log");
    var leaf = new BlockState("minecraft:oak_leaves", leafAtDistance(1));
    world.captureState(new Position(9, STANDING + 1, 4), leaf);
    world.setDefaultState(new BlockState("minecraft:oak_leaves", leafAtDistance(7)));
    world.allowSlopes(1);
    platform(7);
    world.replantMatching();
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    var planted = new Position(4, 8, 4);
    assertEquals("minecraft:oak_leaves", at(planted));
    world.captureState(planted, leaf);

    platform(3);
    world.replantNothing();
    plans.add(plan());

    assertEquals(Ground.AIR, at(planted));
    assertRollsBack(plans);
  }

  private static Map<String, String> leafAtDistance(int distance) {
    return Map.of(
        "distance", Integer.toString(distance), "persistent", "false", "waterlogged", "false");
  }

  /// A pad cuts and plants, and a formation then fills over the planting.
  private List<Map<Position, BlockState>> filledOverOwnPlanting(String plant) throws Exception {
    cover(plant);
    pad(3);
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    assertEquals("minecraft:" + plant, at(new Position(6, 5, 5)));
    world.removePads();
    raise(Formation.builder());
    plans.add(plan());
    return plans;
  }

  private void raise(Formation.Builder formation) throws Exception {
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, 8, 0);
      }
    }
    world.fitFormations(world.registerFormation("pier", formation));
  }

  @ParameterizedTest
  @ValueSource(strings = {"grass", "poppy"})
  void openingTakesWhatTheCutPlanted(String plant) throws Exception {
    cover(plant);
    pad(3);
    var plans = new ArrayList<Map<Position, BlockState>>();
    plans.add(plan());
    var planted = new Position(6, 5, 5);
    assertEquals("minecraft:" + plant, at(planted));

    world.removePads();
    raise(Formation.builder().opening(6, 5, 4, 6));
    plans.add(plan());

    assertEquals(Ground.AIR, at(planted));
    assertRollsBack(plans);
  }

  @Test
  void openingStaysSolvableUntilItsPlanTakesEffect() throws Exception {
    cover("grass");
    pad(3);
    plan();
    world.removePads();
    raise(Formation.builder().opening(6, 5, 4, 6));
    var accepted = solved(world.solve());
    world.acceptProposal(accepted);

    var again = solved(world.solve());

    assertArrayEquals(bytes(accepted), bytes(again));
  }

  /// The fill buried the planting, so what the cell holds is the fill and not the plant.
  @ParameterizedTest
  @ValueSource(strings = {"grass", "poppy"})
  void openingAddedOverTheFillOfAPlantingIsSolved(String plant) throws Exception {
    var plans = filledOverOwnPlanting(plant);

    raise(Formation.builder().opening(6, 5, 4, 6));
    plans.add(plan());

    assertEquals(Ground.AIR, at(new Position(6, 5, 5)));
    assertRollsBack(plans);
  }
}
