package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static earthworks.authoring.Formation.Holding.GIVING_BACK;
import static earthworks.authoring.Formation.Holding.HELD;
import static earthworks.authoring.Formation.Holding.OWED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Verifies that overlapping claims of one column keep each cell's seal, as two formations fitted
/// to one earthwork make them overlap.
final class ClaimColumnTest {
  private static final BlockState AIR = originalState(Ground.AIR);

  private final ClaimColumn column = new ClaimColumn();

  private void add(int fromY, int toY, boolean sealing) {
    column.add(fromY, toY, AIR, HELD, sealing, false);
  }

  private static Formation.Claim run(int fromY, int toY, boolean sealing) {
    return new Formation.Claim(0, 0, fromY, toY, AIR, HELD, sealing);
  }

  private void assertRuns(Formation.Claim... expected) {
    assertEquals(List.of(expected), column.claims(0, 0));
  }

  @Test
  void anUnsealedClaimInsideASealedRunLeavesAllOfItSealed() {
    add(2, 8, true);

    add(4, 6, false);

    assertRuns(run(2, 8, true));
  }

  @Test
  void aSealedClaimInsideAnUnsealedRunSealsOnlyItsOwnCells() {
    add(2, 8, false);

    add(4, 6, true);

    assertRuns(run(2, 3, false), run(4, 6, true), run(7, 8, false));
  }

  @Test
  void anUnsealedClaimAroundASealedRunSealsNothingMore() {
    add(4, 5, true);

    add(2, 8, false);

    assertRuns(run(2, 3, false), run(4, 5, true), run(6, 8, false));
  }

  @Test
  void aSealedClaimAroundAnUnsealedRunSealsAllOfIt() {
    add(4, 5, false);

    add(2, 8, true);

    assertRuns(run(2, 8, true));
  }

  @Test
  void aSealInTheMiddleOfARunSplitsIt() {
    add(2, 8, false);

    column.seal(4, 6);

    assertRuns(run(2, 3, false), run(4, 6, true), run(7, 8, false));
  }

  private static final BlockState DIRT = originalState("minecraft:dirt");
  private static final BlockState STONE = originalState("minecraft:stone");
  private static final BlockState TALL_GRASS =
      new BlockState("minecraft:tall_grass", Map.of("half", "lower"));

  /// The runs that two formations leave, claimed in either order, which has to make no difference.
  private static List<Formation.Claim> fitted(Formation.Claim one, Formation.Claim other) {
    var forward = fittedInOrder(one, other);
    assertEquals(forward, fittedInOrder(other, one));
    return forward;
  }

  private static List<Formation.Claim> fittedInOrder(
      Formation.Claim first, Formation.Claim second) {
    var column = new ClaimColumn();
    for (var claim : List.of(first, second)) {
      var conflict =
          column.addFitted(
              claim.fromY(),
              claim.toY(),
              claim.original(),
              claim.holding(),
              claim.sealing(),
              claim.cleared());
      assertEquals(Optional.empty(), conflict);
    }
    return column.claims(0, 0);
  }

  private static Formation.Claim claim(BlockState original, Formation.Holding holding) {
    return new Formation.Claim(0, 0, 4, 4, original, holding);
  }

  @Test
  void anOwedClaimGivesWayToAHoldOrAGiveBackOfAnotherFormation() {
    for (var holding : List.of(HELD, GIVING_BACK)) {
      for (var original : List.of(DIRT, STONE)) {
        var runs = fitted(claim(DIRT, OWED), claim(original, holding));

        assertEquals(List.of(claim(original, holding)), runs);
      }
    }
  }

  @Test
  void twoFormationsThatOweOneOriginalOweIt() {
    assertEquals(List.of(claim(DIRT, OWED)), fitted(claim(DIRT, OWED), claim(DIRT, OWED)));
  }

  @Test
  void twoFormationsThatOweDifferentOriginalsOweAir() {
    assertEquals(List.of(claim(AIR, OWED)), fitted(claim(DIRT, OWED), claim(STONE, OWED)));
  }

  @Test
  void anOwedRunKeepsItsOwnOriginalAroundTheClaimThatItGivesWayTo() {
    var owed = new Formation.Claim(0, 0, 2, 8, DIRT, OWED);
    var held = new Formation.Claim(0, 0, 4, 6, STONE, HELD);

    var runs = fitted(owed, held);

    assertEquals(
        List.of(
            new Formation.Claim(0, 0, 2, 3, DIRT, OWED),
            held,
            new Formation.Claim(0, 0, 7, 8, DIRT, OWED)),
        runs);
  }

  /// The structure that owes the half would stop at whatever another one built there.
  @ParameterizedTest
  @CsvSource({"HELD, true", "HELD, false", "GIVING_BACK, true", "GIVING_BACK, false"})
  void anOwedHalfOfAPlantConflictsWithAClaimOfAnotherOriginal(
      Formation.Holding holding, boolean isOwedFirst) {
    var owed = claim(TALL_GRASS, OWED);
    var other = claim(DIRT, holding);
    var first = isOwedFirst ? owed : other;
    var second = isOwedFirst ? other : owed;
    column.addFitted(4, 4, first.original(), first.holding(), false, false);

    var conflict = column.addFitted(4, 4, second.original(), second.holding(), false, false);

    assertEquals(Optional.of(new ClaimColumn.Conflict(4, first.original())), conflict);
  }

  private static Formation.Claim cleared(BlockState original) {
    return new Formation.Claim(0, 0, 4, 4, original, HELD, false, false, false, true);
  }

  @Test
  void aCellThatOneFormationClearsAndAnotherHoldsIsNotCleared() {
    var runs = fitted(cleared(DIRT), claim(DIRT, HELD));

    assertEquals(List.of(claim(DIRT, HELD)), runs);
  }

  @Test
  void aCellStaysClearedWhereEveryFormationClearsOrOwesIt() {
    assertEquals(List.of(cleared(DIRT)), fitted(cleared(DIRT), cleared(DIRT)));
    assertEquals(List.of(cleared(DIRT)), fitted(cleared(DIRT), claim(DIRT, OWED)));
    assertEquals(List.of(cleared(DIRT)), fitted(cleared(DIRT), claim(DIRT, GIVING_BACK)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCellThatIsASpillAndKeptOpenIsASpillInTheColumnItself(boolean isSpillFirst) {
    add(4, 4, false);

    if (isSpillFirst) {
      column.spill(4, 4);
      column.keepOpen(4, 4);
    } else {
      column.keepOpen(4, 4);
      column.spill(4, 4);
    }

    var span = column.at(4).orElseThrow();
    assertTrue(span.spill());
    assertFalse(span.keptOpen());
  }

  @Test
  void aMarkTakesClearedOffTheColumnItself() {
    column.add(1, 3, AIR, HELD, false, true);

    column.seal(1, 1);
    column.spill(2, 2);
    column.keepOpen(3, 3);

    for (int y = 1; y <= 3; y++) {
      assertFalse(column.at(y).orElseThrow().cleared());
    }
  }

  @Test
  void anOwedHalfOfAPlantGivesWayToAClaimOfThatPlant() {
    var runs = fitted(claim(TALL_GRASS, OWED), claim(TALL_GRASS, HELD));

    assertEquals(List.of(claim(TALL_GRASS, HELD)), runs);
  }

  @Test
  void holdAndGiveBackOfDifferentOriginalsStillConflictAfterAnOwedClaim() {
    column.addFitted(4, 4, AIR, OWED, false, false);
    column.addFitted(4, 4, DIRT, HELD, false, false);

    var conflict = column.addFitted(4, 4, STONE, GIVING_BACK, false, false);

    assertEquals(Optional.of(new ClaimColumn.Conflict(4, DIRT)), conflict);
  }

  @Test
  void aLaterHoldThatReachesBelowASpillLeavesTheSpillWhereItWas() {
    add(3, 4, false);
    column.spill(3, 4);

    add(1, 6, false);

    assertRuns(
        run(1, 2, false),
        new Formation.Claim(0, 0, 3, 4, AIR, HELD, false, true),
        run(5, 6, false));
  }

  /// A spill is a held cell, so it wins over another formation's owed claim in either order.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSpillOfOneFormationWinsOverACellThatAnotherOwes(boolean isOwedFirst) {
    if (isOwedFirst) {
      column.addFitted(2, 8, DIRT, OWED, false, false);
    }
    column.addFitted(4, 6, STONE, HELD, false, false);
    column.spill(4, 6);
    if (!isOwedFirst) {
      column.addFitted(2, 8, DIRT, OWED, false, false);
    }

    assertRuns(
        new Formation.Claim(0, 0, 2, 3, DIRT, OWED),
        new Formation.Claim(0, 0, 4, 6, STONE, HELD, false, true),
        new Formation.Claim(0, 0, 7, 8, DIRT, OWED));
  }

  private ClaimColumn.Span owed(String block, String half) {
    var properties = half == null ? Map.<String, String>of() : Map.of("half", half);
    column.add(0, 0, new BlockState(block, properties), OWED, false, false);
    return column.at(0).orElseThrow();
  }

  @ParameterizedTest
  @CsvSource({
    "minecraft:tall_grass, lower",
    "minecraft:tall_grass, upper",
    "minecraft:large_fern, lower",
    "minecraft:peony, upper",
    "minecraft:sunflower, lower"
  })
  void anOwedHalfOfATwoBlockPlantCountsAsThePlant(String block, String half) {
    var claim = owed(block, half);

    assertEquals(claim.original(), claim.countsAs());
    assertEquals(AIR, claim.leaves());
  }

  /// A plant of one block, a leaf, a door, the halves of blocks that stand by themselves, and a
  /// plant that Earthworks does not know.
  @ParameterizedTest
  @CsvSource({
    "minecraft:poppy,",
    "minecraft:oak_leaves,",
    "minecraft:oak_door, lower",
    "minecraft:oak_door, upper",
    "minecraft:oak_stairs, top",
    "minecraft:oak_trapdoor, bottom",
    "somemod:tall_grass, lower"
  })
  void anOwedCellOfAnythingElseCountsAsAir(String block, String half) {
    assertEquals(AIR, owed(block, half).countsAs());
  }
}
