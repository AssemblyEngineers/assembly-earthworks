package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks openings that reach the solver in separate, individually valid formation files.
final class FormationMergeTest {
  private static final int X = 5;
  private static final int Z = 5;
  private static final int ROAD_TOP = 8;
  private final CapturedWorld world = new CapturedWorld();

  @Test
  void upperOpeningConflictsWithEarlierLowerOpening() throws Exception {
    assertConflict(2, 4);
  }

  @Test
  void lowerOpeningConflictsWithEarlierUpperOpening() throws Exception {
    assertConflict(4, 2);
  }

  @Test
  void identicalOpeningsLowerToTheSameEditsAsOneFormation() throws Exception {
    world.allowSlopes(1);
    var first = registerOpening("first", 2);
    var duplicate = registerOpening("duplicate", 2);
    world.fitFormations(first);
    var single = world.apply(solved(world.solve()));
    world.fitFormations(first, duplicate);

    var withDuplicate = solved(world.solve());
    var changed = world.apply(withDuplicate);

    assertEquals(single, changed);
    assertEquals(1, withDuplicate.storeFiles().size());
    assertEquals(Ground.AIR, blockAfter(changed, 2));
    assertEquals(Ground.AIR, blockAfter(changed, 3));
    assertFalse(Ground.air(blockAfter(changed, 4)), "the opening has a solid roof");
    assertEquals("minecraft:grass_block", blockAfter(changed, ROAD_TOP));
  }

  /// Both files pin the same surface, so only their inclusive opening bands can disagree.
  private Name registerOpening(String name, int fromY) throws IOException {
    return world.registerFormation(
        name, Formation.builder().column(X, Z, ROAD_TOP, 1).opening(X, Z, fromY, fromY + 1));
  }

  /// Both bands can be solved alone. The second fit owns the stop when they are used together.
  private void assertConflict(int firstFromY, int conflictingFromY) throws Exception {
    world.allowSlopes(1);
    var first = registerOpening("first", firstFromY);
    var conflicting = registerOpening("conflicting", conflictingFromY);
    world.fitFormations(conflicting);
    solved(world.solve());
    world.fitFormations(first);
    var accepted = solved(world.solve());
    world.acceptProposal(accepted);
    world.fitFormations(first, conflicting);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertEquals(1, stopped.stops().size());
    var stop = stopped.stops().getFirst();
    assertEquals(Ground.cell(X, conflictingFromY, Z), stop.box());
    assertEquals(
        Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
    assertTrue(
        stop.reason().contains("Y " + firstFromY + " to Y " + (firstFromY + 1)), stop::reason);
    assertTrue(
        stop.reason().contains("Y " + conflictingFromY + " to Y " + (conflictingFromY + 1)),
        stop::reason);

    world.fitFormations(first);
    var recovered = solved(world.solve());
    assertEquals(accepted.data(), recovered.data());
    assertEquals(accepted.storeFiles(), recovered.storeFiles());
  }

  private String blockAfter(Map<Position, String> changed, int y) {
    return changed.getOrDefault(new Position(X, y, Z), world.block(X, y, Z));
  }

  private static Solution solved(Outcome outcome) {
    return assertInstanceOf(
        Solution.class, outcome, () -> outcome instanceof Stopped stop ? stop.summary() : "");
  }
}
