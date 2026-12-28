package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.TerrainEdits.Vegetation;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The game turns a grass block with a block on it to dirt. An earthwork that laid the grass keeps
/// the dirt while something stays on it, and lays grass again once the cell is open.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. A top at Y 6 is one
/// block of fill. The stand-in structures ask for the nine columns around (5, 5).
final class CoveredGrassTest {
  private static final String DIRT = "minecraft:dirt";
  private static final String GRASS = "minecraft:grass_block";
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final String CHANGED = "This block changed since";

  private final CapturedWorld world = new CapturedWorld();

  /// Recorded from 0.1.6 (266d6b1) on the control plain, with and without the held deck.
  private static byte[] recorded(int top, boolean covered, String suffix) throws IOException {
    var path = "/base-" + top + "-" + covered + "." + suffix;
    try (var data = CoveredGrassTest.class.getResourceAsStream(path)) {
      return data.readAllBytes();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {6, 7, 8})
  void uncoveredFillKeepsBothFilesByteForByte(int top) throws Exception {
    fit(platform(top, 0));

    var solution = solved(world.solve());

    assertArrayEquals(recorded(top, false, "solved"), bytes(solution));
    assertArrayEquals(recorded(top, false, "ground"), store(solution));
  }

  @ParameterizedTest
  @CsvSource({"6, false", "6, true", "7, false", "7, true", "8, false", "8, true"})
  void aBuiltSiteFrom016SettlesAfterAtMostOnePlan(int top, boolean turned) throws Exception {
    var cells = Structure.ROAD.cells(top);
    fit(holding(platform(top, 0), cells));
    buildFrom016(top);
    if (turned) {
      age();
    }

    var changes = plan();

    var expected = new LinkedHashMap<Position, String>();
    if (!turned) {
      cells.forEach(cell -> expected.put(under(cell), DIRT));
    }
    assertEquals(expected, changes);
    assertSettled();
    fit(givingBack(platform(top, 0), cells));
    demolish(cells);
    plan();
    cells.forEach(cell -> assertEquals(GRASS, at(under(cell)), cell::toString));
  }

  /// Apply the original files with the current lowerer, before any new solve.
  private void buildFrom016(int top) throws Exception {
    var payload = ByteBuffer.wrap(recorded(top, true, "solved"));
    var ground = ByteBuffer.wrap(recorded(top, true, "ground"));
    var store = new StoreFile(CapturedStore.ground(new Name("grade")), ground);
    world.acceptProposal(new Solution(new Name("solved"), payload, "", List.of(), List.of(store)));
    world.build();
    build(Structure.ROAD.cells(top));
  }

  @BeforeEach
  void allowSteepSides() {
    world.allowSlopes(1);
  }

  /// The blocks of a stand-in structure on a platform: the heights that it holds in each column.
  private enum Structure {
    ROAD,
    WALL,
    ABUTMENT;

    /// The held cells for a platform whose top is at `top`.
    List<Position> cells(int top) {
      var cells = new ArrayList<Position>();
      for (int x = 4; x <= 6; x++) {
        for (int z = 4; z <= 6; z++) {
          switch (this) {
            case ROAD -> cells.add(new Position(x, top + 1, z));
            case WALL -> {
              for (int y = top + 1; x == 5 && y <= top + 3; y++) {
                cells.add(new Position(x, y, z));
              }
            }
            case ABUTMENT -> {
              // A pier from the first ground up through the fill, under a deck.
              for (int y = x == 4 ? CapturedWorld.GRASS_TOP + 1 : top + 1; y <= top + 1; y++) {
                cells.add(new Position(x, y, z));
              }
            }
          }
        }
      }
      return cells;
    }
  }

  private static Formation.Builder platform(int top, int clearAbove) {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, top, clearAbove);
      }
    }
    return formation;
  }

  private static Formation.Builder holding(Formation.Builder formation, List<Position> cells) {
    for (var cell : cells) {
      int y = (int) cell.y();
      formation.hold((int) cell.x(), (int) cell.z(), y, y, AIR);
    }
    return formation;
  }

  private static Formation.Builder givingBack(Formation.Builder formation, List<Position> cells) {
    for (var cell : cells) {
      int y = (int) cell.y();
      formation.giveBack((int) cell.x(), (int) cell.z(), y, y, AIR);
    }
    return formation;
  }

  /// A road's claim as the road keeps it, with the block that it found in each of its cells.
  private Map<Position, BlockState> foundAt(List<Position> cells) {
    var found = new LinkedHashMap<Position, BlockState>();
    cells.forEach(cell -> found.put(cell, world.state(cell)));
    return found;
  }

  private void fit(Formation.Builder formation) throws IOException {
    world.fitFormations(world.registerFormation("road", formation));
  }

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class,
        outcome,
        () -> outcome instanceof Stopped stopped ? stopped.stops().toString() : "");
  }

  private String stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve());
    assertEquals(1, stopped.stops().size(), stopped.stops()::toString);
    return stopped.stops().getFirst().reason();
  }

  /// Solves, accepts and applies the plan, and returns the cells that the plan changed.
  private Map<Position, String> plan() throws Exception {
    world.acceptProposal(solved(world.solve()));
    return world.build();
  }

  private void build(List<Position> cells) {
    cells.forEach(cell -> world.captureBlock(cell, BRICKS));
  }

  private void demolish(List<Position> cells) {
    cells.forEach(cell -> world.captureBlock(cell, Ground.AIR));
  }

  private String at(Position cell) {
    return world.block(cell.x(), cell.y(), cell.z());
  }

  private static Position over(Position cell) {
    return new Position(cell.x(), cell.y() + 1, cell.z());
  }

  private static Position under(Position cell) {
    return new Position(cell.x(), cell.y() - 1, cell.z());
  }

  private static List<Position> everywhere() {
    var cells = new ArrayList<Position>();
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        for (int y = 0; y <= 11; y++) {
          cells.add(new Position(x, y, z));
        }
      }
    }
    return cells;
  }

  /// What the game does in time: grass and mycelium under anything but air, a plant or snow turn to
  /// dirt. Returns those cells.
  private List<Position> age() {
    var aged =
        everywhere().stream()
            .filter(cell -> GroundCover.turnsToDirt(at(cell)))
            .filter(cell -> !GroundCover.leavesOpen(at(over(cell))))
            .toList();
    aged.forEach(cell -> world.captureBlock(cell, DIRT));
    return aged;
  }

  /// A further solve gives the same solved file and saved ground, and its plan is empty.
  private void assertSettled() throws Exception {
    var first = solved(world.solve());
    world.acceptProposal(first);
    assertEquals(Map.of(), world.build());
    var second = solved(world.solve());
    assertArrayEquals(bytes(first), bytes(second));
    assertArrayEquals(store(first), store(second));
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

  @ParameterizedTest
  @CsvSource({
    "WALL, 6, minecraft:grass_block",
    "WALL, 8, minecraft:grass_block",
    "ROAD, 6, minecraft:grass_block",
    "ROAD, 7, minecraft:grass_block",
    "ROAD, 8, minecraft:grass_block",
    "WALL, 7, minecraft:grass_block",
    "ABUTMENT, 7, minecraft:grass_block",
    "ROAD, 7, minecraft:mycelium",
  })
  void firstPlanLaysDirtOnlyUnderTheStructure(Structure structure, int top, String surface)
      throws Exception {
    everywhere().stream()
        .filter(cell -> cell.y() == CapturedWorld.GRASS_TOP)
        .forEach(cell -> world.captureBlock(cell, surface));
    var cells = structure.cells(top);
    fit(holding(platform(top, 0), cells));

    var changes = plan();
    build(cells);

    for (var cell : changes.keySet()) {
      if (cell.y() == top && !cells.contains(cell)) {
        assertEquals(cells.contains(over(cell)) ? DIRT : surface, at(cell), cell::toString);
        assertSavedTarget(cell, surface);
      }
    }
    assertTrue(age().stream().noneMatch(changes::containsKey));
    assertSettled();
  }

  @ParameterizedTest
  @CsvSource({
    "ROAD, 6, minecraft:grass_block",
    "ROAD, 7, minecraft:grass_block",
    "ROAD, 8, minecraft:grass_block",
    "WALL, 7, minecraft:grass_block",
    "ABUTMENT, 7, minecraft:grass_block",
    "ROAD, 7, minecraft:mycelium",
  })
  void grassThatTurnedToDirtUnderAStructureStaysDirt(Structure structure, int top, String surface)
      throws Exception {
    everywhere().stream()
        .filter(cell -> cell.y() == CapturedWorld.GRASS_TOP)
        .forEach(cell -> world.captureBlock(cell, surface));
    var cells = structure.cells(top);
    fit(platform(top, 0));
    plan();
    fit(holding(platform(top, 0), cells));
    build(cells);
    var aged = age();
    assertTrue(aged.stream().anyMatch(cell -> cell.y() == top), aged::toString);

    var changes = plan();

    assertEquals(Map.of(), changes);
    assertSettled();
    aged.forEach(cell -> assertEquals(DIRT, at(cell), cell::toString));
  }

  /// The structure holds its cell, so grass laid there would be covered again once it is rebuilt.
  @Test
  void dirtStaysUnderAHeldCellWhoseBlockIsGone() throws Exception {
    var cells = Structure.ROAD.cells(7);
    fit(holding(platform(7, 0), cells));
    plan();
    build(cells);
    age();
    demolish(cells);

    var changes = plan();

    assertEquals(Map.of(), changes);
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(ints = {6, 7, 8})
  void grassIsLaidAgainOnceTheStructureHasLetGo(int top) throws Exception {
    var cells = Structure.ROAD.cells(top);
    fit(holding(platform(top, 0), cells));
    buildFrom016(top);
    var aged = age();
    plan();
    fit(givingBack(platform(top, 0), cells));
    demolish(cells);

    plan();

    aged.stream()
        .filter(cell -> cell.y() == top)
        .forEach(cell -> assertEquals(GRASS, at(cell), cell::toString));
    fit(platform(top, 0));
    assertSettled();
  }

  /// Lower the structure by one block. Its former deck is returned and its new deck stands on the
  /// fill, with no claim on the soil beneath it.
  @Test
  void loweringAFillOneBlockLaysDirtUnderTheNewDeck() throws Exception {
    var oldDeck = Structure.ROAD.cells(7);
    var newDeck = Structure.ROAD.cells(6);
    fit(holding(platform(7, 0), oldDeck));
    plan();
    build(oldDeck);
    var before = snapshot();
    var lower = givingBack(platform(6, 0), oldDeck);
    for (var cell : newDeck) {
      lower.hold((int) cell.x(), (int) cell.z(), 7, 7, world.state(cell));
    }
    fit(lower);

    var changes = plan();
    demolish(oldDeck);
    build(newDeck);

    for (var cell : newDeck) {
      var soil = under(cell);
      assertEquals(DIRT, at(soil), soil::toString);
      if (before.get(soil).block().equals(DIRT)) {
        assertFalse(changes.containsKey(soil), soil::toString);
      } else {
        assertEquals(DIRT, changes.get(soil), soil::toString);
      }
      assertSavedTarget(soil, GRASS);
    }
    assertTrue(age().stream().noneMatch(changes::containsKey));
    assertSettled();
  }

  /// The road's claim keeps the block that it found, the earthwork's old fill, while the
  /// earthwork's own first ground there is air. The give-back solve puts that air back, so the cell
  /// under the deck is open in it.
  @ParameterizedTest
  @CsvSource({"1, false", "1, true", "2, false", "2, true", "3, false", "3, true"})
  void grassComesBackInTheSolveThatGivesALoweredRoadBack(int lowered, boolean isDemolished)
      throws Exception {
    int top = 8 - lowered;
    var deck = Structure.ROAD.cells(top);
    fit(platform(8, 0));
    plan();
    var found = foundAt(deck);
    var held = platform(top, 0);
    found.forEach((cell, state) -> {
      int y = (int) cell.y();
      held.hold((int) cell.x(), (int) cell.z(), y, y, state);
    });
    fit(held);
    plan();
    build(deck);
    age();
    assertEquals(Map.of(), plan());
    var given = platform(top, 0);
    found.forEach((cell, state) -> {
      int y = (int) cell.y();
      given.giveBack((int) cell.x(), (int) cell.z(), y, y, state);
    });
    fit(given);
    if (isDemolished) {
      demolish(deck);
    }

    plan();

    assertEquals(GRASS, at(new Position(5, top, 5)));
    assertSettled();
  }

  /// Leaves are what a player can set on filled ground without the solve refusing the block itself.
  @Test
  void dirtStaysUnderLeavesThatAPlayerSetAndGrassComesBackAfterThem() throws Exception {
    var set = new Position(5, 8, 5);
    fit(platform(7, 0));
    plan();
    world.captureBlock(set, "minecraft:oak_leaves");
    age();

    assertEquals(Map.of(), plan());

    assertSettled();
    assertEquals("minecraft:oak_leaves", at(set));
    world.captureBlock(set, Ground.AIR);
    var changes = plan();
    assertEquals(Map.of(new Position(5, 7, 5), GRASS), changes);
    assertSettled();
  }

  /// The solve refuses a built block on filled ground, and natural ground over the air that it
  /// recorded, as it did before. Once the block is gone, the dirt that it left stops nothing.
  @ParameterizedTest
  @ValueSource(strings = {BRICKS, "minecraft:stone"})
  void grassComesBackWhereAPlayersBlockWasTakenAway(String block) throws Exception {
    var set = new Position(5, 8, 5);
    fit(platform(7, 0));
    plan();
    world.captureBlock(set, block);
    age();
    assertFalse(stop().startsWith(CHANGED));
    world.captureBlock(set, Ground.AIR);

    var changes = plan();

    assertEquals(Map.of(new Position(5, 7, 5), GRASS), changes);
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:snow", "minecraft:poppy"})
  void plantOrSnowOnTheDirtLeavesTheCellOpen(String cover) throws Exception {
    var cell = new Position(5, 7, 5);
    fit(platform(7, 0));
    plan();
    world.captureBlock(over(cell), BRICKS);
    age();
    world.captureBlock(over(cell), cover);

    plan();

    assertEquals(GRASS, at(cell));
  }

  @Test
  void grassComesBackUnderAPlantThatTheEarthworkPutsBack() throws Exception {
    var poppy = "minecraft:poppy";
    for (int x = 0; x <= 10; x++) {
      for (int z = 0; z <= 10; z++) {
        var natural = new Position(x, CapturedWorld.GRASS_TOP + 1, z);
        world.captureState(natural, originalState(poppy));
      }
    }
    world.replantMatching();
    fit(platform(7, 0));
    var cell =
        plan().keySet().stream()
            .filter(planted -> at(planted).equals(GRASS) && at(over(planted)).equals(poppy))
            .findFirst()
            .orElseThrow();
    world.captureBlock(over(cell), BRICKS);
    age();
    world.captureBlock(over(cell), Ground.AIR);

    plan();

    assertEquals(GRASS, at(cell));
    assertEquals(poppy, at(over(cell)));
    assertSettled();
  }

  private Map<Position, BlockState> snapshot() {
    var states = new LinkedHashMap<Position, BlockState>();
    everywhere().forEach(cell -> states.put(cell, world.state(cell)));
    return states;
  }

  /// The first ground is back everywhere, but for natural grass that the earthwork only buried: it
  /// never wrote there, so the dirt that the game made of it is nobody's to replace.
  private void assertFirstGround(Map<Position, BlockState> first, Set<Position> written) {
    first.forEach((cell, state) -> {
      boolean isBuried =
          !written.contains(cell)
              && state.block().equals(GRASS)
              && world.block(cell.x(), cell.y(), cell.z()).equals(DIRT);
      if (!isBuried) {
        assertEquals(state, world.state(cell), cell::toString);
      }
    });
  }

  /// A plan can lay dirt while the saved target still names the surface that belongs here.
  private void assertSavedTarget(Position cell, String surface) {
    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store(world.accepted())), 0, 12);
    var column = history.columns.get(Ground.key((int) cell.x(), (int) cell.z()));
    assertEquals(surface, column.writes().get((int) cell.y()).target().block(), cell::toString);
  }

  private void assertNothingRecorded() {
    var solution = solved(world.solve());
    var history = IntactGround.decodeWithoutDigest(ByteBuffer.wrap(store(solution)), 0, 12);
    history.columns.forEach(
        (key, column) -> assertTrue(column.writes().isEmpty(), () -> column.writes().toString()));
  }

  @ParameterizedTest
  @ValueSource(ints = {6, 7, 8})
  void movedAndRemovedDesignGivesTheFirstGroundBackOnce(int top) throws Exception {
    var first = snapshot();
    var cells = Structure.ROAD.cells(top);
    var written = new HashSet<Position>();
    fit(holding(platform(top, 0), cells));
    written.addAll(plan().keySet());
    build(cells);
    age();
    var moved = Formation.builder();
    var movedCells = new ArrayList<Position>();
    for (int x = 5; x <= 7; x++) {
      for (int z = 4; z <= 6; z++) {
        moved.column(x, z, top, 0);
        movedCells.add(new Position(x, top + 1, z));
      }
    }
    var left = cells.stream().filter(cell -> !movedCells.contains(cell)).toList();
    fit(givingBack(holding(moved, movedCells), left));
    written.addAll(plan().keySet());
    demolish(left);
    build(movedCells);
    age();
    written.addAll(plan().keySet());
    assertSettled();
    fit(givingBack(Formation.builder(), movedCells));

    plan();
    demolish(movedCells);

    world.fitNothing();
    plan();
    assertFirstGround(first, written);
    assertNothingRecorded();
  }

  /// The platform stays in place as the structure changes width and moves across it. Build the
  /// platform first, so that even the buried surface belongs to the earthwork where it wrote it.
  @ParameterizedTest
  @ValueSource(ints = {6, 7, 8})
  void eachChangeOfWidthSettlesInOnePlan(int top) throws Exception {
    var first = snapshot();
    var cells = Structure.ROAD.cells(top);
    List<Position> standing = List.of();
    fit(platform(top, 0));
    var written = new HashSet<>(plan().keySet());
    for (var columns :
        List.of(Set.of(4), Set.of(4, 5, 6), Set.of(5, 6), Set.of(6), Set.<Integer>of())) {
      var next = cells.stream().filter(cell -> columns.contains((int) cell.x())).toList();
      written.addAll(changeDeck(top, standing, next));
      standing = next;
      assertSettled();
    }
    world.fitNothing();
    plan();
    assertFirstGround(first, written);
    assertEquals(Map.of(), plan());
    assertNothingRecorded();
  }

  /// Apply both elements and check the soil at every position, including those just uncovered.
  private Set<Position> changeDeck(int top, List<Position> standing, List<Position> next)
      throws Exception {
    var left = standing.stream().filter(cell -> !next.contains(cell)).toList();
    fit(givingBack(holding(platform(top, 0), next), left));
    var changes = plan();
    demolish(left);
    build(next);
    for (var cell : Structure.ROAD.cells(top)) {
      assertEquals(next.contains(cell) ? DIRT : GRASS, at(under(cell)), cell::toString);
    }
    assertTrue(age().stream().noneMatch(changes::containsKey));
    return changes.keySet();
  }

  /// An accepted design can be superseded before it is built. The next plan must still use the
  /// first ground, and its final removal must give it back exactly once.
  @ParameterizedTest
  @ValueSource(ints = {6, 7, 8})
  void movingAndSkippingPlansPreservesFirstGround(int top) throws Exception {
    var random = new Random(570 + top);
    var first = snapshot();
    var cells = Structure.ROAD.cells(top);
    List<Position> standing = List.of();
    fit(platform(top, 0));
    var written = new HashSet<>(plan().keySet());
    for (int step = 0; step < 30; step++) {
      var next = cells.stream().filter(cell -> random.nextBoolean()).toList();
      if (random.nextBoolean()) {
        var left = standing.stream().filter(cell -> !next.contains(cell)).toList();
        fit(givingBack(holding(platform(top, 0), next), left));
        world.acceptProposal(solved(world.solve()));
      } else {
        if (random.nextBoolean()) {
          // A newly placed block can cover the old fill before the next solve.
          build(next);
          age();
        }
        written.addAll(changeDeck(top, standing, next));
        standing = next;
      }
    }
    changeDeck(top, standing, List.of());
    world.fitNothing();
    plan();
    assertFirstGround(first, written);
    assertEquals(Map.of(), plan());
    assertNothingRecorded();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void soilUnderTheRemainingBlockIsDirtWhenTheLowerCellIsReleased(boolean owed) throws Exception {
    var soil = new Position(5, 7, 5);
    var above = over(soil);
    fit(platform(7, 0).hold(5, 5, 7, 8, AIR));
    plan();
    build(List.of(soil, above));
    var next = platform(7, 0).hold(5, 5, 8, 8, AIR);
    if (owed) {
      next.owe(5, 5, 7, 7, AIR);
      world.captureBlock(soil, Ground.AIR);
    } else {
      next.giveBack(5, 5, 7, 7, AIR);
    }
    fit(next);

    var changes = plan();

    assertEquals(DIRT, changes.get(soil));
    assertSavedTarget(soil, GRASS);
    assertTrue(age().stream().noneMatch(changes::containsKey));
    fit(platform(7, 0).hold(5, 5, 8, 8, AIR));
    assertSettled();
    fit(platform(7, 0).giveBack(5, 5, 8, 8, AIR));
    demolish(List.of(above));
    assertEquals(GRASS, plan().get(soil));
    assertSettled();
  }

  /// Firm fill wins a clearance, while a solid block in the same cell wins over the fill.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void fillUnderABlockRespectsTheLowerClaim(boolean cleared) throws Exception {
    var soil = new Position(5, 7, 5);
    var formation = platform(7, 0).hold(5, 5, 8, 8, AIR);
    if (cleared) {
      formation.clear(5, 5, 7, 7, AIR);
    } else {
      formation.hold(5, 5, 7, 7, AIR);
    }
    fit(formation);

    var changes = plan();
    build(cleared ? List.of(over(soil)) : List.of(soil, over(soil)));

    assertEquals(cleared ? DIRT : GRASS, changes.get(soil));
    assertEquals(cleared ? DIRT : BRICKS, at(soil));
    assertSavedTarget(soil, GRASS);
    assertTrue(age().stream().noneMatch(changes::containsKey));
    assertSettled();
  }

  /// A shortened pier gives back the original surface, which the profile alone would bury.
  @Test
  void returnedGrassKeptUnderThePierIsLaidAsDirt() throws Exception {
    var soil = new Position(5, CapturedWorld.GRASS_TOP, 5);
    var above = over(soil);
    fit(platform(7, 0).hold(5, 5, 5, 5, originalState(GRASS)).hold(5, 5, 6, 6, AIR));
    plan();
    build(List.of(soil, above));
    fit(platform(7, 0).giveBack(5, 5, 5, 5, originalState(GRASS)).hold(5, 5, 6, 6, AIR));

    var changes = plan();

    assertEquals(DIRT, changes.get(soil));
    assertSavedTarget(soil, GRASS);
    assertTrue(age().stream().noneMatch(changes::containsKey));
  }

  @ParameterizedTest
  @ValueSource(strings = {"clear", "open", "spill"})
  void aClaimThatBearsNothingLeavesTheGrass(String kind) throws Exception {
    fit(opening(kind));

    var changes = plan();

    assertEquals(GRASS, changes.get(new Position(5, 7, 5)));
    assertSettled();
  }

  @ParameterizedTest
  @ValueSource(strings = {"clear", "open", "spill"})
  void grassReturnsInThePlanThatOpensTheCellAbove(String kind) throws Exception {
    var soil = new Position(5, 7, 5);
    var deck = over(soil);
    fit(platform(7, 0).hold(5, 5, 8, 8, AIR));
    plan();
    build(List.of(deck));
    assertEquals(DIRT, at(soil));
    fit(opening(kind));

    var changes = plan();
    demolish(List.of(deck));

    assertEquals(GRASS, changes.get(soil));
    assertSettled();
  }

  /// The structure keeps its claim but no longer puts a solid block over the soil.
  private static Formation.Builder opening(String kind) {
    var formation = platform(7, 0);
    return switch (kind) {
      case "clear" -> formation.clear(5, 5, 8, 8, AIR);
      case "open" -> formation.hold(5, 5, 8, 8, AIR).keepOpen(5, 5, 8, 8);
      case "spill" -> formation.hold(5, 5, 8, 8, AIR).spill(5, 5, 8, 8);
      default -> throw new AssertionError(kind);
    };
  }

  /// A road whose deck is level with the ground, so the cell under it was dirt at first. A solve
  /// that nothing claims above that cell lays grass there, as an earlier Earthworks did under a
  /// held block too, and the game turns it back to the first ground.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void levelRoadOnDirtIsLeftAsTheGameTurnedIt(boolean isGrassLaidBefore) throws Exception {
    int top = CapturedWorld.GRASS_TOP - 1;
    var deck = Structure.ROAD.cells(top);
    var ground = new Position(5, top, 5);
    assertEquals(DIRT, at(ground));
    if (isGrassLaidBefore) {
      fit(platform(top, 1));
      plan();
      assertEquals(GRASS, at(ground));
    }
    fit(holding(platform(top, 1), deck));
    if (!isGrassLaidBefore) {
      assertFalse(plan().containsKey(ground));
    }
    build(deck);
    assertEquals(isGrassLaidBefore, age().contains(ground));

    assertEquals(Map.of(), plan());

    assertSettled();
    assertEquals(DIRT, at(ground));
  }

  @Test
  void unrelatedDirtInACutStillStopsUnderAStructure() throws Exception {
    var deck = Structure.ROAD.cells(CapturedWorld.GRASS_TOP);
    fit(holding(platform(CapturedWorld.GRASS_TOP - 1, 1), deck));
    plan();
    build(deck);
    world.captureBlock(5, CapturedWorld.GRASS_TOP, 5, DIRT);
    fit(holding(Formation.builder(), deck));

    assertTrue(stop().startsWith(CHANGED));
  }

  /// The dug cell held grass at first. A restoration under a structure puts dirt there and the
  /// record waits until the cell is open.
  @Test
  void firstGroundThatWasGrassComesBackWhenItsCellIsOpen() throws Exception {
    var first = snapshot();
    var deck = Structure.ROAD.cells(CapturedWorld.GRASS_TOP);
    fit(holding(platform(CapturedWorld.GRASS_TOP - 1, 1), deck));
    plan();
    build(deck);
    var dug = new Position(5, CapturedWorld.GRASS_TOP, 5);
    assertEquals(Ground.AIR, at(dug));
    fit(holding(Formation.builder(), deck));
    assertEquals(DIRT, plan().get(dug));
    assertSavedTarget(dug, GRASS);
    assertEquals(DIRT, at(dug));
    age();

    assertEquals(Map.of(), plan());

    assertSettled();
    assertEquals(DIRT, at(dug));
    fit(givingBack(Formation.builder(), deck));
    demolish(deck);
    assertEquals(GRASS, plan().get(dug));
    assertFirstGround(first, Set.of(dug));
    world.fitNothing();
    assertNothingRecorded();
  }

  /// The earthwork laid the grass, a design that no plan has run digs there, and only then the game
  /// turns the grass. The record of that looks like the one of a dug cell, so the dirt is taken
  /// only while something lies on the cell or the structure holds the cell above.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void grassThatALaterUnappliedSolveWouldDigIsStillTheEarthworks(boolean isDeckStanding)
      throws Exception {
    var deck = Structure.ROAD.cells(7);
    fit(holding(platform(7, 0), deck));
    buildFrom016(7);
    fit(holding(platform(6, 0), deck));
    world.acceptProposal(solved(world.solve()));
    var aged = age();
    assertTrue(aged.contains(new Position(5, 7, 5)), aged::toString);
    if (!isDeckStanding) {
      demolish(deck);
    }

    var solution = world.solve();

    solved(solution);
  }

  /// The same with a block that no structure claims.
  @Test
  void grassThatALaterUnappliedSolveWouldDigStaysTheEarthworksUnderABlock() throws Exception {
    fit(platform(7, 0));
    plan();
    fit(platform(6, 0));
    world.acceptProposal(solved(world.solve()));
    world.captureBlock(5, 8, 5, "minecraft:oak_leaves");
    age();

    var solution = world.solve();

    solved(solution);
  }

  /// The earthwork emptied the cell of the grass that it had laid there. Dirt that a person puts
  /// into it is theirs, since nothing covers it.
  @ParameterizedTest
  @CsvSource({"true, minecraft:air", "false, minecraft:air", "false, minecraft:snow"})
  void dirtThatAPersonPutIntoAnEmptiedCellStops(boolean isDesignRemoved, String onTop)
      throws Exception {
    var cell = new Position(5, 7, 5);
    fit(platform(7, 0));
    plan();
    if (isDesignRemoved) {
      world.fitNothing();
    } else {
      fit(platform(6, 0));
    }
    plan();
    assertEquals(Ground.AIR, at(cell));
    world.captureBlock(cell, DIRT);
    world.captureBlock(5, 8, 5, onTop);

    assertTrue(stop().startsWith(CHANGED));
  }

  @ParameterizedTest
  @ValueSource(strings = {"minecraft:stone", "minecraft:coarse_dirt", "minecraft:podzol"})
  void anotherBlockInPlaceOfTheCoveredGrassStillStops(String found) throws Exception {
    var cells = Structure.ROAD.cells(7);
    fit(holding(platform(7, 0), cells));
    plan();
    build(cells);
    world.captureBlock(5, 7, 5, found);

    assertTrue(stop().startsWith(CHANGED));
  }

  @Test
  void dirtInPlaceOfLaidStoneStillStops() throws Exception {
    fit(platform(8, 0));
    plan();
    assertEquals("minecraft:stone", world.block(5, 6, 5));
    world.captureBlock(5, 6, 5, DIRT);

    assertTrue(stop().startsWith(CHANGED));
  }

  /// The first ground of the dug cell was grass, which the earthwork did not lay.
  @Test
  void dirtInADugCellStillStops() throws Exception {
    fit(platform(CapturedWorld.GRASS_TOP - 1, 1));
    plan();
    world.captureBlock(5, CapturedWorld.GRASS_TOP, 5, DIRT);

    assertTrue(stop().startsWith(CHANGED));
  }

  /// The ground has dirt at Y 4, so a cut of one block asks for grass where dirt stands. A log
  /// planted on the cell stands in for whatever covers it. A fill asks for grass where air stands.
  /// A structure that gives the cell back may have its own block there.
  @ParameterizedTest
  @CsvSource({
    "4, minecraft:dirt, true, false, true",
    "4, minecraft:dirt, false, false, false",
    "4, minecraft:stone, true, false, false",
    "4, minecraft:dirt, true, true, false",
    "6, minecraft:dirt, true, false, false",
  })
  void terrainCheckTakesDirtForGrassOnlyWhereItStandsAndStaysCovered(
      int top, String written, boolean isCovered, boolean isClaimed, boolean isAccepted)
      throws IOException {
    var formation = Formation.builder();
    if (isClaimed) {
      fit(formation.giveBack(5, 5, top, top, originalState(DIRT)));
    }
    var fits = isClaimed ? FitReader.readAll(world.problem()) : List.<FitReader.Saved>of();
    var ground = world.survey(new SurveyClaims(fits, Map.of()));
    var grade = world.grading(ground);
    int[] surface = ground.intactTopY.clone();
    surface[ground.at(5, 5)] = top;
    var rows =
        Materials.choose(ground, surface, grade).stream()
            .map(row -> GroundCover.withMaterial(row, top, originalState(written)))
            .toList();
    var log =
        new Placement(Cell.fromWorldCoordinates(5, top + 1, 5), originalState("minecraft:oak_log"));
    var cover = isCovered ? List.of(log) : List.<Placement>of();
    var edits =
        new TerrainEdits(
            rows,
            new Vegetation(false, Set.of(), Set.of(), List.of(), cover, Set.of(), List.of()),
            List.of(),
            List.of());
    var check = new TerrainCheck(ground, grade);

    var refusal = refusalOf(check, edits);

    assertEquals(isAccepted, refusal.isEmpty(), refusal::toString);
    refusal.ifPresent(reason -> assertTrue(reason.startsWith("The soil should use"), reason));
  }

  /// Nothing above the Site bounds is known, so dirt under a block there is not kept.
  @Test
  void grassAtTheTopOfTheSiteBoundsIsLaidAgain() throws Exception {
    var cell = new Position(5, 7, 5);
    world.setSiteBounds(new Box(new Position(0, 0, 0), new Position(10, 7, 10)));
    fit(platform(7, 0));
    plan();
    world.captureBlock(over(cell), BRICKS);
    age();

    plan();

    assertEquals(GRASS, at(cell));
  }

  private static Optional<String> refusalOf(TerrainCheck check, TerrainEdits edits) {
    try {
      check.verify(edits, (x, y, z) -> WaterBodies.Climate.UNKNOWN);
      return Optional.empty();
    } catch (Refusal refused) {
      return Optional.of(refused.getMessage());
    }
  }

  /// A dependent's blocks are its own to judge, so its grass that turned to dirt stops as before.
  @Test
  void dependentStillStopsAtItsGrassThatTurnedToDirt() throws Exception {
    var floor = new Position(5, 6, 5);
    var solved = new Name("solved");
    var store = new StoreName(Optional.of(new Name("grade")), "ground.aeground");
    var built = GroundHistory.open(world.problem(), solved, store, List.of());
    built.write(floor, originalState(GRASS));
    built.finish();
    var payload = ByteBuffer.wrap(new byte[] {1, 2, 3});
    var file = built.encode(payload);
    world.acceptProposal(new Solution(solved, payload, "", List.of(), List.of(file)));
    world.captureBlock(floor, DIRT);
    var next = GroundHistory.open(world.problem(), solved, store, List.of());

    assertThrows(Refusal.class, () -> next.verifyPredecessor(floor));
  }
}
