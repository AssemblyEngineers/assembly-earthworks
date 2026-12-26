package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Trunks and branches that touch only over an edge or a corner, as Minecraft 1.20.1 grows them.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone. Each tree has its
/// foot at X 5, Y 6, Z 5. The shapes are cut down to the steps that matter, each as the placer
/// named on it can lay them.
final class SlantingTrunkTest {
  private static final Position FOOT = new Position(5, 6, 5);

  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void widenTheSite() {
    world.setSiteBounds(new Box(at(0, 0, 0), at(15, 30, 15)));
  }

  private static Position at(int x, int y, int z) {
    return new Position(x, y, z);
  }

  /// The blocks of one tree, or of what stands beside it.
  private static final class Shape {
    private final Map<Position, String> blocks = new LinkedHashMap<>();
    private final String kind;
    boolean isPlacedByHand;

    Shape(String kind) {
      this.kind = kind;
    }

    @Override
    public String toString() {
      return kind + " of " + logCells().size() + " logs";
    }

    Shape logs(int... cells) {
      for (int i = 0; i < cells.length; i += 3) {
        blocks.put(at(cells[i], cells[i + 1], cells[i + 2]), "minecraft:" + kind + "_log");
      }
      return this;
    }

    /// Logs in one column, from `fromY` to `toY`.
    Shape column(int x, int z, int fromY, int toY) {
      for (int y = fromY; y <= toY; y++) {
        logs(x, y, z);
      }
      return this;
    }

    /// Leaves on the free faces of a cell.
    Shape tuft(int x, int y, int z) {
      int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
      for (int[] face : faces) {
        blocks.putIfAbsent(
            at(x + face[0], y + face[1], z + face[2]), "minecraft:" + kind + "_leaves");
      }
      return this;
    }

    /// One leaf, for a shape that may put none beside another tree.
    Shape leaf(int x, int y, int z) {
      blocks.put(at(x, y, z), "minecraft:" + kind + "_leaves");
      return this;
    }

    Set<Position> cells() {
      return blocks.keySet();
    }

    Set<Position> logCells() {
      var logs = new HashSet<Position>();
      blocks.forEach((cell, block) -> {
        if (block.endsWith("_log")) {
          logs.add(cell);
        }
      });
      return logs;
    }
  }

  /// `ForkingTrunkPlacer`: a trunk that leans one way near its top, one step up and one across at a
  /// time, and a second branch that leaves it another way.
  private static Shape acacia() {
    return new Shape("acacia")
        .column(5, 5, 6, 8)
        .logs(6, 9, 5, 7, 10, 5, 7, 11, 5)
        .logs(4, 7, 5, 3, 8, 5, 2, 9, 5)
        .tuft(7, 11, 5)
        .tuft(2, 9, 5);
  }

  /// `DarkOakTrunkPlacer`: a trunk of two by two that leans two columns, and short columns under
  /// the crown at the places around the trunk's foot. The column at X 4, Z 4 touches the trunk at a
  /// corner alone.
  private static Shape darkOak() {
    var shape = new Shape("dark_oak");
    for (int z = 5; z <= 6; z++) {
      shape.column(5, z, 6, 8).logs(6, 9, z, 7, 9, z, 7, 10, z, 8, 10, z, 7, 11, z, 8, 11, z);
      shape.column(6, z, 6, 8);
    }
    shape.column(4, 4, 9, 10).column(4, 7, 9, 10);
    return shape.tuft(4, 10, 4).tuft(4, 10, 7).tuft(7, 11, 5).tuft(8, 11, 6);
  }

  /// `FancyTrunkPlacer`: a branch laid as a straight line from the trunk, which steps over edges
  /// and corners.
  private static Shape fancyOak() {
    return new Shape("oak")
        .column(5, 5, 6, 12)
        .logs(6, 9, 6, 7, 9, 7, 8, 10, 8)
        .tuft(8, 10, 8)
        .tuft(5, 12, 5);
  }

  /// `CherryTrunkPlacer`: branches that go out and up one face at a time.
  private static Shape cherry() {
    return new Shape("cherry")
        .column(5, 5, 6, 10)
        .logs(6, 8, 5, 7, 8, 5, 7, 9, 5, 8, 9, 5, 8, 10, 5)
        .tuft(8, 10, 5)
        .tuft(5, 10, 5);
  }

  /// `MegaJungleTrunkPlacer`: a trunk of two by two with branches that climb at an angle.
  private static Shape megaJungle() {
    var shape = new Shape("jungle");
    for (int z = 5; z <= 6; z++) {
      shape.column(5, z, 6, 14).column(6, z, 6, 14);
    }
    return shape.logs(7, 11, 7, 8, 11, 8, 9, 12, 9).tuft(9, 12, 9).tuft(5, 14, 5);
  }

  /// `UpwardsBranchingTrunkPlacer`, which mangroves use.
  private static Shape mangrove() {
    return new Shape("mangrove")
        .column(5, 5, 6, 11)
        .logs(6, 10, 5, 7, 11, 5)
        .tuft(7, 11, 5)
        .tuft(5, 11, 5);
  }

  /// `BendingTrunkPlacer`, which the oak trunk of an azalea tree uses.
  private static Shape azalea() {
    var shape = new Shape("oak").column(5, 5, 6, 8).logs(6, 9, 5, 7, 9, 5).tuft(7, 9, 5);
    shape.blocks.replaceAll((_, block) -> block.replace("oak_leaves", "azalea_leaves"));
    shape.blocks.put(at(7, 10, 5), "minecraft:flowering_azalea_leaves");
    return shape;
  }

  private static Stream<Shape> shapes() {
    return Stream.of(acacia(), darkOak(), fancyOak(), cherry(), megaJungle(), mangrove(), azalea());
  }

  /// Leaves as a player places them, which never decay.
  private static BlockState placed(String leaves) {
    return new BlockState(leaves, Map.of("persistent", "true"));
  }

  private void place(Shape shape) {
    shape.blocks.forEach(world::captureBlock);
  }

  private Set<Position> cleared(Position... room) {
    var cells = new HashSet<Position>();
    VegetationClearing.plan(world.problem(), List.of(room))
        .forEach(clear -> cells.add(clear.cell()));
    return cells;
  }

  /// An earthwork that needs one block of clear space over the ground of these columns.
  private void clearAbove(int clearance, Position... feet) throws Exception {
    var formation = Formation.builder();
    for (Position foot : feet) {
      formation.column(
          Math.toIntExact(foot.x()), Math.toIntExact(foot.z()), CapturedWorld.GRASS_TOP, clearance);
    }
    world.fitFormations(world.registerFormation("pier", formation));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static String stopReason(Outcome outcome) {
    return assertInstanceOf(Stopped.class, outcome).stops().getFirst().reason();
  }

  @Nested
  class WholeTrees {
    @ParameterizedTest
    @MethodSource("earthworks.authoring.SlantingTrunkTest#shapes")
    void clearingTheFootTakesTheWholeTree(Shape tree) {
      place(tree);

      assertEquals(tree.cells(), cleared(FOOT));
    }

    @ParameterizedTest
    @MethodSource("earthworks.authoring.SlantingTrunkTest#shapes")
    void earthworkTakesTheWholeTree(Shape tree) throws Exception {
      place(tree);
      clearAbove(1, FOOT);

      var changed = world.apply(solved(world.solve()));

      assertEquals(tree.cells(), changed.keySet());
      assertEquals(Set.of(Ground.AIR), new HashSet<>(changed.values()));
    }

    @Test
    void clearingALimbTakesTheTrunkToo() {
      var tree = acacia();
      place(tree);

      assertEquals(tree.cells(), cleared(at(2, 9, 5)));
    }

    /// A mangrove stands on its roots, which are no vegetation.
    @Test
    void mangroveOnItsRootsIsTakenWhole() {
      var tree = mangrove();
      place(tree);
      world.captureBlock(at(5, 5, 5), "minecraft:mangrove_roots");
      world.captureBlock(at(6, 9, 5), "minecraft:mangrove_roots");

      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// The game can start a mangrove's trunk over air, with the roots around it.
    @Test
    void mangroveThatItsRootsHoldFromTheSideIsTakenWhole() {
      var tree = new Shape("mangrove").column(5, 5, 8, 11).logs(6, 10, 5, 7, 11, 5).tuft(7, 11, 5);
      place(tree);
      world.captureBlock(at(4, 7, 5), "minecraft:mangrove_roots");
      world.captureBlock(at(4, 6, 5), "minecraft:mangrove_roots");

      assertEquals(tree.cells(), cleared(at(5, 8, 5)));
    }

    /// Roots under another kind of tree hold nothing, so its limbs beside them stay limbs.
    @Test
    void rootsHoldMangrovesAlone() {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 8, 6), "minecraft:mangrove_roots");

      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// Cocoa pods and bee nests grow on trees, so they do not mark a limb as built.
    @ParameterizedTest
    @ValueSource(strings = {"minecraft:cocoa", "minecraft:red_mushroom_block"})
    void whatGrowsBesideATreeDoesNotKeepALimb(String grown) {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 9, 6), grown);

      assertEquals(tree.cells(), cleared(FOOT));
    }

    @Test
    void naturalGroundBesideALimbDoesNotKeepIt() {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 9, 6), "minecraft:stone");

      assertEquals(tree.cells(), cleared(FOOT));
    }
  }

  @Test
  void earthworkTakesALimbBesideNaturalGround() throws Exception {
    var tree = acacia();
    place(tree);
    world.captureBlock(at(6, 9, 6), "minecraft:stone");
    clearAbove(1, FOOT);

    var changed = world.apply(solved(world.solve()));

    assertTrue(changed.keySet().containsAll(tree.logCells()), changed::toString);
  }

  @Nested
  class Neighbors {
    private Shape straight(String kind, int x, int z, int top) {
      return new Shape(kind).column(x, z, 6, top).tuft(x, top, z);
    }

    @ParameterizedTest
    @ValueSource(strings = {"oak", "acacia", "dark_oak", "jungle", "mangrove"})
    void treesThatStandCornerToCornerStayTwo(String kind) {
      var first = straight(kind, 5, 5, 9);
      var second = straight(kind, 6, 6, 10);
      place(second);
      place(first);

      var cells = cleared(FOOT);

      assertTrue(cells.containsAll(first.logCells()));
      second.logCells().forEach(log -> assertTrue(!cells.contains(log), log::toString));
    }

    @Test
    void treeOnAStepOfGroundStaysItsOwn() {
      var first = straight("oak", 5, 5, 9);
      var higher = new Shape("oak").column(6, 6, 7, 11).tuft(6, 11, 6);
      place(higher);
      place(first);
      world.captureBlock(at(6, 6, 6), "minecraft:dirt");

      var cells = cleared(FOOT);

      higher.logCells().forEach(log -> assertTrue(!cells.contains(log), log::toString));
    }

    /// A step up from one trunk and level with another: nothing tells which of the two grew it.
    @Test
    void limbThatTwoTrunksReachByDifferentStepsIsTakenByNeither() {
      var leaning = new Shape("acacia").column(5, 5, 6, 8);
      var limb = new Shape("acacia").logs(6, 9, 5).tuft(6, 9, 5);
      var beside = new Shape("acacia").column(7, 6, 9, 11);
      place(limb);
      place(leaning);
      place(beside);
      world.captureBlock(at(7, 8, 6), "minecraft:dirt");

      var ofTheOther = cleared(at(7, 9, 6));
      var ofTheLeaning = cleared(FOOT);

      assertTrue(!ofTheOther.contains(at(6, 9, 5)), ofTheOther::toString);
      assertTrue(!ofTheLeaning.contains(at(6, 9, 5)), ofTheLeaning::toString);
    }

    @Test
    void limbThatTwoTrunksReachIsTakenByNeither() {
      var first = new Shape("acacia").column(4, 5, 6, 8);
      var second = new Shape("acacia").column(6, 5, 6, 8);
      var between = new Shape("acacia").logs(5, 9, 5).tuft(5, 9, 5);
      place(first);
      place(second);
      place(between);

      assertEquals(first.cells(), cleared(at(4, 6, 5)));
      assertEquals(second.cells(), cleared(at(6, 6, 5)));
    }

    /// The limb's own leaves are two limbs further along, and the other trunk reaches the last one.
    @Test
    void limbPastOneThatTwoTrunksReachIsTakenByNeither() {
      var first = new Shape("acacia").column(5, 5, 6, 8);
      var second = new Shape("acacia").column(9, 5, 6, 9);
      var limbs = new Shape("acacia").logs(6, 9, 5, 8, 10, 5).column(7, 5, 10, 10).tuft(8, 10, 5);
      place(first);
      place(second);
      place(limbs);

      assertTrue(limbs.logCells().stream().noneMatch(cleared(FOOT)::contains));
      assertTrue(limbs.logCells().stream().noneMatch(cleared(at(9, 6, 5))::contains));
    }

    /// The second trunk reaches the limb only through another of its own, after the first trunk has
    /// already gone past it.
    @Test
    void limbPastATieThatComesTheLongWayRoundIsTakenByNeither() {
      var first = new Shape("acacia").column(5, 5, 6, 8);
      var second = new Shape("acacia").column(8, 5, 6, 7);
      var between = new Shape("acacia").logs(7, 8, 5);
      var limbs = new Shape("acacia").logs(6, 9, 5, 6, 10, 6).tuft(6, 10, 6);
      place(limbs);
      place(first);
      place(second);
      place(between);

      var cells = cleared(FOOT);

      assertTrue(cells.containsAll(first.cells()));
      assertTrue(limbs.logCells().stream().noneMatch(cells::contains), cells::toString);
    }

    /// The game grows no limb downward from where it starts.
    @Test
    void limbThatOnlyAStepDownReachesStays() {
      var trunk = new Shape("oak").column(5, 5, 6, 9).logs(6, 9, 5, 7, 9, 5);
      var below = new Shape("oak").logs(8, 8, 5).tuft(8, 8, 5);
      place(below);
      place(trunk);

      var cells = cleared(FOOT);

      assertTrue(cells.containsAll(trunk.logCells()));
      assertTrue(!cells.contains(at(8, 8, 5)), cells::toString);
    }
  }

  /// Built logs that touch a tree over an edge or a corner are no part of it.
  @Nested
  class BuiltLogs {
    private final Shape tree = new Shape("oak").column(5, 5, 6, 10).tuft(5, 10, 5);

    /// A beam in the air, level with the trunk's Y 7 and corner to corner with it.
    private final Shape beam = new Shape("oak").logs(6, 8, 6, 6, 8, 7, 6, 8, 8);

    private void placeTreeAndBeam() {
      place(tree);
      place(beam);
    }

    private void assertBeamStays() {
      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// The control for the cases below: with a grown leaf of its kind and nothing built beside it,
    /// the same beam reads as a limb.
    @Test
    void beamWithAGrownLeafReadsAsALimb() {
      placeTreeAndBeam();
      world.captureBlock(at(6, 9, 6), "minecraft:oak_leaves");

      var expected = new HashSet<>(tree.cells());
      expected.addAll(beam.cells());
      expected.add(at(6, 9, 6));
      assertEquals(expected, cleared(FOOT));
    }

    @Test
    void beamWithNoLeavesStays() {
      placeTreeAndBeam();

      assertBeamStays();
    }

    @Test
    void beamBesideALeafThatAPlayerPlacedStays() {
      placeTreeAndBeam();
      world.captureState(at(6, 9, 6), placed("minecraft:oak_leaves"));

      assertBeamStays();
    }

    @Test
    void beamBesideTheLeavesOfAnotherKindStays() {
      placeTreeAndBeam();
      world.captureBlock(at(7, 8, 7), "minecraft:birch_leaves");

      assertBeamStays();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"minecraft:oak_planks", "minecraft:stripped_oak_wood", "minecraft:glass_pane"})
    void beamThatTouchesABuiltBlockStays(String built) {
      placeTreeAndBeam();
      world.captureBlock(at(6, 9, 6), "minecraft:oak_leaves");
      world.captureBlock(at(6, 8, 9), built);

      var cells = cleared(FOOT);

      assertTrue(beam.cells().stream().noneMatch(cells::contains));
    }

    @Test
    void earthworkLeavesTheBeamBesideAPlacedLeaf() throws Exception {
      placeTreeAndBeam();
      world.captureState(at(6, 9, 6), placed("minecraft:oak_leaves"));
      clearAbove(1, FOOT);

      var changed = world.apply(solved(world.solve()));

      assertTrue(beam.cells().stream().noneMatch(changed::containsKey));
      assertTrue(changed.keySet().containsAll(tree.logCells()));
    }

    /// A house frame on a plank floor, under the crown of a tree that stands corner to corner with
    /// one of its posts, and a fence of logs on the ground.
    @Test
    void houseFrameAndFenceStandByThemselves() {
      var frame =
          new Shape("oak")
              .column(6, 6, 7, 9)
              .column(9, 6, 7, 9)
              .logs(7, 9, 6, 8, 9, 6)
              .logs(4, 6, 4, 3, 6, 3, 2, 6, 2);
      place(tree);
      place(frame);
      for (int x = 6; x <= 9; x++) {
        world.captureBlock(at(x, 6, 6), "minecraft:oak_planks");
      }
      world.captureBlock(at(7, 10, 6), "minecraft:oak_leaves");

      var cells = cleared(FOOT);

      assertTrue(cells.containsAll(tree.logCells()));
      assertTrue(frame.cells().stream().noneMatch(cells::contains));
    }

    /// A roof of logs laid as stairs from two posts. Its steps touch over edges alone, and no leaf
    /// is near, so a post is all that goes with a post.
    @Test
    void stepsOfARoofDoNotDrawEachOtherIn() {
      var post = new Shape("dark_oak").column(2, 2, 6, 8);
      var roof = new Shape("dark_oak").logs(3, 9, 2, 4, 10, 2, 5, 11, 2);
      place(post);
      place(roof);

      assertEquals(post.cells(), cleared(at(2, 6, 2)));
    }

    /// A structure's own post holds up the log above it, though clearing reads the post as air.
    @Test
    void logThatRestsOnTheCallersOwnBlockStands() {
      var limb = new Shape("oak").logs(6, 9, 6).tuft(6, 9, 6);
      place(tree);
      place(limb);
      var post = at(6, 8, 6);
      world.captureBlock(post, "minecraft:spruce_log");

      var clears =
          VegetationClearing.plan(world.problem(), List.of(FOOT), post::equals).stream()
              .map(VegetationClearing.Clear::cell)
              .toList();

      assertTrue(!clears.contains(at(6, 9, 6)), clears::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"birch", "spruce", "cherry"})
    void kindsThatDoNotGrowOnASlantFollowFacesAlone(String kind) {
      var trunk = new Shape(kind).column(5, 5, 6, 8).tuft(5, 8, 5);
      var diagonal = new Shape(kind).logs(6, 9, 6).tuft(6, 9, 6);
      place(trunk);
      place(diagonal);

      assertTrue(!cleared(FOOT).contains(at(6, 9, 6)));
    }
  }

  @Nested
  class PastTheCapture {
    private void assertBeyond(String reason) {
      assertTrue(reason.contains("part of it lies beyond"), reason);
    }

    @Test
    void limbPastTheSiteBoundsStopsTheClearing() {
      place(acacia());
      world.setSiteBounds(new Box(at(0, 0, 0), at(6, 30, 15)));

      var refused = assertThrows(Refusal.class, () -> cleared(FOOT));

      assertBeyond(refused.getMessage());
    }

    @Test
    void limbOutsideTheAreasStopsTheEarthwork() throws Exception {
      place(acacia());
      world.limitAreaTo(new Box(at(0, 0, 0), at(6, 30, 10)));
      clearAbove(1, FOOT);

      assertBeyond(stopReason(world.solve()));
    }

    /// A branch over an edge from the trunk that is part of a tree which stands outside the Areas:
    /// only following it there shows that it stands.
    @Test
    void branchOfATreeThatStandsOutsideTheAreasStaysWithIt() throws Exception {
      var trunk = new Shape("acacia").column(5, 5, 6, 8);
      var other =
          new Shape("acacia").column(8, 5, 6, 8).logs(8, 9, 5, 7, 9, 5, 6, 9, 5).leaf(6, 10, 5);
      place(other);
      place(trunk);
      world.limitAreaTo(new Box(at(0, 0, 0), at(6, 30, 10)));
      clearAbove(1, FOOT);

      var changed = world.apply(solved(world.solve()));

      assertEquals(trunk.logCells(), logsAmong(changed.keySet(), trunk, other));
    }

    /// A second trunk outside the Areas leads to the limb through a piece that is outside them too.
    @Test
    void limbThatAnUncapturedTrunkAlsoLeadsToStays() throws Exception {
      var trunk = new Shape("acacia").column(5, 5, 6, 9);
      var other = new Shape("acacia").column(8, 5, 6, 8).logs(7, 9, 5);
      var limb = new Shape("acacia").logs(6, 10, 5).leaf(6, 11, 5);
      place(limb);
      place(trunk);
      place(other);
      world.limitAreaTo(new Box(at(0, 0, 0), at(6, 30, 10)));
      clearAbove(1, FOOT);

      var changed = world.apply(solved(world.solve()));

      assertEquals(trunk.logCells(), logsAmong(changed.keySet(), trunk, limb));
    }

    private Set<Position> logsAmong(Set<Position> cells, Shape... shapes) {
      var logs = new HashSet<Position>();
      for (Shape shape : shapes) {
        logs.addAll(shape.logCells());
      }
      logs.retainAll(cells);
      return logs;
    }

    @Test
    void limbOfATrunkOutsideTheAreasStopsTheEarthwork() throws Exception {
      place(acacia());
      world.limitAreaTo(new Box(at(6, 0, 0), at(15, 30, 10)));
      clearAbove(6, at(7, 6, 5));

      assertBeyond(stopReason(world.solve()));
    }
  }

  /// A saved solution from before limbs were followed took the foot of an acacia alone.
  @Test
  void solvingAgainAfterTheFootWasFelledTakesTheRest() throws Exception {
    var foot = new Shape("acacia").column(5, 5, 6, 8).logs(4, 7, 5);
    var whole = acacia();
    place(foot);
    clearAbove(1, FOOT);
    world.acceptProposal(solved(world.solve()));
    assertEquals(foot.cells(), world.build().keySet());

    var rest = new HashSet<>(whole.cells());
    rest.removeAll(foot.cells());
    rest.forEach(cell -> world.captureBlock(cell, whole.blocks.get(cell)));
    var changed = world.apply(solved(world.solve()));

    assertEquals(rest, changed.keySet());
  }

  /// A donor acacia clear of the pad, on the one grass column of its sample box. It is wider than
  /// the pad's slopes reach, so the rest of the box is stone.
  private void replantFromAcacia(Shape donor) {
    for (var entry : donor.blocks.entrySet()) {
      var cell = entry.getKey();
      var there = at((int) cell.x() + 7, (int) cell.y(), (int) cell.z() + 7);
      if (entry.getValue().endsWith("_leaves") && donor.isPlacedByHand) {
        world.captureState(there, placed(entry.getValue()));
      } else {
        world.captureBlock(there, entry.getValue());
      }
    }
    for (int x = 8; x <= 15; x++) {
      for (int z = 9; z <= 15; z++) {
        if (x != 12 || z != 12) {
          world.captureBlock(at(x, CapturedWorld.GRASS_TOP, z), "minecraft:stone");
        }
      }
    }
    world.raisedPadAt(5, 8);
    world.replantFrom(new Box(at(8, 0, 9), at(15, 20, 15)), 1);
  }

  private long plantedLogs() throws Exception {
    var changed = world.apply(solved(world.solve()));
    return changed.values().stream().filter("minecraft:acacia_log"::equals).count();
  }

  /// A donor tree is planted with all its steps, or not at all.
  @Test
  void replantingCopiesAWholeAcacia() throws Exception {
    var donor = acacia();
    replantFromAcacia(donor);

    long logs = plantedLogs();

    assertTrue(logs > 0, "nothing was planted");
    assertEquals(0, logs % donor.logCells().size(), () -> "planted logs: " + logs);
  }

  /// With leaves that a player placed, the donor's limbs are not read as grown, and the copy is of
  /// the trunk that its foot reaches by faces.
  @Test
  void replantingReadsNoLimbFromPlacedLeaves() throws Exception {
    var donor = acacia();
    donor.isPlacedByHand = true;
    replantFromAcacia(donor);

    long logs = plantedLogs();

    assertTrue(logs > 0, "nothing was planted");
    assertEquals(0, logs % 4, () -> "planted logs: " + logs);
  }
}
