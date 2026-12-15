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
import java.util.Optional;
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
  private final List<String> lookups = new ArrayList<>();

  @Test
  void projectsTheFinalCutAndReplacementStatesTogetherInColumnOrder() {
    var cleared = new Position(5, 4, 2);
    var olderSource = new Position(7, 6, 7);
    var restored = new Position(3, 8, 4);
    var customAt = new Position(7, 6, 8);
    var sameTrunk = new Position(6, 5, 6);
    var custom = new BlockState("example:timber", Map.of("axis", "z"));
    var snowyGrass = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
    var restore = new Restoration(new Cell(3, 4, 8), WaterBodies.SOURCE, snowyGrass);
    var problem =
        support(
            (_, _, arguments) -> {
              assertEquals(List.of(cleared), arguments[0]);
              var replacements = (Map<?, ?>) arguments[1];
              assertEquals(
                  List.of(restored, ROOT, olderSource, customAt),
                  new ArrayList<>(replacements.keySet()));
              assertEquals(
                  Map.of(
                      restored,
                      snowyGrass,
                      ROOT,
                      HORIZONTAL,
                      olderSource,
                      WaterBodies.SOURCE,
                      customAt,
                      custom),
                  replacements);
              return List.of();
            },
            Map.of(LOG.block(), HORIZONTAL, custom.block(), custom));
    var defaults = new DefaultBlockStates(problem);
    write(olderSource, resolve(defaults, olderSource, WaterBodies.SOURCE), STONE);
    write(cleared, AIR, STONE);
    write(ROOT, resolve(defaults, ROOT, LOG), VERTICAL);
    write(sameTrunk, resolve(defaults, sameTrunk, LOG), HORIZONTAL);
    write(restored, snowyGrass, WaterBodies.SOURCE);
    write(customAt, resolve(defaults, customAt, bare(custom.block())), STONE);

    TerrainSupport.check(problem, history, List.of(restore), defaults);

    assertEquals(List.of(LOG.block(), custom.block()), lookups);
  }

  @Test
  void restoringAPropertylessBlockIntoAirChecksItTogetherWithNewSupport() {
    var addedSupport = new Position(4, 4, 6);
    var original = bare("example:natural");
    var restoration = new Restoration(new Cell(4, 6, 5), AIR, original);
    var problem =
        support(
            (_, _, arguments) -> {
              assertEquals(List.of(), arguments[0]);
              var replacements = (Map<?, ?>) arguments[1];
              assertEquals(List.of(addedSupport, ROOT), new ArrayList<>(replacements.keySet()));
              assertEquals(Map.of(addedSupport, HORIZONTAL, ROOT, original), replacements);
              return List.of();
            },
            Map.of(LOG.block(), HORIZONTAL));
    var defaults = new DefaultBlockStates(problem);
    write(ROOT, original, AIR);
    write(addedSupport, resolve(defaults, addedSupport, LOG), AIR);

    TerrainSupport.check(problem, history, List.of(restoration), defaults);

    assertEquals(List.of(LOG.block()), lookups);
  }

  @Test
  void ordinaryAdditionsAndRestoringAirIntoAirNeedNoOverlay() {
    var caveAir = bare("minecraft:cave_air");
    var airCell = new Position(4, 6, 6);
    var restoration = new Restoration(new Cell(4, 6, 6), caveAir, AIR);
    var problem =
        support(
            (_, _, _) -> {
              throw new AssertionError("Unexpected support check");
            },
            Map.of(LOG.block(), HORIZONTAL));
    var defaults = new DefaultBlockStates(problem);
    write(ROOT, resolve(defaults, ROOT, LOG), AIR);
    write(airCell, AIR, caveAir);

    TerrainSupport.check(problem, history, List.of(restoration), defaults);

    assertEquals(List.of(LOG.block()), lookups);
  }

  @Test
  void stopsAtTheRestorationWhenTheExactOverlayHasNoSnapshot() {
    var ordinaryAddition = new Position(3, 5, 6);
    var restoration = new Restoration(new Cell(4, 6, 5), AIR, STONE);
    write(ordinaryAddition, VERTICAL, AIR);
    write(ROOT, STONE, AIR);
    var problem =
        support(
            (_, _, _) -> {
              throw new IllegalStateException("No stored snapshot");
            },
            Map.of());

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                TerrainSupport.check(
                    problem, history, List.of(restoration), new DefaultBlockStates(problem)));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("No stored snapshot"));
  }

  @Test
  void anAbsentDefaultCannotBeUsedInAWrite() {
    var problem = support((_, _, _) -> List.of(), Map.of());
    var defaults = new DefaultBlockStates(problem);

    var refused = assertThrows(Refusal.class, () -> resolve(defaults, ROOT, LOG));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains(LOG.block()));
    assertEquals(List.of(LOG.block()), lookups);
  }

  @Test
  void aHostWithoutDefaultLookupsChecksBareWritesAsLossesAndDoesNotGuess() {
    var custom = new Position(8, 6, 0);
    var inAir = new Position(9, 6, 0);
    var problem =
        support(
            (_, _, arguments) -> {
              assertEquals(1, arguments.length);
              assertEquals(List.of(ROOT, custom), arguments[0]);
              return List.of();
            },
            null);
    var defaults = new DefaultBlockStates(problem);
    write(ROOT, resolve(defaults, ROOT, LOG), VERTICAL);
    var bareCustom = bare("example:timber");
    write(custom, resolve(defaults, custom, bareCustom), bareCustom);
    write(inAir, resolve(defaults, inAir, bareCustom), AIR);

    TerrainSupport.check(problem, history, List.of(), defaults);

    assertEquals(List.of(LOG.block()), lookups);
  }

  @Test
  void aRegisteredPropertylessDefaultCanReplaceSupport() {
    var problem =
        support(
            (_, _, arguments) -> {
              assertEquals(List.of(), arguments[0]);
              assertEquals(Map.of(ROOT, STONE), arguments[1]);
              return List.of();
            },
            Map.of(STONE.block(), STONE));
    var defaults = new DefaultBlockStates(problem);
    write(ROOT, resolve(defaults, ROOT, STONE), VERTICAL);

    TerrainSupport.check(problem, history, List.of(), defaults);

    assertEquals(List.of(STONE.block()), lookups);
  }

  @Test
  void refusesARegistryThatMakesALegacyStatefulBlockIndistinguishableFromABareTarget() {
    var problem = support((_, _, _) -> List.of(), Map.of(LOG.block(), LOG));
    var defaults = new DefaultBlockStates(problem);

    var refused = assertThrows(Refusal.class, () -> resolve(defaults, ROOT, LOG));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("without properties"));
  }

  @Test
  void stopsWhenALegacyHostCannotEvaluateTheExactReplacement() {
    write(ROOT, VERTICAL, STONE);
    var problem =
        support(
            (proxy, method, arguments) -> InvocationHandler.invokeDefault(proxy, method, arguments),
            Map.of());

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                TerrainSupport.check(problem, history, List.of(), new DefaultBlockStates(problem)));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("cannot check support for the planned replacements"));
  }

  @Test
  void keepsTheFirstDisturbedCellForAnOverlayFailureWithCutsAndRestorations() {
    var retired = new Position(3, 5, 6);
    var restoration = new Restoration(new Cell(3, 6, 5), AIR, STONE);
    write(retired, STONE, AIR);
    write(ROOT, AIR, STONE);
    var problem =
        support(
            (_, _, _) -> {
              throw new IllegalStateException("Unknown cell at 4,5,6");
            },
            Map.of());

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                TerrainSupport.check(
                    problem, history, List.of(restoration), new DefaultBlockStates(problem)));

    assertEquals(new Box(ROOT, ROOT), refused.box);
    assertTrue(refused.getMessage().contains("Unknown cell at 4,5,6"));
  }

  @Test
  void reportsTheFinalBlockWhenAReplacementIsUnsupported() {
    write(ROOT, VERTICAL, STONE);
    var problem = support((_, _, _) -> List.of(ROOT), Map.of());

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                TerrainSupport.check(problem, history, List.of(), new DefaultBlockStates(problem)));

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
  private Problem support(InvocationHandler query, Map<String, BlockState> registry) {
    return Problem.class.cast(
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (proxy, method, arguments) -> {
              if (method.getName().equals("defaultBlockState")) {
                String block = (String) arguments[0];
                lookups.add(block);
                return registry == null
                    ? InvocationHandler.invokeDefault(proxy, method, arguments)
                    : Optional.ofNullable(registry.get(block));
              }
              assertEquals("stranded", method.getName());
              return query.invoke(proxy, method, arguments);
            }));
  }

  private static BlockState resolve(DefaultBlockStates defaults, Position at, BlockState state) {
    return defaults.forWrite(
        state, Cell.fromWorldCoordinates((int) at.x(), (int) at.y(), (int) at.z()));
  }

  private static BlockState bare(String id) {
    return new BlockState(id, Map.of());
  }
}
