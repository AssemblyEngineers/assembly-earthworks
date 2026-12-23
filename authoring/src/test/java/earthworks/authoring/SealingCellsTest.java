package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.CapturedWorld.BasinShape;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/// Solves water bodies whose banks and beds are partly a fitted structure's sealing cells.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The lake covers x 3
/// to 6 and z 3 to 6, with its bed at Y 3 and water at Y 4 and 5. Its eastern bank is the column at
/// x 7, which a quay closes where the ground there stops short of the water.
final class SealingCellsTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final String WATER = "minecraft:water";
  private static final String SAND = "minecraft:sand";
  private static final int QUAY_X = 7;
  private static final int BED_Y = 3;
  private static final int LEVEL = 5;

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  @BeforeEach
  void allowTheDropBehindAQuay() {
    world.allowSlopes(2);
  }

  /// Leaves the eastern bank without its two blocks at the water, as ground that falls away does.
  private void openTheEasternBank() {
    for (int z = 3; z <= 6; z++) {
      world.captureBlock(QUAY_X, 4, z, Ground.AIR);
      world.captureBlock(QUAY_X, 5, z, Ground.AIR);
    }
  }

  private static List<Position> quayCells() {
    var cells = new ArrayList<Position>();
    for (int z = 3; z <= 6; z++) {
      cells.add(new Position(QUAY_X, 4, z));
      cells.add(new Position(QUAY_X, 5, z));
    }
    return cells;
  }

  private static Formation.Builder sealed(List<Position> cells) {
    var formation = Formation.builder();
    for (var cell : cells) {
      int x = (int) cell.x();
      int y = (int) cell.y();
      int z = (int) cell.z();
      formation.hold(x, z, y, y, AIR).seal(x, z, y, y);
    }
    return formation;
  }

  /// Fits the lake after each of these structures.
  private void fitLake(Formation.Builder... structures) throws IOException {
    var lake = world.fitBasin(BasinShape.LAKE);
    var fits = new ArrayList<Name>();
    for (var structure : structures) {
      fits.add(world.registerFormation("quay" + fits.size(), structure));
    }
    fits.add(lake.name());
    world.fitFormations(fits.toArray(Name[]::new));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Stop stop(EarthworkSolver solver) {
    var stopped = assertInstanceOf(Stopped.class, world.solve(solver));
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private void assertStops(String reason, int x, int y, int z) {
    var stop = stop(warm);
    assertTrue(stop.reason().contains(reason), stop::reason);
    assertEquals(Ground.cell(x, y, z), stop.box());
  }

  private static byte[] bytes(ByteBuffer data) {
    var bytes = new byte[data.remaining()];
    data.duplicate().get(bytes);
    return bytes;
  }

  /// What a plan of this solution changes, over the plain as captured.
  private Map<Position, String> applied() throws Exception {
    return world.apply(solved(world.solve(warm)));
  }

  @Nested
  class Quay {
    @Test
    void aPlannedQuayIsTheLakesEasternBank() throws Exception {
      openTheEasternBank();
      fitLake(sealed(quayCells()));

      var changed = applied();

      for (var cell : quayCells()) {
        assertFalse(changed.containsKey(cell), () -> "the earthwork wrote " + cell);
        assertEquals(WATER, changed.get(new Position(QUAY_X - 1, cell.y(), cell.z())));
      }
    }

    @Test
    void theSameCellsStopTheSolveWhenTheyAreOnlyHeld() throws Exception {
      openTheEasternBank();
      var held = Formation.builder();
      for (int z = 3; z <= 6; z++) {
        held.hold(QUAY_X, z, 4, 5, AIR);
      }
      fitLake(held);

      assertStops("There is a gap in bank containment for pond", QUAY_X, 4, 3);
    }

    @Test
    void oneCellLeftOutOfTheFormationIsNamedAsTheGap() throws Exception {
      openTheEasternBank();
      var cells = quayCells();
      cells.remove(new Position(QUAY_X, 5, 4));
      fitLake(sealed(cells));

      var stop = stop(warm);

      assertEquals(Ground.cell(QUAY_X, 5, 4), stop.box());
      assertEquals(
          "There is a gap in bank containment for pond at Water level Y 5. The bank block here is"
              + " minecraft:air.",
          stop.reason());
      assertEquals(
          Optional.of(new StopSubject(BasinShape.LAKE.name, new Name("level"))), stop.subject());
    }

    @Test
    void waterThatStoodInASealedCellStillStops() throws Exception {
      openTheEasternBank();
      var quay = sealed(quayCells().subList(0, 7));
      var water = originalState(WATER);
      quay.hold(QUAY_X, 6, 5, 5, water).seal(QUAY_X, 6, 5, 5);
      fitLake(quay);

      assertStops("Existing water or lava touches the bank", QUAY_X, 5, 6);
    }

    @Test
    void aBuiltQuayAndAPlannedOneGiveTheSameBytes() throws Exception {
      openTheEasternBank();
      fitLake(sealed(quayCells()));
      var planned = solved(world.solve(warm));

      quayCells().forEach(cell -> world.captureBlock(cell, BRICKS));
      var built = solved(world.solve(warm));

      assertArrayEquals(bytes(planned.data()), bytes(built.data()));
      assertArrayEquals(
          bytes(planned.storeFiles().getFirst().data()),
          bytes(built.storeFiles().getFirst().data()));
    }

    /// A quay cut into a whole bank. Its cells were dirt and grass, which an unsealed cell still
    /// counts as, so the seals left out change nothing that the solve decides.
    @Test
    void anUnsealedCellInAWholeBankCountsAsItsGround() throws Exception {
      var lake = world.fitBasin(BasinShape.LAKE);
      var frozen = new ArrayList<byte[]>();
      for (int unsealed : new int[] {0, 1, 8}) {
        var quay = Formation.builder();
        var cells = quayCells();
        for (var cell : cells) {
          int y = (int) cell.y();
          int z = (int) cell.z();
          var original = originalState(y == LEVEL ? "minecraft:grass_block" : "minecraft:dirt");
          quay.hold(QUAY_X, z, y, y, original);
          if (cells.indexOf(cell) >= unsealed) {
            quay.seal(QUAY_X, z, y, y);
          }
        }
        var name = world.registerFormation("quay" + unsealed, quay);
        world.fitFormations(name, lake.name());
        var solution = solved(world.solve(warm));
        frozen.add(bytes(solution.data()));
      }

      assertArrayEquals(frozen.get(0), frozen.get(1));
      assertArrayEquals(frozen.get(0), frozen.get(2));
    }

    @Test
    void groundAndSealingCellsMakeOneRing() throws Exception {
      // Two columns keep their dirt under the quay's top course, and two keep all of their ground.
      for (int z = 3; z <= 4; z++) {
        world.captureBlock(QUAY_X, 5, z, Ground.AIR);
      }
      fitLake(sealed(List.of(new Position(QUAY_X, 5, 3), new Position(QUAY_X, 5, 4))));

      var changed = applied();

      assertEquals("minecraft:sand", changed.get(new Position(QUAY_X, 4, 3)));
      assertEquals("minecraft:sand", changed.get(new Position(QUAY_X, 5, 6)));
      assertFalse(changed.containsKey(new Position(QUAY_X, 5, 3)));
    }

    @Test
    void aRingOfSealingCellsNeedsNoCorners() throws Exception {
      var ring = new ArrayList<Position>();
      for (int i = 3; i <= 6; i++) {
        for (int y = 4; y <= 5; y++) {
          ring.add(new Position(2, y, i));
          ring.add(new Position(QUAY_X, y, i));
          ring.add(new Position(i, y, 2));
          ring.add(new Position(i, y, 7));
        }
      }
      ring.forEach(cell -> world.captureBlock(cell, Ground.AIR));
      // Water flows through faces alone, so the four corners of the ring may stay open.
      for (int y = 4; y <= 5; y++) {
        for (int x : new int[] {2, QUAY_X}) {
          world.captureBlock(x, y, 2, Ground.AIR);
          world.captureBlock(x, y, 7, Ground.AIR);
        }
      }
      fitLake(sealed(ring));

      solved(world.solve(warm));
    }

    @Test
    void aSealingCellDiagonalToAGapDoesNotCloseIt() throws Exception {
      openTheEasternBank();
      world.captureBlock(QUAY_X, 4, 2, Ground.AIR);
      var cells = quayCells();
      cells.remove(new Position(QUAY_X, 4, 3));
      cells.add(new Position(QUAY_X, 4, 2));
      fitLake(sealed(cells));

      assertStops("gap in bank", QUAY_X, 4, 3);
    }

    @Test
    void sandRestsOnASealingCellAndIsLinedAsUsual() throws Exception {
      // The surface stays at Y 5 over a void that the quay fills.
      for (int z = 3; z <= 6; z++) {
        world.captureBlock(QUAY_X, 4, z, Ground.AIR);
        world.captureBlock(QUAY_X, 5, z, "minecraft:gravel");
      }
      var course = new ArrayList<Position>();
      for (int z = 3; z <= 6; z++) {
        course.add(new Position(QUAY_X, 4, z));
      }
      fitLake(sealed(course));

      assertEquals(SAND, applied().get(new Position(QUAY_X, 5, 3)));
    }
  }

  @Nested
  class Areas {
    private static final Box WEST = new Box(new Position(0, 0, 0), new Position(6, 12, 10));

    private static Box east(int topY) {
      return new Box(new Position(QUAY_X, 0, 0), new Position(10, topY, 10));
    }

    @Test
    void aSealingCellAboveItsAreaDoesNotCount() throws Exception {
      openTheEasternBank();
      world.declareAreas(List.of(WEST, east(4)));
      fitLake(sealed(quayCells()));

      assertStops("gap in bank", QUAY_X, 5, 3);
    }

    @Test
    void theSameCellsCountInsideTheArea() throws Exception {
      openTheEasternBank();
      world.declareAreas(List.of(WEST, east(5)));
      fitLake(sealed(quayCells()));

      solved(world.solve(warm));
    }
  }

  @Nested
  class Bed {
    /// The column (5, 4) of the bed drops to Y 1, below the bed at Y 3.
    private void dropTheBed() {
      for (int y = 2; y <= 5; y++) {
        world.captureBlock(5, y, 4, Ground.AIR);
      }
    }

    @Test
    void aFootingUpToTheBedCarriesTheWater() throws Exception {
      dropTheBed();
      fitLake(sealed(List.of(new Position(5, 2, 4), new Position(5, 3, 4))));

      var changed = applied();

      // The shore goes into the footing as into any held cell, where the structure's blocks win.
      assertEquals(SAND, changed.get(new Position(5, 2, 4)));
      assertEquals(SAND, changed.get(new Position(5, 3, 4)));
      assertEquals(WATER, changed.get(new Position(5, 4, 4)));
      assertEquals(WATER, changed.get(new Position(5, 5, 4)));
    }

    @Test
    void aBuiltFootingAndAPlannedOneGiveTheSameBytes() throws Exception {
      dropTheBed();
      fitLake(sealed(List.of(new Position(5, 2, 4), new Position(5, 3, 4))));
      var planned = solved(world.solve(warm));

      world.captureBlock(5, 2, 4, BRICKS);
      world.captureBlock(5, 3, 4, BRICKS);
      var built = solved(world.solve(warm));

      assertArrayEquals(bytes(planned.data()), bytes(built.data()));
    }

    @Test
    void aVoidUnderTheFootingIsNamed() throws Exception {
      dropTheBed();
      world.captureBlock(5, 1, 4, Ground.AIR);
      fitLake(sealed(List.of(new Position(5, 2, 4), new Position(5, 3, 4))));

      assertStops("gap underneath the bed", 5, 1, 4);
    }

    @Test
    void aFootingThatStopsShortOfTheBedIsNamed() throws Exception {
      dropTheBed();
      fitLake(sealed(List.of(new Position(5, 2, 4))));

      assertStops("gap underneath the bed", 5, 3, 4);
    }

    @Test
    void aSealingCellBacksTheBedOverACave() throws Exception {
      world.captureBlock(5, 2, 4, Ground.AIR);
      fitLake(sealed(List.of(new Position(5, 2, 4))));

      var changed = applied();

      assertEquals(SAND, changed.get(new Position(5, 3, 4)));
      assertFalse(changed.containsKey(new Position(5, 2, 4)));
    }

    @Test
    void aFootingCanBeTheBedItselfOverACave() throws Exception {
      world.captureBlock(5, 2, 4, Ground.AIR);
      world.captureBlock(5, 3, 4, Ground.AIR);
      fitLake(sealed(List.of(new Position(5, 2, 4), new Position(5, 3, 4))));

      var changed = applied();

      assertEquals(SAND, changed.get(new Position(5, 3, 4)));
      assertFalse(changed.containsKey(new Position(5, 2, 4)));
    }

    @Test
    void aSealingCellWhereWaterGoesStops() throws Exception {
      fitLake(sealed(List.of(new Position(4, 4, 4))));

      var stop = stop(warm);

      assertEquals(
          "Water body points for pond would put water at Y 4 in a cell that a structure fills to"
              + " seal water.",
          stop.reason());
      assertEquals(Ground.cell(4, 4, 4), stop.box());
      assertEquals(
          Optional.of(new StopSubject(BasinShape.LAKE.name, new Name("points"))), stop.subject());
    }

    @Test
    void aSealingCellAtTheWaterLevelStops() throws Exception {
      fitLake(sealed(List.of(new Position(4, LEVEL, 4))));

      assertStops("would put water at Y 5", 4, LEVEL, 4);
    }

    /// Where the ground stands above the water, a sealed cell there is no place for water.
    @Test
    void aSealingCellInGroundAboveTheWaterDoesNotStop() throws Exception {
      world.captureBlock(4, LEVEL + 1, 4, "minecraft:dirt");
      var slab = originalState("minecraft:dirt");
      fitLake(Formation.builder().hold(4, 4, 6, 6, slab).seal(4, 4, 6, 6));

      var changed = applied();

      assertEquals(Ground.AIR, changed.get(new Position(4, LEVEL + 1, 4)));
    }

    @Test
    void aSealingCellAboveTheWaterDoesNotStop() throws Exception {
      fitLake(sealed(List.of(new Position(4, LEVEL + 2, 4))));

      solved(world.solve(warm));
    }
  }

  /// A road strip across x 2 to 7 and z 5 to 6 at Y 8, with the channel of x 4 to 5 and z 4 to 7
  /// under it. The strip's columns at x 3 and 6 are the channel's banks there.
  @Nested
  class Crossing {
    private static final int ROAD_TOP = 8;

    private static Formation.Builder road() {
      var road = Formation.builder();
      for (int x = 2; x <= 7; x++) {
        for (int z = 5; z <= 6; z++) {
          road.column(x, z, ROAD_TOP, 1);
          if (x == 4 || x == 5) {
            road.opening(x, z, BED_Y + 1, LEVEL + 1);
          }
        }
      }
      return road;
    }

    private static Formation.Builder headwall(Formation.Builder road, int fromY, int toY) {
      for (int z = 5; z <= 6; z++) {
        road.hold(3, z, fromY, toY, AIR).seal(3, z, fromY, toY);
      }
      return road;
    }

    private void fit(Formation.Builder road) throws IOException {
      world.fitRoadAndChannel(road);
      world.allowSlopes(3);
    }

    /// A notch under the grass of the western bank, at the water.
    private void notchTheBank() {
      world.captureBlock(3, 4, 5, Ground.AIR);
      world.captureBlock(3, 4, 6, Ground.AIR);
    }

    @Test
    void aNotchInTheBankStopsTheCrossing() throws Exception {
      notchTheBank();
      fit(road());

      assertStops("gap in bank", 3, 4, 5);
    }

    @Test
    void aHeadwallClosesTheNotch() throws Exception {
      notchTheBank();
      fit(headwall(road(), BED_Y + 1, BED_Y + 1));

      var changed = applied();

      assertFalse(changed.containsKey(new Position(3, BED_Y + 1, 5)));
      assertEquals(WATER, changed.get(new Position(4, BED_Y + 1, 5)));
      assertEquals(WATER, changed.get(new Position(4, LEVEL, 6)));
    }

    @Test
    void theRoadsFillGoesOverHeadwallCellsAsOverAnyHeldCell() throws Exception {
      fit(headwall(road(), BED_Y + 1, ROAD_TOP - 1));

      var changed = applied();

      assertTrue(changed.containsKey(new Position(3, ROAD_TOP - 1, 5)));
    }

    @Test
    void aFootingUnderTheOpeningIsLinedFromTheGroundUp() throws Exception {
      for (int y = 2; y <= 5; y++) {
        world.captureBlock(4, y, 5, Ground.AIR);
      }
      var road = road();
      road.hold(4, 5, 2, BED_Y, AIR).seal(4, 5, 2, BED_Y);
      fit(road);

      var changed = applied();

      assertEquals(SAND, changed.get(new Position(4, 2, 5)));
      assertEquals(SAND, changed.get(new Position(4, BED_Y, 5)));
      assertEquals(WATER, changed.get(new Position(4, BED_Y + 1, 5)));
    }

    /// A culvert's base slab fills a cave under the channel's bed, with ground above it. The road's
    /// fill stands higher still.
    @Test
    void aSlabInACaveUnderTheOpeningCarriesTheWater() throws Exception {
      for (int y = 2; y <= BED_Y; y++) {
        world.captureBlock(4, y, 5, Ground.AIR);
      }
      var road = road();
      road.hold(4, 5, 2, BED_Y, AIR).seal(4, 5, 2, BED_Y);
      fit(road);

      var changed = applied();

      assertEquals(SAND, changed.get(new Position(4, BED_Y, 5)));
      assertFalse(changed.containsKey(new Position(4, 2, 5)));
      assertEquals(WATER, changed.get(new Position(4, BED_Y + 1, 5)));
    }

    /// The ground stands a block higher all over, so the road's fill copies soil deep enough to
    /// reach the notch under the top source block.
    @Test
    void aHeadwallClosesANotchUnderHigherGround() throws Exception {
      for (int x = 0; x <= 10; x++) {
        for (int z = 0; z <= 10; z++) {
          world.captureBlock(x, LEVEL + 1, z, "minecraft:dirt");
        }
      }
      world.captureBlock(3, LEVEL, 5, Ground.AIR);
      world.captureBlock(3, LEVEL, 6, Ground.AIR);
      fit(headwall(road(), LEVEL, LEVEL));

      var changed = applied();

      assertEquals(WATER, changed.get(new Position(4, LEVEL, 5)));
    }

    @Test
    void aSealingCellInAnOpeningStops() throws Exception {
      var road = road();
      road.hold(4, 5, LEVEL + 1, LEVEL + 1, AIR).seal(4, 5, LEVEL + 1, LEVEL + 1);
      fit(road);

      var stop = stop(warm);

      assertEquals(
          "A structure under Landforms to fit seals water with the cell at Y 6, but an opening from"
              + " Y 4 to Y 6 keeps it empty.",
          stop.reason());
      assertEquals(Ground.cell(4, LEVEL + 1, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 0)), stop.subject());
    }

    @Test
    void aSealingCellAtTheFootOfAnOpeningStops() throws Exception {
      var road = road();
      road.hold(4, 5, BED_Y + 1, BED_Y + 1, AIR).seal(4, 5, BED_Y + 1, BED_Y + 1);
      fit(road);

      assertStops("but an opening from Y 4 to Y 6 keeps it empty", 4, BED_Y + 1, 5);
    }

    @Test
    void aSealedRunThatReachesIntoTheClearSpaceStops() throws Exception {
      fit(headwall(road(), ROAD_TOP - 1, ROAD_TOP + 1));

      assertStops(
          "the clear space above the fitted surface at Y 8 keeps it empty", 3, ROAD_TOP + 1, 5);
    }

    @Test
    void aSealingCellInTheClearSpaceAboveTheRoadStops() throws Exception {
      fit(headwall(road(), ROAD_TOP + 1, ROAD_TOP + 1));

      assertStops(
          "the clear space above the fitted surface at Y 8 keeps it empty", 3, ROAD_TOP + 1, 5);
    }

    @Test
    void aSealingCellAboveTheClearSpaceDoesNotStop() throws Exception {
      fit(headwall(road(), ROAD_TOP + 2, ROAD_TOP + 2));

      solved(world.solve(warm));
    }
  }

  /// A dry earthwork has no water to seal, so it writes its ground at a sealing cell as at any held
  /// one. Only a formation that also keeps the cell clear contradicts itself.
  @Nested
  class Dry {
    private Formation.Builder platform(int top, int y) {
      return ClaimedCellsTest.platform(top).hold(5, 5, y, y, AIR).seal(5, 5, y, y);
    }

    private void fit(Formation.Builder formation) throws IOException {
      world.allowSlopes(1);
      world.fitFormations(world.registerFormation("quay", formation));
    }

    @Test
    void aCutGoesThroughASealingCell() throws Exception {
      var grass = originalState("minecraft:grass_block");
      fit(ClaimedCellsTest.platform(3).hold(7, 5, 5, 5, grass).seal(7, 5, 5, 5));

      var changed = applied();

      assertEquals(Ground.AIR, changed.get(new Position(7, 5, 5)));
    }

    @Test
    void aFillGoesOverASealingCell() throws Exception {
      fit(platform(7, 6));

      var changed = applied();

      assertEquals("minecraft:dirt", changed.get(new Position(5, 6, 5)));
    }

    /// Takes the dirt under the grass of one column, which the platform's fill then covers.
    private void hollow() {
      world.captureBlock(5, 4, 5, Ground.AIR);
    }

    @Test
    void aFillOverASealedCaveNeedsNoWaterBody() throws Exception {
      hollow();
      fit(platform(6, 4));

      var changed = applied();

      assertEquals("minecraft:stone", changed.get(new Position(5, 4, 5)));
    }

    @Test
    void aFillOverAHeldCaveStillStops() throws Exception {
      hollow();
      fit(ClaimedCellsTest.platform(6).hold(5, 5, 4, 4, AIR));

      assertStops("would fill part of an existing cave", 5, 4, 5);
    }

    @Test
    void theClearSpaceStillStopsWithoutWater() throws Exception {
      fit(platform(7, 8));

      assertStops("the clear space above the fitted surface at Y 7", 5, 8, 5);
    }

    @Test
    void aSealThatAnotherFormationKeepsClearStops() throws Exception {
      var seal = Formation.builder().hold(5, 5, 8, 8, AIR).seal(5, 5, 8, 8);
      world.allowSlopes(1);
      world.fitFormations(
          world.registerFormation("quay", seal),
          world.registerFormation("road", ClaimedCellsTest.platform(7)));

      var stop = stop(warm);

      assertEquals(Ground.cell(5, 8, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 0)), stop.subject());
    }
  }

  @Nested
  class Merging {
    @Test
    void aCellThatOneStructureHoldsAndAnotherSealsSeals() throws Exception {
      openTheEasternBank();
      var held = Formation.builder();
      for (int z = 3; z <= 6; z++) {
        held.hold(QUAY_X, z, 4, 5, AIR);
      }
      fitLake(sealed(quayCells()), held);

      solved(world.solve(warm));
    }

    @Test
    void theSealOfTheLaterFitCountsToo() throws Exception {
      openTheEasternBank();
      var givenBack = Formation.builder();
      for (int z = 3; z <= 6; z++) {
        givenBack.giveBack(QUAY_X, z, 4, 5, AIR);
      }
      fitLake(givenBack, sealed(quayCells()));

      solved(world.solve(warm));
    }
  }
}
