package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

/// The ground under a block that a fitted structure holds keeps its state.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A stand-in structure
/// asks for the nine columns around (5, 5) and holds one block over the middle one.
final class SoilUnderHeldBlocksTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState GRASS = originalState("minecraft:grass_block");
  private static final String BRICKS = "minecraft:stone_bricks";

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
  void aBlockWithAirUnderItBearsOnNothing() throws Exception {
    var changed = changed(platform(3).hold(5, 5, 5, 5, GRASS));

    assertEquals("minecraft:grass_block", after(changed, 5, 3));
    assertEquals("minecraft:dirt", after(changed, 5, 2));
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
