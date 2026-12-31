package fixture.road.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import earthworks.authoring.GroundHistory;
import earthworks.authoring.GroundHistory.Changes;
import earthworks.authoring.GroundHistory.Restoration;
import earthworks.authoring.GroundHistory.SourceGuard;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import earthworks.authoring.VegetationClearing;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The exported ground history, used from another module on a structure of the dependent's own
/// kind, with its own solved member and store file.
final class GroundHistoryExportTest {
  private static final Box SITE = new Box(new Position(0, -64, 0), new Position(15, -48, 15));
  private static final Name PIER = new Name("pier");
  private static final Name SOLVED = new Name("solved");
  private static final StopSubject SUBJECT = new StopSubject(PIER, SOLVED);

  private static final BlockState AIR = state("minecraft:air");
  private static final BlockState DIRT = state("minecraft:dirt");
  private static final BlockState BRICKS = state("minecraft:stone_bricks");
  private static final BlockState ANDESITE = state("minecraft:polished_andesite");
  private static final BlockState PLANKS = state("minecraft:oak_planks");
  private static final BlockState STONE = state("minecraft:stone");
  private static final BlockState SAND = state("minecraft:sand");
  private static final BlockState GRASS =
      new BlockState("minecraft:grass_block", Map.of("snowy", "true"));

  private static final BlockState WALL =
      new BlockState(
          "minecraft:stone_brick_wall",
          Map.of(
              "north",
              "none",
              "east",
              "none",
              "south",
              "none",
              "west",
              "none",
              "up",
              "true",
              "waterlogged",
              "false"));
  private static final BlockState STAIRS =
      new BlockState(
          "minecraft:oak_stairs",
          Map.of("facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "false"));
  private static final BlockState RAIL =
      new BlockState("minecraft:rail", Map.of("shape", "north_south"));
  private static final BlockState GATE =
      new BlockState(
          "minecraft:oak_fence_gate",
          Map.of("facing", "north", "in_wall", "false", "open", "false", "powered", "false"));
  private static final BlockState DOOR =
      new BlockState("minecraft:oak_door", Map.of("facing", "north", "half", "lower"));
  private static final BlockState VINE =
      new BlockState(
          "minecraft:vine",
          Map.of(
              "east", "true", "north", "false", "south", "false", "up", "false", "west", "false"));
  private static final BlockState TRUNK = new BlockState("minecraft:oak_log", Map.of("axis", "y"));

  private static BlockState leafState(String block) {
    return new BlockState(
        block, Map.of("distance", "7", "persistent", "false", "waterlogged", "false"));
  }

  private static final Map<String, BlockState> DEFAULTS =
      Map.of(
          WALL.block(),
          WALL,
          STAIRS.block(),
          STAIRS,
          RAIL.block(),
          RAIL,
          GATE.block(),
          GATE,
          DOOR.block(),
          DOOR,
          "minecraft:vine",
          VINE,
          "minecraft:oak_log",
          TRUNK,
          "minecraft:oak_leaves",
          leafState("minecraft:oak_leaves"),
          "minecraft:birch_leaves",
          leafState("minecraft:birch_leaves"));

  private static final Position WEST = new Position(5, -61, 6);
  private static final Position MIDDLE = new Position(6, -61, 6);
  private static final Position EAST = new Position(7, -61, 6);

  /// Flat dirt up to Y -61 under air, except where a test puts something else.
  private final Map<Position, BlockState> world = new HashMap<>();

  /// Cells read with `blockState`. The Engine does not count a read with `block` as an input.
  private final Set<Position> trackedReads = new HashSet<>();

  private final Set<Position> data = new HashSet<>();
  private final Set<Position> uncaptured = new HashSet<>();
  private final List<Box> protections = new ArrayList<>();
  private final List<String> siteNatural = new ArrayList<>();
  private ByteBuffer acceptedSolved;
  private ByteBuffer acceptedStore;

  /// The structure that the problem answers for, and the accepted pairs of the others.
  private Name structure = PIER;

  private final Map<Name, Saved> others = new HashMap<>();

  private record Saved(ByteBuffer solved, ByteBuffer store) {}

  private void turnTo(Name next) {
    others.put(structure, new Saved(acceptedSolved, acceptedStore));
    var saved = others.getOrDefault(next, new Saved(null, null));
    structure = next;
    acceptedSolved = saved.solved();
    acceptedStore = saved.store();
  }

  private StoreName storeName() {
    return new StoreName(Optional.of(structure), "ground.aeground");
  }

  private static BlockState state(String block) {
    return new BlockState(block, Map.of());
  }

  private static <T> T fake(Class<T> type, BiFunction<String, Object[], Object> answers) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> answers.apply(method.getName(), arguments)));
  }

  /// The state with one property changed, as a neighbor or a builder leaves it.
  private static BlockState with(BlockState state, String property, String value) {
    var properties = new HashMap<>(state.properties());
    properties.put(property, value);
    return new BlockState(state.block(), properties);
  }

  private static BlockState tallGrass(String half) {
    return new BlockState("minecraft:tall_grass", Map.of("half", half));
  }

  private BlockState captured(Position at) {
    return world.getOrDefault(at, at.y() <= -61 ? DIRT : AIR);
  }

  private Object readWorld(String method, Object[] arguments) {
    var at = new Position((int) arguments[0], (int) arguments[1], (int) arguments[2]);
    return switch (method) {
      case "block" -> captured(at).block();
      case "blockState" -> {
        if (uncaptured.contains(at)) {
          throw new IllegalStateException("not captured");
        }
        trackedReads.add(at);
        yield captured(at);
      }
      case "hasBlockEntity" -> data.contains(at);
      default -> throw new AssertionError("Unexpected world read: " + method);
    };
  }

  private Object readElement(String method, Object[] arguments) {
    return switch (method) {
      case "name" -> structure;
      case "has" -> acceptedSolved != null;
      case "dataFile" -> acceptedSolved.duplicate();
      default -> throw new AssertionError("Unexpected element read: " + method);
    };
  }

  private Object readSetting(String method, Object[] arguments) {
    return switch (method) {
      case "has" -> !siteNatural.isEmpty();
      case "count" -> siteNatural.size();
      case "record" -> fake(RecordValue.class, (_, _) -> siteNatural.get((int) arguments[0]));
      default -> throw new AssertionError("Unexpected setting read: " + method);
    };
  }

  private Problem problem() {
    Element element = fake(Element.class, this::readElement);
    SnapshotWorld snapshot = fake(SnapshotWorld.class, this::readWorld);
    return fake(
        Problem.class,
        (method, arguments) ->
            switch (method) {
              case "element" -> element;
              case "bounds" -> SITE;
              case "protections" -> List.copyOf(protections);
              case "world" -> snapshot;
              case "setting" -> fake(Setting.class, this::readSetting);
              case "defaultBlockState" ->
                  Optional.of(DEFAULTS.getOrDefault(arguments[0], state((String) arguments[0])));
              case "storeFile" -> {
                assertEquals(storeName(), arguments[0]);
                yield Optional.ofNullable(acceptedStore).map(ByteBuffer::duplicate);
              }
              default -> throw new AssertionError("Unexpected problem read: " + method);
            });
  }

  private GroundHistory open(String... replaceable) {
    return GroundHistory.open(problem(), SOLVED, storeName(), List.of(replaceable));
  }

  /// Accepts a solve that writes one state at these cells, without applying it to the world.
  private Changes accept(BlockState target, Position... cells) {
    var history = open();
    for (var cell : cells) {
      history.write(cell, target);
    }
    return accept(history);
  }

  /// Accepts the solve that a history was told of, without applying it to the world.
  private Changes accept(GroundHistory history) {
    var changes = history.finish();

    // The history reads nothing from the payload, so any bytes that identify this solve serve.
    var solved = ByteBuffer.wrap(changes.toString().getBytes());
    var file = history.encode(solved);
    assertEquals(storeName(), file.name());
    acceptedStore = file.data();
    acceptedSolved = solved;
    return changes;
  }

  private void apply(Changes changes, BlockState target) {
    for (var guard : changes.sourceGuards()) {
      world.put(guard.cell(), target);
    }
    for (var restoration : changes.restorations()) {
      world.put(restoration.cell(), restoration.original());
    }
  }

  private static Stop refusal(Runnable action) {
    var refused = assertThrows(Refusal.class, action::run);
    var stop = refused.stopped().stops().getFirst();
    assertFalse(stop.reason().contains("earthwork"), stop.reason());
    return stop;
  }

  private static Stop stopAt(String reason, Position cell) {
    return new Stop(reason, new Box(cell, cell), SUBJECT);
  }

  /// The claims that a finished history declares in a formation.
  private static List<Formation.Claim> claims(GroundHistory history) {
    var formation = Formation.builder();
    history.addClaimsTo(formation);
    var bytes = new ByteArrayOutputStream();
    try {
      formation.writeTo(bytes);
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
    return Formation.decode(ByteBuffer.wrap(bytes.toByteArray())).claims();
  }

  private static Formation.Claim claim(
      Position cell, BlockState original, Formation.Holding holding) {
    int y = (int) cell.y();
    return new Formation.Claim((int) cell.x(), (int) cell.z(), y, y, original, holding);
  }

  /// The finished history of a solve that writes bricks at these cells.
  private GroundHistory finished(Position... cells) {
    var history = open();
    for (var cell : cells) {
      history.write(cell, BRICKS);
    }
    history.finish();
    return history;
  }

  /// What the reference tells a structure that clears vegetation to do with its ground history.
  @Nested
  class Clearing {
    /// The reference's test for a structure's own blocks, counting every kind that clearing takes.
    @Test
    void vinesThatTheStructureHungAreNotReadAsATrees() {
      apply(accept(VINE, WEST), VINE);
      var history = open();
      var problem = problem();
      Predicate<Position> own =
          at -> {
            String now = problem.world().block((int) at.x(), (int) at.y(), (int) at.z());
            return NaturalGround.vegetation().contains(now)
                && !history.originalBlock(at).equals(now);
          };

      assertEquals(List.of(), VegetationClearing.plan(problem, List.of(WEST), own));
      var stop = refusedClearing(problem);
      assertTrue(stop.reason().contains("no trunk of theirs"), stop::reason);
    }

    private Stop refusedClearing(Problem problem) {
      var refused =
          assertThrows(Refusal.class, () -> VegetationClearing.plan(problem, List.of(WEST)));
      return refused.stopped().stops().getFirst();
    }

    /// The reference's condition for writing air at a cell that has to stay clear, judged on every
    /// solve. Once the air is applied the cell no longer holds a block of the structure's.
    @ParameterizedTest
    @ValueSource(strings = {"minecraft:oak_log", "minecraft:grass"})
    void airWrittenWhereTheStructureStoodKeepsVegetationFromComingBack(String block) {
      var original = block.equals(TRUNK.block()) ? TRUNK : state(block);
      world.put(WEST, original);
      apply(accept(BRICKS, WEST), BRICKS);

      for (int solve = 2; solve <= 3; solve++) {
        var history = open();
        history.write(MIDDLE, BRICKS);
        assertTrue(keptClear(history, WEST), "solve " + solve);
        history.write(WEST, AIR);
        assertEquals(List.of(), accept(history).restorations());
        world.put(WEST, AIR);
        world.put(MIDDLE, BRICKS);
      }

      var leftAlone = open();
      leftAlone.write(MIDDLE, BRICKS);
      var back = leftAlone.finish().restorations().getFirst();
      assertEquals(WEST, back.cell());
      assertEquals(original, back.original());
    }

    private boolean keptClear(GroundHistory history, Position cell) {
      String original = history.originalBlock(cell);
      var captured = problem().world();
      return NaturalGround.vegetation().contains(original)
          && !original.equals(captured.block((int) cell.x(), (int) cell.y(), (int) cell.z()));
    }
  }

  /// A leaf that the structure covered, after the leaf beside it and the log that held both go.
  @Nested
  class Leaves {
    private final Position covered = new Position(5, -59, 6);
    // Off the structure's row, so that a write does not reach the trunk's column.
    private final Position beside = new Position(5, -59, 7);
    private final Position trunk = new Position(5, -59, 8);
    private final Position above = new Position(5, -58, 6);
    // VINE holds on to the block east of it.
    private final Position vine = new Position(4, -59, 6);
    private final BlockState snow = new BlockState("minecraft:snow", Map.of("layers", "1"));

    private BlockState leaf(boolean persistent) {
      return new BlockState(
          "minecraft:oak_leaves",
          Map.of(
              "distance", "1",
              "persistent", Boolean.toString(persistent),
              "waterlogged", "false"));
    }

    private void cover(BlockState original) {
      world.put(covered, original);
      grow();
      apply(accept(BRICKS, covered), BRICKS);
    }

    private void grow() {
      world.put(beside, leaf(false));
      world.put(trunk, TRUNK);
    }

    private void fell() {
      world.put(beside, AIR);
      world.put(trunk, AIR);
    }

    /// The history of a solve for the structure once it has moved off the leaf.
    private GroundHistory movedOff() {
      var history = open();
      history.write(EAST, BRICKS);
      return history;
    }

    private Restoration givenBack(GroundHistory history) {
      return history.finish().restorations().getFirst();
    }

    /// The structure has moved off a leaf whose tree is gone, and the plan has run.
    private void leaveOwed() {
      cover(leaf(false));
      fell();
      apply(accept(movedOff()), BRICKS);
    }

    private List<Formation.Claim> claimsAfter(Position owed) {
      return List.of(
          claim(owed, leaf(false), Formation.Holding.OWED),
          claim(EAST, DIRT, Formation.Holding.HELD));
    }

    /// The structure builds a log over the leaf, the tree is felled, and leaves stand by the log.
    private void coverWithALog(Position leaf, BlockState standingByIt) {
      world.put(covered, leaf(false));
      grow();
      apply(accept(TRUNK, covered), TRUNK);
      fell();
      world.put(leaf, standingByIt);
    }

    @Test
    void savedLeafReplacesALogWhoseAirWouldStrandALeaf() {
      coverWithALog(above, leaf(false));

      var changes = movedOff().finish();

      assertEquals(List.of(new Restoration(covered, TRUNK, leaf(false))), changes.restorations());
    }

    /// Only the sixth leaf up loses its hold: each of the others has a branch of its own to a log.
    @Test
    void leafSixStepsFromTheCellCounts() {
      coverWithALog(above, leaf(false));
      for (int y = -57; y <= -53; y++) {
        world.put(new Position(5, y, 6), leaf(false));
      }
      for (int y = -58; y <= -54; y++) {
        for (int x = 6; x <= 10; x++) {
          world.put(new Position(x, y, 6), leaf(false));
        }
        world.put(new Position(11, y, 6), TRUNK);
      }

      assertEquals(leaf(false), givenBack(movedOff()).original());
    }

    /// The structure still writes the leaf by its log, so what the plan writes there is its own.
    @Test
    void leafThatTheStructureWritesIsNotStranded() {
      world.put(covered, leaf(false));
      grow();
      var first = open();
      first.write(covered, TRUNK);
      first.write(above, leaf(false));
      accept(first);
      world.put(covered, TRUNK);
      world.put(above, leaf(false));
      fell();
      var history = open();
      history.write(above, leaf(false));

      assertEquals(AIR, givenBack(history).original());
    }

    /// The leaf above hangs on a log that the plan clears, through the structure's own leaf.
    @Test
    void leafThatHangsOnALogThePlanRemovesIsNotStranded() {
      world.put(covered, leaf(false));
      grow();
      var birch = new BlockState("minecraft:birch_leaves", leaf(false).properties());
      apply(accept(birch, covered), birch);
      world.put(above, leaf(false));
      var history = movedOff();
      history.noteRemoval(trunk);

      assertEquals(AIR, givenBack(history).original());
    }

    /// The plan clears the log that holds a leaf now, and writes a leaf that would join it to the
    /// cell. Air there takes no hold from it that the plan does not take anyway.
    @Test
    void leafHeldOnlyByALogThePlanRemovesIsNotStranded() {
      var between = new Position(4, -59, 6);
      var held = new Position(3, -59, 6);
      var cleared = new Position(2, -59, 6);
      world.put(covered, leaf(false));
      apply(accept(TRUNK, covered), TRUNK);
      world.put(held, leaf(false));
      world.put(cleared, TRUNK);
      var history = movedOff();
      history.write(between, leaf(false));
      history.noteRemoval(cleared);

      assertEquals(AIR, givenBack(history).original());
    }

    @Test
    void leafStrandedBeyondAPersistentOneCounts() {
      coverWithALog(above, leaf(true));
      world.put(new Position(5, -57, 6), leaf(false));

      assertEquals(leaf(false), givenBack(movedOff()).original());
    }

    @Test
    void persistentLeafByTheLogNeedsNoneAndTheSavedLeafWaits() {
      coverWithALog(above, leaf(true));

      assertEquals(AIR, givenBack(movedOff()).original());
    }

    /// The log stands six steps from the leaf by the structure's log, so seven from the cell.
    @Test
    void savedLeafWaitsWhereTheLeafByTheLogHasALogOfItsOwn() {
      coverWithALog(above, leaf(false));
      for (int y = -57; y <= -53; y++) {
        world.put(new Position(5, y, 6), leaf(false));
      }
      world.put(new Position(5, -52, 6), TRUNK);

      assertEquals(AIR, givenBack(movedOff()).original());
    }

    /// The far leaf hangs on nothing today: the structure's bricks stand between it and the log.
    @Test
    void savedLeafWaitsWhereTheOnlyLeafItCouldReachHoldsNothingNow() {
      world.put(covered, leaf(false));
      world.put(beside, leaf(false));
      buildTogether(TRUNK, beside);
      world.put(trunk, leaf(false));

      var restorations = movedOff().finish().restorations();

      assertEquals(
          List.of(new Restoration(covered, TRUNK, AIR), new Restoration(beside, BRICKS, AIR)),
          restorations);
    }

    /// The leaf beside loses the structure's other log, and nothing by the bricks going.
    @Test
    void savedLeafWaitsWhereTheStructureBlockThereIsNoLog() {
      var post = new Position(5, -58, 7);
      world.put(covered, leaf(false));
      buildTogether(BRICKS, post);
      world.put(beside, leaf(false));

      var restorations = movedOff().finish().restorations();

      assertEquals(new Restoration(covered, BRICKS, AIR), restorations.getFirst());
    }

    /// One solve that puts `block` at the covered cell, and bricks at the other cell where the
    /// covered one gets a log, or a log where it gets bricks.
    private void buildTogether(BlockState block, Position other) {
      var otherBlock = block.equals(TRUNK) ? BRICKS : TRUNK;
      var history = open();
      history.write(covered, block);
      history.write(other, otherBlock);
      accept(history);
      world.put(covered, block);
      world.put(other, otherBlock);
    }

    @Test
    void leafThatNothingHoldsLeavesAirAndComesBackWithItsTree() {
      cover(leaf(false));
      fell();

      var history = movedOff();
      var changes = history.finish();

      assertEquals(List.of(new Restoration(covered, BRICKS, AIR)), changes.restorations());
      assertEquals(claimsAfter(covered), claims(history));
      assertEquals(changes, accept(movedOff()));

      apply(changes, BRICKS);
      for (int solve = 0; solve < 3; solve++) {
        var waiting = movedOff();
        assertEquals(List.of(), accept(waiting).restorations());
        assertEquals(claimsAfter(covered), claims(waiting));
      }

      grow();
      var back = accept(movedOff());
      assertEquals(List.of(new Restoration(covered, AIR, leaf(false))), back.restorations());
      apply(back, BRICKS);
      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claims(finished(EAST)));
    }

    /// An earthwork's fill, a player's block, weather, a plant and another tree's leaf.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "minecraft:dirt",
          "minecraft:oak_planks",
          "minecraft:snow",
          "minecraft:grass",
          "minecraft:birch_leaves"
        })
    void blockThatComesToAnOwedCellIsLeftAloneAndTheLeafStaysOwed(String block) {
      leaveOwed();
      world.put(covered, state(block));

      var history = movedOff();

      assertEquals(List.of(), accept(history).restorations());
      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claims(history));

      world.put(covered, AIR);
      grow();
      assertEquals(leaf(false), givenBack(movedOff()).original());
    }

    /// The plan that emptied the cell filled it in the same run, so no solve saw it empty.
    @Test
    void structureBlockThatReplacesAFillOnAnOwedCellIsLeftAlone() {
      cover(leaf(false));
      fell();
      accept(movedOff());
      world.put(covered, DIRT);
      accept(movedOff());
      world.put(covered, BRICKS);

      assertEquals(List.of(), movedOff().finish().restorations());
    }

    @Test
    void structureCanBuildOverAnOwedCellAndStillOwesItsLeaf() {
      leaveOwed();
      apply(accept(BRICKS, covered), BRICKS);
      grow();

      assertEquals(new Restoration(covered, BRICKS, leaf(false)), givenBack(movedOff()));
    }

    /// A draft that was accepted and never planned loses nothing.
    @Test
    void leafThatNeverMovedComesBackAfterASolveThatWasNotPlanned() {
      cover(leaf(false));
      var draft = movedOff();
      draft.write(trunk, BRICKS);
      draft.write(beside, BRICKS);
      assertEquals(AIR, accept(draft).restorations().getFirst().original());

      assertEquals(leaf(false), givenBack(movedOff()).original());
    }

    /// The structure steps from the first leaf to the second, which alone holds the first.
    @Test
    void leafHeldThroughACoveredLeafComesBackWithThatOne() {
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, covered), BRICKS);
      var step = accept(BRICKS, beside);
      assertEquals(List.of(new Restoration(covered, BRICKS, AIR)), step.restorations());
      apply(step, BRICKS);

      var changes = movedOff().finish();

      assertEquals(
          List.of(
              new Restoration(covered, AIR, leaf(false)),
              new Restoration(beside, BRICKS, leaf(false))),
          changes.restorations());
    }

    @Test
    void owedCellThatMayNoLongerBeWrittenStopsNothing() {
      leaveOwed();
      grow();
      protections.add(new Box(covered, covered));

      var history = movedOff();

      assertEquals(List.of(), history.finish().restorations());
      assertEquals(claimsAfter(covered), claims(history));
    }

    /// The first leaf's one way to the log is the second, which stays empty.
    @Test
    void leafIsNotHeldThroughAnOwedCellThatMayNoLongerBeWritten() {
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, covered, beside), BRICKS);
      world.put(trunk, AIR);
      apply(accept(movedOff()), BRICKS);
      world.put(trunk, TRUNK);
      protections.add(new Box(beside, beside));

      assertEquals(List.of(), movedOff().finish().restorations());
    }

    @Test
    void snowAndVinesThatOnlyTheLeafHeldWaitForItToo() {
      var below = new Position(4, -60, 6);
      world.put(above, snow);
      world.put(vine, VINE);
      world.put(below, VINE);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, below, vine, covered, above), BRICKS);
      fell();

      var gone = accept(movedOff());

      assertEquals(
          List.of(AIR, AIR, AIR, AIR),
          gone.restorations().stream().map(Restoration::original).toList());
      apply(gone, BRICKS);
      grow();
      assertEquals(
          List.of(VINE, VINE, leaf(false), snow),
          movedOff().finish().restorations().stream().map(Restoration::original).toList());
    }

    @Test
    void vineThatAnotherBlockHoldsComesBack() {
      var both = with(VINE, "west", "true");
      world.put(vine, both);
      world.put(new Position(3, -59, 6), STONE);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, vine, covered), BRICKS);
      fell();

      assertEquals(
          List.of(both, AIR),
          movedOff().finish().restorations().stream().map(Restoration::original).toList());
    }

    /// What rests on the structure's block, or clings to it, apart from the plan.
    private void standByTheCell(String thing) {
      var lichen = new BlockState("minecraft:glow_lichen", VINE.properties());
      switch (thing) {
        case "snow above" -> world.put(above, snow);
        case "vine beside" -> world.put(vine, VINE);
        case "lichen beside" -> world.put(vine, lichen);
        case "vine below, on its top face" ->
            world.put(new Position(5, -60, 6), with(with(VINE, "east", "false"), "up", "true"));
        default -> world.put(new Position(5, -60, 6), state("minecraft:hanging_roots"));
      }
    }

    /// Air there would strand it, and the Engine refuses such a plan.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "snow above",
          "vine beside",
          "lichen beside",
          "vine below, on its top face",
          "roots below"
        })
    void savedLeafGoesBackWhereAirWouldStrandWhatStandsByTheCell(String thing) {
      cover(leaf(false));
      standByTheCell(thing);
      fell();

      assertEquals(new Restoration(covered, BRICKS, leaf(false)), givenBack(movedOff()));
    }

    /// A vine on another face as well, one that faces the other way and one that hangs on nothing.
    @ParameterizedTest
    @ValueSource(strings = {"east west", "west", "north"})
    void savedLeafWaitsBesideAVineThatItsAirDoesNotStrand(String faces) {
      cover(leaf(false));
      var hung = with(with(VINE, "east", "false"), "north", "false");
      for (var face : faces.split(" ")) {
        hung = with(hung, face, "true");
      }
      world.put(vine, hung);
      world.put(new Position(3, -59, 6), STONE);
      fell();

      assertEquals(AIR, givenBack(movedOff()).original());
    }

    /// Snow that hangs over an empty cell already has nothing that air there could take from it.
    @Test
    void owedLeafStaysOwedWhateverHangsOverItsEmptyCell() {
      leaveOwed();
      world.put(above, snow);

      assertEquals(List.of(), movedOff().finish().restorations());
    }

    @Test
    void savedLeafWaitsWhereThePlanRemovesTheVineBesideIt() {
      cover(leaf(false));
      world.put(vine, VINE);
      fell();
      var history = movedOff();
      history.noteRemoval(vine);

      assertEquals(AIR, givenBack(history).original());
    }

    /// The snow cell waits with the leaf under it, unless its own air would strand the vine on it.
    @Test
    void snowThatWouldWaitGoesBackWhereAirWouldStrandAVine() {
      var hung = new Position(4, -58, 6);
      world.put(above, snow);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, covered, above), BRICKS);
      world.put(hung, VINE);
      fell();

      var restorations = movedOff().finish().restorations();

      assertEquals(List.of(AIR, snow), restorations.stream().map(Restoration::original).toList());
    }

    /// Snow on the covered leaf, which is felled and left owed with it.
    private void leaveOwedWithSnow() {
      world.put(above, snow);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, covered, above), BRICKS);
      fell();
      apply(accept(movedOff()), BRICKS);
    }

    /// The other face is on a cell past the capture, which may well hold the vine.
    @Test
    void vineWithAFacePastTheCaptureComesBack() {
      var both = with(VINE, "west", "true");
      world.put(vine, both);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, vine, covered), BRICKS);
      fell();
      uncaptured.add(new Position(3, -59, 6));

      assertEquals(
          List.of(both, AIR),
          movedOff().finish().restorations().stream().map(Restoration::original).toList());
    }

    /// Another element has built in the leaf's cell, and the snow must not come back onto that.
    @Test
    void owedSnowStaysOwedWhileAnotherBlockHasTheCellUnderIt() {
      leaveOwedWithSnow();
      world.put(covered, PLANKS);
      grow();

      var history = movedOff();

      assertEquals(List.of(), accept(history).restorations());
      assertEquals(
          List.of(
              claim(above, snow, Formation.Holding.OWED),
              claim(EAST, DIRT, Formation.Holding.HELD)),
          claims(history));

      world.put(covered, AIR);
      assertEquals(
          List.of(leaf(false), snow),
          movedOff().finish().restorations().stream().map(Restoration::original).toList());
    }

    @Test
    void owedSnowStaysOwedOverTheStructuresOwnBlock() {
      leaveOwedWithSnow();
      grow();
      apply(accept(BRICKS, covered), BRICKS);

      var history = open();
      history.write(covered, BRICKS);

      assertEquals(List.of(), history.finish().restorations());
    }

    @Test
    void owedVineComesBackOnlyOntoABlockThatItHungOn() {
      world.put(vine, VINE);
      world.put(covered, leaf(false));
      grow();
      apply(accept(BRICKS, vine, covered), BRICKS);
      fell();
      apply(accept(movedOff()), BRICKS);
      world.put(covered, PLANKS);

      assertEquals(List.of(), accept(movedOff()).restorations());

      world.put(covered, AIR);
      grow();
      assertEquals(
          List.of(VINE, leaf(false)),
          movedOff().finish().restorations().stream().map(Restoration::original).toList());
    }

    @Test
    void persistentLeafComesBackWithoutATree() {
      cover(leaf(true));
      fell();

      assertEquals(new Restoration(covered, BRICKS, leaf(true)), givenBack(movedOff()));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "minecraft:oak_log",
          "minecraft:oak_wood",
          "minecraft:stripped_oak_log",
          "minecraft:crimson_stem"
        })
    void leafThatACapturedLogHoldsComesBack(String log) {
      cover(leaf(false));
      world.put(trunk, state(log));

      assertEquals(leaf(false), givenBack(movedOff()).original());
    }

    /// The Engine lets a leaf decay seven steps from a log.
    @ParameterizedTest
    @ValueSource(ints = {6, 7})
    void leafIsHeldThroughLeavesForSixSteps(int steps) {
      cover(leaf(false));
      fell();
      for (int step = 1; step < steps; step++) {
        world.put(new Position(5 + step, -59, 6), leaf(false));
      }
      world.put(new Position(5 + steps, -59, 6), TRUNK);

      assertEquals(steps == 6 ? leaf(false) : AIR, givenBack(movedOff()).original());
    }

    @Test
    void leafThatALogOfTheStructureHoldsComesBack() {
      cover(leaf(false));
      fell();
      var history = movedOff();
      history.write(beside, TRUNK);

      assertEquals(leaf(false), givenBack(history).original());
    }

    @Test
    void leafThatALogPutBackBySameSolveHoldsComesBack() {
      world.put(covered, leaf(false));
      world.put(beside, TRUNK);
      apply(accept(BRICKS, covered, beside), BRICKS);

      var restorations = movedOff().finish().restorations();

      assertEquals(
          List.of(
              new Restoration(covered, BRICKS, leaf(false)),
              new Restoration(beside, BRICKS, TRUNK)),
          restorations);
    }

    @Test
    void logThatTheStructureWritesOverHoldsNothing() {
      cover(leaf(false));
      var history = movedOff();
      history.write(trunk, BRICKS);

      assertEquals(AIR, givenBack(history).original());
    }

    @Test
    void logThatThePlanRemovesWithoutTheHistoryHoldsNothingOnceNoted() {
      cover(leaf(false));
      var history = movedOff();
      history.noteRemoval(trunk);

      assertEquals(AIR, givenBack(history).original());
      assertThrows(IllegalStateException.class, () -> history.noteRemoval(beside));
    }

    @Test
    void writeCountsOverARemovalNotedAtItsCell() {
      cover(leaf(false));
      fell();
      var history = movedOff();
      history.noteRemoval(beside);
      history.write(beside, TRUNK);

      assertEquals(leaf(false), givenBack(history).original());
    }

    @Test
    void restorationCountsOverARemovalNotedAtItsCell() {
      world.put(covered, leaf(false));
      world.put(beside, TRUNK);
      apply(accept(BRICKS, covered, beside), BRICKS);
      var history = movedOff();
      history.noteRemoval(beside);

      assertEquals(leaf(false), givenBack(history).original());
    }

    @Test
    void captureThatMissesACellNearAnUnheldLeafStops() {
      cover(leaf(false));
      fell();
      var missed = new Position(5, -58, 6);
      uncaptured.add(missed);
      var history = movedOff();

      var stop = refusal(history::finish);

      assertEquals(
          stopAt(
              "The leaves to put back at X 5, Y -59, Z 6 may have no log to hold them up, and the"
                  + " ground capture is missing a block near them. Details: leaf support past the"
                  + " capture.",
              missed),
          stop);
    }

    @Test
    void captureThatMissesACellNearAnOwedCellStopsNothing() {
      leaveOwed();
      uncaptured.add(above);

      assertEquals(List.of(), movedOff().finish().restorations());
    }

    @Test
    void cellThatTheCaptureMissesStopsNothingWhereALogHoldsTheLeaf() {
      cover(leaf(false));
      uncaptured.add(above);

      assertEquals(leaf(false), givenBack(movedOff()).original());
    }
  }

  @Nested
  class Claiming {
    @Test
    void writtenCellsAreHeldAndVacatedOnesGivenBackWithTheirSavedOriginals() {
      world.put(WEST, GRASS);
      apply(accept(BRICKS, WEST, MIDDLE), BRICKS);

      var claimed = claims(finished(MIDDLE, EAST));

      assertEquals(
          List.of(
              claim(WEST, GRASS, Formation.Holding.GIVING_BACK),
              claim(MIDDLE, DIRT, Formation.Holding.HELD),
              claim(EAST, DIRT, Formation.Holding.HELD)),
          claimed);
    }

    @Test
    void cellWrittenAsAirIsClaimedAsCleared() {
      world.put(WEST, GRASS);
      var history = open();
      history.write(WEST, AIR);
      history.write(MIDDLE, BRICKS);
      history.finish();

      assertEquals(
          List.of(cleared(WEST, GRASS), claim(MIDDLE, DIRT, Formation.Holding.HELD)),
          claims(history));
    }

    @Test
    void blockOnTheCellOfAShortPlantIsNotCleared() {
      var at = new Position(5, -60, 6);
      var plant = state("minecraft:short_grass");
      world.put(at, plant);

      var claimed = claims(finished(at));

      assertEquals(List.of(claim(at, plant, Formation.Holding.HELD)), claimed);
    }

    private static Formation.Claim cleared(Position cell, BlockState original) {
      int y = (int) cell.y();
      return new Formation.Claim(
          (int) cell.x(),
          (int) cell.z(),
          y,
          y,
          original,
          Formation.Holding.HELD,
          false,
          false,
          false,
          true);
    }

    @Test
    void cellThatAlreadyShowsItsOriginalIsNotClaimed() {
      accept(BRICKS, WEST);

      var claimed = claims(finished(EAST));

      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claimed);
    }

    @Test
    void halfThatStaysVacantUntilItsPartnerIsUncoveredIsOwed() {
      var lower = new Position(5, -60, 6);
      var upper = new Position(5, -59, 6);
      world.put(lower, tallGrass("lower"));
      world.put(upper, tallGrass("upper"));
      apply(accept(BRICKS, lower, upper), BRICKS);
      apply(accept(BRICKS, upper), BRICKS);
      world.put(lower, AIR);

      var claimed = claims(finished(upper));

      assertEquals(
          List.of(
              claim(lower, tallGrass("lower"), Formation.Holding.OWED),
              claim(upper, tallGrass("upper"), Formation.Holding.HELD)),
          claimed);
    }

    @Test
    void historyThatIsNotFinishedCannotClaim() {
      var history = open();
      history.write(WEST, BRICKS);

      assertThrows(IllegalStateException.class, () -> history.addClaimsTo(Formation.builder()));
    }
  }

  @Nested
  class Moving {
    @Test
    void vacatedCellReturnsToItsExactOriginal() {
      world.put(WEST, GRASS);
      apply(accept(BRICKS, WEST, MIDDLE), BRICKS);

      var changes = accept(BRICKS, MIDDLE, EAST);

      assertEquals(List.of(new Restoration(WEST, BRICKS, GRASS)), changes.restorations());
      assertEquals(
          List.of(new SourceGuard(MIDDLE, BRICKS), new SourceGuard(EAST, DIRT)),
          changes.sourceGuards());
    }

    @Test
    void pendingRestorationIsPlannedAgainUntilTheCaptureShowsTheOriginal() {
      apply(accept(BRICKS, WEST), BRICKS);
      var moved = accept(BRICKS, EAST);

      var again = accept(BRICKS, EAST);
      apply(again, BRICKS);
      var released = accept(BRICKS, EAST);

      assertEquals(moved.restorations(), again.restorations());
      assertEquals(List.of(), released.restorations());
    }

    @Test
    void ownEarlierBlockCanBecomeAnother() {
      apply(accept(BRICKS, WEST), BRICKS);

      var changes = accept(ANDESITE, WEST);

      assertEquals(List.of(new SourceGuard(WEST, BRICKS)), changes.sourceGuards());
    }

    @Test
    void writeThatMatchesItsOriginalCanBeSolvedAgain() {
      accept(DIRT, WEST);

      var changes = accept(DIRT, WEST);

      assertEquals(List.of(new SourceGuard(WEST, DIRT)), changes.sourceGuards());
    }

    @Test
    void originalBlockIsTheSavedOneOnlyAtATrackedCell() {
      apply(accept(BRICKS, WEST), BRICKS);
      world.put(EAST, PLANKS);

      var history = open();

      assertEquals("minecraft:dirt", history.originalBlock(WEST));
      assertEquals("minecraft:oak_planks", history.originalBlock(EAST));
      assertTrue(trackedReads.contains(EAST), "the survey must make the solution stale");
    }

    @Test
    void storeHoldsNoSurvey() {
      accept(BRICKS, WEST);

      // The survey count follows the magic, version, digest and height range.
      assertEquals(0, acceptedStore.getInt(4 + 1 + 32 + 4 + 4));
    }
  }

  /// What becomes of a cell that the accepted solve only put back.
  @Nested
  class Settling {
    private static final Position CLEAR = new Position(5, -60, 6);

    /// Builds bricks at WEST and accepts their removal.
    private void acceptRemoval() {
      apply(accept(BRICKS, WEST), BRICKS);
      accept(BRICKS);
    }

    @Test
    void cellShowingItsOriginalLeavesAndItsNextWriteSavesTheBlockStandingThere() {
      world.put(WEST, with(GRASS, "snowy", "false"));
      acceptRemoval();
      world.put(WEST, GRASS);

      var back = finished(WEST);

      assertEquals(List.of(claim(WEST, GRASS, Formation.Holding.HELD)), claims(back));
    }

    @Test
    void cellShowingAnOriginalThatIsNotGroundLeaves() {
      var poppy = state("minecraft:poppy");
      world.put(WEST, poppy);
      acceptRemoval();
      world.put(WEST, poppy);
      accept(BRICKS);
      // A cell that had left is no longer given back, even where the old block returns.
      world.put(WEST, BRICKS);

      var changes = accept(BRICKS);

      assertEquals(List.of(), changes.restorations());
    }

    @Test
    void cellThatNaturalGroundTookIsNeitherRestoredNorClaimed() {
      acceptRemoval();
      world.put(WEST, STONE);

      var again = open();
      var changes = again.finish();

      assertEquals(List.of(), changes.restorations());
      assertEquals(List.of(), claims(again));
    }

    @Test
    void holeDugAtAVacatedCellLetsItGo() {
      acceptRemoval();
      // Air is not natural ground, but a write of air takes it as it takes ground.
      world.put(WEST, AIR);
      accept(BRICKS);
      world.put(WEST, BRICKS);

      var changes = accept(BRICKS);

      assertEquals(List.of(), changes.restorations());
    }

    @Test
    void everyCellOfAColumnThatGroundTookLeaves() {
      apply(accept(BRICKS, WEST, CLEAR), BRICKS);
      accept(BRICKS);
      world.put(WEST, STONE);
      world.put(CLEAR, STONE);

      var changes = accept(BRICKS);

      assertEquals(List.of(), changes.restorations());
    }

    @Test
    void cellThatLeftIsUntrackedForEveryCallOfTheSolve() {
      acceptRemoval();
      world.put(WEST, STONE);

      var history = open();

      assertEquals("minecraft:stone", history.originalBlock(WEST));
      history.verifyPredecessor(WEST);
      assertEquals(new SourceGuard(WEST, STONE), history.requireGuard(WEST, ANDESITE));
      history.write(WEST, ANDESITE);
      history.finish();
      assertEquals(List.of(claim(WEST, STONE, Formation.Holding.HELD)), claims(history));
    }

    @Test
    void acceptedSolveThatWasNotAppliedGivesTheSameCellsBackWithTheSameBytes() {
      apply(accept(BRICKS, WEST, MIDDLE), BRICKS);
      var moved = accept(BRICKS, MIDDLE, EAST);
      var solved = acceptedSolved;
      var store = acceptedStore;

      var again = accept(BRICKS, MIDDLE, EAST);

      assertEquals(List.of(new Restoration(WEST, BRICKS, DIRT)), again.restorations());
      assertEquals(moved, again);
      assertEquals(solved, acceptedSolved);
      assertEquals(store, acceptedStore);
    }

    @Test
    void planRolledBackBeforeAnotherSolveGivesTheCellsBackAgain() {
      apply(accept(BRICKS, WEST), BRICKS);
      var built = new HashMap<>(world);
      var moved = accept(BRICKS, EAST);
      apply(moved, BRICKS);
      world.clear();
      world.putAll(built);

      var again = accept(BRICKS, EAST);

      assertEquals(moved, again);
    }

    /// The first stage of a staged plan can hold every write while the removals wait.
    private void landOnlyTheWritesOfAMove(BlockState block) {
      apply(accept(block, WEST, MIDDLE), block);
      var moved = accept(block, MIDDLE, EAST);
      moved.sourceGuards().forEach(guard -> world.put(guard.cell(), block));

      var again = accept(block, MIDDLE, EAST);

      assertEquals(moved.restorations(), again.restorations());
      assertEquals(List.of(new Restoration(WEST, block, AIR)), again.restorations());
    }

    @Test
    void stagedPlanThatLandsOnlyItsWritesGivesTheCellsBackAgain() {
      world.put(WEST, AIR);

      landOnlyTheWritesOfAMove(BRICKS);
    }

    @Test
    void stagedPlanOfADirtStructureGivesItsNaturalBlocksBackAgain() {
      world.put(WEST, AIR);

      landOnlyTheWritesOfAMove(DIRT);
    }

    @Test
    void digByHandOfTheCellThatAPlanWouldCutLeavesTheOldCellPending() {
      apply(accept(BRICKS, WEST), BRICKS);
      var moving = open();
      moving.write(MIDDLE, AIR);
      var moved = accept(moving);
      // A player digs the one cell that the plan would cut, and no plan is applied.
      world.put(MIDDLE, AIR);
      var after = open();
      after.write(MIDDLE, AIR);

      var again = accept(after);

      assertEquals(moved.restorations(), again.restorations());
      assertEquals(List.of(new Restoration(WEST, BRICKS, DIRT)), again.restorations());
    }

    @Test
    void cellHeldAsAirStaysPendingWhereAirIsPutThere() {
      apply(accept(AIR, WEST), AIR);
      var removed = accept(BRICKS);
      // Ground of air takes the cell, so the applied plan leaves the capture as it was.

      var again = accept(BRICKS);

      assertEquals(List.of(new Restoration(WEST, AIR, DIRT)), removed.restorations());
      assertEquals(removed, again);
    }

    @Test
    void vacatedBlockThatJoinedANeighborStaysPending() {
      apply(accept(state(WALL.block()), WEST), WALL);
      accept(BRICKS, EAST);
      var joined = with(WALL, "west", "low");
      world.put(WEST, joined);

      var again = accept(BRICKS, EAST);

      assertEquals(List.of(new Restoration(WEST, joined, DIRT)), again.restorations());
    }

    @Test
    void clearanceThatAPlayerFilledStillStops() {
      accept(AIR, CLEAR);
      world.put(CLEAR, PLANKS);
      var history = open();

      var stop = refusal(history::finish);

      assertEquals(new Box(CLEAR, CLEAR), stop.box());
      assertTrue(
          stop.reason().startsWith("This block changed since the Saved solution was accepted."),
          stop.reason());
    }

    @Test
    void playersNaturalBlockOverAWriteOfTheSavedOriginalDoesNotStop() {
      // Writing dirt back over bricks, where dirt was, is recorded as a restoration is.
      apply(accept(BRICKS, WEST), BRICKS);
      accept(DIRT, WEST);
      world.put(WEST, SAND);

      var sand = open();
      var guard = sand.requireGuard(WEST, DIRT);
      world.put(WEST, PLANKS);
      var planks = open();
      var stop = refusal(() -> planks.write(WEST, DIRT));

      assertEquals(new SourceGuard(WEST, SAND), guard);
      assertEquals(new Box(WEST, WEST), stop.box());
    }

    @Test
    void captureThatMissesACellBeingGivenBackStopsWhenTheHistoryOpens() {
      acceptRemoval();
      uncaptured.add(WEST);

      var stop = refusal(GroundHistoryExportTest.this::open);

      assertEquals(
          stopAt(
              "The ground capture is missing a block needed to track changes. Details: missing"
                  + " captured state: not captured",
              WEST),
          stop);
    }

    @Test
    void rollbackPastALaterSolveNeedsTheSolvedFileAndStoreOfThatPlan() {
      apply(accept(BRICKS, WEST), BRICKS);
      var built = new HashMap<>(world);
      apply(accept(BRICKS, EAST), BRICKS);
      var plannedSolved = acceptedSolved;
      var plannedStore = acceptedStore;
      accept(BRICKS, EAST);
      world.clear();
      world.putAll(built);

      var later = finished(EAST);
      var movedBack = finished(WEST);
      acceptedSolved = plannedSolved;
      acceptedStore = plannedStore;
      var putBack = accept(BRICKS, EAST);

      // The old bricks are nowhere in the later history, which takes them for the ground.
      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claims(later));
      assertEquals(
          List.of(claim(WEST, BRICKS, Formation.Holding.HELD)),
          claims(movedBack).stream().filter(claim -> claim.x() == WEST.x()).toList());
      assertEquals(List.of(new Restoration(WEST, BRICKS, DIRT)), putBack.restorations());
    }

    @Test
    void rollbackPastALaterSolveStopsAtABlockThatThePlanHadChanged() {
      apply(accept(ANDESITE, WEST), ANDESITE);
      var built = new HashMap<>(world);
      apply(accept(BRICKS, WEST), BRICKS);
      accept(BRICKS, WEST);
      world.clear();
      world.putAll(built);
      var history = open();

      var stop = refusal(() -> history.write(WEST, BRICKS));

      assertEquals(new Box(WEST, WEST), stop.box());
      assertTrue(
          stop.reason().startsWith("This block changed since the Saved solution was accepted."),
          stop.reason());
    }
  }

  /// Two structures without an earthwork whose cells change hands. Above the ground, so that the
  /// untouched world there is air.
  @Nested
  class Joints {
    private static final Name LEFT = new Name("left");
    private static final Name RIGHT = new Name("right");
    private static final Position FIRST = new Position(5, -60, 6);
    private static final Position SECOND = new Position(6, -60, 6);
    private static final Position JOINT = new Position(7, -60, 6);
    private static final Position FOURTH = new Position(8, -60, 6);

    private record Wall(Changes changes, BlockState block) {}

    private Wall solve(Name name, BlockState block, Position... cells) {
      turnTo(name);
      return new Wall(accept(block, cells), block);
    }

    /// Applies one plan of both walls. A written block wins over the other's restoration.
    private void land(Wall left, Wall right) {
      for (var wall : List.of(left, right)) {
        wall.changes().restorations().forEach(back -> world.put(back.cell(), back.original()));
      }
      for (var wall : List.of(left, right)) {
        wall.changes().sourceGuards().forEach(guard -> world.put(guard.cell(), wall.block()));
      }
    }

    /// Builds the walls, moves their joint one cell west, removes both and returns the blocks that
    /// then differ from untouched air.
    private List<Position> moveTheJointAndRemoveBoth(BlockState left, BlockState right) {
      land(solve(LEFT, left, SECOND, JOINT), solve(RIGHT, right, FOURTH));
      land(solve(LEFT, left, FIRST, SECOND), solve(RIGHT, right, JOINT, FOURTH));
      land(solve(LEFT, left, FIRST, SECOND), solve(RIGHT, right, JOINT, FOURTH));
      land(solve(LEFT, left), solve(RIGHT, right));
      land(solve(LEFT, left), solve(RIGHT, right));
      return world.entrySet().stream()
          .filter(cell -> !cell.getValue().equals(AIR))
          .map(Map.Entry::getKey)
          .toList();
    }

    @Test
    void wallsOfOneBlockThatMoveTheirJointLeaveTheGroundUntouched() {
      var left = moveTheJointAndRemoveBoth(BRICKS, BRICKS);

      assertEquals(List.of(), left);
    }

    @Test
    void wallThatBuildsOverTheOthersNaturalBlockLeavesTheGroundUntouched() {
      var left = moveTheJointAndRemoveBoth(STONE, BRICKS);

      assertEquals(List.of(), left);
    }
  }

  /// A block that is neither the original, the structure's own nor natural ground, over a cell that
  /// is being given back.
  @Nested
  class SetAside {
    private static final BlockState POPPY = state("minecraft:poppy");
    private static final BlockState LOG = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
    private static final BlockState LEAVES =
        new BlockState(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "false", "waterlogged", "false"));

    /// Builds bricks at WEST, accepts a move to EAST and puts a block over WEST.
    private void coverACellBeingGivenBack(BlockState block) {
      apply(accept(BRICKS, WEST), BRICKS);
      accept(BRICKS, EAST);
      world.put(WEST, block);
    }

    @Test
    void cellIsNeitherRestoredNorClaimedNorAStop() {
      coverACellBeingGivenBack(PLANKS);
      var history = open();

      history.verifyPredecessor(WEST);
      history.write(EAST, BRICKS);
      var changes = history.finish();

      assertEquals("minecraft:oak_planks", history.originalBlock(WEST));
      assertEquals(List.of(), changes.restorations());
      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claims(history));
    }

    @Test
    void cellIsGivenBackWhenTheOldBlockStandsThereAgain() {
      coverACellBeingGivenBack(PLANKS);
      accept(BRICKS, EAST);
      world.put(WEST, BRICKS);

      var changes = accept(BRICKS, EAST);

      assertEquals(List.of(new Restoration(WEST, BRICKS, DIRT)), changes.restorations());
    }

    @Test
    void cellLeavesWhenNaturalGroundStandsThereLater() {
      coverACellBeingGivenBack(PLANKS);
      accept(BRICKS, EAST);
      world.put(WEST, STONE);
      accept(BRICKS, EAST);
      world.put(WEST, BRICKS);

      var changes = accept(BRICKS, EAST);

      assertEquals(List.of(), changes.restorations());
    }

    @Test
    void storeHoldsTheSameBytesWhenNothingChanged() {
      coverACellBeingGivenBack(PLANKS);
      accept(BRICKS, EAST);
      var solved = acceptedSolved;
      var store = acceptedStore;

      accept(BRICKS, EAST);

      assertEquals(solved, acceptedSolved);
      assertEquals(store, acceptedStore);
    }

    @Test
    void recordOfALeafKeepsItsPredictionWhileTheCellIsSetAside() {
      var log = new Position(5, -61, 5);
      world.put(WEST, LEAVES);
      world.put(log, LOG);
      coverACellBeingGivenBack(PLANKS);
      accept(BRICKS, EAST);
      var store = acceptedStore;
      // Without its log, a new prediction of the leaf's distance would differ.
      world.put(log, DIRT);

      accept(BRICKS, EAST);

      assertEquals(store, acceptedStore);
    }

    @Test
    void encodingLeavesTheCellUntrackedForTheRestOfTheSolve() {
      coverACellBeingGivenBack(PLANKS);
      var history = open();
      history.write(EAST, BRICKS);
      history.finish();

      history.encode(ByteBuffer.wrap(new byte[] {1}));

      assertEquals("minecraft:oak_planks", history.originalBlock(WEST));
      assertEquals(List.of(claim(EAST, DIRT, Formation.Holding.HELD)), claims(history));
    }

    @Test
    void recordThatWaitsOutlivesAWriteElsewhereInItsColumn() {
      var above = new Position(5, -60, 6);
      coverACellBeingGivenBack(PLANKS);
      accept(BRICKS, above);
      world.put(WEST, BRICKS);

      var changes = accept(BRICKS, above);

      assertEquals(List.of(new Restoration(WEST, BRICKS, DIRT)), changes.restorations());
    }

    @Test
    void writeOverVegetationThereTakesItAsTheOriginal() {
      coverACellBeingGivenBack(POPPY);
      var history = open();

      history.write(WEST, BRICKS);
      var changes = accept(history);

      assertEquals(List.of(new SourceGuard(WEST, POPPY)), changes.sourceGuards());
      assertTrue(claims(history).contains(claim(WEST, POPPY, Formation.Holding.HELD)));
      apply(changes, BRICKS);
      assertTrue(accept(BRICKS).restorations().contains(new Restoration(WEST, BRICKS, POPPY)));
    }

    @Test
    void writeOfTheBlockThatStandsThereTakesItAsTheOriginal() {
      coverACellBeingGivenBack(PLANKS);
      var history = open();

      history.write(WEST, PLANKS);
      history.finish();

      assertTrue(claims(history).contains(claim(WEST, PLANKS, Formation.Holding.HELD)));
    }

    /// Moves a brick structure off WEST and applies that, lets something else put a block there,
    /// draws the structure there again in one accepted solve and drops it before any plan.
    private void drawAndDropOver(BlockState built, BlockState drawn) {
      apply(accept(BRICKS, WEST), BRICKS);
      apply(accept(BRICKS, EAST), BRICKS);
      world.put(WEST, built);
      accept(BRICKS, EAST);
      accept(drawn, WEST, EAST);

      var dropped = accept(BRICKS, EAST);
      apply(dropped, BRICKS);

      assertEquals(List.of(), dropped.restorations());
      assertEquals(built, world.get(WEST));
    }

    @Test
    void logThatAPlayerPutThereStaysWhenACellDrawnAgainIsDropped() {
      drawAndDropOver(LOG, BRICKS);
    }

    @Test
    void planksThatAPlayerPutThereStayWhenACellDrawnInPlanksIsDropped() {
      drawAndDropOver(PLANKS, PLANKS);
    }

    @Test
    void plantStandingThereStaysWhenACellDrawnAgainIsDropped() {
      drawAndDropOver(state("minecraft:grass"), BRICKS);
    }

    @Test
    void plantPutBackUnderTheStructureReturnsWhenItLeavesAgain() {
      var grass = state("minecraft:grass");
      apply(accept(BRICKS, WEST), BRICKS);
      apply(accept(BRICKS), BRICKS);
      // An earthwork that had filled here retreats too and restores the plant under its fill.
      world.put(WEST, grass);
      accept(BRICKS);
      apply(accept(BRICKS, WEST), BRICKS);

      apply(accept(BRICKS), BRICKS);

      assertEquals(grass, world.get(WEST));
    }

    @Test
    void writeThatTheBlockRulesRefuseStops() {
      coverACellBeingGivenBack(PLANKS);
      var history = open();

      var stop = refusal(() -> history.write(WEST, BRICKS));

      assertEquals(
          stopAt(
              "The planned change cannot replace minecraft:oak_planks with"
                  + " minecraft:stone_bricks.",
              WEST),
          stop);
    }

    @Test
    void blockThatHoldsDataStopsAWriteButNotTheSolve() {
      // The fake marks the cell as holding data, over a block that the write could else replace.
      coverACellBeingGivenBack(POPPY);
      data.add(WEST);
      var history = open();

      var stop = refusal(() -> history.write(WEST, BRICKS));
      history.write(EAST, BRICKS);

      assertEquals(
          stopAt(
              "The work cannot safely change a block that can hold data."
                  + " Details: cannot restore data-bearing cell.",
              WEST),
          stop);
      assertEquals(List.of(), history.finish().restorations());
    }
  }

  @Nested
  class PropertyStates {
    @Test
    void wallThatConnectedToItsNeighborsCanBeSolvedAgainAndVacated() {
      var bare = state(WALL.block());
      accept(bare, WEST, MIDDLE);
      world.put(WEST, with(WALL, "east", "low"));
      world.put(MIDDLE, with(WALL, "west", "low"));

      var again = accept(bare, WEST, MIDDLE);
      var moved = accept(bare, MIDDLE);

      assertEquals(List.of(), again.restorations());
      assertEquals(
          List.of(new Restoration(WEST, with(WALL, "east", "low"), DIRT)), moved.restorations());
    }

    @Test
    void wallThatChangedInAnotherWayStops() {
      accept(state(WALL.block()), WEST);
      world.put(WEST, with(WALL, "waterlogged", "true"));
      var history = open();

      var stop = refusal(history::finish);

      assertEquals(new Box(WEST, WEST), stop.box());
    }

    @Test
    void targetThatNamesSomePropertiesIsRecordedWithTheOthersAtTheirDefaults() {
      var authored = new BlockState(STAIRS.block(), Map.of("facing", "south"));
      accept(authored, WEST);
      world.put(WEST, with(with(STAIRS, "facing", "south"), "shape", "outer_left"));

      var changes = accept(authored, WEST);

      assertEquals(1, changes.sourceGuards().size());
    }

    @Test
    void stairTurnedByHandStops() {
      accept(state(STAIRS.block()), WEST);
      world.put(WEST, with(STAIRS, "facing", "south"));
      var history = open();

      var stop = refusal(history::finish);

      assertEquals(new Box(WEST, WEST), stop.box());
    }

    @Test
    void propertyTheBlockDoesNotHaveStops() {
      var history = open();

      var stop =
          refusal(
              () -> history.write(WEST, new BlockState(WALL.block(), Map.of("facing", "north"))));

      assertEquals(
          stopAt("The block minecraft:stone_brick_wall has no property facing.", WEST), stop);
    }

    @Test
    void targetThatCanHoldDataStops() {
      var history = open();

      var stop = refusal(() -> history.write(WEST, state("minecraft:oak_sign")));

      assertEquals(
          stopAt(
              "A structure cannot place minecraft:oak_sign here, because a block that can hold data"
                  + " cannot be replaced later.",
              WEST),
          stop);
    }

    @Test
    void acceptedChangeThatIsNotAppliedYetSurvivesANewNeighbor() {
      var bare = state(WALL.block());
      apply(accept(bare, WEST), WALL);
      accept(BRICKS, WEST);
      world.put(WEST, with(WALL, "west", "low"));

      var again = accept(BRICKS, WEST);
      var moved = accept(BRICKS, EAST);

      assertEquals(List.of(new SourceGuard(WEST, with(WALL, "west", "low"))), again.sourceGuards());
      assertEquals(
          List.of(new Restoration(WEST, with(WALL, "west", "low"), DIRT)), moved.restorations());
    }

    @Test
    void restoredGroundThatOnlyTheGameChangedIsReleased() {
      world.put(WEST, with(GRASS, "snowy", "false"));
      apply(accept(BRICKS, WEST), BRICKS);
      apply(accept(BRICKS, EAST), BRICKS);
      world.put(WEST, with(GRASS, "snowy", "true"));

      var changes = accept(BRICKS, EAST);

      assertEquals(List.of(), changes.restorations());
    }

    @Test
    void builtWallAtItsTargetMayJoinANeighborButIsNeverReplaced() {
      world.put(WEST, WALL);
      accept(state(WALL.block()), WEST);
      world.put(WEST, with(WALL, "east", "low"));

      accept(state(WALL.block()), WEST);
      var history = open();
      var stop = refusal(() -> history.write(WEST, BRICKS));

      assertEquals(new Box(WEST, WEST), stop.box());
      assertEquals(List.of(), history.finish().restorations());
    }

    @Test
    void railLaidAnotherWayStops() {
      apply(accept(RAIL, WEST), RAIL);
      world.put(WEST, with(RAIL, "shape", "south_east"));
      var history = open();

      var stop = refusal(() -> history.write(WEST, RAIL));

      assertEquals(new Box(WEST, WEST), stop.box());
    }

    @Test
    void gateThatAPlayerOpenedCanBeSolvedAgain() {
      apply(accept(GATE, WEST), GATE);
      world.put(WEST, with(GATE, "open", "true"));

      assertEquals(1, accept(GATE, WEST).sourceGuards().size());
    }
  }

  @Nested
  class Halves {
    private static final Position LOWER = new Position(5, -60, 6);
    private static final Position UPPER = new Position(5, -59, 6);
    private static final Position ABOVE = new Position(5, -58, 6);

    private void plant() {
      world.put(LOWER, tallGrass("lower"));
      world.put(UPPER, tallGrass("upper"));
    }

    @Test
    void coveringOneHalfOfAStandingPlantStops() {
      plant();
      var covering = open();
      covering.write(LOWER, BRICKS);

      var stop = refusal(covering::finish);

      assertEquals(
          stopAt(
              "The structure would leave half of minecraft:tall_grass. Cover both of its blocks or"
                  + " neither.",
              LOWER),
          stop);
    }

    @Test
    void halfWithoutItsPartnerCanBeCovered() {
      world.put(LOWER, tallGrass("lower"));

      assertEquals(1, accept(BRICKS, LOWER).sourceGuards().size());
    }

    @Test
    void structureRaisedOffAPlantLeavesAirAndGivesBothHalvesBackLater() {
      plant();
      apply(accept(BRICKS, LOWER, UPPER), BRICKS);

      var raised = accept(BRICKS, UPPER, ABOVE);
      world.put(LOWER, AIR);
      world.put(ABOVE, BRICKS);
      var again = accept(BRICKS, UPPER, ABOVE);
      var gone = accept(BRICKS, EAST);

      assertEquals(List.of(new Restoration(LOWER, BRICKS, AIR)), raised.restorations());
      assertEquals(List.of(), again.restorations());
      assertEquals(
          List.of(
              new Restoration(LOWER, AIR, tallGrass("lower")),
              new Restoration(UPPER, BRICKS, tallGrass("upper")),
              new Restoration(ABOVE, BRICKS, AIR)),
          gone.restorations());
    }

    /// Gives both halves of a covered plant back, with a built block over one of them.
    private Changes giveBackAroundABlockAt(Position covered) {
      plant();
      apply(accept(BRICKS, LOWER, UPPER), BRICKS);
      accept(BRICKS, EAST);
      world.put(covered, PLANKS);
      return accept(BRICKS, EAST);
    }

    @Test
    void halfBesideOneSetAsideBecomesAirUntilBothCanStand() {
      var around = giveBackAroundABlockAt(LOWER);
      apply(around, BRICKS);
      world.put(LOWER, BRICKS);

      var freed = accept(BRICKS, EAST);

      assertEquals(List.of(new Restoration(UPPER, BRICKS, AIR)), around.restorations());
      assertEquals(
          List.of(
              new Restoration(LOWER, BRICKS, tallGrass("lower")),
              new Restoration(UPPER, AIR, tallGrass("upper"))),
          freed.restorations());
    }

    @Test
    void lowerHalfBesideAnUpperOneSetAsideBecomesAir() {
      var around = giveBackAroundABlockAt(UPPER);

      assertEquals(List.of(new Restoration(LOWER, BRICKS, AIR)), around.restorations());
    }

    private static final Position BELOW = new Position(5, -61, 6);

    private static BlockState half(String block, String half) {
      return new BlockState(block, Map.of("half", half));
    }

    /// Covers both halves of a plant and then moves one block up or down, so that one half is left
    /// alone beside a brick. The plan has run. Returns the cell of that half.
    private Position moveOffOneHalf(String block, boolean up) {
      world.put(LOWER, half(block, "lower"));
      world.put(UPPER, half(block, "upper"));
      apply(accept(BRICKS, LOWER, UPPER), BRICKS);
      apply(accept(BRICKS, moved(up)), BRICKS);
      return up ? LOWER : UPPER;
    }

    private static Position[] moved(boolean up) {
      return up ? new Position[] {UPPER, ABOVE} : new Position[] {BELOW, LOWER};
    }

    /// The history of a solve for the structure where it now stands.
    private GroundHistory stayingMoved(boolean up) {
      var history = open();
      for (var cell : moved(up)) {
        history.write(cell, BRICKS);
      }
      return history;
    }

    /// Both halves of the plant as a solve that lets the whole structure go puts them back.
    private void assertPlantComesBack(String block) {
      var back = new HashMap<Position, BlockState>();
      for (var restoration : accept(BRICKS, EAST).restorations()) {
        back.put(restoration.cell(), restoration.original());
      }

      assertEquals(half(block, "lower"), back.get(LOWER));
      assertEquals(half(block, "upper"), back.get(UPPER));
    }

    @ParameterizedTest
    @CsvSource({
      "minecraft:tall_grass, true",
      "minecraft:tall_grass, false",
      "minecraft:peony, true",
      "minecraft:peony, false"
    })
    void groundOverALoneHalfIsLeftAlone(String block, boolean up) {
      var freed = moveOffOneHalf(block, up);
      world.put(freed, DIRT);

      for (int solve = 0; solve < 3; solve++) {
        var history = stayingMoved(up);
        assertEquals(List.of(), accept(history).restorations());
        assertTrue(claims(history).stream().noneMatch(claim -> claim.fromY() == freed.y()));
      }

      world.put(freed, AIR);
      assertPlantComesBack(block);
    }

    @Test
    void groundThatTheSiteListsCountsOverALoneHalf() {
      siteNatural.add("minecraft:moss_block");
      var freed = moveOffOneHalf("minecraft:tall_grass", true);
      world.put(freed, state("minecraft:moss_block"));

      assertEquals(List.of(), accept(stayingMoved(true)).restorations());
    }

    @ParameterizedTest
    @CsvSource({
      "minecraft:oak_planks, true",
      "minecraft:oak_planks, false",
      "minecraft:water, true",
      "minecraft:water, false"
    })
    void anythingElseOverALoneHalfStops(String block, boolean up) {
      var freed = moveOffOneHalf("minecraft:tall_grass", up);
      world.put(freed, state(block));
      var staying = stayingMoved(up);
      var going = open();

      for (var history : List.of(staying, going)) {
        var stop = refusal(history::finish);
        assertEquals(new Box(freed, freed), stop.box());
        assertTrue(
            stop.reason().startsWith("This block changed since the Saved solution was accepted."),
            stop.reason());
      }
    }

    /// The earthwork that filled the cell may be gone by the time the structure comes back, so the
    /// structure's own saved ground has to hold the plant.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void structureThatMovesBackOverAFilledHalfStillHasThePlant(boolean up) {
      var freed = moveOffOneHalf("minecraft:tall_grass", up);
      world.put(freed, DIRT);
      accept(stayingMoved(up));

      var back = accept(BRICKS, LOWER, UPPER);
      apply(back, BRICKS);

      assertTrue(back.sourceGuards().contains(new SourceGuard(freed, DIRT)), back::toString);
      assertPlantComesBack("minecraft:tall_grass");
    }

    /// The same where the solve that moves it back is the first to see the ground.
    @Test
    void structureThatMovesBackAtOnceOverAFilledHalfStillHasThePlant() {
      var freed = moveOffOneHalf("minecraft:tall_grass", true);
      world.put(freed, DIRT);

      apply(accept(BRICKS, LOWER, UPPER), BRICKS);

      assertPlantComesBack("minecraft:tall_grass");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void filledHalfStaysWhileTheRestOfTheStructureGoes(boolean up) {
      var freed = moveOffOneHalf("minecraft:tall_grass", up);
      var other = up ? UPPER : LOWER;
      world.put(freed, DIRT);

      var gone = accept(BRICKS, EAST);
      apply(gone, BRICKS);

      var written = gone.restorations().stream().map(Restoration::cell).toList();
      assertFalse(written.contains(freed), written::toString);
      assertTrue(
          gone.restorations().contains(new Restoration(other, BRICKS, AIR)), written::toString);

      world.put(freed, AIR);
      assertPlantComesBack("minecraft:tall_grass");
    }

    /// Soil and a plant that nothing holds up are owed together. No half is covered, so a built
    /// block leaves the record waiting, as at any owed cell.
    @Test
    void builtBlockOverAnOwedPlantThatNoStructureCoversStopsNothing() {
      world.put(BELOW, leafState("minecraft:oak_leaves"));
      world.put(LOWER, tallGrass("lower"));
      world.put(UPPER, tallGrass("upper"));
      apply(accept(BRICKS, BELOW, LOWER, UPPER), BRICKS);
      apply(accept(BRICKS, EAST), BRICKS);
      world.put(LOWER, PLANKS);

      assertEquals(List.of(), accept(BRICKS, EAST).restorations());
    }

    /// The solve that owed the cell saw the structure's block there, before the plan ran. Once
    /// ground has filled it, that block is no sign of a plan still to run.
    @Test
    void builtBlockAtACellThatGroundFilledStops() {
      plant();
      apply(accept(BRICKS, LOWER, UPPER), BRICKS);
      accept(BRICKS, moved(true));
      world.put(LOWER, DIRT);
      world.put(ABOVE, BRICKS);
      accept(stayingMoved(true));
      world.put(LOWER, BRICKS);
      var staying = stayingMoved(true);

      var stop = refusal(staying::finish);

      assertEquals(new Box(LOWER, LOWER), stop.box());
    }

    /// The structure lets the other half go while ground fills this one, so no half is covered.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void builtBlockOverAFilledHalfStopsNothingOnceTheOtherIsLetGo(boolean up) {
      var freed = moveOffOneHalf("minecraft:tall_grass", up);
      world.put(freed, DIRT);
      accept(BRICKS, EAST);
      world.put(freed, PLANKS);

      var gone = accept(BRICKS, EAST);

      assertTrue(gone.restorations().stream().noneMatch(cell -> cell.cell().equals(freed)));
    }

    /// The plant half is owed, so it does not come back once the ground it stood on is gone.
    @Test
    void owedHalfStaysAwayWhereTheGroundUnderThePlantIsGone() {
      var freed = moveOffOneHalf("minecraft:tall_grass", true);
      world.put(BELOW, AIR);

      var gone = accept(BRICKS, EAST);

      assertTrue(
          gone.restorations().stream()
              .noneMatch(cell -> cell.cell().equals(freed) && !cell.original().equals(AIR)),
          () -> gone.restorations().toString());
      assertTrue(
          gone.restorations().contains(new Restoration(UPPER, BRICKS, AIR)),
          () -> gone.restorations().toString());
    }

    /// A door has two halves and is no plant: its lone half stays a write of air, given back.
    @Test
    void loneDoorHalfIsGivenBackAndStopsAtGround() {
      var upperDoor = with(DOOR, "half", "upper");
      world.put(LOWER, DOOR);
      world.put(UPPER, upperDoor);
      var covering = open(DOOR.block());
      covering.write(LOWER, BRICKS);
      covering.write(UPPER, BRICKS);
      apply(accept(covering), BRICKS);
      var raised = open(DOOR.block());
      raised.write(UPPER, BRICKS);
      raised.write(ABOVE, BRICKS);
      apply(accept(raised), BRICKS);

      var staying = open(DOOR.block());
      staying.write(UPPER, BRICKS);
      staying.write(ABOVE, BRICKS);
      staying.finish();
      assertTrue(
          claims(staying).contains(claim(LOWER, DOOR, Formation.Holding.GIVING_BACK)),
          () -> claims(staying).toString());

      world.put(LOWER, DIRT);
      var filled = open(DOOR.block());
      var stop = refusal(filled::finish);
      assertEquals(new Box(LOWER, LOWER), stop.box());
    }

    @Test
    void doorNeedsBothOfItsBlocks() {
      var alone = open();
      alone.write(LOWER, DOOR);
      var twice = open();
      twice.write(LOWER, DOOR);
      twice.write(UPPER, DOOR);
      var whole = open();
      whole.write(LOWER, DOOR);
      whole.write(UPPER, with(DOOR, "half", "upper"));

      String reason =
          "The structure would place half of minecraft:oak_door here. Place both of its blocks.";
      assertEquals(stopAt(reason, LOWER), refusal(alone::finish));
      assertEquals(new Box(LOWER, LOWER), refusal(twice::finish).box());
      assertEquals(2, whole.finish().sourceGuards().size());
    }
  }

  @Nested
  class Refusals {
    @Test
    void builtBlockStopsAtItsCellAndTheSolvedMember() {
      world.put(EAST, PLANKS);
      var history = open();

      var stop = refusal(() -> history.write(EAST, BRICKS));

      assertEquals(
          stopAt(
              "The planned change cannot replace minecraft:oak_planks with"
                  + " minecraft:stone_bricks.",
              EAST),
          stop);
    }

    @Test
    void refusedWriteRecordsNothing() {
      world.put(EAST, PLANKS);
      var history = open();
      refusal(() -> history.write(EAST, BRICKS));

      var changes = history.finish();

      assertEquals(List.of(), changes.sourceGuards());
    }

    @Test
    void ownCellThatSomethingElseChangedStops() {
      apply(accept(BRICKS, WEST), BRICKS);
      world.put(WEST, PLANKS);
      var history = open();

      var stop = refusal(() -> history.write(WEST, BRICKS));

      assertTrue(
          stop.reason().startsWith("This block changed since the Saved solution was accepted."),
          stop.reason());
      assertEquals(Optional.of(SUBJECT), stop.subject());
    }

    @Test
    void vacatedCellThatSomethingElseChangedStopsTheFinish() {
      apply(accept(BRICKS, WEST), BRICKS);
      world.put(WEST, PLANKS);
      var history = open();

      var stop = refusal(history::finish);

      assertEquals(new Box(WEST, WEST), stop.box());
      assertEquals(Optional.of(SUBJECT), stop.subject());
    }

    @Test
    void protectedCellStops() {
      protections.add(new Box(EAST, EAST));
      var history = open();

      var stop = refusal(() -> history.write(EAST, BRICKS));

      assertEquals(stopAt("Site protection prevents the change here.", EAST), stop);
    }

    @Test
    void cellOutsideTheSiteStops() {
      var outside = new Position(16, -61, 6);
      var history = open();

      var stop = refusal(() -> history.verifyPermission(outside));

      assertEquals(stopAt("The change at X 16, Y -61, Z 6 is outside Site bounds.", outside), stop);
    }

    @Test
    void blockThatHoldsDataStopsEvenWhenItIsNatural() {
      data.add(EAST);
      var history = open();

      var stop = refusal(() -> history.verifyPredecessor(EAST));

      assertEquals(Optional.of(SUBJECT), stop.subject());
      assertEquals(new Box(EAST, EAST), stop.box());
    }

    @Test
    void storeWithoutItsSolvedFileStopsAtTheMember() {
      accept(BRICKS, WEST);
      acceptedSolved = null;

      var stop = refusal(GroundHistoryExportTest.this::open);

      assertEquals(Optional.of(SUBJECT), stop.subject());
    }

    @Test
    void storeFromAnotherSolutionStops() {
      accept(BRICKS, WEST);
      acceptedSolved = ByteBuffer.wrap(new byte[] {1});

      var stop = refusal(GroundHistoryExportTest.this::open);

      assertTrue(stop.reason().endsWith("does not match solved file"), stop.reason());
    }
  }

  /// The solved payload, the store or both cannot be read.
  @Nested
  class UnreadableFiles {
    private static final String RESTORE_PAIR =
        "Restore the Saved solution and Saved ground accepted for the last applied plan. Before"
            + " restoring older ones, roll back the plans applied since.";

    private static final ByteBuffer UNREADABLE = ByteBuffer.wrap("not a payload".getBytes());

    private GroundHistory openWithoutDigestCheck() {
      return GroundHistory.openWithoutDigestCheck(problem(), SOLVED, storeName(), List.of());
    }

    /// Changes one byte of the store's last column, which leaves its checksum wrong.
    private void damageStore() {
      var bytes = new byte[acceptedStore.remaining()];
      acceptedStore.duplicate().get(bytes);
      bytes[bytes.length - 5] ^= 1;
      acceptedStore = ByteBuffer.wrap(bytes);
    }

    /// Writes a version that no reader knows yet, with the checksum that such a writer would add.
    private void storeFromALaterVersion() {
      var bytes = new byte[acceptedStore.remaining()];
      acceptedStore.duplicate().get(bytes);
      bytes[4] = 7;
      var crc = new CRC32();
      crc.update(bytes, 0, bytes.length - Integer.BYTES);
      ByteBuffer.wrap(bytes).putInt(bytes.length - Integer.BYTES, (int) crc.getValue());
      acceptedStore = ByteBuffer.wrap(bytes);
    }

    @Test
    void openStillComparesThePayload() {
      accept(BRICKS, WEST);
      acceptedSolved = UNREADABLE;

      var stop = refusal(GroundHistoryExportTest.this::open);

      assertTrue(
          stop.reason()
              .startsWith(
                  RESTORE_PAIR + " Saved ground could not be loaded with the Saved solution."),
          stop.reason());
    }

    @Test
    void historyWithoutTheDigestGivesBackWhatTheStoreRecords() {
      world.put(WEST, GRASS);
      apply(accept(BRICKS, WEST, MIDDLE), BRICKS);
      acceptedSolved = UNREADABLE;

      var history = openWithoutDigestCheck();
      history.write(MIDDLE, BRICKS);
      history.write(EAST, BRICKS);
      var changes = accept(history);

      assertEquals(List.of(new Restoration(WEST, BRICKS, GRASS)), changes.restorations());
      assertEquals(
          List.of(new SourceGuard(MIDDLE, BRICKS), new SourceGuard(EAST, DIRT)),
          changes.sourceGuards());
    }

    @Test
    void cellThatDoesNotFitTheStoreStops() {
      apply(accept(BRICKS, WEST), BRICKS);
      acceptedSolved = UNREADABLE;
      world.put(WEST, PLANKS);
      var history = openWithoutDigestCheck();

      var stop = refusal(history::finish);

      assertEquals(new Box(WEST, WEST), stop.box());
      assertTrue(
          stop.reason().startsWith("This block changed since the Saved solution was accepted."),
          stop.reason());
    }

    @Test
    void payloadWithoutItsStoreStops() {
      accept(BRICKS, WEST);
      acceptedSolved = UNREADABLE;
      acceptedStore = null;

      var stop = refusal(this::openWithoutDigestCheck);

      assertTrue(
          stop.reason().startsWith(RESTORE_PAIR + " The Saved ground is missing."), stop.reason());
    }

    @Test
    void damagedStoreStopsEitherWayOfOpening() {
      accept(BRICKS, WEST);
      damageStore();

      var compared = refusal(GroundHistoryExportTest.this::open);
      var unchecked = refusal(this::openWithoutDigestCheck);

      assertEquals(compared, unchecked);
      assertEquals(
          stopReason(
              RESTORE_PAIR
                  + " If there is no pair to restore, delete both and solve again. The blocks there"
                  + " now then count as original ground, so a later removal does not bring back what"
                  + " was first replaced. The Saved ground is damaged.",
              "checksum"),
          compared.reason());
    }

    @Test
    void storeFromALaterVersionStopsEitherWayOfOpening() {
      accept(BRICKS, WEST);
      storeFromALaterVersion();

      var compared = refusal(GroundHistoryExportTest.this::open);
      var unchecked = refusal(this::openWithoutDigestCheck);

      assertEquals(compared, unchecked);
      assertEquals(
          stopReason(
              "Update Earthworks, or restore an older Saved solution and Saved ground after rolling"
                  + " back the plans applied since they were accepted. A later version of Earthworks"
                  + " wrote the Saved ground.",
              "version 7"),
          compared.reason());
    }

    private static String stopReason(String advice, String detail) {
      return advice + " Details: intact-ground store: " + detail;
    }
  }

  @Nested
  class Permissions {
    @Test
    void cutTakesAirAndNaturalGroundAndFillAlsoTakesVegetation() {
      var history = open();

      assertTrue(history.cutAllows("minecraft:air"));
      assertTrue(history.cutAllows("minecraft:dirt"));
      assertFalse(history.cutAllows("minecraft:poppy"));
      assertTrue(history.fillAllows("minecraft:poppy"));
      assertFalse(history.fillAllows("minecraft:oak_planks"));
    }

    @Test
    void namedAndSiteBlocksCanBeReplaced() {
      siteNatural.add("minecraft:moss_block");
      world.put(WEST, state("minecraft:moss_block"));
      world.put(EAST, PLANKS);
      var history = open("minecraft:oak_planks");

      history.write(WEST, BRICKS);
      history.write(EAST, AIR);

      assertEquals(2, history.finish().sourceGuards().size());
    }

    @Test
    void cellAlreadyAtItsTargetIsAcceptedButNeverChangedLater() {
      world.put(WEST, PLANKS);
      accept(PLANKS, WEST);
      var history = open();

      var stop = refusal(() -> history.write(WEST, BRICKS));

      assertEquals(new Box(WEST, WEST), stop.box());
    }

    @Test
    void requireGuardNamesTheCapturedBlockWithoutClaimingTheCell() {
      var history = open();

      var guard = history.requireGuard(WEST, BRICKS);

      assertEquals(new SourceGuard(WEST, DIRT), guard);
      assertEquals(List.of(), history.finish().sourceGuards());
    }
  }

  @Nested
  class Order {
    @Test
    void historyCannotBeEncodedBeforeItIsFinished() {
      var history = open();

      assertThrows(IllegalStateException.class, () -> history.encode(ByteBuffer.allocate(0)));
    }

    @Test
    void finishedHistoryTakesNoMoreWrites() {
      var history = open();
      history.finish();

      assertThrows(IllegalStateException.class, () -> history.write(WEST, BRICKS));
    }
  }
}
