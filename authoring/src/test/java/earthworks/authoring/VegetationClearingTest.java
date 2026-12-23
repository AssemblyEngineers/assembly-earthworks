package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The trees and plants that a dependent's structure takes from the cells that it needs.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone.
final class VegetationClearingTest {
  private static final String LOG = "minecraft:oak_log";
  private static final String LEAF = "minecraft:oak_leaves";

  private final CapturedWorld world = new CapturedWorld();

  private static Position at(int x, int y, int z) {
    return new Position(x, y, z);
  }

  private void place(String block, Position... cells) {
    for (Position cell : cells) {
      world.captureBlock(cell, block);
    }
  }

  /// A trunk from Y 6.
  private List<Position> trunk(int x, int toY) {
    var logs = new ArrayList<Position>();
    for (int y = 6; y <= toY; y++) {
      logs.add(at(x, y, 5));
      world.captureBlock(x, y, 5, LOG);
    }
    return logs;
  }

  private List<Position> leafRow(int fromX, int toX, int y) {
    var leaves = new ArrayList<Position>();
    for (int x = fromX; x <= toX; x++) {
      leaves.add(at(x, y, 5));
      world.captureBlock(x, y, 5, LEAF);
    }
    return leaves;
  }

  private void widenTo(int maxX) {
    world.setSiteBounds(new Box(at(0, 0, 0), at(maxX, 40, 31)));
  }

  private List<VegetationClearing.Clear> plan(Position... cells) {
    return VegetationClearing.plan(world.problem(), List.of(cells));
  }

  private static Set<Position> cellsOf(List<VegetationClearing.Clear> clears) {
    var cells = new HashSet<Position>();
    clears.forEach(clear -> cells.add(clear.cell()));
    return cells;
  }

  private static Set<Position> union(List<Position> first, List<Position> second) {
    var cells = new HashSet<>(first);
    cells.addAll(second);
    return cells;
  }

  private Refusal refused(Position... cells) {
    return assertThrows(Refusal.class, () -> plan(cells));
  }

  private void assertStops(String reason, Position box, Position... cells) {
    var stop = refused(cells).stopped().stops().getFirst();
    assertTrue(stop.reason().contains(reason), stop::reason);
    assertEquals(new Box(box, box), stop.box());
    assertTrue(stop.subject().isEmpty(), "a dependent names its own member");
  }

  @Nested
  class Trees {
    @Test
    void crownInACellTakesTheWholeTree() {
      var logs = trunk(5, 8);
      var leaves = leafRow(3, 5, 9);

      var clears = plan(at(3, 9, 5));

      assertEquals(union(logs, leaves), cellsOf(clears));
    }

    @Test
    void eachClearCarriesTheStateTheSolveCaptured() {
      var log = at(5, 6, 5);
      var captured = new BlockState(LOG, Map.of("axis", "x"));
      world.captureState(log, captured);

      var clears = plan(log);

      assertEquals(List.of(new VegetationClearing.Clear(log, captured)), clears);
      assertTrue(world.exactStateReads().contains(log), "the removal must make the solve stale");
    }

    @Test
    void clearsAreOrderedByXThenZThenY() {
      trunk(5, 7);
      leafRow(4, 4, 7);
      place(LEAF, at(5, 7, 4));

      var cells = plan(at(5, 6, 5)).stream().map(VegetationClearing.Clear::cell).toList();

      assertEquals(List.of(at(4, 7, 5), at(5, 7, 4), at(5, 6, 5), at(5, 7, 5)), cells);
    }

    @Test
    void crownThatHangsWhollyAboveTheCellsStays() {
      trunk(8, 9);
      leafRow(3, 7, 9);

      assertEquals(List.of(), plan(at(3, 6, 5), at(3, 7, 5), at(3, 8, 5)));
    }

    @Test
    void leavesThatAStandingTreeHoldsUpStay() {
      var felled = trunk(2, 8);
      var outer = leafRow(0, 1, 8);
      trunk(8, 8);
      leafRow(3, 7, 8);

      var clears = plan(at(2, 6, 5));

      assertEquals(union(felled, outer), cellsOf(clears));
    }

    @Test
    void leafThatStaysInACellToClearStops() {
      trunk(2, 8);
      trunk(8, 8);
      leafRow(3, 7, 8);

      assertStops("A standing tree holds up the leaves", at(3, 8, 5), at(2, 6, 5), at(3, 8, 5));
    }

    /// The log that holds up the far leaves stands 30 columns from the cell to clear.
    @Test
    void logFarBeyondTheReachStillHoldsUpLeaves() {
      widenTo(40);
      var felled = trunk(0, 8);
      var near = leafRow(1, 15, 8);
      leafRow(16, 29, 8);
      trunk(30, 8);

      var clears = plan(at(0, 6, 5));

      assertEquals(union(felled, near), cellsOf(clears));
    }

    @ParameterizedTest
    @ValueSource(strings = {LOG, LEAF, "minecraft:vine"})
    void treeThatContinuesPastSiteBoundsStops(String past) {
      trunk(10, 7);
      place(past, at(11, 7, 5));

      assertStops("part of it lies beyond Site bounds", at(10, 6, 5), at(10, 6, 5));
    }

    @Test
    void treeBesideABlockThatHoldsDataStops() {
      trunk(5, 7);
      place("minecraft:bee_nest", at(6, 6, 5));

      assertStops("could disturb a block that can hold data", at(5, 6, 5), at(5, 7, 5));
    }

    @Test
    void treeBesideAModdedBlockThatHoldsDataStops() {
      trunk(5, 7);
      place("example:machine", at(6, 6, 5));
      world.holdData(at(6, 6, 5));

      assertStops("could disturb a block that can hold data", at(5, 6, 5), at(5, 7, 5));
    }

    /// A trunk of two logs under a slab of leaves, then more leaves to reach the size.
    private void treeOfCells(int cells) {
      widenTo(31);
      place(LOG, at(9, 6, 9), at(9, 7, 9));
      int leaves = cells - 2;
      for (int y = 8; leaves > 0; y++) {
        for (int x = 2; x < 16 && leaves > 0; x++) {
          for (int z = 2; z < 16 && leaves > 0; z++, leaves--) {
            world.captureBlock(x, y, z, LEAF);
          }
        }
      }
    }

    @Test
    void treeAtTheSizeLimitIsFelled() {
      treeOfCells(2_500);

      assertEquals(2_500, plan(at(9, 6, 9)).size());
    }

    @Test
    void treeOverTheSizeLimitStops() {
      treeOfCells(2_501);

      assertStops("tree exceeds 2500 cells; captured 2501", at(9, 6, 9), at(9, 6, 9));
    }

    @Test
    void crownWithinReachIsFelled() {
      widenTo(40);
      trunk(0, 8);
      leafRow(1, 24, 8);

      assertEquals(27, plan(at(0, 6, 5)).size());
    }

    @Test
    void crownPastReachStops() {
      widenTo(40);
      trunk(0, 8);
      leafRow(1, 25, 8);

      assertStops("tree reaches 25 columns", at(0, 6, 5), at(0, 6, 5));
    }

    @Test
    void stopsOfAFelledTreeGiveTheCoordinatesOfTheCell() {
      trunk(5, 7);
      leafRow(4, 4, 7);
      world.protect(new Box(at(4, 7, 5), at(4, 7, 5)));

      var protectedCrown = refused(at(5, 6, 5)).getMessage();
      world.clearProtections();
      widenTo(40);
      trunk(10, 8);
      leafRow(11, 35, 8);
      var farCrown = refused(at(10, 6, 5)).getMessage();

      assertTrue(protectedCrown.endsWith(" at X 4, Y 7, Z 5."), protectedCrown);
      assertTrue(farCrown.contains(" at X 35, Y 8, Z 5; maximum reach is 24."), farCrown);
    }

    @Test
    void waterloggedLeafStops() {
      trunk(5, 7);
      world.captureState(
          at(4, 7, 5),
          new BlockState(
              LEAF, Map.of("distance", "1", "persistent", "false", "waterlogged", "true")));

      assertStops("water, protection or site edge", at(5, 6, 5), at(5, 6, 5));
    }

    @Test
    void leafAgainstWaterStops() {
      trunk(5, 7);
      leafRow(4, 4, 7);
      place("minecraft:water", at(3, 7, 5));

      assertStops("water, protection or site edge", at(5, 6, 5), at(5, 6, 5));
    }

    @Test
    void logAgainstWaterIsFelled() {
      var logs = trunk(5, 7);
      place("minecraft:water", at(4, 6, 5));

      assertEquals(new HashSet<>(logs), cellsOf(plan(at(5, 6, 5))));
    }

    @Test
    void treeThatReachesIntoAProtectionStops() {
      trunk(5, 7);
      leafRow(4, 4, 7);
      world.protect(new Box(at(4, 7, 5), at(4, 7, 5)));

      assertStops("water, protection or site edge", at(5, 6, 5), at(5, 6, 5));
    }

    /// A trunk at X 2 whose crown reaches X 5, and a vine on the trunk at X 7 that touches the last
    /// leaf: the leaf belongs to the second tree, and only the first one holds it up.
    private void crownThatAVineShares() {
      trunk(2, 9);
      leafRow(3, 5, 9);
      place("minecraft:vine", at(6, 9, 5));
      trunk(7, 9);
    }

    @Test
    void leavesThatFellingWouldTakeTheLastLogFromStopTheSolve() {
      crownThatAVineShares();

      assertStops("with no log to hold them up", at(5, 9, 5), at(2, 6, 5));
    }

    @Test
    void persistentLeavesThatLoseTheirLogStopNothing() {
      crownThatAVineShares();
      world.captureState(at(5, 9, 5), new BlockState(LEAF, Map.of("persistent", "true")));

      assertTrue(!cellsOf(plan(at(2, 6, 5))).contains(at(5, 9, 5)));
    }

    @Test
    void woodThatHoldsTheLeavesLetsTheTreeBeFelled() {
      crownThatAVineShares();
      place("minecraft:stripped_oak_wood", at(5, 8, 5));

      assertEquals(6, plan(at(2, 6, 5)).size());
    }

    @Test
    void leavesThatNoLogHeldBeforeStopNothing() {
      crownThatAVineShares();
      place("minecraft:air", at(3, 9, 5), at(4, 9, 5));

      assertEquals(4, plan(at(2, 6, 5)).size());
    }

    /// Along one row: a standing trunk at X 5, a vine, two leaves and the felled log at X 9. The
    /// wood on the second leaf holds the first one only through that leaf, which goes.
    @Test
    void woodBehindLeavesThatGoHoldsNothing() {
      trunk(5, 7);
      place("minecraft:vine", at(6, 7, 5));
      leafRow(7, 8, 7);
      trunk(9, 7);
      place("minecraft:oak_wood", at(8, 8, 5));

      assertStops("with no log to hold them up", at(7, 7, 5), at(9, 6, 5));
    }

    /// No log holds the leaf at X 7: the standing trunk is seven leaves away from it and the felled
    /// one eight. Wood beyond it does, through a leaf of the felled tree, and without that wood the
    /// leaf loses nothing.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void leavesThatOnlyWoodHeldThroughFelledLeavesStopTheSolve(boolean wood) {
      widenTo(15);
      trunk(0, 7);
      leafRow(1, 14, 7);
      trunk(15, 7);

      if (wood) {
        place("minecraft:oak_wood", at(8, 8, 5));
        assertStops("with no log to hold them up", at(7, 7, 5), at(15, 6, 5));
      } else {
        assertEquals(9, plan(at(15, 6, 5)).size());
      }
    }

    /// A log that lies past the Site edge is not part of the survey, and holds leaves all the same.
    @Test
    void logPastTheSiteEdgeHoldsLeaves() {
      widenTo(12);
      var felled = trunk(9, 7);
      var leaves = leafRow(10, 11, 7);
      place(LEAF, at(12, 7, 5));
      place("minecraft:spruce_log", at(12, 6, 3), at(12, 7, 3));
      place("minecraft:vine", at(12, 7, 4));
      place(LOG, at(13, 7, 5));

      assertEquals(union(felled, leaves), cellsOf(plan(at(9, 6, 5))));
    }

    /// The leaf at the Site edge has a leaf past it, and the capture ends beyond that one. Wood two
    /// steps away holds the leaf, and without it the solve stops for the leaf, not for the capture.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cellsThatTheCaptureMissesHoldNothing(boolean wood) {
      widenTo(14);
      trunk(11, 7);
      leafRow(12, 15, 7);
      place("minecraft:spruce_log", at(14, 6, 3), at(14, 7, 3));
      place("minecraft:vine", at(14, 7, 4));
      place(LEAF, at(14, 7, 6));
      world.omitCapturedColumn(16, 5);

      if (wood) {
        place("minecraft:oak_wood", at(14, 7, 7));
        assertEquals(4, plan(at(11, 6, 5)).size());
      } else {
        assertStops("with no log to hold them up", at(14, 7, 5), at(11, 6, 5));
      }
    }

    /// A block of the structure's own is read as air among the trees and still holds leaves up.
    @Test
    void structuresOwnLogHoldsLeavesUp() {
      crownThatAVineShares();
      place(LOG, at(5, 10, 5));
      var own = Set.of(at(5, 10, 5));

      var clears = VegetationClearing.plan(world.problem(), List.of(at(2, 6, 5)), own::contains);

      var felled =
          union(
              List.of(at(2, 6, 5), at(2, 7, 5), at(2, 8, 5), at(2, 9, 5)),
              List.of(at(3, 9, 5), at(4, 9, 5)));
      assertEquals(felled, cellsOf(clears));
    }

    /// The felled log at X 9 holds the leaf at X 7 only through a leaf that the structure placed.
    @Test
    void leavesHeldThroughTheStructuresOwnLeavesStopTheSolve() {
      trunk(5, 7);
      place("minecraft:vine", at(6, 7, 5));
      leafRow(7, 8, 7);
      trunk(9, 7);
      var own = Set.of(at(8, 7, 5));

      var refused =
          assertThrows(
              Refusal.class,
              () -> VegetationClearing.plan(world.problem(), List.of(at(9, 6, 5)), own::contains));

      assertEquals(new Box(at(7, 7, 5), at(7, 7, 5)), refused.stopped().stops().getFirst().box());
    }

    /// The structure answers for its own leaves, whatever felling does to their log.
    @Test
    void structuresOwnLeafThatLosesItsLogStopsNothing() {
      var felled = trunk(9, 7);
      place(LEAF, at(8, 7, 5));
      var own = Set.of(at(8, 7, 5));

      var clears = VegetationClearing.plan(world.problem(), List.of(at(9, 6, 5)), own::contains);

      assertEquals(Set.copyOf(felled), cellsOf(clears));
    }

    /// Wood holds a leaf from six steps away and not from seven.
    @ParameterizedTest
    @ValueSource(ints = {6, 7})
    void woodHoldsLeavesAsFarAsALogDoes(int steps) {
      widenTo(10);
      crownThatAVineShares();
      for (int z = 6; z < 5 + steps; z++) {
        place(LEAF, at(5, 9, z));
      }
      place("minecraft:oak_wood", at(5, 9, 5 + steps));

      if (steps == 6) {
        assertEquals(6, plan(at(2, 6, 5)).size());
      } else {
        assertStops("with no log to hold them up", at(5, 9, 5), at(2, 6, 5));
      }
    }

    /// The reach is measured from the cells to clear, so a long limb is felled from its far end.
    @Test
    void reachIsMeasuredFromTheCellsToClearAndNotFromTheRoot() {
      widenTo(40);
      var limb = new ArrayList<Position>();
      for (int x = 0; x <= 20; x++) {
        limb.add(at(x, 6, 5));
        place(LOG, at(x, 6, 5));
      }
      var leaves = leafRow(21, 26, 6);

      assertEquals(union(limb, leaves), cellsOf(plan(at(20, 6, 5))));
    }

    /// A felled log at 24 columns holds a leaf at 30, and a log 36 columns out holds that leaf too.
    @Test
    void logAtTheEndOfTheReadReachHoldsUpWhatAFelledLogHeld() {
      widenTo(40);
      for (int x = 0; x <= 24; x++) {
        place(LOG, at(x, 6, 5));
      }
      leafRow(25, 35, 6);
      place("minecraft:spruce_log", at(36, 6, 5));
      for (int x = 25; x <= 29; x++) {
        place("minecraft:birch_log", at(x, 12, 5));
        for (int y = 7; y <= 11; y++) {
          place(LEAF, at(x, y, 5));
        }
      }

      assertEquals(25, plan(at(0, 6, 5)).size());
    }

    /// The capture's answer for a chest of the structure's own says that it holds data.
    @Test
    void structuresOwnBlockThatHoldsDataDoesNotKeepATreeStanding() {
      var logs = trunk(5, 7);
      var chest = at(4, 6, 5);
      place("minecraft:chest", chest);

      assertStops("block that can hold data", at(5, 6, 5), at(5, 6, 5));
      assertEquals(
          new HashSet<>(logs),
          cellsOf(VegetationClearing.plan(world.problem(), List.of(at(5, 6, 5)), chest::equals)));
    }

    /// A built trunk reads as a tree, so a site shields one with a protection.
    @Test
    void protectionStopsTheFellingOfBuiltLogs() {
      place(LOG, at(4, 6, 5), at(5, 6, 5), at(6, 6, 5));
      assertEquals(3, plan(at(5, 6, 5)).size());

      world.protect(new Box(at(4, 6, 5), at(6, 6, 5)));

      assertStops("water, protection or site edge", at(4, 6, 5), at(5, 6, 5));
    }

    /// Placed leaves against a tree are part of its crown.
    @Test
    void protectionStopsTheFellingOfAHedgeThatTouchesATree() {
      var logs = trunk(5, 7);
      var hedge = List.of(at(3, 6, 5), at(4, 6, 5));
      var placed = new BlockState(LEAF, Map.of("persistent", "true"));
      hedge.forEach(cell -> world.captureState(cell, placed));
      assertEquals(union(logs, hedge), cellsOf(plan(at(5, 6, 5))));

      world.protect(new Box(at(3, 6, 5), at(4, 6, 5)));

      assertStops("water, protection or site edge", at(5, 6, 5), at(5, 6, 5));
    }

    /// An acacia's trunk steps diagonally, so each step is a tree of its own to this rule.
    @Test
    void onlyThePiecesOfADiagonalTrunkWithAPartInTheCellsAreFelled() {
      var foot = trunk(5, 7);
      place(LOG, at(6, 8, 5), at(7, 9, 5));

      assertEquals(new HashSet<>(foot), cellsOf(plan(at(5, 6, 5))));
    }

    @Test
    void structuresOwnLogsAreNotFelled() {
      trunk(5, 7);
      var wall = List.of(at(4, 6, 5), at(4, 7, 5));
      wall.forEach(cell -> world.captureBlock(cell, LOG));
      var cells = List.of(at(4, 6, 5), at(4, 7, 5));
      Predicate<Position> own = wall::contains;

      assertEquals(List.of(), VegetationClearing.plan(world.problem(), cells, own));
      assertEquals(4, VegetationClearing.plan(world.problem(), cells).size());
    }
  }

  @Nested
  class Plants {
    private void tallGrass(int x) {
      world.captureState(at(x, 6, 5), half("lower"));
      world.captureState(at(x, 7, 5), half("upper"));
    }

    private static BlockState half(String half) {
      return new BlockState("minecraft:tall_grass", Map.of("half", half));
    }

    @ParameterizedTest
    @ValueSource(ints = {6, 7})
    void eitherHalfTakesBothHalves(int needed) {
      tallGrass(5);

      var clears = plan(at(5, needed, 5));

      assertEquals(Set.of(at(5, 6, 5), at(5, 7, 5)), cellsOf(clears));
    }

    @Test
    void oneCellOfACactusTakesTheColumn() {
      place("minecraft:cactus", at(5, 6, 5), at(5, 7, 5), at(5, 8, 5));

      var clears = plan(at(5, 7, 5));

      assertEquals(Set.of(at(5, 6, 5), at(5, 7, 5), at(5, 8, 5)), cellsOf(clears));
    }

    @Test
    void cellsWithoutVegetationAreLeftToTheCaller() {
      place("minecraft:stone_bricks", at(5, 6, 5));
      place("minecraft:water", at(5, 7, 5));

      assertEquals(List.of(), plan(at(5, 4, 5), at(5, 6, 5), at(5, 7, 5), at(5, 8, 5)));
    }

    @Test
    void plantThatTheSiteCountsAsGroundIsLeftToTheCaller() {
      place("minecraft:poppy", at(5, 6, 5));
      world.addNaturalBlock("minecraft:poppy");

      assertEquals(List.of(), plan(at(5, 6, 5)));
    }

    @ParameterizedTest
    @ValueSource(strings = {LEAF, "minecraft:vine"})
    void crownWithoutATrunkStops(String block) {
      place(block, at(5, 7, 5));

      assertStops("no trunk of theirs was found", at(5, 7, 5), at(5, 7, 5));
    }

    @Test
    void waterloggedPlantStops() {
      world.captureState(
          at(5, 6, 5), new BlockState("minecraft:small_dripleaf", Map.of("waterlogged", "true")));

      assertStops("holds or touches water", at(5, 6, 5), at(5, 6, 5));
    }

    @Test
    void structuresOwnTopOfAColumnStays() {
      place("minecraft:bamboo", at(5, 6, 5), at(5, 7, 5), at(5, 8, 5));
      var own = Set.of(at(5, 8, 5));

      var clears = VegetationClearing.plan(world.problem(), List.of(at(5, 6, 5)), own::contains);

      assertEquals(Set.of(at(5, 6, 5), at(5, 7, 5)), cellsOf(clears));
    }

    @Test
    void partOfAPlantAboveTheSiteBoundsStops() {
      place("minecraft:cactus", at(5, 11, 5), at(5, 12, 5), at(5, 13, 5));

      assertStops("outside Site bounds or into a protection", at(5, 13, 5), at(5, 12, 5));
    }

    @Test
    void protectedPartOfAPlantStops() {
      tallGrass(5);
      world.protect(new Box(at(5, 7, 5), at(5, 7, 5)));

      assertStops("into a protection", at(5, 7, 5), at(5, 6, 5));
    }
  }

  @Nested
  class Reads {
    @Test
    void cellOutsideSiteBoundsStops() {
      assertStops("is outside Site bounds", at(11, 6, 5), at(11, 6, 5));
    }

    @Test
    void cellThatTheCaptureMissesStops() {
      world.omitCapturedColumn(5, 5);

      assertStops("The ground capture is missing a block", at(5, 6, 5), at(5, 6, 5));
    }

    /// A structure's test for its own blocks reads the capture, which throws for a missed cell.
    @Test
    void ownBlocksAreNotAskedForWhereTheCaptureMisses() {
      world.omitCapturedColumn(5, 5);
      var captured = world.problem().world();
      Predicate<Position> own =
          cell -> LOG.equals(captured.block((int) cell.x(), (int) cell.y(), (int) cell.z()));

      var refused =
          assertThrows(
              Refusal.class,
              () -> VegetationClearing.plan(world.problem(), List.of(at(5, 6, 5)), own));

      var reason = refused.stopped().stops().getFirst().reason();
      assertTrue(reason.startsWith("The ground capture is missing a block"), reason);
    }
  }

  /// The same cells as an earthwork takes from the space that a formation at ground level keeps
  /// clear, on arbitrary small woods. A solve that stops is refused here too.
  @Nested
  class SameAsAnEarthwork {
    private static final int WOODS = 400;

    private record Wood(Map<Position, String> blocks, int fromX, int toX, int height) {
      static Wood grow(long seed) {
        var random = new Random(seed);
        var blocks = new LinkedHashMap<Position, String>();
        for (int tree = random.nextInt(1, 4); tree > 0; tree--) {
          String species = random.nextBoolean() ? "minecraft:oak" : "minecraft:spruce";
          int x = random.nextInt(1, 10);
          int z = random.nextInt(1, 10);
          int top = 5 + random.nextInt(1, 5);
          for (int y = 6; y <= top; y++) {
            blocks.put(new Position(x, y, z), species + "_log");
          }
          for (int branch = random.nextInt(1, 5); branch > 0; branch--) {
            var cell = new Position(x, top, z);
            for (int step = random.nextInt(1, 9); step > 0; step--) {
              cell = neighbour(cell, random.nextInt(6));
              blocks.putIfAbsent(cell, species + "_leaves");
            }
          }
        }
        for (int plant = random.nextInt(4); plant > 0; plant--) {
          var cell = new Position(random.nextInt(11), 6, random.nextInt(11));
          blocks.putIfAbsent(cell, "minecraft:poppy");
        }
        // A vine with no tree stops a solve that has to clear it.
        if (random.nextInt(3) == 0) {
          var cell = new Position(random.nextInt(11), random.nextInt(6, 10), random.nextInt(3, 8));
          blocks.putIfAbsent(cell, "minecraft:vine");
        }
        int fromX = random.nextInt(0, 9);
        return new Wood(blocks, fromX, fromX + random.nextInt(1, 3), random.nextInt(1, 5));
      }

      /// A step that stays inside the site and above the ground.
      private static Position neighbour(Position cell, int direction) {
        long x = cell.x() + (direction == 0 ? -1 : direction == 1 ? 1 : 0);
        long y = cell.y() + (direction == 2 ? -1 : direction == 3 ? 1 : 0);
        long z = cell.z() + (direction == 4 ? -1 : direction == 5 ? 1 : 0);
        return new Position(Math.clamp(x, 0, 10), Math.clamp(y, 6, 11), Math.clamp(z, 0, 10));
      }

      private CapturedWorld capture() {
        var captured = new CapturedWorld();
        blocks.forEach(captured::captureBlock);
        return captured;
      }

      private List<Position> cells() {
        var cells = new ArrayList<Position>();
        for (int x = fromX; x <= toX; x++) {
          for (int z = 3; z <= 7; z++) {
            for (int y = 6; y <= 5 + height; y++) {
              cells.add(new Position(x, y, z));
            }
          }
        }
        return cells;
      }

      /// The removals of an earthwork over the wood, or null where it stops.
      private Set<Position> earthwork() throws Exception {
        var captured = capture();
        var formation = Formation.builder();
        for (int x = fromX; x <= toX; x++) {
          for (int z = 3; z <= 7; z++) {
            formation.column(x, z, 5, height);
          }
        }
        captured.fitFormations(captured.registerFormation("pier", formation));
        if (!(captured.solve() instanceof Solution solution)) {
          return null;
        }
        var changes = captured.apply(solution);
        changes.values().forEach(block -> assertEquals(Ground.AIR, block));
        return changes.keySet();
      }
    }

    @Test
    void takesAndStopsAsTheEarthworkDoes() throws Exception {
      int felled = 0;
      int stopped = 0;

      for (long seed = 0; seed < WOODS; seed++) {
        var wood = Wood.grow(seed);
        var expected = wood.earthwork();
        var captured = wood.capture();
        String label = "wood " + seed;
        if (expected == null) {
          assertThrows(
              Refusal.class,
              () -> VegetationClearing.plan(captured.problem(), wood.cells()),
              label);
          stopped++;
        } else {
          var clears = VegetationClearing.plan(captured.problem(), wood.cells());
          assertEquals(expected, cellsOf(clears), label);
          felled += expected.size() > 1 ? 1 : 0;
        }
      }

      // Both outcomes have to be well represented for the comparison to mean something.
      assertTrue(felled > WOODS / 8, "felled " + felled);
      assertTrue(stopped > WOODS / 20, "stopped " + stopped);
    }
  }

  @Test
  void refusalTakesTheDependentsMember() {
    place(LEAF, at(5, 7, 5));
    var subject = new StopSubject(new Name("gate"), new Name("box"));

    var stopped = refused(at(5, 7, 5)).at(subject).stopped();

    assertEquals(Optional.of(subject), stopped.stops().getFirst().subject());
  }
}
