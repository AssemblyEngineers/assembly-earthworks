package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Two stand-in structures that state different heights for the columns where one's footing runs
/// under the other's deck.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The road covers the
/// nine columns around (5, 5): its deck takes the place of the grass, and it asks for the ground
/// under the deck, at Y 4. The wall's footing runs under the three columns at X 4, where it asks
/// for the ground that it found, at Y 5.
final class RowsGivingWayTest {
  private static final BlockState GRASS = originalState("minecraft:grass_block");
  private static final BlockState STONE = originalState("minecraft:stone");
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final int FOUND = 5;
  private static final int UNDER_DECK = 4;
  private static final int FOOTING = 2;

  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void allowSteepSides() {
    world.allowSlopes(1);
  }

  private static Formation.Builder road(boolean holdsDeck) {
    var formation = Formation.builder();
    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        formation.column(x, z, UNDER_DECK, 3);
        if (holdsDeck) {
          formation.hold(x, z, FOUND, FOUND, GRASS);
        }
      }
    }
    return formation;
  }

  private static Formation.Builder road() {
    return road(true);
  }

  /// The wall's footing under the road's edge, from the bottom of the footing up to `highest`.
  private static Formation.Builder footing(int highest) {
    var formation = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      formation.hold(4, z, FOOTING, highest, STONE);
    }
    return formation;
  }

  private static Formation.Builder pinned(Formation.Builder formation, int top) {
    for (int z = 4; z <= 6; z++) {
      formation.column(4, z, top, 0);
    }
    return formation;
  }

  private static Formation.Builder wall() {
    return pinned(footing(FOOTING), FOUND);
  }

  private Name register(String name, Formation.Builder formation) throws IOException {
    return world.registerFormation(name, formation);
  }

  private void fit(Formation.Builder road, Formation.Builder wall) throws IOException {
    world.fitFormations(register("road", road), register("wall", wall));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static Stop stop(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private static byte[] bytes(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  /// What the earthwork makes of the road and the footing when the wall states no height at all.
  private byte[] withoutTheWallsRows() throws Exception {
    fit(road(), footing(FOOTING));
    return bytes(solved(world.solve()));
  }

  private String after(Map<Position, String> changed, int x, int y, int z) {
    return changed.getOrDefault(new Position(x, y, z), world.block(x, y, z));
  }

  @Test
  void theRowOverBuriedBlocksCountsAsNotGiven() throws Exception {
    var expected = withoutTheWallsRows();

    fit(road(), wall());
    var solution = solved(world.solve());
    var changed = world.apply(solution);

    assertArrayEquals(expected, bytes(solution));
    assertEquals(Ground.AIR, after(changed, 4, FOUND, 5));
    assertEquals("minecraft:dirt", after(changed, 4, UNDER_DECK, 5));
  }

  @Test
  void theFacesOfARowThatGivesWayGoWithIt() throws Exception {
    var expected = withoutTheWallsRows();
    var faced = footing(FOOTING);
    for (int z = 4; z <= 6; z++) {
      for (var side : Formation.Side.values()) {
        faced.face(4, z, FOUND, side);
      }
    }

    fit(road(), faced);

    assertArrayEquals(expected, bytes(solved(world.solve())));
  }

  @Test
  void aBlockDirectlyUnderTheOtherHeightIsStillBuried() throws Exception {
    fit(road(), pinned(footing(UNDER_DECK - 1), FOUND));

    solved(world.solve());
  }

  @Test
  void aHeldBlockAtTheOtherHeightStops() throws Exception {
    fit(road(), pinned(footing(UNDER_DECK), FOUND));

    var stop = stop(world.solve());

    assertEquals(
        "The fitted height Y 5 of wall conflicts with the fitted height Y 4 of road. See fitted"
            + " surface row 1 of wall and row 1 of road under Landforms to fit.",
        stop.reason());
    assertEquals(Ground.cell(4, FOUND, 4), stop.box());
    assertEquals(
        Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
  }

  @Test
  void theOrderAndTheNamesChangeNeitherTheAnswerNorTheStop() throws Exception {
    fit(road(), wall());
    var expected = bytes(solved(world.solve()));
    world.fitFormations(register("wall", wall()), register("road", road()));
    assertArrayEquals(expected, bytes(solved(world.solve())));
    world.fitFormations(register("b_road", road()), register("a_wall", wall()));
    assertArrayEquals(expected, bytes(solved(world.solve())));
    world.fitFormations(register("a_road", road()), register("b_wall", wall()));
    assertArrayEquals(expected, bytes(solved(world.solve())));

    var inTheDeck = pinned(footing(UNDER_DECK), FOUND);
    fit(road(), inTheDeck);
    var one = stop(world.solve());
    world.fitFormations(register("wall", inTheDeck), register("road", road()));
    var other = stop(world.solve());

    assertEquals(one.reason(), other.reason());
    assertEquals(one.box(), other.box());
    assertEquals(
        Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 0)), other.subject());
  }

  @Test
  void theOtherNeedsNoBlockThereForARowToGiveWay() throws Exception {
    fit(road(false), wall());
    var changed = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, after(changed, 4, FOUND, 5));
  }

  @Test
  void aRowWithoutABlockNeverGivesWay() throws Exception {
    fit(road(false), pinned(Formation.builder(), FOUND));

    assertTrue(stop(world.solve()).reason().contains(" of wall conflicts with "));
  }

  /// Cells given back or owed are not held, so they cover nothing that a row could give way for.
  @Test
  void aStructureThatLetItsBlocksGoKeepsItsRow() throws Exception {
    var gone = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      gone.column(4, z, FOUND, 0).giveBack(4, z, FOOTING, FOOTING, STONE);
    }

    fit(road(false), gone);

    assertTrue(stop(world.solve()).reason().contains(" of wall conflicts with "));
  }

  @Test
  void nothingGivesWayWhereBothCould() throws Exception {
    var low = Formation.builder();
    for (int z = 4; z <= 6; z++) {
      low.column(4, z, UNDER_DECK, 0).hold(4, z, 1, 1, STONE);
    }

    fit(low, wall());

    assertTrue(stop(world.solve()).reason().contains(" of wall conflicts with "));
  }

  @Test
  void aRowThatAsksForClearBlocksNeverGivesWay() throws Exception {
    var cleared = footing(FOOTING);
    for (int z = 4; z <= 6; z++) {
      cleared.column(4, z, FOUND, 1);
    }

    fit(road(), cleared);

    assertTrue(stop(world.solve()).reason().contains(" of wall conflicts with "));
  }

  @Test
  void everyStructureUnderTheDeckGivesWay() throws Exception {
    world.fitFormations(
        register("road", road()),
        register("wall", footing(FOOTING)),
        register("second", footing(FOOTING)));
    var expected = bytes(solved(world.solve()));

    world.fitFormations(
        register("road", road()), register("wall", wall()), register("second", wall()));

    assertArrayEquals(expected, bytes(solved(world.solve())));
  }

  /// Two footings that could each give way to the other leave no answer, and the stop names those
  /// two in whatever order the three structures are fitted. The road, which asks for clear blocks,
  /// conflicts with neither.
  @Test
  void twoStructuresUnderTheDeckThatDisagreeStop() throws Exception {
    var road = register("road", road());
    var wall = register("wall", wall());
    var second = register("second", pinned(footing(FOOTING), FOUND + 1));

    for (var order :
        List.of(
            new Name[] {road, wall, second},
            new Name[] {road, second, wall},
            new Name[] {wall, second, road},
            new Name[] {second, road, wall})) {
      world.fitFormations(order);
      assertEquals(
          "The fitted height Y 6 of second conflicts with the fitted height Y 5 of wall. See fitted"
              + " surface row 1 of second and row 1 of wall under Landforms to fit.",
          stop(world.solve()).reason());
    }
  }

  /// The wall holds a footing under the road's height and a deck over it, so its row would uncover
  /// the deck.
  @Test
  void aColumnHeldBelowAndAboveTheOtherHeightKeepsItsRow() throws Exception {
    var both = wall();
    for (int z = 4; z <= 6; z++) {
      both.hold(4, z, FOUND + 2, FOUND + 2, STONE);
    }

    fit(road(), both);

    assertTrue(stop(world.solve()).reason().contains(" of wall conflicts with "));
  }

  @Test
  void buriedStructuresThatAgreeBothKeepTheirRows() throws Exception {
    world.fitFormations(
        register("wall", pinned(footing(FOOTING), UNDER_DECK)),
        register("second", pinned(footing(FOOTING), UNDER_DECK)));

    var changed = world.apply(solved(world.solve()));

    assertEquals(Ground.AIR, after(changed, 4, FOUND, 5));
  }

  @Test
  void theStopNamesTheSameOfTwoEqualRowsInAnyOrder() throws Exception {
    var road = register("road", road());
    var first = register("a_wall", pinned(footing(UNDER_DECK), FOUND));
    var second = register("b_wall", pinned(footing(UNDER_DECK), FOUND));

    for (var order : List.of(new Name[] {road, first, second}, new Name[] {road, second, first})) {
      world.fitFormations(order);
      var reason = stop(world.solve()).reason();
      assertTrue(reason.startsWith("The fitted height Y 5 of a_wall conflicts with "), reason);
    }
  }

  /// The wall gives way to the road, so the two are no conflict, though the wall's name sorts
  /// before the slab's.
  @Test
  void theStopNamesTwoStructuresThatConflict() throws Exception {
    world.fitFormations(
        register("road", road()),
        register("a_wall", wall()),
        register("b_slab", pinned(Formation.builder(), FOUND)));

    var reason = stop(world.solve()).reason();

    assertTrue(
        reason.startsWith(
            "The fitted height Y 5 of b_slab conflicts with the fitted height Y 4 of road."),
        reason);
  }

  @Test
  void theStopNamesTheRowOfEachStructure() throws Exception {
    var formation = wall().column(3, 4, FOUND, 0).hold(4, 6, UNDER_DECK, UNDER_DECK, STONE);

    fit(road(), formation);

    var reason = stop(world.solve()).reason();
    assertTrue(reason.contains("See fitted surface row 4 of wall and row 3 of road"), reason);
  }

  private enum Mark {
    SEALED(wall -> wall.seal(4, 5, FOOTING, FOOTING), road -> road),
    SPILL(wall -> wall.spill(4, 5, FOOTING, FOOTING), road -> road),
    OPENING_OF_THE_ONE_THAT_WOULD_GIVE_WAY(wall -> wall.opening(4, 5, 0, 1), road -> road),
    OPENING_OF_THE_OTHER(wall -> wall, road -> road.opening(4, 5, 0, 1));

    private final UnaryOperator<Formation.Builder> onWall;
    private final UnaryOperator<Formation.Builder> onRoad;

    Mark(UnaryOperator<Formation.Builder> onWall, UnaryOperator<Formation.Builder> onRoad) {
      this.onWall = onWall;
      this.onRoad = onRoad;
    }
  }

  @ParameterizedTest
  @EnumSource(Mark.class)
  void anOpeningASealOrASpillKeepsTheStop(Mark mark) throws Exception {
    fit(mark.onRoad.apply(road()), mark.onWall.apply(wall()));

    var reason = stop(world.solve()).reason();

    assertTrue(reason.contains(" of wall conflicts with "), reason);
  }

  /// Built, the road's deck and the footing stand, and the wall that is solved again finds the
  /// ground under the deck where it found the grass before.
  @Test
  void theAnswerIsTheSameBuiltAndNotBuilt() throws Exception {
    fit(road(), wall());
    var unbuilt = bytes(solved(world.solve()));

    for (int x = 4; x <= 6; x++) {
      for (int z = 4; z <= 6; z++) {
        world.captureBlock(x, FOUND, z, BRICKS);
      }
    }
    for (int z = 4; z <= 6; z++) {
      world.captureBlock(4, FOOTING, z, BRICKS);
    }
    assertArrayEquals(unbuilt, bytes(solved(world.solve())));

    fit(road(), pinned(footing(FOOTING), UNDER_DECK));
    assertArrayEquals(unbuilt, bytes(solved(world.solve())));
  }

  @Test
  void rowsThatAgreeAreBothGiven() throws Exception {
    fit(road(), pinned(footing(FOOTING), UNDER_DECK));
    var agreeing = bytes(solved(world.solve()));

    assertArrayEquals(withoutTheWallsRows(), agreeing);
    assertEquals(List.of(), solved(world.solve()).stops());
  }
}
