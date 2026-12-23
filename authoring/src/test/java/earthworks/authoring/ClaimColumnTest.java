package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.originalState;
import static earthworks.authoring.Formation.Holding.HELD;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;

/// Verifies that overlapping claims of one column keep each cell's seal, as two formations fitted
/// to one earthwork make them overlap.
final class ClaimColumnTest {
  private static final BlockState AIR = originalState(Ground.AIR);

  private final ClaimColumn column = new ClaimColumn();

  private void add(int fromY, int toY, boolean sealing) {
    column.add(fromY, toY, AIR, HELD, sealing);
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
}
