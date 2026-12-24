package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Snow falls on finished ground and grass grows on it. That cover is no part of the ground that
/// the earthwork replaced.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A top at Y 6 is one
/// block of fill and a top at Y 8 is three.
final class FinishedGroundCoverTest {
  private static final Position ON_PAD = new Position(5, 7, 5);
  private static final BlockState SNOWY =
      new BlockState("minecraft:grass_block", Map.of("snowy", "true"));

  private final CapturedWorld world = new CapturedWorld();
  // What every cell that a plan or the weather changed held before.
  private final Map<Position, BlockState> first = new LinkedHashMap<>();

  /// Puts a plant on the ground before the earthwork first sees it.
  private void plantNatural(int y, BlockState state) {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        world.captureState(new Position(x, y, z), state);
      }
    }
  }

  private void set(Position cell, BlockState state) {
    first.putIfAbsent(cell, world.state(cell));
    world.captureState(cell, state);
  }

  private void set(Position cell, String block) {
    set(cell, originalState(block));
  }

  private String at(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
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

  /// Solves, runs the plan and accepts it, and returns what each changed cell held before.
  private Map<Position, BlockState> plan() throws Exception {
    var receipt = new LinkedHashMap<Position, BlockState>();
    var solution = solved(world.solve());
    var states = written(solution);
    var changes = world.apply(solution);
    // A plan leaves a block that it only writes again in its own state.
    changes.forEach((cell, block) -> {
      if (!block.equals(at(cell))) {
        receipt.put(cell, world.state(cell));
        set(cell, states.getOrDefault(cell, originalState(block)));
        unmark(new Position(cell.x(), cell.y() - 1, cell.z()));
      }
    });
    world.acceptProposal(solution);
    return receipt;
  }

  private void rollBack(Map<Position, BlockState> receipt) {
    receipt.forEach(this::set);
  }

  /// The game takes the mark off a block when what lies on it stops being snow.
  private void unmark(Position below) {
    var above = new Position(below.x(), below.y() + 1, below.z());
    if (world.state(below).equals(SNOWY) && !GroundCover.snow(at(above))) {
      set(below, "minecraft:grass_block");
    }
  }

  /// The exact state that the plan writes in each cell that it fills.
  private Map<Position, BlockState> written(Solution solution) throws Exception {
    world.acceptSolution(solution);
    var states = new HashMap<Position, BlockState>();
    for (var form : world.lowerSolved()) {
      if (form instanceof Form.GuardedSolid solid) {
        var box = solid.box();
        for (long y = box.min().y(); y <= box.max().y(); y++) {
          var cell = new Position(box.min().x(), y, box.min().z());
          states.put(cell, world.plannedState(solid.part().content()));
        }
      }
    }
    return states;
  }

  private void assertFirstGround() {
    first.forEach((cell, state) -> assertEquals(state, world.state(cell), cell::toString));
  }

  /// Raises the ground to `top` under a pad or a formation.
  private void raise(boolean isFormation, int top) throws Exception {
    world.allowSlopes(1);
    if (!isFormation) {
      world.raisedPadAt(5, top);
      return;
    }
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, 0);
      }
    }
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private void drop() {
    world.removePads();
    world.fitNothing();
  }

  /// Puts the cover on every raised column, over the highest block of the ground there.
  private void cover(String kind) {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        int top = surface(x, z);
        // A column whose highest block is a plant was not raised.
        if (top > CapturedWorld.GRASS_TOP && !GroundCover.stands(world.block(x, top, z))) {
          coverColumn(kind, new Position(x, top, z));
        }
      }
    }
  }

  private int surface(int x, int z) {
    int y = 12;
    while (Ground.air(world.block(x, y, z))) {
      y--;
    }
    return y;
  }

  private void coverColumn(String kind, Position top) {
    var above = new Position(top.x(), top.y() + 1, top.z());
    switch (kind) {
      case "tall_grass" -> {
        set(above, tall("lower"));
        set(new Position(top.x(), top.y() + 2, top.z()), tall("upper"));
      }
      case "snow" -> {
        set(above, "minecraft:snow");
        // The game marks the grass that snow lies on.
        if (at(top).equals("minecraft:grass_block")) {
          set(top, SNOWY);
        }
      }
      default -> set(above, "minecraft:" + kind);
    }
  }

  private static BlockState tall(String half) {
    return new BlockState("minecraft:tall_grass", Map.of("half", half));
  }

  @ParameterizedTest
  @CsvSource({
    "snow, false",
    "snow, true",
    "grass, false",
    "grass, true",
    "tall_grass, false",
    "tall_grass, true",
  })
  void designRaisedOverCoverEndsAtTheFirstGround(String kind, boolean isFormation)
      throws Exception {
    raise(isFormation, 6);
    plan();
    cover(kind);
    raise(isFormation, 8);
    plan();

    drop();
    plan();

    assertFirstGround();
  }

  @ParameterizedTest
  @ValueSource(strings = {"snow", "grass", "tall_grass", "poppy", "moss_carpet", "oak_sapling"})
  void coverThatCameAfterTheLastPlanGoesWithTheGround(String kind) throws Exception {
    raise(false, 8);
    plan();
    cover(kind);

    drop();
    plan();

    assertFirstGround();
  }

  @ParameterizedTest
  @ValueSource(strings = {"snow", "grass", "tall_grass"})
  void loweringTheGroundTakesTheCoverWithIt(String kind) throws Exception {
    raise(false, 8);
    plan();
    cover(kind);

    raise(false, 6);
    plan();
    cover(kind);
    drop();
    plan();

    assertFirstGround();
  }

  @ParameterizedTest
  @CsvSource({"grass, false", "tall_grass, false", "poppy, true"})
  void solvingTheSameDesignWithCoverGivesTheSameBytes(String kind, boolean isFormation)
      throws Exception {
    raise(isFormation, 8);
    plan();
    var bare = solved(world.solve());
    cover(kind);

    var covered = solved(world.solve());

    assertArrayEquals(bytes(bare), bytes(covered));
    assertArrayEquals(store(bare), store(covered));
  }

  /// The solved file has to say that the grass under the snow is marked, or the plan would write it
  /// again. Once the snow has melted the solve is the one from before it fell.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void solvingTheSameDesignWithSnowWritesNothingNew(boolean isFormation) throws Exception {
    raise(isFormation, 8);
    plan();
    var bare = solved(world.solve());
    cover("snow");

    var accepted = world.accepted();
    var covered = solved(world.solve());

    var states = written(covered);
    world.acceptProposal(accepted);
    states.forEach((cell, state) -> assertEquals(world.state(cell), state, cell::toString));
    var top = new Position(5, surface(5, 5) - 1, 5);
    assertEquals(SNOWY, states.get(top), top::toString);
    plan();
    melt();
    var melted = solved(world.solve());
    assertArrayEquals(bytes(bare), bytes(melted));
    assertArrayEquals(store(bare), store(melted));
  }

  private void melt() {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        var top = new Position(x, surface(x, z), z);
        if (at(top).equals("minecraft:snow")) {
          set(top, Ground.AIR);
          unmark(new Position(x, top.y() - 1, z));
        }
      }
    }
  }

  /// Planting turned on after cover came wants some of the same cells.
  @ParameterizedTest
  @ValueSource(strings = {"snow", "grass", "poppy"})
  void plantingOverCoverEndsAtTheFirstGround(String kind) throws Exception {
    for (int x = 0; x <= 10; x += 10) {
      for (int z = 0; z <= 10; z++) {
        world.captureState(new Position(x, 6, z), originalState("minecraft:dandelion"));
      }
    }
    world.replantNothing();
    raise(false, 8);
    plan();
    world.replantMatching();
    for (var cell : plantedCells()) {
      coverColumn(kind, new Position(cell.x(), cell.y() - 1, cell.z()));
    }

    plan();
    drop();
    plan();

    assertFirstGround();
  }

  /// A planting takes the snow's place, so the block under it is written without the snow's mark.
  @Test
  void blockUnderAPlantingThatReplacesSnowKeepsNoMark() throws Exception {
    for (int x = 0; x <= 10; x += 10) {
      for (int z = 0; z <= 10; z++) {
        world.captureState(new Position(x, 6, z), originalState("minecraft:dandelion"));
      }
    }
    world.replantNothing();
    raise(false, 8);
    plan();
    world.replantMatching();
    var wanted = plantedCells();
    for (var cell : wanted) {
      coverColumn("snow", new Position(cell.x(), cell.y() - 1, cell.z()));
    }

    var states = written(solved(world.solve()));

    for (var cell : wanted) {
      assertEquals("minecraft:dandelion", states.get(cell).block(), cell::toString);
      var below = new Position(cell.x(), cell.y() - 1, cell.z());
      assertEquals(originalState("minecraft:grass_block"), states.get(below), below::toString);
    }
  }

  /// Where the solve would plant. Looking at a proposal drops what was accepted, which goes back.
  private List<Position> plantedCells() throws Exception {
    var accepted = world.accepted();
    var planted = new ArrayList<Position>();
    world
        .apply(solved(world.solve()))
        .forEach((cell, block) -> {
          if (block.equals("minecraft:dandelion")) {
            planted.add(cell);
          }
        });
    world.acceptProposal(accepted);
    assertFalse(planted.isEmpty());
    return planted;
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  private static byte[] store(Solution solution) {
    var data = solution.storeFiles().getFirst().data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  /// The grass around the pad turns to podzol, so the solve gives the pad that surface too. What
  /// stands on the old surface goes with it.
  @Test
  void coverGoesWhenTheSurfaceUnderItChanges() throws Exception {
    raise(false, 6);
    plan();
    cover("grass");
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        if (world.block(x, 7, z).equals(Ground.AIR) && world.block(x, 6, z).equals(Ground.AIR)) {
          world.captureState(new Position(x, 5, z), originalState("minecraft:podzol"));
        }
      }
    }
    var solution = solved(world.solve());

    var changes = world.apply(solution);

    assertEquals("minecraft:podzol", changes.get(new Position(5, 6, 5)), changes::toString);
    assertEquals(Ground.AIR, changes.get(ON_PAD), changes::toString);
  }

  @ParameterizedTest
  @ValueSource(strings = {"snow", "grass", "poppy"})
  void plantOnNaturalGroundIsBroughtBack(String kind) throws Exception {
    plantNatural(6, originalState("minecraft:" + kind));
    raise(false, 6);
    plan();
    cover("grass");
    raise(false, 8);
    plan();

    drop();
    plan();

    assertFirstGround();
  }

  /// The cell over the first top held the upper half of tall grass, which the first plan cleared.
  @ParameterizedTest
  @ValueSource(strings = {"snow", "grass"})
  void coverWhereAPlantWasClearedEndsWithThePlantBack(String kind) throws Exception {
    plantNatural(6, tall("lower"));
    plantNatural(7, tall("upper"));
    raise(false, 6);
    plan();
    coverColumn(kind, new Position(5, 6, 5));
    // The same design removes what now stands where the tall grass did.
    plan();
    assertEquals(Ground.AIR, at(ON_PAD));
    coverColumn(kind, new Position(5, 6, 5));
    raise(false, 8);
    plan();

    drop();
    plan();

    assertFirstGround();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone_bricks", "minecraft:torch", "minecraft:oak_fence"})
  void blockBuiltOnFinishedGroundStopsTheRaise(String built) throws Exception {
    raise(false, 6);
    plan();
    set(ON_PAD, built);
    raise(false, 8);

    var stop = stop();

    assertTrue(stop.reason().contains(built), stop::reason);
  }

  /// Where the plan put a block, a plant in its place is a change like any other.
  @Test
  void plantInThePlaceOfAFilledBlockStopsTheSolve() throws Exception {
    raise(false, 8);
    plan();
    var top = new Position(5, 8, 5);
    set(top, "minecraft:grass");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertEquals(Ground.cell(5, 8, 5), stop.box());
  }

  /// The surface of an excavation was never air, so what appears on it is still refused.
  @Test
  void coverOnAnExcavatedSurfaceStillStopsTheSolve() throws Exception {
    world.raisedPadAt(5, 3);
    plan();
    set(new Position(5, 4, 5), "minecraft:grass");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertEquals(Ground.cell(5, 4, 5), stop.box());
  }

  /// A structure finds the snow and claims the cell. The earthwork under it still takes the cell to
  /// have been empty.
  @Test
  void structureAndEarthworkAgreeOnTheCellUnderTheSnow() throws Exception {
    raise(false, 6);
    plan();
    cover("snow");
    var snow = originalState("minecraft:snow");
    // The structure takes the snow's place, and the grass below loses its mark.
    set(ON_PAD, "minecraft:stone_bricks");
    set(new Position(5, 6, 5), "minecraft:grass_block");
    fit(Formation.builder().hold(5, 5, 7, 7, snow));
    plan();
    world.removePads();
    plan();
    fit(Formation.builder().giveBack(5, 5, 7, 7, snow));

    plan();

    assertEquals(Ground.AIR, at(ON_PAD));
  }

  private void fit(Formation.Builder formation) throws Exception {
    world.fitFormations(world.registerFormation("pier", formation));
  }

  /// The snow left the cells of a fitted formation's clearance, which the formation holds empty.
  @Test
  void coverInTheClearanceOfAFormationIsRemoved() throws Exception {
    world.allowSlopes(1);
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, 7, 2);
      }
    }
    fit(formation);
    plan();
    cover("snow");

    var changes = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, changes.get(new Position(5, 8, 5)), changes::toString);
  }

  @Test
  void clearingAllVegetationTakesTheCover() throws Exception {
    raise(false, 6);
    world.clearAllVegetation();
    plan();
    cover("grass");

    var changes = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, changes.get(ON_PAD), changes::toString);
  }

  /// A structure holds the top of the pad as it is. Removing the pad leaves that block, so what
  /// stands on it stays too.
  @Test
  void coverOnACellThatAStructureHoldsStays() throws Exception {
    raise(false, 6);
    plan();
    var grass = originalState("minecraft:grass_block");
    fit(Formation.builder().hold(5, 5, 6, 6, grass));
    plan();
    cover("grass");
    world.removePads();

    plan();

    assertEquals("minecraft:grass", at(ON_PAD));
  }

  @Test
  void onlyWhatStandsOnTheBlockBelowIsCover() {
    for (var block : List.of("snow", "grass", "tall_grass", "moss_carpet", "cactus")) {
      assertTrue(GroundCover.stands("minecraft:" + block), block);
    }
    var hanging = List.of("spore_blossom", "glow_lichen", "hanging_roots", "cave_vines");
    for (var block : hanging) {
      assertFalse(GroundCover.stands("minecraft:" + block), block);
    }
    for (var block : List.of("lily_pad", "torch", "oak_leaves", "vine")) {
      assertFalse(GroundCover.stands("minecraft:" + block), block);
    }
    assertFalse(GroundCover.stands("example:grass"));
  }

  /// A structure's paving lies flush with the top of the pad and snow falls on both. The snow on
  /// the paving is left where it is, and the paving and the pad go later without it.
  @Test
  void snowOnAStructuresBlockIsLeftAndIsNoPartOfTheFirstGround() throws Exception {
    var grass = originalState("minecraft:grass_block");
    raise(false, 6);
    plan();
    fit(Formation.builder().hold(5, 5, 6, 6, grass));
    set(new Position(5, 6, 5), "minecraft:stone_bricks");
    plan();
    cover("snow");
    assertEquals("minecraft:snow", at(ON_PAD));

    plan();
    assertEquals("minecraft:snow", at(ON_PAD));
    melt();
    plan();
    fit(Formation.builder().giveBack(5, 5, 6, 6, grass));
    plan();
    world.fitNothing();
    plan();
    drop();
    plan();

    assertFirstGround();
  }

  /// A structure is built into the snowed-on top, and so finds the snow in the cell it takes.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void structureBuiltIntoSnowLeavesNoSnowInTheFirstGround(boolean takesTheTopBlock)
      throws Exception {
    var grass = originalState("minecraft:grass_block");
    var snow = originalState("minecraft:snow");
    raise(false, 6);
    plan();
    cover("snow");
    var held = Formation.builder().hold(5, 5, 7, 7, snow);
    var given = Formation.builder().giveBack(5, 5, 7, 7, snow);
    if (takesTheTopBlock) {
      held.hold(5, 5, 6, 6, grass);
      given.giveBack(5, 5, 6, 6, grass);
      set(new Position(5, 6, 5), "minecraft:stone_bricks");
    }
    set(ON_PAD, "minecraft:stone_bricks");
    unmark(new Position(5, 6, 5));
    fit(held);
    plan();
    melt();
    raise(false, 8);
    plan();
    fit(given);
    plan();
    world.fitNothing();
    plan();
    drop();
    plan();

    assertFirstGround();
  }

  /// The plants' lower halves stand where the upper half of natural tall grass was cleared, or
  /// where a lowered pad emptied a cell. History takes those back, so the upper halves go too.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void twoBlockPlantWithItsFootInATrackedCellGoesWhole(boolean isLowered) throws Exception {
    if (isLowered) {
      raise(false, 7);
      plan();
    } else {
      plantNatural(6, tall("lower"));
      plantNatural(7, tall("upper"));
    }
    raise(false, 6);
    plan();
    coverColumn("tall_grass", new Position(5, 6, 5));

    plan();
    assertEquals(Ground.AIR, at(ON_PAD));
    assertEquals(Ground.AIR, at(new Position(5, 8, 5)));
    drop();
    plan();

    assertFirstGround();
  }

  /// The upper half stands where history emptied a cell, and the lower half does not.
  @Test
  void twoBlockPlantWithItsTopInATrackedCellGoesWhole() throws Exception {
    plantNatural(8, originalState("minecraft:grass"));
    raise(false, 6);
    plan();
    coverColumn("tall_grass", new Position(5, 6, 5));

    plan();

    assertEquals(Ground.AIR, at(ON_PAD));
    assertEquals(Ground.AIR, at(new Position(5, 8, 5)));
  }

  /// The pad was lowered, and the cell over it is still one that history tracks. The snow there
  /// goes with the next solve, and the block under it is written bare.
  @Test
  void snowInACellThatHistoryStillTracksIsRemoved() throws Exception {
    raise(false, 8);
    plan();
    raise(false, 6);
    plan();
    cover("snow");
    var solution = solved(world.solve());

    var states = written(solution);
    var changes = world.apply(solution);

    assertEquals(Ground.AIR, changes.get(ON_PAD), changes::toString);
    var top = new Position(5, 6, 5);
    assertEquals(originalState("minecraft:grass_block"), states.get(top), top::toString);
  }

  /// History took back the upper half of the tall grass here, and a structure then held the pad's
  /// own block under it. The block is the structure's now, so the earthwork does not take the snow
  /// off it.
  @Test
  void snowInATrackedCellOverAStructuresBlockIsNotTaken() throws Exception {
    plantNatural(6, tall("lower"));
    plantNatural(7, tall("upper"));
    raise(false, 6);
    plan();
    fit(Formation.builder().hold(5, 5, 6, 6, originalState("minecraft:grass_block")));
    plan();
    coverColumn("snow", new Position(5, 6, 5));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    assertEquals(Ground.cell(5, 7, 5), stop.box());
  }

  /// A structure's paving is a grass block, which snow marks. The earthwork writes nothing in the
  /// held cell, so its solve is the same as without the snow.
  @Test
  void snowOnAStructuresGrassLeavesTheSolveAsItWas() throws Exception {
    var grass = originalState("minecraft:grass_block");
    raise(false, 6);
    plan();
    fit(Formation.builder().hold(5, 5, 6, 6, grass));
    plan();
    var bare = solved(world.solve());
    coverColumn("snow", new Position(5, 6, 5));

    var covered = solved(world.solve());

    assertArrayEquals(bytes(bare), bytes(covered));
    assertArrayEquals(store(bare), store(covered));
  }

  /// The excavation recorded the whole column, with nothing over the grass. A flower planted there
  /// after the ground is back, or snow that falls on it, is as much part of that ground as before.
  @ParameterizedTest
  @ValueSource(strings = {"poppy", "snow"})
  void coverOnNaturalGroundThatWasRecordedBareComesBack(String kind) throws Exception {
    world.raisedPadAt(5, 3);
    plan();
    drop();
    plan();
    var cell = new Position(5, 6, 5);
    coverColumn(kind, new Position(5, 5, 5));
    first.put(cell, world.state(cell));

    raise(false, 8);
    plan();
    drop();
    plan();

    assertFirstGround();
  }

  /// The grass under the snow is what the excavation recorded, but a structure holds it now.
  @Test
  void snowOnNaturalGroundThatAStructureHoldsIsNoPartOfTheFirstGround() throws Exception {
    var grass = originalState("minecraft:grass_block");
    world.raisedPadAt(5, 3);
    plan();
    drop();
    plan();
    fit(Formation.builder().hold(5, 5, 5, 5, grass));
    coverColumn("snow", new Position(5, 5, 5));
    var cell = new Position(5, 6, 5);

    raise(false, 8);
    plan();
    drop();
    plan();

    assertEquals(Ground.AIR, at(cell));
  }

  /// A formation at `top` over an opening two blocks high in the stone below it. The solve records
  /// the columns over the opening and, at natural grade, writes nothing on the ground there.
  private void tunnelUnder(int top) throws Exception {
    world.allowSlopes(9);
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, 0);
      }
    }
    for (int z = 4; z <= 6; z++) {
      formation.opening(5, z, 1, 2);
    }
    fit(formation);
  }

  @Test
  void snowOnNaturalGroundOverATunnelSurvivesADroppedDesign() throws Exception {
    var top = new Position(5, 5, 5);
    var over = new Position(5, 6, 5);
    tunnelUnder(5);
    plan();
    coverColumn("snow", top);
    tunnelUnder(8);
    plan();

    drop();
    plan();

    assertEquals("minecraft:snow", at(over));
    assertEquals(SNOWY, world.state(top));
    solved(world.solve());
    raise(false, 8);
    plan();
  }

  /// The column was recorded with short grass in it, and bone meal then grew that into tall grass.
  /// Its upper half stands where nothing was, on natural ground, so it is part of that ground.
  @Test
  void grassThatGrewTallOnNaturalGroundComesBackWhole() throws Exception {
    world.captureState(new Position(5, 6, 5), originalState("minecraft:grass"));
    tunnelUnder(5);
    plan();
    coverColumn("tall_grass", new Position(5, 5, 5));
    tunnelUnder(8);
    plan();

    drop();
    plan();

    assertEquals(tall("lower"), world.state(new Position(5, 6, 5)));
    assertEquals(tall("upper"), world.state(ON_PAD));
  }

  @Test
  void plantOnNaturalGroundOverATunnelIsLeftAsItIs() throws Exception {
    var over = new Position(5, 6, 5);
    tunnelUnder(5);
    plan();
    set(over, "minecraft:poppy");

    var changes = world.apply(solved(world.solve()));

    assertEquals(null, changes.get(over), changes::toString);
  }

  /// `clear = all` clears nothing in a fitted column, so grass that grows on a formation stays.
  @Test
  void clearingAllVegetationLeavesTheCoverOfAFittedColumn() throws Exception {
    world.clearAllVegetation();
    raise(true, 6);
    plan();
    set(ON_PAD, "minecraft:grass");

    var changes = world.apply(solved(world.solve()));

    assertEquals(null, changes.get(ON_PAD), changes::toString);
  }

  /// A structure that finds snow on the platform holds that cell and builds there. The cell's claim
  /// says what it found, so the earthwork takes the snow as come since, and does not record the
  /// structure's block as ground to bring back.
  @Test
  void cellThatAStructureFoundSnowInIsNotRecorded() throws Exception {
    raise(true, 6);
    plan();
    set(ON_PAD, "minecraft:stone_bricks");
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, 6, 0);
      }
    }
    fit(formation.hold(5, 5, 7, 7, originalState("minecraft:snow")));

    var solution = solved(world.solve());

    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store(solution)), 0, 12);
    assertFalse(history.columns.get(Ground.key(5, 5)).writes().containsKey((int) ON_PAD.y()));
  }

  /// The survey asks about every plant in the Areas and reads none of their states, so what grows
  /// on natural ground does not make a solution stale. Here one column has history and one has not.
  @Test
  void plantsOnNaturalGroundAreNoInputsOfTheSolve() throws Exception {
    world.raisedPadAt(5, 3);
    plan();
    drop();
    plan();
    var plants = List.of(new Position(5, 6, 5), new Position(5, 7, 5), new Position(0, 6, 0));
    plants.forEach(cell -> set(cell, "minecraft:sugar_cane"));
    world.forgetStateReads();

    solved(world.solve());

    for (var cell : plants) {
      assertFalse(world.exactStateReads().contains(cell), cell::toString);
    }
  }

  private static final Position FLOWER = new Position(5, 6, 5);

  /// Every column under the pad and around it.
  private void snowOnTheGround() {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        coverColumn("snow", new Position(x, surface(x, z), z));
      }
    }
  }

  /// Accepts a solve and leaves its plan unrun.
  private Solution acceptOnly() {
    var solution = solved(world.solve());
    world.acceptProposal(solution);
    return solution;
  }

  /// A formation at the natural level with room over it, which clears the plants of its columns and
  /// writes no ground.
  private void flatPad() throws Exception {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, CapturedWorld.GRASS_TOP, 1);
      }
    }
    fit(formation);
  }

  private void assertNotRecorded(Position cell) {
    var store = store(solved(world.solve()));
    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store), 0, 12);
    var column = history.columns.get(Ground.key((int) cell.x(), (int) cell.z()));
    assertTrue(column == null || !column.writes().containsKey((int) cell.y()), cell::toString);
  }

  /// The ground is back under a dropped design, or under one that was lowered to the natural level.
  /// The snow that falls on it then is first ground, as it is where no design has been.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void snowOnGroundThatWasGivenBackIsFirstGround(boolean isLowered) throws Exception {
    raise(false, 8);
    plan();
    if (isLowered) {
      raise(false, 5);
    } else {
      drop();
    }
    plan();
    first.clear();
    snowOnTheGround();

    assertNotRecorded(FLOWER);
    raise(false, 8);
    plan();
    drop();
    plan();

    assertEquals("minecraft:snow", at(FLOWER));
  }

  @ParameterizedTest
  @ValueSource(strings = {"poppy", "oak_log"})
  void snowWhereAFlatPadClearedAPlantGoesAndThePlantComesBack(String kind) throws Exception {
    world.captureState(FLOWER, originalState("minecraft:" + kind));
    flatPad();
    plan();
    assertEquals(Ground.AIR, at(FLOWER));
    coverColumn("snow", new Position(5, 5, 5));

    plan();

    assertEquals(Ground.AIR, at(FLOWER));
    drop();
    plan();
    assertEquals("minecraft:" + kind, at(FLOWER));
  }

  /// The snow cannot show that the flower was put back, so the record stays and puts it there.
  @Test
  void snowOverAFlowerThatHasNotComeBackYetKeepsItsRecord() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    drop();
    acceptOnly();
    coverColumn("snow", new Position(5, 5, 5));

    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
  }

  /// The design cleared the cell and history saw it empty before the restoration was solved. Air
  /// there can be the plan that has not run, so the flower stays to be put back.
  @Test
  void emptyCellThatAFlowerHasNotComeBackToKeepsItsRecord() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    drop();
    acceptOnly();

    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
  }

  @Test
  void flowerPlantedOnGivenBackGroundStays() throws Exception {
    raise(false, 8);
    plan();
    drop();
    plan();
    set(FLOWER, "minecraft:poppy");

    raise(false, 8);
    plan();
    drop();
    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
  }

  /// What the player planted where a dropped design gave a flower back is the ground from then on.
  @Test
  void anotherFlowerOnGivenBackGroundTakesTheFirstOnesPlace() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    drop();
    plan();
    set(FLOWER, "minecraft:dandelion");

    flatPad();
    plan();
    assertEquals(Ground.AIR, at(FLOWER));
    drop();
    plan();

    assertEquals("minecraft:dandelion", at(FLOWER));
  }

  /// The design still clears the cell, so reading it anew would remove what was planted there.
  @Test
  void flowerPlantedInACellThatTheDesignKeepsClearStillStops() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    set(FLOWER, "minecraft:dandelion");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A raise that has not run finds snow where it has air to fill, in a snowy place.
  @Test
  void snowBeforeAPlanRunsDoesNotStopTheNextSolve() throws Exception {
    raise(false, 8);
    acceptOnly();
    set(FLOWER, "minecraft:snow");

    plan();

    assertEquals("minecraft:stone", at(FLOWER));
  }

  /// The record cannot show whether the plan ran, so an empty cell may still be owed its plant,
  /// also where a player picked it. A flower picked after a solve has seen it back stays picked.
  /// Snow that goes stays gone.
  @ParameterizedTest
  @CsvSource({"poppy, minecraft:poppy", "snow, minecraft:air"})
  void pickedFlowerComesBackUntilASolveHasSeenItBack(String kind, String back) throws Exception {
    world.captureState(FLOWER, originalState("minecraft:" + kind));
    raise(false, 8);
    plan();
    drop();
    plan();
    set(FLOWER, Ground.AIR);

    plan();

    assertEquals(back, at(FLOWER));
    plan();
    set(FLOWER, Ground.AIR);
    plan();
    assertEquals(Ground.AIR, at(FLOWER));
  }

  @ParameterizedTest
  @CsvSource({"poppy, minecraft:poppy", "snow, minecraft:air"})
  void flowerThatGoesBeforeThePlanRunsComesBack(String kind, String back) throws Exception {
    world.captureState(FLOWER, originalState("minecraft:" + kind));
    raise(false, 8);
    acceptOnly();
    set(FLOWER, Ground.AIR);

    plan();
    drop();
    plan();

    assertEquals(back, at(FLOWER));
  }

  @Test
  void snowThatMeltsBeforeThePlanRunsDoesNotStopTheNextSolve() throws Exception {
    snowOnTheGround();
    raise(false, 8);
    acceptOnly();
    melt();

    plan();
    drop();
    plan();

    assertEquals(Ground.AIR, at(FLOWER));
    assertEquals(originalState("minecraft:grass_block"), world.state(new Position(5, 5, 5)));
  }

  /// Tall grass stood where the platform is, and snow lies where its upper half was. The dropped
  /// design's plan has not run when a design removes that snow.
  @Test
  void snowWhereTheUpperHalfOfTallGrassWasCanBeRemovedBeforeItComesBack() throws Exception {
    plantNatural(6, tall("lower"));
    plantNatural(7, tall("upper"));
    raise(false, 6);
    plan();
    coverColumn("snow", new Position(5, 6, 5));
    drop();
    acceptOnly();

    raise(false, 4);
    plan();

    assertEquals(Ground.AIR, at(ON_PAD));
    drop();
    plan();
    assertFirstGround();
  }

  /// A plan runs in stages. The cells over a block that is still there to remove hold cover on the
  /// earthwork's own block, so their records stay and the plan clears them.
  @Test
  void snowOverABlockNotYetRemovedGoesWithIt() throws Exception {
    raise(false, 8);
    plan();
    raise(false, 6);
    plan();
    drop();
    acceptOnly();
    coverColumn("snow", new Position(5, 6, 5));

    var changes = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, changes.get(ON_PAD), changes::toString);
  }

  /// What the earthwork planted is in its history, so it stays the earthwork's own even where the
  /// ground under it is back to what was there first.
  @Test
  void plantingOverGroundThatWasDugBackIsStillTheEarthworks() throws Exception {
    for (int x = 0; x <= 10; x += 10) {
      for (int z = 0; z <= 10; z++) {
        world.captureState(new Position(x, 6, z), originalState("minecraft:dandelion"));
      }
    }
    world.replantNothing();
    raise(false, 8);
    plan();
    world.replantMatching();
    var planted = plantedCells();
    plan();
    for (var cell : planted) {
      for (int y = 5; y < cell.y(); y++) {
        var under = new Position(cell.x(), y, cell.z());
        set(under, first.getOrDefault(under, world.state(under)));
      }
    }

    plan();
    drop();
    plan();

    assertFirstGround();
  }

  /// The design still fills the cell, and history has seen its fill there. Air or another plant
  /// there is a change that someone made, and the flower's record stays.
  @ParameterizedTest
  @CsvSource({"air, 2", "dandelion, 2", "dandelion, 1"})
  void fillThatWasDugOutStillStops(String found, int solves) throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    raise(false, 8);
    for (int i = 0; i < solves; i++) {
      plan();
    }
    set(FLOWER, "minecraft:" + found);
    // The block under it is back to what was there first.
    set(new Position(5, 5, 5), "minecraft:grass_block");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// Only snow falls where a tree was felled. Anything planted there would be lost to the log that
  /// the design gives back.
  @Test
  void flowerWhereALogWasFelledStillStops() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:oak_log"));
    flatPad();
    plan();
    set(FLOWER, "minecraft:dandelion");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// The upper half of the plant that the design cleared is still empty, as it was left. Forgetting
  /// the lower cell alone would later put that half back over the flower.
  @Test
  void flowerWhereADesignClearedATallPlantStillStops() throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    world.captureState(FLOWER, tall("lower"));
    world.captureState(upper, tall("upper"));
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, CapturedWorld.GRASS_TOP, 2);
      }
    }
    fit(formation);
    plan();
    assertEquals(Ground.AIR, at(upper));
    set(FLOWER, "minecraft:poppy");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A tall plant came back with the dropped design and then broke, with or without snow falling
  /// where it stood. It comes back once, both halves.
  @ParameterizedTest
  @ValueSource(strings = {"air", "snow"})
  void givenBackTallPlantThatBrokeComesBack(String lower) throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    breakAGivenBackTallPlant(upper);
    set(FLOWER, "minecraft:" + lower);

    plan();

    assertEquals(tall("lower"), world.state(FLOWER));
    assertEquals(tall("upper"), world.state(upper));
  }

  /// A player took a tall plant that had been given back and put a flower in its lower cell. The
  /// flower has that cell, and the empty upper one is forgotten with it.
  @Test
  void flowerWhereAGivenBackTallPlantStoodStays() throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    breakAGivenBackTallPlant(upper);
    set(FLOWER, "minecraft:poppy");

    raise(false, 8);
    plan();
    drop();
    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
    assertEquals(Ground.AIR, at(upper));
  }

  /// The upper cell is not empty, so the lower one cannot be forgotten alone.
  @Test
  void flowerUnderABlockWhereAGivenBackTallPlantStoodStillStops() throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    breakAGivenBackTallPlant(upper);
    set(FLOWER, "minecraft:poppy");
    set(upper, "minecraft:stone_bricks");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A structure claims the upper cell, so that cell keeps its record and the lower one with it.
  @Test
  void flowerUnderAStructuresCellWhereATallPlantStoodStillStops() throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    breakAGivenBackTallPlant(upper);
    set(FLOWER, "minecraft:poppy");
    fit(Formation.builder().hold(5, 5, 7, 7, originalState(Ground.AIR)));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A formation of one layer records only the lower half, so nothing is left to come back over the
  /// flower.
  @Test
  void flowerWhereTheOnlyRecordedHalfWasStays() throws Exception {
    var upper = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    world.captureState(FLOWER, tall("lower"));
    world.captureState(upper, tall("upper"));
    flatPad();
    plan();
    set(upper, Ground.AIR);
    drop();
    plan();
    set(FLOWER, "minecraft:poppy");

    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
    assertEquals(Ground.AIR, at(upper));
  }

  private void breakAGivenBackTallPlant(Position upper) throws Exception {
    world.captureState(FLOWER, tall("lower"));
    world.captureState(upper, tall("upper"));
    raise(false, 8);
    plan();
    plan();
    drop();
    plan();
    assertEquals(tall("upper"), world.state(upper));
    set(upper, Ground.AIR);
    set(FLOWER, Ground.AIR);
  }

  /// The cells that the first ground holds a plant or log in, which the pad clears.
  private Map<Position, BlockState> captureOwed(String kind) {
    var owed = new LinkedHashMap<Position, BlockState>();
    if (kind.equals("tall_grass")) {
      owed.put(FLOWER, tall("lower"));
      owed.put(new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z()), tall("upper"));
    } else {
      owed.put(FLOWER, originalState("minecraft:" + kind));
    }
    owed.forEach(world::captureState);
    return owed;
  }

  private void clearingPad() throws Exception {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, CapturedWorld.GRASS_TOP, 2);
      }
    }
    fit(formation);
  }

  private void assertHolds(Map<Position, BlockState> owed) {
    owed.forEach((cell, state) -> assertEquals(state, world.state(cell), cell::toString));
  }

  /// Snow that a solve saw over a cleared plant is its witness. When it melts, the plant has still
  /// not been put back, whatever was solved in between.
  @ParameterizedTest
  @CsvSource({
    "poppy, drop", "oak_log, drop", "tall_grass, drop",
    "poppy, fill", "oak_log, fill", "tall_grass, fill",
    "poppy, same", "oak_log, same", "tall_grass, same",
    "poppy, run", "oak_log, run", "tall_grass, run",
  })
  void plantUnderSnowThatMeltsComesBack(String kind, String then) throws Exception {
    var owed = captureOwed(kind);
    clearingPad();
    plan();
    set(FLOWER, "minecraft:snow");
    switch (then) {
      case "drop" -> {
        drop();
        acceptOnly();
      }
      case "fill" -> {
        drop();
        raise(false, 8);
        acceptOnly();
      }
      case "same" -> acceptOnly();
      default -> {
        drop();
        plan();
      }
    }
    melt();

    plan();
    drop();
    plan();
    plan();

    assertHolds(owed);
  }

  /// A rollback can leave a given back cell empty.
  @ParameterizedTest
  @ValueSource(strings = {"poppy", "tall_grass"})
  void plantComesBackAfterARaiseOverItIsRolledBack(String kind) throws Exception {
    var owed = captureOwed(kind);
    clearingPad();
    plan();
    drop();
    raise(false, 8);
    var raised = plan();
    drop();
    acceptOnly();
    rollBack(raised);

    plan();
    plan();

    assertHolds(owed);
  }

  /// An older plan that clears the plant runs after a newer solve that raises the ground over it.
  @ParameterizedTest
  @ValueSource(strings = {"poppy", "tall_grass"})
  void plantComesBackAfterAnOlderPlanRuns(String kind) throws Exception {
    var owed = captureOwed(kind);
    clearingPad();
    var older = solved(world.solve());
    var changes = world.apply(older);
    world.acceptProposal(older);
    drop();
    raise(false, 8);
    acceptOnly();
    changes.forEach(this::set);

    plan();
    drop();
    plan();

    assertHolds(owed);
  }

  /// A log is not a plant that may be picked: where a rollback leaves its cell empty, the solve
  /// stops until the log is back.
  @Test
  void airWhereARolledBackRaiseLeftNoLogStillStops() throws Exception {
    var owed = captureOwed("oak_log");
    clearingPad();
    plan();
    drop();
    raise(false, 8);
    var raised = plan();
    drop();
    acceptOnly();
    rollBack(raised);

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
    set(FLOWER, "minecraft:oak_log");
    plan();
    assertHolds(owed);
  }

  /// The history has not seen the raised ground, so a block dug out of it reads like a plan that
  /// never ran. The solve fills it again, and the plant under it is not forgotten.
  @ParameterizedTest
  @CsvSource({"poppy, 1", "tall_grass, 1", "poppy, 2"})
  void plantComesBackAfterABlockIsDugOutOfAOneHighPad(String kind, int height) throws Exception {
    var owed = captureOwed(kind);
    raise(false, 5 + height);
    plan();
    set(FLOWER, Ground.AIR);

    plan();
    drop();
    plan();

    assertHolds(owed);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void airWhereAGivenBackLogOrLeafStoodStillStops(int height) throws Exception {
    var leaves = new Position(FLOWER.x(), FLOWER.y() + 1, FLOWER.z());
    world.captureState(FLOWER, originalState("minecraft:oak_log"));
    world.captureState(leaves, leaf(1));
    raise(false, 8);
    plan();
    drop();
    plan();
    set(new Position(FLOWER.x(), FLOWER.y() + height, FLOWER.z()), Ground.AIR);

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  @Test
  void flowerPlantedWhereGivenBackSnowWasStays() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:snow"));
    raise(false, 8);
    plan();
    drop();
    plan();
    set(FLOWER, "minecraft:poppy");

    raise(false, 8);
    plan();
    drop();
    plan();

    assertEquals("minecraft:poppy", at(FLOWER));
  }

  /// The block under the cell has the same ID as the first ground there and another state, so it is
  /// not the first ground.
  @Test
  void plantOverGroundInAnotherStateStillStops() throws Exception {
    var under = new Position(5, 5, 5);
    world.captureState(under, deepslate("y"));
    world.captureState(FLOWER, originalState("minecraft:snow"));
    flatPad();
    plan();
    drop();
    plan();
    world.captureState(under, deepslate("x"));
    set(FLOWER, "minecraft:poppy");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  private static BlockState deepslate(String axis) {
    return new BlockState("minecraft:deepslate", Map.of("axis", axis));
  }

  /// A structure's cell higher in the column says nothing about the ground.
  @Test
  void snowOnGivenBackGroundBelowAStructureIsFirstGround() throws Exception {
    raise(false, 8);
    plan();
    drop();
    plan();
    fit(Formation.builder().hold(5, 5, 10, 10, originalState(Ground.AIR)));
    set(FLOWER, "minecraft:snow");

    assertNotRecorded(FLOWER);
  }

  /// A rollback puts back snowed-on grass that the history did not see last. The snow that then
  /// melts takes only its mark.
  @Test
  void snowMarkThatGoesAfterARollbackDoesNotStopTheNextSolve() throws Exception {
    var ground = new Position(5, 5, 5);
    world.captureState(ground, SNOWY);
    raise(false, 8);
    var raised = plan();
    plan();
    rollBack(raised);
    set(ground, "minecraft:grass_block");

    plan();
    drop();
    plan();

    assertEquals(originalState("minecraft:grass_block"), world.state(ground));
  }

  /// The pad cleared snow that was there first, and deeper snow has fallen since. It is cover where
  /// a plant was, as snow counts as one, so the design goes on clearing the cell.
  @Test
  void deeperSnowWhereTheDesignClearedSnowStillGoes() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:snow"));
    flatPad();
    plan();
    plan();
    set(FLOWER, new BlockState("minecraft:snow", Map.of("layers", "3")));

    plan();

    assertEquals(Ground.AIR, at(FLOWER));
  }

  @Test
  void snowWhereAFlowerWasOverAStructuresBlockStillStops() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, CapturedWorld.GRASS_TOP, 1);
      }
    }
    fit(formation.hold(5, 5, 5, 5, originalState("minecraft:grass_block")));
    set(FLOWER, "minecraft:snow");

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A structure holds a cell that the design fills. Snow seen there is not what the earthwork left
  /// in it.
  @Test
  void snowInAHeldCellIsNotRecordedAsSeen() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    raise(false, 8);
    plan();
    set(new Position(5, 5, 5), "minecraft:grass_block");
    fit(Formation.builder().hold(5, 5, 6, 6, originalState(Ground.AIR)));
    set(FLOWER, "minecraft:snow");

    var solution = solved(world.solve());

    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store(solution)), 0, 12);
    var write = history.columns.get(Ground.key(5, 5)).writes().get((int) FLOWER.y());
    assertEquals("minecraft:poppy", write.witnessed().block());
  }

  /// The snow that was there first has fallen again where a design cleared it. Nothing has to be
  /// asked of the block under it, so that block is no input of the solve.
  @Test
  void snowThatWasThereFirstMakesNoInputOfTheBlockUnderIt() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:snow"));
    flatPad();
    plan();
    plan();
    coverColumn("snow", new Position(5, 5, 5));
    world.forgetStateReads();

    solved(world.solve());

    assertFalse(world.exactStateReads().contains(new Position(5, 5, 5)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"stone_bricks", "torch"})
  void blockBuiltOnGivenBackGroundStillStops(String built) throws Exception {
    raise(false, 8);
    plan();
    drop();
    plan();
    set(FLOWER, "minecraft:" + built);

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// The raised pad turned the grass into dirt, which the dropped design gave back.
  @Test
  void groundThatWasGivenBackAndDugOutStillStops() throws Exception {
    raise(false, 8);
    plan();
    plan();
    drop();
    plan();
    set(new Position(5, 5, 5), Ground.AIR);

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  @Test
  void snowOverABlockThatWasChangedStillStops() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    set(new Position(5, 5, 5), "minecraft:podzol");
    coverColumn("snow", new Position(5, 5, 5));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  /// A structure holds a cell that a dropped design gave back. What is there does not take away the
  /// record of the flower, which comes back once the structure has gone.
  @Test
  void cellThatAStructureClaimsKeepsItsRecord() throws Exception {
    world.captureState(FLOWER, originalState("minecraft:poppy"));
    flatPad();
    plan();
    drop();
    plan();
    fit(Formation.builder().hold(5, 5, 6, 6, originalState(Ground.AIR)));
    set(FLOWER, "minecraft:dandelion");

    var solution = solved(world.solve());

    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store(solution)), 0, 12);
    var column = history.columns.get(Ground.key(5, 5));
    assertEquals("minecraft:poppy", column.original((int) FLOWER.y()).block());
    assertTrue(column.writes().containsKey((int) FLOWER.y()));
  }

  @Test
  void snowInAGivenBackCellOverAStructuresBlockStillStops() throws Exception {
    raise(false, 8);
    plan();
    drop();
    plan();
    fit(Formation.builder().hold(5, 5, 5, 5, originalState("minecraft:grass_block")));
    coverColumn("snow", new Position(5, 5, 5));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  @Test
  void snowInADugCellStillStops() throws Exception {
    world.raisedPadAt(5, 3);
    plan();
    coverColumn("snow", new Position(5, 3, 5));

    var stop = stop();

    assertTrue(stop.reason().startsWith("This block changed since"), stop::reason);
  }

  private static BlockState leaf(int distance) {
    return new BlockState(
        "minecraft:oak_leaves",
        Map.of(
            "distance", Integer.toString(distance), "persistent", "false", "waterlogged", "false"));
  }

  /// A planted tree is no ground that cover can stay on.
  @Test
  void snowOnAPlantedTreeGoesAtTheNextSolve() throws Exception {
    for (int y = 6; y <= 8; y++) {
      world.captureState(new Position(4, y, 4), originalState("minecraft:oak_log"));
    }
    world.captureState(new Position(9, 6, 4), originalState("minecraft:oak_log"));
    world.captureState(new Position(9, 7, 4), leaf(1));
    world.setDefaultState(leaf(7));
    var formation = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      formation.column(5, z, 7, 0);
    }
    world.allowSlopes(1);
    fit(formation);
    world.replantMatching();
    plan();
    var planted = new Position(4, 8, 4);
    assertEquals("minecraft:oak_leaves", at(planted));
    // The game gives a leaf beside its log the distance that the solve expects there.
    set(planted, leaf(1));
    var over = new Position(4, 9, 4);
    set(over, "minecraft:snow");

    var changes = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, changes.get(over), changes::toString);
  }

  private static final Name SOLVED = new Name("solved");
  private static final StoreName STORE =
      new StoreName(java.util.Optional.of(new Name("grade")), "ground.aeground");

  private GroundHistory history() {
    return GroundHistory.open(world.problem(), SOLVED, STORE, List.of());
  }

  private void accept(GroundHistory history) throws IOException {
    var payload = ByteBuffer.wrap(new byte[] {1, 2, 3});
    StoreFile store = history.encode(payload);
    world.acceptProposal(new Solution(SOLVED, payload, "", List.of(), List.of(store)));
  }

  /// Snow that a dependent's solve saw over a cell it cleared is the witness of that cell. When it
  /// melts, the plant or log has still not been put back.
  @ParameterizedTest
  @CsvSource({"poppy, false", "poppy, true", "oak_log, false", "oak_log, true"})
  void dependentGivesBackAPlantThatItClearedAfterTheSnowMelts(String kind, boolean isSnowNatural)
      throws Exception {
    var cleared = new Position(5, 6, 5);
    var replaceable = new ArrayList<>(List.of("minecraft:poppy", "minecraft:oak_log"));
    if (isSnowNatural) {
      replaceable.add("minecraft:snow");
    }
    set(cleared, "minecraft:" + kind);
    var clearing = GroundHistory.open(world.problem(), SOLVED, STORE, replaceable);
    clearing.write(cleared, originalState(Ground.AIR));
    clearing.finish();
    accept(clearing);
    set(cleared, Ground.AIR);
    set(cleared, "minecraft:snow");
    var dropping = GroundHistory.open(world.problem(), SOLVED, STORE, replaceable);
    dropping.finish();
    accept(dropping);
    set(cleared, Ground.AIR);

    var removing = GroundHistory.open(world.problem(), SOLVED, STORE, replaceable);
    var restorations = removing.finish().restorations();
    accept(removing);
    var again = GroundHistory.open(world.problem(), SOLVED, STORE, replaceable).finish();

    for (var left : List.of(restorations, again.restorations())) {
      assertEquals(1, left.size(), left::toString);
      assertEquals("minecraft:" + kind, left.getFirst().original().block());
    }
  }

  /// A structure's own floor is finished ground too.
  @Test
  void dependentTakesTheCellUnderSnowOnItsFloorToHaveBeenEmpty() throws Exception {
    var floor = new Position(5, 6, 5);
    var built = history();
    built.write(floor, originalState("minecraft:dirt"));
    built.finish();
    accept(built);
    set(floor, "minecraft:dirt");
    set(ON_PAD, "minecraft:snow");

    var raised = history();
    assertEquals(Ground.AIR, raised.originalBlock(ON_PAD));
    raised.write(floor, originalState("minecraft:dirt"));
    raised.write(ON_PAD, originalState("minecraft:dirt"));
    raised.finish();
    accept(raised);
    set(ON_PAD, "minecraft:dirt");

    var removed = history().finish();

    var originals = new HashMap<Position, String>();
    removed.restorations().forEach(back -> originals.put(back.cell(), back.original().block()));
    assertEquals(Map.of(floor, Ground.AIR, ON_PAD, Ground.AIR), originals);
  }

  /// A structure with a footing under a room: what comes to grow or fall in the room is not the
  /// structure's own, so clearing the room returns it.
  @ParameterizedTest
  @CsvSource({"poppy, 1", "snow, 1", "oak_sapling, 1", "sugar_cane, 3"})
  void dependentClearsWhatCameToGrowInItsRoom(String kind, int height) throws Exception {
    var footing = new Position(5, 4, 5);
    var brick = originalState("minecraft:stone_bricks");
    var built = history();
    built.write(footing, brick);
    built.finish();
    accept(built);
    set(footing, brick);
    var room = new ArrayList<Position>();
    for (int y = 6; y < 6 + height; y++) {
      room.add(new Position(5, y, 5));
    }
    room.forEach(cell -> set(cell, "minecraft:" + kind));
    var next = history();
    next.write(footing, brick);

    var clears =
        VegetationClearing.plan(
            world.problem(),
            room,
            cell ->
                NaturalGround.vegetation().contains(at(cell))
                    && !next.originalBlock(cell).equals(at(cell)));

    assertEquals(room, clears.stream().map(VegetationClearing.Clear::cell).toList());
  }

  /// A flower that came after the structure's first solve is not one that it wrote: it may not
  /// write air over it, and a wall built there gives the flower back when it moves.
  @Test
  void dependentGivesBackAFlowerThatItsWallReplaced() throws Exception {
    var footing = new Position(5, 4, 5);
    var flower = new Position(5, 6, 5);
    var brick = originalState("minecraft:stone_bricks");
    var built = history();
    built.write(footing, brick);
    built.finish();
    accept(built);
    set(footing, brick);
    set(flower, "minecraft:poppy");
    var emptying = history();
    assertThrows(Refusal.class, () -> emptying.write(flower, originalState(Ground.AIR)));
    var walled = history();
    walled.write(footing, brick);
    walled.write(flower, brick);
    walled.finish();
    accept(walled);
    set(flower, brick);
    var moved = history();
    moved.write(footing, brick);

    var restorations = moved.finish().restorations();

    assertEquals(1, restorations.size(), restorations::toString);
    assertEquals(originalState("minecraft:poppy"), restorations.getFirst().original());
  }

  /// A dependent asks for the first ground as an earthwork does. Cover that came where nothing
  /// stood is no part of it only on a block that the dependent put there. A plant that history
  /// found stays, and a torch is no cover.
  @ParameterizedTest
  @CsvSource({
    // Block now under the cell, what history first found in it, what it holds now, first ground.
    "dirt, air, snow, air",
    "stone_bricks, air, snow, snow",
    "air, air, snow, snow",
    "dirt, poppy, poppy, poppy",
    "dirt, air, torch, torch",
  })
  void dependentTakesCoverToBeNewOnlyOnItsOwnBlock(
      String under, String found, String now, String expected) throws Exception {
    var floor = new Position(5, 6, 5);
    set(ON_PAD, "minecraft:" + found);
    var built = history();
    built.write(floor, originalState("minecraft:dirt"));
    built.finish();
    accept(built);
    set(floor, "minecraft:" + under);
    set(ON_PAD, "minecraft:" + now);

    assertEquals("minecraft:" + expected, history().originalBlock(ON_PAD));
  }

  /// In a cell that history tracks, cover is new only over a block that the dependent put there and
  /// that still stands.
  @ParameterizedTest
  @CsvSource({
    // What the dependent wrote on the grass block, what the cell holds now, whether snow is new.
    "dirt, dirt, true",
    "dirt, grass_block, false",
    "dirt, stone_bricks, false",
    "air, air, false",
  })
  void dependentTakesSnowInATrackedCellOnlyOnItsOwnBlock(String written, String now, boolean isNew)
      throws Exception {
    var floor = new Position(5, 5, 5);
    var over = new Position(5, 6, 5);
    var built = history();
    built.write(floor, originalState("minecraft:" + written));
    built.write(over, originalState(Ground.AIR));
    built.finish();
    accept(built);
    set(floor, "minecraft:" + now);
    set(over, "minecraft:snow");
    var next = history();

    if (isNew) {
      next.verifyPredecessor(over);
    } else {
      assertThrows(Refusal.class, () -> next.verifyPredecessor(over));
    }
  }
}
