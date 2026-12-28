package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.Map;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The ground under a block that a fitted structure holds keeps its state. A cell that the
/// structure only clears, keeps open or spills from is no such block.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A stand-in structure
/// asks for the nine columns around (5, 5) and holds one block over the middle one.
final class SoilUnderHeldBlocksTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState GRASS = originalState("minecraft:grass_block");
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final String SAND = "minecraft:sand";

  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void allowSteepSides() {
    world.allowSlopes(1);
  }

  private static Formation.Builder platform(int top) {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, 0);
      }
    }
    return formation;
  }

  private void fit(Formation.Builder formation) throws IOException {
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  private Map<Position, String> changed(Formation.Builder formation) throws Exception {
    fit(formation);
    var changed = world.apply(solved(world.solve()));
    world.clearAcceptedSolution();
    return changed;
  }

  private String after(Map<Position, String> changed, int x, int y) {
    return changed.getOrDefault(new Position(x, y, 5), world.block(x, y, 5));
  }

  @Test
  void noSoilIsLaidUnderABlockAndTheColumnBesideItGetsItsSoil() throws Exception {
    var changed = changed(platform(3).hold(5, 5, 4, 4, originalState("minecraft:dirt")));

    assertEquals("minecraft:stone", after(changed, 5, 3));
    assertEquals("minecraft:stone", after(changed, 5, 2));
    assertEquals("minecraft:grass_block", after(changed, 4, 3));
    assertEquals("minecraft:dirt", after(changed, 4, 2));
  }

  @Test
  void aPassageElsewhereLeavesTheSoilUnderABlockAsItWas() throws Exception {
    var formation = platform(3).hold(5, 5, 4, 4, originalState("minecraft:dirt"));
    formation.hold(0, 0, 1, 1, originalState("minecraft:stone")).keepOpen(0, 0, 1, 1);

    var changed = changed(formation);

    assertEquals("minecraft:stone", after(changed, 5, 3));
    assertEquals("minecraft:stone", after(changed, 5, 2));
  }

  @Test
  void aBlockWithAirUnderItBearsOnNothing() throws Exception {
    var changed = changed(platform(3).hold(5, 5, 5, 5, GRASS));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
  }

  @Test
  void aClearedCellBearsOnNothing() throws Exception {
    var dirt = originalState("minecraft:dirt");

    var changed = changed(platform(3).clear(5, 5, 4, 4, dirt));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
  }

  @Test
  void aSpillBearsOnNothing() throws Exception {
    var dirt = originalState("minecraft:dirt");

    var changed = changed(platform(3).hold(5, 5, 4, 4, dirt).spill(5, 5, 4, 4));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
  }

  /// One structure clears the cell and another writes a block into it, which is what stands there.
  @Test
  void aCellThatOneStructureClearsAndAnotherWritesBears() throws Exception {
    var dirt = originalState("minecraft:dirt");
    var clearing = world.registerFormation("cutting", platform(3).clear(5, 5, 4, 4, dirt));
    var writing = world.registerFormation("pier", Formation.builder().hold(5, 5, 4, 4, dirt));
    world.fitFormations(clearing, writing);

    var changed = world.apply(solved(world.solve()));

    assertEquals("minecraft:stone", after(changed, 5, 3));
    assertEquals("minecraft:stone", after(changed, 5, 2));
  }

  /// The structure's block stands where a short plant did, and the plant's soil bears it.
  @Test
  void theSoilUnderABlockOnTheCellOfAShortPlantIsKept() throws Exception {
    world.captureBlock(5, 6, 5, "minecraft:short_grass");
    var plant = originalState("minecraft:short_grass");

    var changed = changed(platform(8).hold(5, 5, 6, 6, plant));

    assertEquals("minecraft:grass_block", after(changed, 5, 5));
    assertEquals("minecraft:grass_block", after(changed, 4, 8));
  }

  /// A structure's floor goes a cell down and up again. The cell it leaves still holds the old
  /// floor, under the floor that is held again, and was surveyed as stone.
  @ParameterizedTest
  @EnumSource(Gone.class)
  void aCellThatAStructureLetsGoUnderAHeldOneGetsItsOriginalBack(Gone gone) throws Exception {
    var stone = originalState("minecraft:stone");
    var lowered = platform(3).hold(5, 5, 3, 3, AIR).hold(5, 5, 2, 2, stone);
    build(platform(3).hold(5, 5, 3, 3, stone));
    build(lowered);
    world.captureBlock(5, 3, 5, BRICKS);
    world.captureBlock(5, 2, 5, BRICKS);
    var raised = platform(3).hold(5, 5, 3, 3, stone);
    if (gone == Gone.GIVEN_BACK) {
      raised.giveBack(5, 5, 2, 2, stone);
    } else {
      raised.owe(5, 5, 2, 2, stone);
    }

    var changed = build(raised);
    var next = build(platform(3).hold(5, 5, 3, 3, stone));

    assertEquals("minecraft:stone", changed.get(new Position(5, 2, 5)));
    assertFalse(next.containsKey(new Position(5, 2, 5)), next::toString);
    assertEquals("minecraft:stone", world.block(5, 2, 5));
  }

  /// Deepslate lies on its side here, which the name of the surveyed block does not say.
  @Test
  void theOriginalComesBackUnderAHeldBlockWithItsProperties() throws Exception {
    var cell = new Position(5, 2, 5);
    var sideways = new BlockState("minecraft:deepslate", Map.of("axis", "x"));
    world.captureState(cell, sideways);
    build(platform(3).hold(5, 5, 3, 3, originalState("minecraft:stone")));
    build(platform(3).hold(5, 5, 3, 3, AIR).hold(5, 5, 2, 2, sideways));
    world.captureBlock(5, 3, 5, BRICKS);
    world.captureBlock(5, 2, 5, BRICKS);
    var raised = platform(3).hold(5, 5, 3, 3, originalState("minecraft:stone"));

    fit(raised.giveBack(5, 5, 2, 2, sideways));
    world.acceptSolution(solved(world.solve()));
    world.build();

    assertEquals(sideways, world.state(cell));
  }

  /// Fits one formation, solves, applies the plan to the world and accepts the solve.
  private Map<Position, String> build(Formation.Builder formation) throws Exception {
    fit(formation);
    var solution = solved(world.solve());
    var changed = world.apply(solution);
    changed.forEach(world::captureBlock);
    world.acceptProposal(solution);
    return changed;
  }

  @Test
  void theGroundIsKeptThreeCellsDown() throws Exception {
    var changed = changed(platform(8).hold(5, 5, 8, 8, AIR));

    assertEquals("minecraft:grass_block", after(changed, 5, 5));
    assertEquals("minecraft:stone", after(changed, 5, 4));
    assertEquals("minecraft:stone", after(changed, 4, 5));
  }

  @Test
  void aHeldCellItselfIsPlannedAsBefore() throws Exception {
    var changed = changed(platform(3).hold(5, 5, 3, 3, originalState("minecraft:stone")));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:stone", after(changed, 5, 2));
  }

  /// Sand in every column of the control site from one height to another.
  private void sand(int from, int to) {
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        for (int y = from; y <= to; y++) {
          world.captureBlock(x, y, z, SAND);
        }
      }
    }
  }

  @Test
  void looseSoilOverAnOpeningStillStops() throws Exception {
    sand(4, 8);
    var formation = platform(7);
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.hold(x, z, 8, 8, originalState(SAND)).opening(x, z, 3, 4);
      }
    }
    fit(formation);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertEquals("The soil can fall because it has no solid base.", stopped.summary());
  }

  @Test
  void looseSoilOverACaveIsLaidAsAnywhereElse() throws Exception {
    sand(5, 5);
    world.captureBlock(5, 4, 5, Ground.AIR);

    var changed = changed(platform(7).hold(5, 5, 8, 8, AIR));

    assertEquals("minecraft:stone", after(changed, 5, 5));
  }

  @Test
  void looseSoilOverAnOpeningIsLaidAsAnywhereElse() throws Exception {
    sand(5, 5);

    var changed = changed(platform(7).hold(5, 5, 8, 8, AIR).opening(5, 5, 3, 4));

    assertEquals("minecraft:stone", after(changed, 5, 5));
  }

  /// The spill holds stone, which the profile has there too. A spill that the profile would write
  /// into stops the solve.
  @Test
  void looseSoilOverASpillIsLaidAsAnywhereElse() throws Exception {
    sand(5, 5);
    world.captureBlock(5, 4, 5, "minecraft:stone");
    var stone = originalState("minecraft:stone");
    var formation = platform(7).hold(5, 5, 8, 8, AIR).hold(5, 5, 4, 4, stone).spill(5, 5, 4, 4);

    var changed = changed(formation);

    assertEquals("minecraft:stone", after(changed, 5, 5));
    assertEquals("minecraft:stone", after(changed, 5, 4));
  }

  @Test
  void looseSoilOverSolidGroundIsKept() throws Exception {
    sand(5, 5);

    var changed = changed(platform(7).hold(5, 5, 8, 8, AIR));

    assertEquals(SAND, after(changed, 5, 5));
  }

  /// A plan is stale once a state that its solve read has changed, and a cell that the earthwork
  /// leaves alone is none of its business. The history reads a column's states when it starts to
  /// track it, so a later solve is the one that can show this.
  @Test
  void theStateOfAKeptCellIsNotRead() throws Exception {
    fit(platform(6).hold(5, 5, 6, 6, AIR));
    world.acceptProposal(solved(world.solve()));
    world.forgetStateReads();

    var changed = world.apply(solved(world.solve()));

    assertEquals("minecraft:grass_block", after(changed, 5, 5));
    assertFalse(world.exactStateReads().contains(new Position(5, 5, 5)));
  }

  private enum Gone {
    GIVEN_BACK,
    OWED
  }

  @ParameterizedTest
  @EnumSource(Gone.class)
  void aStructureThatLetsACellGoBearsOnNothing(Gone gone) throws Exception {
    var formation = platform(3);
    var dirt = originalState("minecraft:dirt");
    if (gone == Gone.GIVEN_BACK) {
      formation.giveBack(5, 5, 4, 4, dirt);
    } else {
      formation.owe(5, 5, 4, 4, dirt);
    }

    var changed = changed(formation);

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
  }

  @Test
  void solvingAgainOverTheBuiltBlockGivesTheSameBytes() throws Exception {
    fit(platform(3).hold(5, 5, 4, 4, originalState("minecraft:dirt")));
    var first = solved(world.solve());
    world.apply(first).forEach(world::captureBlock);
    world.acceptProposal(first);

    world.captureBlock(5, 4, 5, BRICKS);

    assertArrayEquals(bytes(first), bytes(solved(world.solve())));
  }

  /// The earthwork laid its soil before the structure came, and the structure was solved on it.
  @Test
  void soilThatStandsWhenTheBlockComesStays() throws Exception {
    fit(platform(3));
    var first = solved(world.solve());
    world.apply(first).forEach(world::captureBlock);
    world.acceptProposal(first);
    assertEquals("minecraft:grass_block", world.block(5, 3, 5));

    fit(platform(3).hold(5, 5, 4, 4, AIR));
    var changed = world.apply(solved(world.solve()));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
  }

  /// The same where the earthwork's solution was accepted and never applied: the structure was
  /// solved on the old ground, which stays.
  @Test
  void soilThatWasOnlyAcceptedIsNotLaid() throws Exception {
    fit(platform(3));
    var first = solved(world.solve());
    world.acceptProposal(first);

    fit(platform(3).hold(5, 5, 4, 4, AIR));
    var changed = world.apply(solved(world.solve()));

    assertEquals("minecraft:stone", after(changed, 5, 3));
    assertEquals("minecraft:stone", after(changed, 5, 2));
    assertEquals("minecraft:grass_block", after(changed, 4, 3));
  }
}
