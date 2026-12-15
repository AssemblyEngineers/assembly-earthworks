package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.IntactGround.Column;
import earthworks.authoring.IntactGround.Run;
import earthworks.authoring.IntactGround.Write;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Restoration;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The query is made from final writes and their verified capture witnesses.
final class TerrainSupportTest {
  private static final BlockState AIR = bare("minecraft:air");
  private static final BlockState STONE = bare("minecraft:stone");
  private static final BlockState LOG = bare("minecraft:oak_log");
  private static final BlockState VERTICAL = new BlockState(LOG.block(), Map.of("axis", "y"));
  private static final BlockState HORIZONTAL = new BlockState(LOG.block(), Map.of("axis", "x"));
  private static final Position ROOT = new Position(4, 5, 6);

  private final IntactGround history = new IntactGround(0, 12);

  @Test
  void projectsTheFinalCutAndReplacementStatesTogetherInColumnOrder() {
    var cleared = new Position(5, 4, 2);
    var olderSource = new Position(7, 6, 7);
    var restored = new Position(3, 8, 4);
    var snowyGrass = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
    write(olderSource, WaterBodies.SOURCE, STONE);
    write(cleared, AIR, STONE);
    write(ROOT, LOG, HORIZONTAL);
    write(restored, snowyGrass, WaterBodies.SOURCE);
    var restore = new Restoration(new Cell(3, 4, 8), WaterBodies.SOURCE, snowyGrass);
    var problem =
        support((_, _, arguments) -> {
          assertEquals(List.of(cleared), arguments[0]);
          var replacements = (Map<?, ?>) arguments[1];
          assertEquals(
              List.of(restored, ROOT, olderSource), new ArrayList<>(replacements.keySet()));
          assertEquals(
              Map.of(restored, snowyGrass, ROOT, VERTICAL, olderSource, WaterBodies.SOURCE),
              replacements);
          return List.of();
        });

    TerrainSupport.check(problem, history, List.of(restore));
  }

  @Test
  void usesTheLegacyQueryForRemovalsAndLeavesAnExactlyMatchingTrunkInPlace() {
    var unknown = new Position(8, 6, 0);
    var clear = new Position(7, 9, 0);
    var custom = new BlockState("example:timber", Map.of("axis", "x"));
    write(ROOT, LOG, VERTICAL);
    write(clear, AIR, STONE);
    write(unknown, bare(custom.block()), custom);
    var problem =
        support((_, _, arguments) -> {
          assertEquals(1, arguments.length);
          assertEquals(List.of(clear, unknown), arguments[0]);
          return List.of();
        });

    TerrainSupport.check(problem, history, List.of());
  }

  @Test
  void stopsWhenALegacyHostCannotEvaluateTheExactReplacement() {
    write(ROOT, LOG, STONE);
    var problem =
        support((proxy, method, arguments) ->
            InvocationHandler.invokeDefault(proxy, method, arguments));

    var refused =
        assertThrows(Refusal.class, () -> TerrainSupport.check(problem, history, List.of()));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("cannot check support for the planned replacements"));
  }

  @Test
  void stopsWhenEngineCannotReadTheEditFootprint() {
    write(ROOT, LOG, STONE);
    var problem =
        support((_, _, _) -> {
          throw new IllegalStateException("Unknown cell at 4,5,6");
        });

    var refused =
        assertThrows(Refusal.class, () -> TerrainSupport.check(problem, history, List.of()));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("Unknown cell at 4,5,6"));
  }

  @Test
  void reportsTheFinalBlockWhenAReplacementIsUnsupported() {
    write(ROOT, LOG, STONE);
    var problem = support((_, _, _) -> List.of(ROOT));

    var refused =
        assertThrows(Refusal.class, () -> TerrainSupport.check(problem, history, List.of()));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("Engine stranded minecraft:oak_log"));
  }

  /// Builds the write set at the same point at which the solver submits it to the query.
  private void write(Position at, BlockState target, BlockState witness) {
    long key = Ground.key(Math.toIntExact(at.x()), Math.toIntExact(at.z()));
    var column =
        history.columns.computeIfAbsent(
            key, _ -> new Column(List.of(new Run(12, STONE)), new TreeMap<>()));
    column.writes().put(Math.toIntExact(at.y()), new Write(target, witness));
  }

  /// Fails other Problem reads so a query cannot silently bypass the verified witnesses.
  private static Problem support(InvocationHandler query) {
    return Problem.class.cast(
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (proxy, method, arguments) -> {
              assertEquals("stranded", method.getName());
              return query.invoke(proxy, method, arguments);
            }));
  }

  private static BlockState bare(String id) {
    return new BlockState(id, Map.of());
  }
}
