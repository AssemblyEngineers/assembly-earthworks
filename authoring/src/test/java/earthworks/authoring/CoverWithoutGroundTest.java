package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import earthworks.authoring.GroundHistory.Changes;
import earthworks.authoring.GroundHistory.Restoration;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A structure gives back a block with a plant on it, and another element cuts both away in the
/// same plan. The plant has nothing to stand on until that ground is there again.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The structure is a
/// road that paves the grass and clears the cell above it.
final class CoverWithoutGroundTest {
  private static final Name SOLVED = new Name("solved");
  private static final StoreName STORE =
      new StoreName(Optional.of(new Name("grade")), "ground.aeground");
  private static final Position SOIL = new Position(5, 5, 5);
  private static final Position COVER = new Position(5, 6, 5);
  private static final Position ABOVE = new Position(5, 7, 5);
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final BlockState BRICKS = originalState("minecraft:stone_bricks");
  private static final BlockState GRASS = originalState("minecraft:grass_block");
  private static final BlockState PLANT = originalState("minecraft:grass");
  private static final BlockState SNOW = originalState("minecraft:snow");
  private static final List<String> CLEARED =
      List.of(
          "minecraft:grass",
          "minecraft:tall_grass",
          "minecraft:snow",
          "minecraft:vine",
          "minecraft:glow_lichen");

  private final CapturedWorld world = new CapturedWorld();

  /// Solves the road for the cells it now covers, accepts the solution and leaves the world as it
  /// is.
  private Changes solve(Map<Position, BlockState> design) {
    var history = GroundHistory.open(world.problem(), SOLVED, STORE, CLEARED);
    design.entrySet().stream()
        .sorted((one, other) -> Long.compare(one.getKey().y(), other.getKey().y()))
        .forEach(write -> history.write(write.getKey(), write.getValue()));
    var changes = history.finish();
    var payload = ByteBuffer.wrap(changes.toString().getBytes(UTF_8));
    var ground = history.encode(payload);
    world.acceptProposal(new Solution(SOLVED, payload, "", List.of(), List.of(ground)));
    return changes;
  }

  /// Solves the road and applies its plan alone.
  private Changes build(Map<Position, BlockState> design) {
    var changes = solve(design);
    for (var guard : changes.sourceGuards()) {
      world.captureState(guard.cell(), design.get(guard.cell()));
    }
    for (var back : changes.restorations()) {
      world.captureState(back.cell(), back.original());
    }
    return changes;
  }

  private static Map<Position, BlockState> road() {
    return Map.of(SOIL, BRICKS, COVER, AIR);
  }

  private static Map<Position, BlockState> narrowed() {
    return Map.of();
  }

  /// The road is built over the plant, then narrowed. The plan of the narrower road puts the ground
  /// and the plant back, and an earthwork in it cuts both away.
  private void narrowAndCut() {
    world.captureState(COVER, PLANT);
    build(road());
    var back = solve(narrowed()).restorations();
    assertEquals(2, back.size(), back::toString);
    cut(SOIL, COVER);
  }

  private void cut(Position... cells) {
    for (var cell : cells) {
      world.captureState(cell, AIR);
    }
  }

  private static List<Restoration> restored(Position cell, BlockState original) {
    return List.of(new Restoration(cell, AIR, original));
  }

  @Test
  void plantWhoseGroundIsGoneStaysOwedAndComesBackOnce() {
    narrowAndCut();

    assertEquals(List.of(), build(narrowed()).restorations());
    assertEquals(List.of(), build(narrowed()).restorations());
    var elsewhere = new Position(8, 5, 5);
    assertEquals(List.of(), build(Map.of(elsewhere, BRICKS)).restorations());

    world.captureState(SOIL, GRASS);

    assertEquals(restored(COVER, PLANT), build(Map.of(elsewhere, BRICKS)).restorations());
    assertEquals(List.of(), build(Map.of(elsewhere, BRICKS)).restorations());
    world.captureState(COVER, AIR);
    assertEquals(List.of(), build(Map.of(elsewhere, BRICKS)).restorations());
  }

  /// The history saved grass at the lower cell, and no other block there is the plant's ground.
  @Test
  void plantStaysOwedOverAnotherBlockThanItStoodOn() {
    narrowAndCut();
    build(narrowed());

    world.captureState(SOIL, originalState("minecraft:stone"));

    assertEquals(List.of(), build(narrowed()).restorations());
  }

  @ParameterizedTest
  @ValueSource(strings = {"dirt", "podzol", "mycelium", "coarse_dirt", "rooted_dirt"})
  void plantComesBackOntoAnotherSoil(String soil) {
    narrowAndCut();
    build(narrowed());

    world.captureState(SOIL, originalState("minecraft:" + soil));

    assertEquals(restored(COVER, PLANT), build(narrowed()).restorations());
  }

  /// The history saves the whole column when the road first writes the cell at Y 4, with dirt at Y
  /// 5. Grass and a tall plant came later, and the road never wrote the grass.
  @Test
  void bothHalvesOfATallPlantComeBackOntoGrassThatSpreadSinceTheColumnWasSaved() {
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var buried = new Position(5, 4, 5);
    world.captureState(SOIL, originalState("minecraft:dirt"));
    build(Map.of(buried, BRICKS));
    world.captureState(SOIL, GRASS);
    world.captureState(COVER, lower);
    world.captureState(ABOVE, upper);
    build(Map.of(buried, BRICKS, COVER, AIR, ABOVE, AIR));

    assertEquals(List.of(), build(Map.of(buried, BRICKS, ABOVE, AIR)).restorations());
    assertEquals(
        List.of(new Restoration(COVER, AIR, lower), new Restoration(ABOVE, AIR, upper)),
        build(Map.of(buried, BRICKS)).restorations());
  }

  @Test
  void blockThatAPlayerPutsInTheCellIsLeftAlone() {
    narrowAndCut();
    build(narrowed());
    var placed = originalState("minecraft:oak_planks");

    world.captureState(SOIL, GRASS);
    world.captureState(COVER, placed);
    var covered = build(narrowed());
    world.captureState(COVER, AIR);

    assertEquals(List.of(), covered.restorations());
    assertEquals(restored(COVER, PLANT), build(narrowed()).restorations());
  }

  @Test
  void snowFollowsTheSameRule() {
    world.captureState(COVER, SNOW);
    build(road());
    solve(narrowed());
    cut(SOIL, COVER);

    assertEquals(List.of(), build(narrowed()).restorations());
    world.captureState(SOIL, GRASS);
    assertEquals(restored(COVER, SNOW), build(narrowed()).restorations());
  }

  /// The vine holds on to the face of a bank that the road also cuts into.
  @ParameterizedTest
  @ValueSource(strings = {"minecraft:vine", "minecraft:glow_lichen"})
  void vineAndLichenFollowTheSameRule(String block) {
    var bank = new Position(4, 6, 5);
    var clinging = new BlockState(block, Map.of("west", "true"));
    world.captureState(bank, GRASS);
    world.captureState(COVER, clinging);
    build(Map.of(bank, BRICKS, COVER, AIR));
    solve(narrowed());
    cut(bank, COVER);

    assertEquals(List.of(), build(narrowed()).restorations());
    world.captureState(bank, GRASS);
    assertEquals(restored(COVER, clinging), build(narrowed()).restorations());
  }

  @Test
  void bothHalvesOfATallPlantWaitForTheirGround() {
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    world.captureState(COVER, lower);
    world.captureState(ABOVE, upper);
    var paved = Map.of(SOIL, BRICKS, COVER, AIR, ABOVE, AIR);
    build(paved);
    solve(narrowed());
    cut(SOIL, COVER, ABOVE);

    assertEquals(List.of(), build(narrowed()).restorations());
    world.captureState(SOIL, GRASS);
    assertEquals(
        List.of(new Restoration(COVER, AIR, lower), new Restoration(ABOVE, AIR, upper)),
        build(narrowed()).restorations());
  }

  /// The road is widened over the owed plant again and then narrowed. Its history now holds air
  /// under the plant, and takes whatever ground is there next.
  @Test
  void plantStaysOwedWhenTheRoadIsWidenedOverItAndNarrowedAgain() {
    narrowAndCut();
    build(narrowed());
    build(road());

    var back = build(narrowed()).restorations();

    assertEquals(List.of(new Restoration(SOIL, BRICKS, AIR)), back);
    assertEquals(List.of(), build(narrowed()).restorations());
    world.captureState(SOIL, GRASS);
    assertEquals(restored(COVER, PLANT), build(narrowed()).restorations());
  }

  /// No plan of the narrower road ran, and both cells still hold what the wider road put there.
  @Test
  void unappliedSolutionPlansBothBackAsBefore() {
    world.captureState(COVER, PLANT);
    build(road());
    var first = solve(narrowed()).restorations();

    var again = solve(narrowed()).restorations();

    assertEquals(first, again);
    assertEquals(
        List.of(new Restoration(SOIL, BRICKS, GRASS), new Restoration(COVER, AIR, PLANT)), again);
  }
}
