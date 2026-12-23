package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.VegetationClearing.Crowns;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Clearing that cuts the crowns of the trees that stay, and the trunks that a stop names.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone.
final class VegetationCutTest {
  private static final String LOG = "minecraft:oak_log";
  private static final String LEAF = "minecraft:oak_leaves";
  private static final String WATER = "minecraft:water";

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

  private void leafRow(int fromX, int toX, int y) {
    for (int x = fromX; x <= toX; x++) {
      world.captureBlock(x, y, 5, LEAF);
    }
  }

  private void placedByAPlayer(Position leaf) {
    world.captureState(leaf, new BlockState(LEAF, Map.of("persistent", "true")));
  }

  private void protect(Position cell) {
    world.protect(new Box(cell, cell));
  }

  /// A trunk at X 8 with a row of leaves from it to X 3, five steps out.
  private void limb() {
    trunk(8, 9);
    leafRow(3, 7, 9);
  }

  /// A trunk at X 2 whose crown reaches X 5, and a vine on the trunk at X 7 that touches the last
  /// leaf: the leaf belongs to the second tree, and only the first one holds it up.
  private void crownThatAVineShares() {
    trunk(2, 9);
    leafRow(3, 5, 9);
    place("minecraft:vine", at(6, 9, 5));
    trunk(7, 9);
  }

  private List<VegetationClearing.Clear> cut(Position... cells) {
    return VegetationClearing.plan(world.problem(), List.of(cells), _ -> false, Crowns.CUT);
  }

  private List<VegetationClearing.Clear> keep(Position... cells) {
    return VegetationClearing.plan(world.problem(), List.of(cells), _ -> false, Crowns.KEEP);
  }

  private static Set<Position> cellsOf(List<VegetationClearing.Clear> clears) {
    var cells = new HashSet<Position>();
    clears.forEach(clear -> cells.add(clear.cell()));
    return cells;
  }

  private static void assertStop(String reason, Position box, Runnable plan) {
    var stop = assertThrows(Refusal.class, plan::run).stopped().stops().getFirst();
    assertEquals(reason, stop.reason());
    assertEquals(new Box(box, box), stop.box());
  }

  @Nested
  class Cuts {
    @Test
    void leafThatAStandingTreeHoldsIsCutAndTheTreeStays() {
      var felled = trunk(2, 8);
      trunk(8, 8);
      leafRow(3, 7, 8);

      var clears = cut(at(2, 6, 5), at(3, 8, 5));

      var expected = new HashSet<>(felled);
      expected.add(at(3, 8, 5));
      assertEquals(expected, cellsOf(clears));
    }

    @Test
    void crownInACellDoesNotFellItsTree() {
      limb();

      assertEquals(Set.of(at(3, 9, 5)), cellsOf(cut(at(3, 9, 5))));
      assertEquals(9, keep(at(3, 9, 5)).size());
    }

    @Test
    void logInACellFellsItsTreeAsWithoutTheCut() {
      limb();

      assertEquals(keep(at(8, 6, 5)), cut(at(8, 6, 5)));
    }

    /// The vine of the standing tree is all of it that is in the cells.
    @Test
    void vineOfATreeThatStaysIsCut() {
      trunk(8, 8);
      place("minecraft:vine", at(7, 8, 5));

      assertEquals(Set.of(at(7, 8, 5)), cellsOf(cut(at(7, 8, 5))));
      assertEquals(4, keep(at(7, 8, 5)).size());
    }

    @Test
    void leavesThatTheCutStrandsGoOutsideTheCellsWithTheirCapturedStates() {
      limb();
      var captured =
          new BlockState(
              LEAF, Map.of("distance", "5", "persistent", "false", "waterlogged", "false"));
      world.captureState(at(3, 9, 5), captured);

      var clears = cut(at(6, 9, 5));

      var expected = Set.of(at(3, 9, 5), at(4, 9, 5), at(5, 9, 5), at(6, 9, 5));
      assertEquals(expected, cellsOf(clears));
      assertEquals(new VegetationClearing.Clear(at(3, 9, 5), captured), clears.getFirst());
      assertTrue(world.exactStateReads().contains(at(3, 9, 5)), "the removal must make it stale");
    }

    /// The hole is beside the vine, which hangs under a leaf that goes.
    @Test
    void vineOfATreeThatStaysIsLeftOutsideTheCellsAsFellingLeavesIt() {
      limb();
      place("minecraft:vine", at(3, 8, 5));

      var clears = cut(at(6, 9, 5));

      assertEquals(4, clears.size());
      assertTrue(!cellsOf(clears).contains(at(3, 8, 5)));
    }

    @Test
    void leavesThatFellingWouldTakeTheLastLogFromGo() {
      crownThatAVineShares();

      var clears = cut(at(2, 6, 5));

      assertEquals(7, clears.size());
      assertTrue(cellsOf(clears).contains(at(5, 9, 5)));
    }

    /// The two far leaves are seven and eight steps from the trunk.
    @Test
    void leavesThatNoLogHeldBeforeStay() {
      trunk(9, 8);
      leafRow(1, 8, 8);

      var clears = cut(at(7, 8, 5));

      assertEquals(
          Set.of(at(3, 8, 5), at(4, 8, 5), at(5, 8, 5), at(6, 8, 5), at(7, 8, 5)), cellsOf(clears));
    }

    @Test
    void persistentLeafThatTheCutStrandsStays() {
      limb();
      placedByAPlayer(at(4, 9, 5));

      var clears = cut(at(6, 9, 5));

      assertEquals(Set.of(at(3, 9, 5), at(5, 9, 5), at(6, 9, 5)), cellsOf(clears));
    }

    @Test
    void woodThatStillHoldsLeavesKeepsThem() {
      limb();
      place("minecraft:stripped_oak_wood", at(4, 8, 5));

      assertEquals(Set.of(at(6, 9, 5)), cellsOf(cut(at(6, 9, 5))));
    }

    @Test
    void structuresOwnLogKeepsLeaves() {
      limb();
      place(LOG, at(4, 8, 5));
      var own = Set.of(at(4, 8, 5));

      var clears =
          VegetationClearing.plan(world.problem(), List.of(at(6, 9, 5)), own::contains, Crowns.CUT);

      assertEquals(Set.of(at(6, 9, 5)), cellsOf(clears));
    }

    /// Five leaves that a second tree holds lead from the felled log at X 1 to a sixth, which a
    /// vine gives to the tree at X 9. Only the felled log holds that one, from six steps away.
    private void leafSixStepsFromTheFelledLog() {
      trunk(1, 9);
      for (int y = 6; y <= 9; y++) {
        place("minecraft:birch_log", at(2, y, 7));
      }
      leafRow(2, 7, 9);
      place(LEAF, at(2, 9, 6));
      place("minecraft:vine", at(8, 9, 5));
      trunk(9, 9);
    }

    @Test
    void leafSixStepsFromARemovedLogIsFound() {
      leafSixStepsFromTheFelledLog();

      var clears = cut(at(1, 6, 5));

      var expected = Set.of(at(1, 6, 5), at(1, 7, 5), at(1, 8, 5), at(1, 9, 5), at(7, 9, 5));
      assertEquals(expected, cellsOf(clears));
      var refused = assertThrows(Refusal.class, () -> keep(at(1, 6, 5)));
      var there = new Box(at(7, 9, 5), at(7, 9, 5));
      assertEquals(there, refused.stopped().stops().getFirst().box());
    }

    @Test
    void structuresOwnLeafThatLosesItsLogStays() {
      var felled = trunk(5, 8);
      place(LEAF, at(6, 8, 5));
      var own = Set.of(at(6, 8, 5));

      var clears =
          VegetationClearing.plan(world.problem(), List.of(at(5, 6, 5)), own::contains, Crowns.CUT);

      assertEquals(Set.copyOf(felled), cellsOf(clears));
    }

    @Test
    void leafThatTheSiteCountsAsGroundIsLeftToTheCaller() {
      trunk(5, 8);
      place(LEAF, at(6, 8, 5));
      world.addNaturalBlock(LEAF);

      assertEquals(List.of(), cut(at(6, 8, 5)));
    }

    /// The capture ends at the Site edge at X 10, and the grass stands there.
    @Test
    void removedPlantBesideTheEndOfTheCaptureStopsNothing() {
      place("minecraft:grass", at(10, 6, 5));
      world.omitCapturedColumn(11, 5);

      assertEquals(Set.of(at(10, 6, 5)), cellsOf(cut(at(10, 6, 5))));
      assertEquals(keep(at(10, 6, 5)), cut(at(10, 6, 5)));
    }

    /// The leaf at X 1 is seven steps from the trunk at X 8, so no captured log holds it. Leaves of
    /// the structure's own lead from it to a missed cell, six steps off and seven from the cut.
    @Test
    void leafThatNoCapturedLogHeldStaysBesideAMissedCell() {
      trunk(8, 9);
      leafRow(1, 7, 9);
      var own = new HashSet<Position>();
      for (int z = 6; z <= 10; z++) {
        own.add(at(1, 9, z));
        place(LEAF, at(1, 9, z));
      }
      world.omitCapturedColumn(1, 11);

      var clears =
          VegetationClearing.plan(world.problem(), List.of(at(2, 9, 5)), own::contains, Crowns.CUT);

      assertEquals(Set.of(at(2, 9, 5)), cellsOf(clears));
    }

    /// The reach of what the solve reads covers a leaf that a felled log holds past the clear reach
    /// and another log holds from six further.
    @Test
    void logAtTheEndOfTheReadReachHoldsUpWhatTheCutLeaves() {
      world.setSiteBounds(new Box(at(0, 0, 0), at(40, 40, 31)));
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

      assertEquals(25, cut(at(0, 6, 5)).size());
    }
  }

  @Nested
  class Stops {
    private static final String LIMB_HOLDS = "The tree with its trunk at X 8, Y 6, Z 5 holds them";

    private void heldByTheTrunkAt(int x, int z, Position... cells) {
      assertStop(
          "A standing tree holds up the leaves at X 3, Y 8, Z 5, so they stay. Its trunk is at X "
              + x
              + ", Y 6, Z "
              + z
              + ". Details: supported leaves in a cell to clear.",
          at(3, 8, 5),
          () -> keep(cells));
    }

    @Test
    void stopWithoutACutNamesTheLeafAndItsTrunk() {
      trunk(2, 8);
      trunk(8, 8);
      leafRow(3, 7, 8);

      heldByTheTrunkAt(8, 5, at(2, 6, 5), at(3, 8, 5));
    }

    /// The trunk at X 6 is three steps from the leaf, and the one at Z 1 four.
    @Test
    void nearestTrunkThatHoldsTheLeafIsNamed() {
      trunk(2, 8);
      trunk(6, 8);
      leafRow(3, 5, 8);
      place(LEAF, at(3, 8, 4), at(3, 8, 3), at(3, 8, 2));
      place(LOG, at(3, 6, 1), at(3, 7, 1), at(3, 8, 1));

      heldByTheTrunkAt(6, 5, at(2, 6, 5), at(3, 8, 5));
    }

    /// Both trunks are four steps from the leaf, and X 3 comes before X 7.
    @Test
    void firstRootIsNamedAmongTrunksEquallyNear() {
      trunk(2, 8);
      trunk(7, 8);
      leafRow(3, 6, 8);
      place(LEAF, at(3, 8, 4), at(3, 8, 3), at(3, 8, 2));
      place(LOG, at(3, 6, 1), at(3, 7, 1), at(3, 8, 1));

      heldByTheTrunkAt(3, 1, at(2, 6, 5), at(3, 8, 5));
    }

    @Test
    void persistentLeafOfATreeThatStaysStops() {
      limb();
      placedByAPlayer(at(6, 9, 5));

      assertStop(
          "The leaves at X 6, Y 9, Z 5 cannot be cut from the cells to clear, because a player"
              + " placed that block (persistent=true). "
              + LIMB_HOLDS
              + " up. Details: crown cannot be cut.",
          at(6, 9, 5),
          () -> cut(at(6, 9, 5)));
    }

    @Test
    void persistentLeafThatNoTrunkHoldsNamesTheTreeItBelongsTo() {
      trunk(8, 9);
      leafRow(1, 7, 9);
      placedByAPlayer(at(1, 9, 5));

      assertStop(
          "The leaves at X 1, Y 9, Z 5 cannot be cut from the cells to clear, because a player"
              + " placed that block (persistent=true). That block belongs to the tree with its trunk"
              + " at X 8, Y 6, Z 5. Details: crown cannot be cut.",
          at(1, 9, 5),
          () -> cut(at(1, 9, 5)));
    }

    /// A persistent leaf of a felled tree goes with it, unless a standing tree holds it.
    @Test
    void persistentLeafOfAFelledTreeGoesWithIt() {
      limb();
      placedByAPlayer(at(6, 9, 5));

      assertEquals(9, cut(at(8, 6, 5), at(6, 9, 5)).size());
    }

    @Test
    void protectedLeafInTheCellsStops() {
      limb();
      protect(at(6, 9, 5));

      assertStop(
          "The leaves at X 6, Y 9, Z 5 cannot be cut from the cells to clear, because that cell is"
              + " in a protection. "
              + LIMB_HOLDS
              + " up. Details: crown cannot be cut.",
          at(6, 9, 5),
          () -> cut(at(6, 9, 5)));
    }

    @Test
    void wetLeafInTheCellsStops() {
      limb();
      place(WATER, at(6, 8, 5));

      assertStop(
          "The leaves at X 6, Y 9, Z 5 cannot be cut from the cells to clear, because that block"
              + " holds or touches water. "
              + LIMB_HOLDS
              + " up. Details: crown cannot be cut.",
          at(6, 9, 5),
          () -> cut(at(6, 9, 5)));
    }

    @Test
    void protectedVineInTheCellsStops() {
      trunk(8, 8);
      place("minecraft:vine", at(7, 8, 5));
      protect(at(7, 8, 5));

      assertStop(
          "The vine at X 7, Y 8, Z 5 cannot be cut from the cells to clear, because that cell is in"
              + " a protection. That block belongs to the tree with its trunk at X 8, Y 6, Z 5."
              + " Details: crown cannot be cut.",
          at(7, 8, 5),
          () -> cut(at(7, 8, 5)));
    }

    private void strandedStop(String because, Position leaf, Position... cells) {
      var where = "X " + leaf.x() + ", Y " + leaf.y() + ", Z " + leaf.z();
      assertStop(
          "The cut would leave the leaves at "
              + where
              + " to decay and cannot remove them, because "
              + because
              + ". "
              + LIMB_HOLDS
              + " up. Details: stranded leaves cannot be removed.",
          leaf,
          () -> cut(cells));
    }

    @Test
    void protectedLeafThatTheCutStrandsStops() {
      limb();
      protect(at(3, 9, 5));

      strandedStop("that cell is in a protection", at(3, 9, 5), at(6, 9, 5));
    }

    @Test
    void wetLeafThatTheCutStrandsStops() {
      limb();
      place(WATER, at(2, 9, 5));

      strandedStop("that block holds or touches water", at(3, 9, 5), at(6, 9, 5));
    }

    /// The crown reaches two blocks past the Site edge at X 10.
    @Test
    void leafPastSiteBoundsThatTheCutStrandsStops() {
      trunk(8, 9);
      leafRow(9, 12, 9);

      strandedStop("that cell is outside Site bounds", at(11, 9, 5), at(10, 9, 5));
    }

    @Test
    void persistentStrandedLeafStopsNothingWhereItCouldNotBeRemoved() {
      limb();
      placedByAPlayer(at(3, 9, 5));
      protect(at(3, 9, 5));

      assertEquals(3, cut(at(6, 9, 5)).size());
    }

    @Test
    void leafWithoutATrunkInTheCellsStops() {
      place(LEAF, at(5, 7, 5));

      assertStop(
          "These leaves or vines cannot be cleared, because no trunk of theirs was found. Details:"
              + " cannot remove crown without captured trunk.",
          at(5, 7, 5),
          () -> cut(at(5, 7, 5)));
    }

    /// The structure's own leaf is all that joins the leaf at X 7 to the felled log.
    @Test
    void strandedLeafWithoutATrunkStops() {
      trunk(9, 7);
      leafRow(7, 8, 7);
      var own = Set.of(at(8, 7, 5));

      assertStop(
          "The cut would leave the leaves at X 7, Y 7, Z 5 to decay and cannot remove them, because"
              + " no trunk was found for that block. Details: stranded leaves cannot be removed.",
          at(7, 7, 5),
          () ->
              VegetationClearing.plan(
                  world.problem(), List.of(at(9, 6, 5)), own::contains, Crowns.CUT));
    }

    /// Leaves of the structure's own lead from the leaf at X 5 to a cell that the capture misses.
    private Set<Position> ownLeavesToAMissedColumn(int toZ) {
      crownThatAVineShares();
      var own = new HashSet<Position>();
      for (int z = 6; z <= toZ; z++) {
        own.add(at(5, 9, z));
        place(LEAF, at(5, 9, z));
      }
      world.omitCapturedColumn(5, toZ + 1);
      return own;
    }

    /// The missed cell is six steps from the leaf and seven from any removed block.
    @Test
    void leafWhoseSupportTheCaptureCannotShowStops() {
      var own = ownLeavesToAMissedColumn(10);

      assertStop(
          "The cut cannot tell whether a log holds up the leaves at X 5, Y 9, Z 5, because the"
              + " ground capture is missing a block near them. That block belongs to the tree with"
              + " its trunk at X 7, Y 6, Z 5. Details: leaf support past the capture.",
          at(5, 9, 5),
          () ->
              VegetationClearing.plan(
                  world.problem(), List.of(at(2, 6, 5)), own::contains, Crowns.CUT));
    }

    /// The only way from the leaf at X 1 to the missed cell is through the leaf that is cut, so
    /// whether it loses a log there cannot be told.
    @Test
    void missedCellThatOnlyTheCutLeafLedToStops() {
      trunk(8, 9);
      leafRow(1, 7, 9);
      var own = Set.of(at(2, 9, 6), at(2, 9, 7));
      own.forEach(cell -> place(LEAF, cell));
      world.omitCapturedColumn(2, 8);

      var refused =
          assertThrows(
              Refusal.class,
              () ->
                  VegetationClearing.plan(
                      world.problem(), List.of(at(2, 9, 5)), own::contains, Crowns.CUT));

      var reason = refused.getMessage();
      assertTrue(reason.startsWith("The ground capture is missing a block"), reason);
    }

    @Test
    void missedCellThatCouldBeAStrandedLeafStops() {
      var own = ownLeavesToAMissedColumn(7);

      var refused =
          assertThrows(
              Refusal.class,
              () ->
                  VegetationClearing.plan(
                      world.problem(), List.of(at(2, 6, 5)), own::contains, Crowns.CUT));

      var reason = refused.getMessage();
      assertTrue(reason.startsWith("The ground capture is missing a block"), reason);
    }
  }

  /// An earthwork stops where a leaf that a standing tree holds is in its way, and names the tree.
  @Nested
  class Earthworks {
    /// A tree at X 0 whose crown is in the way, and one at X 8 that holds its leaves up.
    private void sharedCrown() {
      trunk(0, 7);
      leafRow(1, 7, 7);
      trunk(8, 8);
    }

    private void assertEarthworkStops(String reason, int x) {
      var stopped = assertInstanceOf(Stopped.class, world.solve());
      var stop = stopped.stops().getFirst();
      assertEquals(
          reason
              + " The tree with its trunk at X 8, Y 6, Z 5 holds up the leaves at X "
              + x
              + ", Y 7, Z 5.",
          stop.reason());
      assertEquals(new Box(at(x, 7, 5), at(x, 7, 5)), stop.box());
    }

    private Formation.Builder columns(int top, int clearance) {
      var formation = Formation.builder();
      for (int x = 2; x <= 4; x++) {
        for (int z = 4; z <= 6; z++) {
          formation.column(x, z, top, clearance);
        }
      }
      return formation;
    }

    @Test
    void clearanceOfAFormation() throws Exception {
      sharedCrown();
      world.fitFormations(world.registerFormation("pier", columns(5, 3)));

      assertEarthworkStops(
          "Fitted surface data under Landforms to fit requires 3 clear blocks above Y 5, but found"
              + " minecraft:oak_leaves at Y 7.",
          2);
    }

    @Test
    void fill() {
      sharedCrown();
      world.raisedPadAt(4);

      assertEarthworkStops(
          "The terrain change cannot replace this block: minecraft:oak_leaves.", 4);
    }

    @Test
    void opening() throws Exception {
      sharedCrown();
      world.allowSlopes(8);
      var formation = columns(9, 0);
      for (int x = 2; x <= 4; x++) {
        for (int z = 4; z <= 6; z++) {
          formation.opening(x, z, 6, 7);
        }
      }
      world.fitFormations(world.registerFormation("pier", formation));

      assertEarthworkStops("The opening cannot clear this block: minecraft:oak_leaves.", 2);
    }
  }

  @Nested
  class Woods {
    private static final int ROOMS = 300;

    /// How often each result comes up for small rooms in woods, by the details of a stop.
    private static Map<String, Integer> results(int spacing, Crowns crowns) {
      var problem = MadeUpWoods.dense(283, spacing).problem();
      var random = new Random(283);
      var results = new TreeMap<String, Integer>();
      for (int room = 0; room < ROOMS; room++) {
        var cells = MadeUpWoods.smallRoom(random);
        String result = "cleared";
        try {
          VegetationClearing.plan(problem, cells, _ -> false, crowns);
        } catch (Refusal refused) {
          var reason = refused.getMessage();
          result = reason.substring(reason.indexOf("Details:") + "Details: ".length());
        }
        results.merge(result, 1, Integer::sum);
      }
      return results;
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 7, 9})
    void smallRoomsInWoodsStopWithoutACutAndClearWithOne(int spacing) {
      int held = spacing == 5 ? 283 : spacing == 7 ? 33 : 0;
      var kept = new TreeMap<String, Integer>(Map.of("cleared", ROOMS - held));
      if (held > 0) {
        kept.put("supported leaves in a cell to clear.", held);
      }

      assertEquals(kept, results(spacing, Crowns.KEEP));
      assertEquals(Map.of("cleared", ROOMS), results(spacing, Crowns.CUT));
    }

    /// The digest of d4379da, before a crown could be cut. A change to what `plan` removes, or to
    /// where it stops, changes it.
    @Test
    void plansWithoutACrownChoiceRemoveWhatTheyDidBefore() throws Exception {
      assertEquals(
          "7aa37426f7dbd39e1b8365385721b7e199a2458d45d1d1e5768a284478ee3ffb",
          MadeUpWoods.digestOfClearing(2_000));
    }
  }

  /// The cut against a second statement of the game's rule, over scattered woods: a log or wood is
  /// at distance 0, a leaf is one further than its nearest neighbour, and at 7 it decays unless a
  /// player placed it.
  @Nested
  class DecayRule {
    private static final int WOODS = 1_500;

    private static boolean leaf(BlockState state) {
      return state != null && state.block().endsWith("_leaves");
    }

    private static boolean wood(BlockState state) {
      return state != null && (state.block().endsWith("_log") || state.block().endsWith("_wood"));
    }

    private static List<Position> neighbours(Position at) {
      return List.of(
          at(at, -1, 0, 0),
          at(at, 1, 0, 0),
          at(at, 0, -1, 0),
          at(at, 0, 1, 0),
          at(at, 0, 0, -1),
          at(at, 0, 0, 1));
    }

    private static Position at(Position from, int x, int y, int z) {
      return new Position(from.x() + x, from.y() + y, from.z() + z);
    }

    private static Map<Position, Integer> distances(Map<Position, BlockState> blocks) {
      var distances = new HashMap<Position, Integer>();
      blocks.forEach((at, state) -> {
        if (leaf(state)) {
          distances.put(at, 7);
        }
      });
      boolean changed = true;
      while (changed) {
        changed = false;
        for (var entry : distances.entrySet()) {
          for (Position next : neighbours(entry.getKey())) {
            int through = wood(blocks.get(next)) ? 0 : distances.getOrDefault(next, 7);
            if (through + 1 < entry.getValue()) {
              entry.setValue(through + 1);
              changed = true;
            }
          }
        }
      }
      return distances;
    }

    /// The logs that touch face to face with one of the same kind, from `start`.
    private static Set<Position> trunkOf(MadeUpWoods.Wood wood, Position start) {
      var trunk = new HashSet<Position>(Set.of(start));
      var frontier = new ArrayList<>(List.of(start));
      while (!frontier.isEmpty()) {
        for (Position next : neighbours(frontier.removeLast())) {
          var state = wood.blocks().get(next);
          if (state != null
              && state.block().equals(wood.blocks().get(start).block())
              && !wood.own().contains(next)
              && trunk.add(next)) {
            frontier.add(next);
          }
        }
      }
      return trunk;
    }

    private static void assertCellsAndTrunksAreTaken(
        MadeUpWoods.Wood wood, Set<Position> removed, String label) {
      for (var entry : wood.blocks().entrySet()) {
        Position cell = entry.getKey();
        String block = entry.getValue().block();
        if (wood.own().contains(cell)) {
          assertTrue(!removed.contains(cell), label + " own " + cell);
          continue;
        }
        if (wood.room().contains(cell) && !block.equals(WATER) && !block.endsWith("_wood")) {
          assertTrue(removed.contains(cell), label + " left in the room " + cell);
        }
        if (block.endsWith("_log")) {
          boolean felled = trunkOf(wood, cell).stream().anyMatch(wood.room()::contains);
          assertEquals(felled, removed.contains(cell), label + " log " + cell);
        }
      }
    }

    /// Checks that nothing is left to decay which was not before the cut.
    private static void assertNothingDecays(
        MadeUpWoods.Wood wood, Set<Position> removed, String label) {
      var after = new HashMap<>(wood.blocks());
      after.keySet().removeAll(removed);
      var held = distances(wood.blocks());
      distances(after)
          .forEach((cell, distance) -> {
            boolean persistent = "true".equals(after.get(cell).properties().get("persistent"));
            if (distance == 7 && !persistent && !wood.own().contains(cell)) {
              assertEquals(7, held.get(cell), label + " decays " + cell);
            }
          });
    }

    /// Checks each leaf that went from outside the room against the rule, with those leaves back in
    /// their cells: no log may hold one. Only for woods without wood, since the leaves of a felled
    /// tree go with it where wood alone would hold them.
    private static int assertOnlyDecayingLeavesGoOutside(
        MadeUpWoods.Wood wood, Set<Position> removed, String label) {
      var without = new HashMap<>(wood.blocks());
      without
          .entrySet()
          .removeIf(entry ->
              removed.contains(entry.getKey())
                  && (!leaf(entry.getValue()) || wood.room().contains(entry.getKey())));
      var distances = distances(without);
      int outside = 0;
      for (Position cell : removed) {
        if (leaf(wood.blocks().get(cell)) && !wood.room().contains(cell)) {
          assertEquals(7, distances.get(cell), label + " was still held " + cell);
          outside++;
        }
      }
      return outside;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void leavesNothingToDecayAndTakesNoLeafThatALogHolds(boolean others) {
      int cleared = 0;
      int outside = 0;
      for (long seed = 0; seed < WOODS; seed++) {
        var wood = MadeUpWoods.scattered(seed, others);
        List<VegetationClearing.Clear> clears;
        try {
          clears =
              VegetationClearing.plan(
                  wood.capture().problem(), wood.room(), wood.own()::contains, Crowns.CUT);
        } catch (Refusal refused) {
          continue;
        }
        var removed = cellsOf(clears);
        String label = "wood " + seed;
        assertCellsAndTrunksAreTaken(wood, removed, label);
        assertNothingDecays(wood, removed, label);
        if (!others) {
          outside += assertOnlyDecayingLeavesGoOutside(wood, removed, label);
        }
        cleared++;
      }

      // Enough woods have to clear, with leaves to remove outside the room, to mean something.
      assertTrue(cleared > WOODS * 2 / 3, "cleared " + cleared);
      assertTrue(others || outside > WOODS, "outside " + outside);
    }
  }
}
