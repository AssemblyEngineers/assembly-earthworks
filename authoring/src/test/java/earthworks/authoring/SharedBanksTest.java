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
import java.util.Arrays;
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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Solves two water bodies on the two sides of one wall, as at a lock gate or a weir.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. The upper channel
/// runs from x 2 to 4 and the lower from x 6 to 8, both over z 4 to 6, so the column at x 5 is the
/// one bank between them. The upper water is at Y 4 and 5 over a bed at Y 3, and the lower water at
/// Y 2 and 3 over a bed at Y 1.
final class SharedBanksTest {
  private static final BlockState AIR = originalState(Ground.AIR);
  private static final String WATER = "minecraft:water";
  private static final String SAND = "minecraft:sand";
  private static final String CLAY = "minecraft:clay";
  private static final String BRICKS = "minecraft:stone_bricks";
  private static final int WALL_X = 5;

  private final CapturedWorld world = new CapturedWorld();
  private final EarthworkSolver warm = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);

  private Name channel(String name, int fromX, int toX, int level, int depth, String shore) {
    var points = List.of(new Position(fromX, 0, 5), new Position(toX, 0, 5));
    return world.registerBody(name, BasinShape.CHANNEL, points, 3, level, depth, shore);
  }

  private Name upper() {
    return channel("upper", 2, 4, 5, 2, SAND);
  }

  private Name lower() {
    return channel("lower", 6, 8, 3, 2, SAND);
  }

  private Name structure(String name, Formation.Builder formation) throws IOException {
    return world.registerFormation(name, formation);
  }

  private void fit(Name... fits) {
    world.fitFormations(fits);
  }

  private BlockState original(int y) {
    return originalState(CapturedWorld.intactBlock(y));
  }

  /// The wall column over z 4 to 6, from `fromY` through `toY`.
  private static List<Position> wall(int fromY, int toY) {
    var cells = new ArrayList<Position>();
    for (int z = 4; z <= 6; z++) {
      for (int y = fromY; y <= toY; y++) {
        cells.add(new Position(WALL_X, y, z));
      }
    }
    return cells;
  }

  private Formation.Builder sealed(List<Position> cells) {
    return sealAlso(Formation.builder(), cells);
  }

  private Formation.Builder sealAlso(Formation.Builder formation, List<Position> cells) {
    for (var cell : cells) {
      int x = (int) cell.x();
      int y = (int) cell.y();
      int z = (int) cell.z();
      formation.hold(x, z, y, y, original(y)).seal(x, z, y, y);
    }
    return formation;
  }

  private Formation.Builder spillAlso(Formation.Builder formation, List<Position> cells) {
    for (var cell : cells) {
      int x = (int) cell.x();
      int y = (int) cell.y();
      int z = (int) cell.z();
      formation.hold(x, z, y, y, original(y)).spill(x, z, y, y);
    }
    return formation;
  }

  /// A weir: a sealed crest up to the lower water's top and one over, with a spill at the upper
  /// level.
  private Formation.Builder weir() {
    return spillAlso(sealed(wall(2, 4)), wall(5, 5));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private Solution solution() {
    return solved(world.solve(warm));
  }

  private Stop stop() {
    var stopped = assertInstanceOf(Stopped.class, world.solve(warm));
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private void assertStops(String reason, int x, int y, int z) {
    var stop = stop();
    assertTrue(stop.reason().contains(reason), stop::reason);
    assertEquals(Ground.cell(x, y, z), stop.box());
  }

  private Map<Position, String> applied() throws Exception {
    return world.apply(solution());
  }

  private static byte[] bytes(ByteBuffer data) {
    var bytes = new byte[data.remaining()];
    data.duplicate().get(bytes);
    return bytes;
  }

  private static void assertSameBytes(Solution first, Solution second) {
    assertArrayEquals(bytes(first.data()), bytes(second.data()));
    assertArrayEquals(
        bytes(first.storeFiles().getFirst().data()), bytes(second.storeFiles().getFirst().data()));
  }

  /// The sentences of a summary that say where water leaves.
  private static List<String> spillReports(Solution solution) {
    return Arrays.stream(solution.summary().split("(?<=\\.) "))
        .filter(sentence -> sentence.startsWith("Water leaves"))
        .toList();
  }

  /// Puts an applied plan into the captured world, its water as sources.
  private void capture(Map<Position, String> changed) {
    changed.forEach((cell, block) -> {
      if (block.equals(WATER)) {
        world.captureState(cell, WaterBodies.SOURCE);
      } else {
        world.captureBlock(cell, block);
      }
    });
  }

  private static void assertWater(Map<Position, String> changed, int x, int fromY, int toY) {
    for (int z = 4; z <= 6; z++) {
      for (int y = fromY; y <= toY; y++) {
        assertEquals(WATER, changed.get(new Position(x, y, z)), "at " + x + " " + y + " " + z);
      }
    }
  }

  @Nested
  class Gate {
    @Test
    void twoChannelsAtTwoLevelsShareASealedGate() throws Exception {
      fit(structure("gate", sealed(wall(2, 5))), upper(), lower());

      var solution = solution();
      var changed = world.apply(solution);

      assertWater(changed, 4, 4, 5);
      assertWater(changed, 6, 2, 3);
      assertEquals(List.of(), spillReports(solution));
    }

    /// Every cell that either body holds water against has to be sealed, and no other.
    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5})
    void oneSharedCellOfPlainGroundStops(int y) throws Exception {
      var cells = wall(2, 5);
      cells.remove(new Position(WALL_X, y, 6));
      fit(structure("gate", sealed(cells)), upper(), lower());

      var stop = stop();

      assertEquals(
          "The footprint defined by Water body points for lower overlaps or shares a bank with"
              + " upper. They may share a bank only where a structure seals or spills each block"
              + " beside their water.",
          stop.reason());
      assertEquals(Ground.cell(WALL_X, y, 6), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("lower"), new Name("points"))), stop.subject());
    }

    @Test
    void aWallOfPlainGroundStops() throws Exception {
      fit(upper(), lower());

      assertStops("shares a bank with upper", WALL_X, 4, 4);
    }

    @Test
    void theOrderOfTheBodiesNamesTheSecond() throws Exception {
      fit(lower(), upper());

      assertStops("points for upper overlaps or shares a bank with lower", WALL_X, 2, 4);
    }

    /// The upper water is at Y 5 alone and the lower at Y 2 alone, so the ground between them in
    /// the wall touches neither.
    @ParameterizedTest
    @ValueSource(strings = {CLAY, SAND})
    void groundBetweenTheTwoWatersStaysGround(String upperShore) throws Exception {
      var high = channel("upper", 2, 4, 5, 1, upperShore);
      var low = channel("lower", 6, 8, 2, 1, SAND);
      var cells = wall(2, 2);
      cells.addAll(wall(5, 5));
      fit(structure("gate", sealed(cells)), high, low);

      var changed = applied();

      // The lining goes one block over each water, and none between.
      assertEquals(SAND, changed.get(new Position(WALL_X, 2, 5)));
      assertEquals(SAND, changed.get(new Position(WALL_X, 3, 5)));
      assertFalse(changed.containsKey(new Position(WALL_X, 4, 5)));
      assertEquals(upperShore, changed.get(new Position(WALL_X, 5, 5)));
    }

    /// Where the two linings reach one cell, the body that comes first in Landforms to fit lines
    /// it.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFirstBodyLinesACellThatBothReach(boolean isUpperFirst) throws Exception {
      var high = channel("upper", 2, 4, 5, 2, CLAY);
      var low = channel("lower", 6, 8, 3, 2, SAND);
      var gate = structure("gate", sealed(wall(2, 5)));
      fit(gate, isUpperFirst ? high : low, isUpperFirst ? low : high);

      var changed = applied();

      assertEquals(SAND, changed.get(new Position(WALL_X, 2, 5)));
      assertEquals(SAND, changed.get(new Position(WALL_X, 3, 5)));
      assertEquals(isUpperFirst ? CLAY : SAND, changed.get(new Position(WALL_X, 4, 5)));
      assertEquals(CLAY, changed.get(new Position(WALL_X, 5, 5)));
    }

    @Test
    void aBuiltGateAndAPlannedOneGiveTheSameBytes() throws Exception {
      fit(structure("gate", sealed(wall(2, 5))), upper(), lower());
      var planned = solution();

      wall(2, 5).forEach(cell -> world.captureBlock(cell, BRICKS));
      var built = solution();

      assertSameBytes(planned, built);
    }

    @Test
    void aWallTwoCellsThickNeedsNoStructure() throws Exception {
      fit(upper(), channel("lower", 7, 8, 3, 2, SAND));

      var changed = applied();

      assertWater(changed, 4, 4, 5);
      assertWater(changed, 7, 2, 3);
    }

    @Test
    void channelsWithNoWallBetweenThemStop() throws Exception {
      fit(structure("gate", sealed(wall(2, 5))), upper(), channel("lower", 5, 8, 3, 2, SAND));

      assertStops("points for lower overlaps or shares a bank with upper", WALL_X, 3, 4);
    }

    /// The diagonal cell past the end of the wall touches no water, so it may stand open.
    @Test
    void anOpenCellDiagonalToTheEndOfTheSharedWallDoesNotLeak() throws Exception {
      for (int y = 2; y <= 5; y++) {
        world.captureBlock(WALL_X, y, 3, Ground.AIR);
        world.captureBlock(WALL_X, y, 7, Ground.AIR);
      }
      fit(structure("gate", sealed(wall(2, 5))), upper(), lower());

      solution();
    }

    @Test
    void aSealDiagonalToAGapAtTheEndOfTheSharedWallDoesNotCloseIt() throws Exception {
      var cells = wall(2, 5);
      for (int y = 2; y <= 5; y++) {
        cells.remove(new Position(WALL_X, y, 6));
        world.captureBlock(WALL_X, y, 6, Ground.AIR);
        cells.add(new Position(WALL_X, y, 7));
      }
      fit(structure("gate", sealed(cells)), upper(), lower());

      assertStops("shares a bank", WALL_X, 4, 6);
    }

    /// Two lakes that meet at a corner share the two columns beside that corner.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lakesThatMeetAtACornerShareTwoColumns(boolean isSealed) throws Exception {
      var first =
          world.registerBody("first", BasinShape.LAKE, lake(2, 4), 0, 5, 2, "minecraft:sand");
      var second =
          world.registerBody("second", BasinShape.LAKE, lake(5, 7), 0, 3, 2, "minecraft:sand");
      var cells = new ArrayList<Position>();
      for (int y = 2; y <= 5; y++) {
        cells.add(new Position(5, y, 4));
        if (isSealed) {
          cells.add(new Position(4, y, 5));
        }
      }
      fit(structure("gate", sealed(cells)), first, second);

      if (isSealed) {
        solution();
      } else {
        assertStops("second overlaps or shares a bank with first", 4, 4, 5);
      }
    }

    private List<Position> lake(int from, int to) {
      return List.of(
          new Position(from, 0, from),
          new Position(to, 0, from),
          new Position(to, 0, to),
          new Position(from, 0, to));
    }

    @Test
    void aLockChamberStandsBetweenTwoChannels() throws Exception {
      var high = channel("upper", 1, 2, 5, 2, SAND);
      var chamber = channel("chamber", 4, 5, 4, 2, SAND);
      var low = channel("lower", 7, 8, 3, 2, SAND);
      var gates = Formation.builder();
      for (int z = 4; z <= 6; z++) {
        for (int y = 2; y <= 5; y++) {
          gates.hold(3, z, y, y, original(y)).seal(3, z, y, y);
          gates.hold(6, z, y, y, original(y)).seal(6, z, y, y);
        }
      }
      fit(structure("gates", gates), high, chamber, low);

      var changed = applied();

      assertWater(changed, 2, 4, 5);
      assertWater(changed, 4, 3, 4);
      assertWater(changed, 7, 2, 3);
    }

    /// Changes the upper water of a gate that is built, and keeps the lower body.
    @Test
    void oneBodyChangesWhileTheOtherStays() throws Exception {
      var gate = structure("gate", sealed(wall(2, 5)));
      var low = lower();
      fit(gate, upper(), low);
      var first = solution();
      capture(world.apply(first));
      wall(2, 5).forEach(cell -> world.captureBlock(cell, BRICKS));
      world.acceptProposal(first);

      fit(gate, channel("upper", 2, 4, 5, 1, SAND), low);
      var changed = world.apply(solution());
      changed
          .entrySet()
          .removeIf(write -> {
            var cell = write.getKey();
            return write.getValue().equals(world.block(cell.x(), cell.y(), cell.z()));
          });

      // The upper bed rises a block, and nothing on the lower side changes.
      assertEquals(SAND, changed.get(new Position(4, 4, 5)));
      assertTrue(changed.keySet().stream().allMatch(cell -> cell.x() < WALL_X), changed::toString);
    }
  }

  @Nested
  class Weir {
    @Test
    void theUpperBodyPassesOverTheCrest() throws Exception {
      fit(structure("weir", weir()), upper(), lower());

      var solution = solution();
      var changed = world.apply(solution);

      assertWater(changed, 4, 4, 5);
      assertWater(changed, 6, 2, 3);
      for (var cell : wall(5, 5)) {
        assertFalse(changed.containsKey(cell), () -> "the earthwork wrote the spill at " + cell);
      }
      for (var cell : wall(2, 4)) {
        assertEquals(SAND, changed.get(cell), () -> "the crest at " + cell);
      }
      assertEquals(
          List.of("Water leaves upper at a spill of weir, at 5 5 4."), spillReports(solution));
    }

    @Test
    void aBuiltWeirAndAPlannedOneGiveTheSameBytes() throws Exception {
      fit(structure("weir", weir()), upper(), lower());
      var planned = solution();

      wall(2, 4).forEach(cell -> world.captureBlock(cell, BRICKS));
      wall(5, 5).forEach(cell -> world.captureBlock(cell, Ground.AIR));
      var built = solution();

      assertSameBytes(planned, built);
    }

    /// Water over the crest flows through the spill and falls into the cells that the earthwork cut
    /// above the lower water. A claim hides it there from the next solve.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFallMustBeClaimedForTheWeirToSolveAgain(boolean isClaimed) throws Exception {
      var fall = new ArrayList<Position>();
      for (var cell : wall(4, 5)) {
        fall.add(new Position(WALL_X + 1, cell.y(), cell.z()));
      }
      var weir = weir();
      if (isClaimed) {
        spillAlso(weir, fall);
      }
      fit(structure("weir", weir), upper(), lower());
      var first = solution();
      capture(world.apply(first));
      wall(2, 4).forEach(cell -> world.captureBlock(cell, BRICKS));
      var flowing = new BlockState(WATER, Map.of("level", "1"));
      wall(5, 5).forEach(cell -> world.captureState(cell, flowing));
      fall.forEach(cell -> world.captureState(cell, flowing));
      world.acceptProposal(first);

      if (isClaimed) {
        assertArrayEquals(bytes(first.data()), bytes(solution().data()));
      } else {
        assertStops("This block changed since the Saved solution", WALL_X + 1, 4, 4);
      }
    }

    @Test
    void anOpenCrestCellThatNoFormationMarksStops() throws Exception {
      wall(5, 5).forEach(cell -> world.captureBlock(cell, Ground.AIR));
      fit(structure("weir", sealed(wall(2, 4))), upper(), lower());

      assertStops("shares a bank with upper", WALL_X, 5, 4);
    }

    @Test
    void anOpenCrestCellThatAStructureOnlyHoldsStops() throws Exception {
      wall(5, 5).forEach(cell -> world.captureBlock(cell, Ground.AIR));
      var held = sealed(wall(2, 4));
      for (int z = 4; z <= 6; z++) {
        held.hold(WALL_X, z, 5, 5, AIR);
      }
      fit(structure("weir", held), upper(), lower());

      assertStops("shares a bank with upper", WALL_X, 5, 4);
    }
  }

  @Nested
  class OpenGate {
    @Test
    void bothBodiesStandBesideTheSpillAndBothAreNamed() throws Exception {
      fit(structure("lock", spillAlso(Formation.builder(), wall(2, 5))), upper(), lower());

      var solution = solution();
      var changed = world.apply(solution);

      assertWater(changed, 4, 4, 5);
      assertWater(changed, 6, 2, 3);
      assertTrue(
          changed.keySet().stream().noneMatch(cell -> cell.x() == WALL_X), changed::toString);
      assertEquals(
          List.of(
              "Water leaves upper at a spill of lock, at 5 4 4.",
              "Water leaves lower at a spill of lock, at 5 2 4."),
          spillReports(solution));
    }

    @Test
    void theReportNamesEachFormationOnce() throws Exception {
      var near = wall(2, 5);
      var far = near.stream().filter(cell -> cell.z() == 6).toList();
      near.removeAll(far);
      var both = new ArrayList<>(far);
      both.add(new Position(WALL_X, 4, 5));
      fit(
          structure("near", spillAlso(Formation.builder(), near)),
          structure("far", spillAlso(Formation.builder(), both)),
          upper(),
          lower());

      assertEquals(
          List.of(
              "Water leaves upper at a spill of near, at 5 4 4.",
              "Water leaves upper at a spill of far, at 5 4 6.",
              "Water leaves lower at a spill of near, at 5 2 4.",
              "Water leaves lower at a spill of far, at 5 2 6."),
          spillReports(solution()));
    }

    @Test
    void twoLevelsOfOneWaterMeetAtOneSpill() throws Exception {
      var other = channel("lower", 6, 8, 5, 2, SAND);
      fit(structure("lock", spillAlso(Formation.builder(), wall(4, 5))), upper(), other);

      assertEquals(2, spillReports(solution()).size());
    }
  }

  /// One channel, with its eastern bank at the wall column.
  @Nested
  class OneBody {
    private void openTheBank() {
      wall(4, 5).forEach(cell -> world.captureBlock(cell, Ground.AIR));
    }

    private Formation.Builder spillAt(List<Position> cells, BlockState original) {
      var formation = Formation.builder();
      for (var cell : cells) {
        int x = (int) cell.x();
        int y = (int) cell.y();
        int z = (int) cell.z();
        formation.hold(x, z, y, y, original).spill(x, z, y, y);
      }
      return formation;
    }

    @Test
    void anOpenBankPassesWhereItIsASpill() throws Exception {
      openTheBank();
      // The ground beside the open bank falls two blocks.
      world.allowSlopes(2);
      fit(structure("outlet", spillAt(wall(4, 5), AIR)), upper());

      assertEquals(
          List.of("Water leaves upper at a spill of outlet, at 5 4 4."), spillReports(solution()));
    }

    @Test
    void aSpillThatNoWaterStandsBesideIsNotNamed() throws Exception {
      fit(structure("outlet", spillAt(wall(6, 6), AIR)), upper());

      assertEquals(List.of(), spillReports(solution()));
    }

    @Test
    void aSpillOutsideTheAreasLetsNothingThrough() throws Exception {
      world.declareAreas(
          List.of(
              new Box(new Position(0, 0, 0), new Position(4, 12, 10)),
              new Box(new Position(WALL_X, 0, 0), new Position(10, 4, 10))));
      fit(structure("outlet", spillAlso(Formation.builder(), wall(5, 5))), upper());

      assertStops("gap in bank", WALL_X, 5, 4);
    }

    /// The claim says that the structure found grass there, which it will take away.
    @Test
    void aSpillInTheBedStopsTheWaterAboveIt() throws Exception {
      fit(structure("outlet", spillAt(List.of(new Position(3, 3, 5)), original(3))), upper());

      assertStops("gap underneath the bed", 3, 3, 5);
    }

    @Test
    void aSpillUnderTheBedStops() throws Exception {
      fit(structure("outlet", spillAt(List.of(new Position(3, 2, 5)), original(2))), upper());

      assertStops("gap underneath the bed", 3, 2, 5);
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5})
    void aSpillWhereASourceGoesStops(int y) throws Exception {
      fit(structure("outlet", spillAt(List.of(new Position(3, y, 5)), original(y))), upper());

      var stop = stop();

      assertEquals(
          "Water body points for upper would put water at Y "
              + y
              + " in a spill that a structure keeps open.",
          stop.reason());
      assertEquals(Ground.cell(3, y, 5), stop.box());
    }

    /// The sand shore would stand on the outlet, so the dirt over it stays.
    @ParameterizedTest
    @ValueSource(strings = {SAND, "minecraft:gravel"})
    void theGroundOverASpillStaysWhereTheShoreFalls(String shore) throws Exception {
      var pond = channel("upper", 2, 4, 5, 2, shore);
      fit(structure("outlet", spillAt(List.of(new Position(WALL_X, 4, 5)), original(4))), pond);

      var changed = applied();

      assertFalse(changed.containsKey(new Position(WALL_X, 5, 5)), changed::toString);
      assertEquals(shore, changed.get(new Position(WALL_X, 5, 4)));
    }

    /// The cell over the water is lined only for looks, and a falling shore there would still drop.
    @Test
    void theCellOverASpillAtTheWaterLevelStaysBare() throws Exception {
      var pond = channel("upper", 2, 4, 4, 1, SAND);
      fit(structure("outlet", spillAt(List.of(new Position(WALL_X, 4, 5)), original(4))), pond);

      var changed = applied();

      assertFalse(changed.containsKey(new Position(WALL_X, 5, 5)), changed::toString);
    }

    @Test
    void aShoreThatDoesNotFallLinesTheGroundOverASpill() throws Exception {
      var pond = channel("upper", 2, 4, 5, 2, CLAY);
      fit(structure("outlet", spillAt(List.of(new Position(WALL_X, 4, 5)), original(4))), pond);

      assertEquals(CLAY, applied().get(new Position(WALL_X, 5, 5)));
    }

    /// Ground of sand or gravel cannot stay over the spill, and no falling shore can replace it.
    @ParameterizedTest
    @ValueSource(strings = {SAND, "minecraft:gravel"})
    void aFallingShoreStopsWhereTheGroundOverASpillFallsToo(String ground) throws Exception {
      world.captureBlock(WALL_X, 5, 5, ground);
      var cell = List.of(new Position(WALL_X, 4, 5));
      fit(structure("outlet", spillAlso(Formation.builder(), cell)), upper());

      var stop = stop();

      assertEquals(
          "The shore minecraft:sand for upper would fall into the spill of outlet under it.",
          stop.reason());
      assertEquals(Ground.cell(WALL_X, 5, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("upper"), new Name("shore"))), stop.subject());
    }

    @Test
    void aShoreThatDoesNotFallReplacesFallingGroundOverASpill() throws Exception {
      world.captureBlock(WALL_X, 5, 5, "minecraft:gravel");
      var cell = List.of(new Position(WALL_X, 4, 5));
      var pond = channel("upper", 2, 4, 5, 2, CLAY);
      fit(structure("outlet", spillAlso(Formation.builder(), cell)), pond);

      assertEquals(CLAY, applied().get(new Position(WALL_X, 5, 5)));
    }

    /// Lining the bank would cover the plant on it, and lining nothing leaves it.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlantOverASpillStaysWhereTheBankIsNotLined(boolean isSpill) throws Exception {
      var plant = new Position(WALL_X, 6, 5);
      world.captureBlock(plant, "minecraft:grass");
      var cell = List.of(new Position(WALL_X, 5, 5));
      var outlet = isSpill ? spillAlso(Formation.builder(), cell) : Formation.builder();
      fit(structure("outlet", outlet), upper());

      var changed = applied();

      assertEquals(isSpill ? null : Ground.AIR, changed.get(plant));
    }
  }

  /// Grading that would put ground into a spill has nowhere to put it.
  @Nested
  class Fill {
    private Formation.Builder spillOverAPlatform(int y) {
      return ClaimedCellsTest.platform(7).hold(5, 5, y, y, original(y)).spill(5, 5, y, y);
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 6})
    void aFillIntoASpillStops(int y) throws Exception {
      world.allowSlopes(1);
      fit(structure("outlet", spillOverAPlatform(y)));

      var stop = stop();

      assertTrue(
          stop.reason().startsWith("The terrain change would write minecraft:")
              && stop.reason().endsWith(" into a spill that a structure keeps open."),
          stop::reason);
      assertEquals(Ground.cell(5, y, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"))), stop.subject());
    }

    @Test
    void aCutGoesThroughASpill() throws Exception {
      world.allowSlopes(1);
      var formation = ClaimedCellsTest.platform(3).hold(5, 5, 5, 5, original(5)).spill(5, 5, 5, 5);
      fit(structure("outlet", formation));

      assertEquals(Ground.AIR, applied().get(new Position(5, 5, 5)));
    }

    /// The platform's skirt raises (3, 5) to Y 6 and matching plants go on it, but not in a spill.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nothingIsPlantedInASpill(boolean isSpill) throws Exception {
      for (int x = 0; x <= 10; x++) {
        for (int z = 0; z <= 10; z++) {
          if (Math.max(Math.abs(x - 5), Math.abs(z - 5)) > 2) {
            world.captureBlock(x, 6, z, "minecraft:grass");
          }
        }
      }
      world.replantMatching();
      world.allowSlopes(1);
      var formation = ClaimedCellsTest.platform(7);
      if (isSpill) {
        formation.hold(3, 5, 7, 7, AIR).spill(3, 5, 7, 7);
      }
      fit(structure("outlet", formation));

      var changed = applied();

      assertEquals(isSpill ? null : "minecraft:grass", changed.get(new Position(3, 7, 5)));
    }
  }

  /// A structure owes a cell where it has left air and still means to put a block back. For water
  /// that is air.
  @Nested
  class Owed {
    private Formation.Builder owe(List<Position> cells) {
      var formation = Formation.builder();
      for (var cell : cells) {
        int y = (int) cell.y();
        formation.owe((int) cell.x(), (int) cell.z(), y, y, original(y));
      }
      return formation;
    }

    @Test
    void anOwedCellIsAGapInABank() throws Exception {
      world.allowSlopes(2);
      fit(structure("leaves", owe(wall(4, 5))), upper());

      assertStops("gap in bank", WALL_X, 4, 4);
    }

    @Test
    void anOwedCellIsNoSealInASharedWall() throws Exception {
      var cells = wall(2, 5);
      var owed = cells.stream().filter(cell -> cell.y() == 3 && cell.z() == 5).toList();
      cells.removeAll(owed);
      fit(structure("gate", sealed(cells)), structure("leaves", owe(owed)), upper(), lower());

      assertStops("points for lower overlaps or shares a bank with upper", WALL_X, 3, 5);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSpillOfAnotherStructureWinsOverAnOwedCell(boolean isOwedFirst) throws Exception {
      var leaves = structure("leaves", owe(wall(2, 5)));
      var lock = structure("lock", spillAlso(Formation.builder(), wall(2, 5)));
      fit(isOwedFirst ? leaves : lock, isOwedFirst ? lock : leaves, upper(), lower());

      assertEquals(
          List.of(
              "Water leaves upper at a spill of lock, at 5 4 4.",
              "Water leaves lower at a spill of lock, at 5 2 4."),
          spillReports(solution()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSealOfAnotherStructureWinsOverAnOwedCell(boolean isOwedFirst) throws Exception {
      var leaves = structure("leaves", owe(wall(2, 5)));
      var gate = structure("gate", sealed(wall(2, 5)));
      fit(isOwedFirst ? leaves : gate, isOwedFirst ? gate : leaves, upper(), lower());

      assertEquals(List.of(), spillReports(solution()));
    }

    @Test
    void sandOverASpillIsJudgedWhereTheCellAboveIsOnlyOwed() throws Exception {
      world.captureBlock(8, 5, 5, SAND);
      var formation = Formation.builder().hold(8, 5, 4, 4, original(4)).spill(8, 5, 4, 4);
      formation.owe(8, 5, 5, 5, originalState(SAND));
      fit(structure("outlet", formation));

      solution();
    }
  }

  /// A spill holds nothing up, whether or not water stands beside it.
  @Nested
  class Support {
    private final Position over = new Position(8, 5, 5);

    private Formation.Builder spillUnderIt() {
      return Formation.builder().hold(8, 5, 4, 4, original(4)).spill(8, 5, 4, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {SAND, "minecraft:red_sand", "minecraft:gravel"})
    void fallingGroundOverASpillStops(String ground) throws Exception {
      world.captureBlock(over, ground);
      fit(structure("outlet", spillUnderIt()));

      var stop = stop();

      assertEquals("The " + ground + " over a spill of outlet would fall into it.", stop.reason());
      assertEquals(Ground.cell(8, 5, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"))), stop.subject());
    }

    @Test
    void sandThatAStructurePutsOverItsSpillIsItsOwn() throws Exception {
      world.captureBlock(over, SAND);
      var held = spillUnderIt().hold(8, 5, 5, 5, originalState(SAND));
      fit(structure("outlet", held));

      solution();
    }

    @Test
    void sandThatTheEarthworkCutsStandsOnNothing() throws Exception {
      world.allowSlopes(1);
      world.captureBlock(5, 5, 5, SAND);
      var formation = ClaimedCellsTest.platform(3).hold(5, 5, 4, 4, original(4)).spill(5, 5, 4, 4);
      fit(structure("outlet", formation));

      solution();
    }

    @Test
    void aBlockThatTheSupportCheckStrandsOnASpillStops() throws Exception {
      world.allowSlopes(1);
      var formation = ClaimedCellsTest.platform(3).hold(5, 5, 5, 5, original(5)).spill(5, 5, 5, 5);
      fit(structure("outlet", formation));
      world.strand(new Position(5, 6, 5));

      var stop = stop();

      assertTrue(
          stop.reason()
              .startsWith(
                  "The work would leave minecraft:air on a spill of outlet, which holds nothing up."),
          stop::reason);
      assertEquals(Ground.cell(5, 6, 5), stop.box());
    }

    /// The saved ground still writes the spill once the Areas have moved away from it, so its claim
    /// takes effect in a column that no Area surveys.
    @Test
    void aStrandedBlockOnASpillOutsideTheAreasStillNamesIt() throws Exception {
      world.allowSlopes(1);
      var cut = ClaimedCellsTest.platform(3).hold(5, 5, 5, 5, original(5)).spill(5, 5, 5, 5);
      fit(structure("outlet", cut));
      var first = solution();
      capture(world.apply(first));
      world.acceptProposal(first);
      world.declareAreas(List.of(new Box(new Position(0, 0, 0), new Position(3, 12, 10))));
      // The claims keep every cut cell beyond the Areas, so only those inside them are put back.
      var claims = Formation.builder();
      for (int x = 4; x <= 10; x++) {
        for (int z = 0; z <= 10; z++) {
          for (int y = 1; y <= 5; y++) {
            claims.hold(x, z, y, y, original(y));
          }
        }
      }
      fit(structure("outlet", claims.spill(5, 5, 5, 5)));
      world.strand(new Position(5, 6, 5));

      var stop = stop();

      assertTrue(stop.reason().contains("on a spill of outlet"), stop::reason);
    }

    @Test
    void aBlockThatTheSupportCheckStrandsInTheSpillIsTheStructures() throws Exception {
      world.allowSlopes(1);
      var formation = ClaimedCellsTest.platform(3).hold(5, 5, 5, 5, original(5)).spill(5, 5, 5, 5);
      fit(structure("outlet", formation));
      world.strand(new Position(5, 5, 5));

      solution();
    }
  }

  /// Three channels of one cell's width end at one column of wall, each at its own level.
  @Nested
  class ThreeAtOneColumn {
    private Name narrow(
        String name, Position from, Position to, int level, int depth, String shore) {
      return world.registerBody(
          name, BasinShape.CHANNEL, List.of(from, to), 1, level, depth, shore);
    }

    private void fitThree(int hole) throws IOException {
      var cells = new ArrayList<Position>();
      for (int y = 2; y <= 5; y++) {
        if (y != hole) {
          cells.add(new Position(WALL_X, y, 5));
        }
        cells.add(new Position(4, y, 4));
        cells.add(new Position(6, y, 4));
      }
      fit(
          structure("wall", sealed(cells)),
          narrow("west", new Position(2, 0, 5), new Position(4, 0, 5), 5, 1, SAND),
          narrow("east", new Position(6, 0, 5), new Position(8, 0, 5), 4, 1, CLAY),
          narrow("north", new Position(5, 0, 2), new Position(5, 0, 4), 3, 2, "minecraft:dirt"));
    }

    @Test
    void eachLevelOfTheColumnTakesTheShoreOfTheBodyThere() throws Exception {
      fitThree(0);

      var changed = applied();

      var shores = List.of("minecraft:dirt", "minecraft:dirt", CLAY, SAND);
      for (int y = 2; y <= 5; y++) {
        assertEquals(shores.get(y - 2), changed.get(new Position(WALL_X, y, 5)), "at Y " + y);
      }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5})
    void anOpenCellAtTheLevelOfAnyOfThemStops(int hole) throws Exception {
      fitThree(hole);

      assertStops("overlaps or shares a bank with west", WALL_X, hole, 5);
    }
  }

  /// The upper body reads the gate column first, and the water at Y 2 is only the lower body's.
  @Test
  void waterThatStoodInASharedBankStopsTheSecondBody() throws Exception {
    var cells = wall(2, 5);
    cells.remove(new Position(WALL_X, 2, 5));
    var gate = sealed(cells).hold(WALL_X, 5, 2, 2, originalState(WATER)).seal(WALL_X, 5, 2, 2);
    wall(2, 5).forEach(cell -> world.captureBlock(cell, BRICKS));
    fit(structure("gate", gate), upper(), lower());

    assertStops("Existing water or lava touches the bank for lower at Y 2", WALL_X, 2, 5);
  }

  @Nested
  class TwoFormations {
    private List<Position> one() {
      return List.of(new Position(WALL_X, 4, 5));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sealingAndSpillOfOneCellContradict(boolean isSealFirst) throws Exception {
      var seal = structure("seal", sealed(wall(2, 5)));
      var spill = structure("spill", spillAlso(Formation.builder(), one()));
      fit(isSealFirst ? seal : spill, isSealFirst ? spill : seal, upper(), lower());

      var stop = stop();

      assertEquals(
          "One formation in Landforms to fit seals water with this block and another marks it as a"
              + " spill. Details: conflicting claims.",
          stop.reason());
      assertEquals(Ground.cell(WALL_X, 4, 5), stop.box());
      assertEquals(
          Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
    }

    /// The contradiction is one cell above the foot of the run that meets it.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theStopBoxesTheContradictedCellOfALongerRun(boolean isSpillTheRun) throws Exception {
      var run = Formation.builder().hold(WALL_X, 5, 2, 3, original(2));
      var single = Formation.builder().hold(WALL_X, 5, 3, 3, original(3));
      if (isSpillTheRun) {
        run.spill(WALL_X, 5, 2, 3);
        single.seal(WALL_X, 5, 3, 3);
      } else {
        run.seal(WALL_X, 5, 2, 3);
        single.spill(WALL_X, 5, 3, 3);
      }
      fit(structure("single", single), structure("run", run), upper());

      assertStops("another marks it as a spill", WALL_X, 3, 5);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCellThatOneStructureHoldsAndAnotherSpillsSpills(boolean isSpillFirst) throws Exception {
      // Each original differs by height, so hold the cells one at a time.
      var plain = Formation.builder();
      for (var cell : wall(2, 5)) {
        int y = (int) cell.y();
        plain.hold(WALL_X, (int) cell.z(), y, y, original(y));
      }
      var holds = structure("held", plain);
      var spills = structure("lock", spillAlso(Formation.builder(), wall(2, 5)));
      fit(isSpillFirst ? spills : holds, isSpillFirst ? holds : spills, upper(), lower());

      solution();
    }

    /// The hold of the other structure covers one end of a two-cell spill, so the rest of the run
    /// has to keep its spill.
    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void aHoldOfPartOfASpillLeavesTheRestSpilling(int y) throws Exception {
      var held = Formation.builder().hold(WALL_X, 5, y, y, original(y));
      fit(
          structure("lock", spillAlso(Formation.builder(), wall(2, 5))),
          structure("held", held),
          upper(),
          lower());

      solution();
    }

    @Test
    void aCellThatOneStructureGivesBackAndAnotherSpillsSpills() throws Exception {
      var vacated = Formation.builder();
      for (var cell : wall(2, 5)) {
        int y = (int) cell.y();
        vacated.giveBack(WALL_X, (int) cell.z(), y, y, original(y));
      }
      fit(
          structure("old", vacated),
          structure("lock", spillAlso(Formation.builder(), wall(2, 5))),
          upper(),
          lower());

      solution();
    }
  }

  /// A design changes and leaves a source that the earthwork placed in what is now a spill.
  @Nested
  class OldWater {
    private final List<Position> pool =
        List.of(
            new Position(4, 4, 4),
            new Position(4, 4, 5),
            new Position(4, 4, 6),
            new Position(4, 5, 4),
            new Position(4, 5, 5),
            new Position(4, 5, 6));

    /// Claims the eastern end of the upper channel.
    private Name claimed(BlockState original, boolean isSpill) throws IOException {
      var formation = Formation.builder();
      for (var cell : pool) {
        int x = (int) cell.x();
        int y = (int) cell.y();
        int z = (int) cell.z();
        formation.hold(x, z, y, y, original);
        if (isSpill) {
          formation.spill(x, z, y, y);
        }
      }
      world.allowSlopes(2);
      return structure("outlet", formation);
    }

    private void fillTheChannel() throws Exception {
      fit(upper());
      var first = solution();
      capture(world.apply(first));
      world.acceptProposal(first);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSourceLeftInASpillOverAirIsCleared(boolean isSpill) throws Exception {
      pool.forEach(cell -> world.captureBlock(cell, Ground.AIR));
      fillTheChannel();

      fit(claimed(AIR, isSpill));
      var changed = applied();

      for (var cell : pool) {
        assertEquals(isSpill ? Ground.AIR : null, changed.get(cell), () -> "at " + cell);
      }
    }

    /// The new channel cuts past the claimed cells, so this solve writes them itself.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSourceThatACutCrossesInASpillIsCleared(boolean isSpill) throws Exception {
      fillTheChannel();

      fit(claimed(originalState("minecraft:dirt"), isSpill), channel("upper", 2, 4, 3, 2, SAND));
      var changed = applied();

      for (var cell : pool) {
        assertEquals(isSpill ? Ground.AIR : null, changed.get(cell), () -> "at " + cell);
      }
    }

    @Test
    void theGroundDoesNotGoBackIntoASpillThatHoldsOldWater() throws Exception {
      fillTheChannel();

      fit(claimed(originalState("minecraft:dirt"), true));
      var changed = applied();

      for (var cell : pool) {
        assertFalse(changed.containsKey(cell), () -> "written at " + cell);
      }
    }

    @Test
    void waterThatFlowsInASpillIsLeft() throws Exception {
      pool.forEach(cell -> world.captureBlock(cell, Ground.AIR));
      fillTheChannel();
      var flowing = new BlockState(WATER, Map.of("level", "1"));
      pool.forEach(cell -> world.captureState(cell, flowing));

      fit(claimed(AIR, true));
      var changed = applied();

      for (var cell : pool) {
        assertFalse(changed.containsKey(cell), () -> "written at " + cell);
      }
    }
  }

  /// The stop names a falling shore only where the lining would have laid it, had it not fallen.
  /// Anywhere else a shore of clay gets the same answer as one of sand.
  @Nested
  class ShoreOverSpill {
    private static final String SHORE =
        "The shore minecraft:sand for upper would fall into the spill of outlet under it.";
    private static final String SAND_FALLS = "The minecraft:sand over a spill of outlet would fall";

    /// The first words of the stop with this shore, or "solved".
    private String answer(String over, String shore) throws Exception {
      var each = new SharedBanksTest();
      each.world.allowSlopes(12);
      each.world.replantNothing();
      var formation = Formation.builder().hold(5, 5, 4, 4, original(4)).spill(5, 5, 4, 4);
      switch (over) {
        case "natural bank" -> {}
        case "air", "sand", "oak_leaves", "grass" ->
            each.world.captureBlock(5, 5, 5, "minecraft:" + over);
        case "sand over a column pinned below it" -> {
          each.world.captureBlock(5, 5, 5, SAND);
          formation.column(5, 5, 5, 0);
        }
        case "air over a pinned column" -> formation.column(5, 5, 3, 0);
        case "sand at the cell over the water" -> {
          each.world.captureBlock(5, 6, 5, SAND);
          formation.hold(5, 5, 5, 5, original(5)).spill(5, 5, 5, 5);
        }
        case "sand given back" -> formation.giveBack(5, 5, 5, 5, originalState(SAND));
        case "air given back" -> formation.giveBack(5, 5, 5, 5, AIR);
        case "sand given back into a hole" -> {
          each.world.captureBlock(5, 5, 5, "minecraft:air");
          each.world.captureBlock(5, 6, 5, "minecraft:stone");
          formation.giveBack(5, 5, 5, 5, originalState(SAND));
        }
        case "sand in a Keep box under the surface" -> {
          each.world.captureBlock(5, 5, 5, SAND);
          each.world.captureBlock(5, 6, 5, "minecraft:stone");
          each.world.keep(new Box(new Position(5, 5, 5), new Position(5, 5, 5)));
        }
        case "sand under a Keep box" -> {
          each.world.captureBlock(5, 5, 5, SAND);
          each.world.keep(new Box(new Position(5, 4, 5), new Position(5, 6, 5)));
        }
        default -> throw new AssertionError(over);
      }
      var pond = each.channel("upper", 2, 4, 5, 2, shore);
      each.fit(each.structure("outlet", formation), pond);
      var outcome = each.world.solve(warm);
      return outcome instanceof Stopped stopped ? stopped.stops().getFirst().reason() : "solved";
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "sand",
          "sand at the cell over the water",
          "sand given back",
          "sand given back into a hole"
        })
    void theShoreIsNamedWhereAnotherShoreWouldHaveBeenLaid(String over) throws Exception {
      assertEquals(SHORE, answer(over, SAND));
      assertEquals("solved", answer(over, CLAY));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "natural bank",
          "air",
          "oak_leaves",
          "grass",
          "sand over a column pinned below it",
          "air over a pinned column",
          "air given back",
          "sand under a Keep box"
        })
    void anotherShoreGetsTheSameAnswerElsewhere(String over) throws Exception {
      assertEquals(answer(over, CLAY), answer(over, SAND));
    }

    /// Sand in a Keep box stays, whatever the shore. Under the surface the box stops a shore of
    /// clay at the cell, and the sand is still what falls.
    @ParameterizedTest
    @ValueSource(strings = {"sand under a Keep box", "sand in a Keep box under the surface"})
    void sandThatTheShoreCannotReplaceIsNamedItself(String over) throws Exception {
      var reason = answer(over, SAND);

      assertTrue(reason.startsWith(SAND_FALLS), reason);
    }
  }

  @Test
  void aSummaryWithoutASpillSaysNothingOfOne() throws Exception {
    fit(upper());

    assertEquals(List.of(), spillReports(solution()));
  }
}
