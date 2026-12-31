package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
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
import org.junit.jupiter.params.provider.Arguments;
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
    @ValueSource(
        strings = {
          "minecraft:cocoa",
          "minecraft:red_mushroom_block",
          "minecraft:moss_block",
          "minecraft:muddy_mangrove_roots"
        })
    void whatGrowsBesideATreeDoesNotKeepALimb(String grown) {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 9, 6), grown);

      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// A site may count moss as its own ground. It still grows by trees.
    @Test
    void mossThatTheSiteCountsAsGroundDoesNotKeepALimb() {
      var tree = acacia();
      place(tree);
      world.addNaturalBlock("minecraft:moss_block");
      world.captureBlock(at(6, 9, 6), "minecraft:moss_block");

      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// A trunk on a hillside has soil against it, which says nothing about who laid it.
    @Test
    void groundBesideATrunkDoesNotKeepItFromItsLimbs() {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 6, 5), "minecraft:stone");

      assertEquals(tree.cells(), cleared(FOOT));
    }

    /// Roots hold a mangrove, so its trunk may rest on more than two columns each way.
    @Test
    void mangroveOnItsRootsMayRestOnMoreThanTwoColumns() {
      var tree = mangrove().logs(6, 6, 5, 7, 6, 5);
      place(tree);
      world.captureBlock(at(4, 6, 5), "minecraft:mangrove_roots");

      assertEquals(tree.cells(), cleared(FOOT));
    }
  }

  /// Logs that somebody built beside a tree, each over an edge or a corner from it.
  @Nested
  class BuiltBesideTrees {
    /// Whether clearing the room takes the logs of `taken` and none of `kept`.
    private void assertTakes(Position room, Shape taken, Shape... kept) {
      var cells = cleared(room);

      assertTrue(cells.containsAll(taken.logCells()), cells::toString);
      for (Shape shape : kept) {
        assertTrue(shape.logCells().stream().noneMatch(cells::contains), cells::toString);
      }
    }

    private void build(String block, int fromX, int toX, int fromZ, int toZ, int fromY, int toY) {
      for (int x = fromX; x <= toX; x++) {
        for (int z = fromZ; z <= toZ; z++) {
          for (int y = fromY; y <= toY; y++) {
            world.captureBlock(at(x, y, z), block);
          }
        }
      }
    }

    /// The walls of a log cabin, one piece that rests on five columns each way.
    private Shape cabin(String kind) {
      var walls = new Shape(kind);
      for (int i = 9; i <= 13; i++) {
        walls.column(i, 9, 6, 8).column(i, 13, 6, 8).column(9, i, 6, 8).column(13, i, 6, 8);
      }
      return walls;
    }

    /// Two logs left in a tree's crown, over a corner from the corner of a cabin.
    private Shape leftLimb() {
      return new Shape("oak").logs(7, 9, 8, 8, 9, 8).tuft(7, 9, 8);
    }

    @Test
    void cabinDoesNotTakeALimbThatWasLeftBesideIt() {
      var walls = cabin("oak");
      var limb = leftLimb();
      place(walls);
      place(limb);

      assertTakes(at(7, 9, 8), limb, walls);
    }

    @Test
    void earthworkThatClearsTheLimbLeavesTheCabin() throws Exception {
      var walls = cabin("oak");
      place(walls);
      place(leftLimb());
      clearAbove(4, at(7, 6, 8));

      var changed = world.apply(solved(world.solve()));

      assertTrue(walls.cells().stream().noneMatch(changed::containsKey), changed::toString);
    }

    /// Plank walls, one post of logs at a corner and a top course of logs from it.
    @Test
    void postOfAPlankCabinDoesNotTakeALimb() {
      build("minecraft:oak_planks", 9, 13, 9, 9, 6, 8);
      build("minecraft:oak_planks", 9, 9, 9, 13, 6, 8);
      var frame =
          new Shape("oak")
              .column(9, 9, 6, 8)
              .logs(10, 8, 9, 11, 8, 9, 12, 8, 9, 9, 8, 10, 9, 8, 11);
      var limb = leftLimb();
      place(frame);
      place(limb);

      assertTakes(at(7, 9, 8), limb, frame);
    }

    /// A log house with one post in each corner and a course of logs around their tops. No plank is
    /// in it, and each post is one column, but the posts are one piece that spans the house.
    @Test
    void logHouseWithOnePostPerCornerTakesNoLimb() {
      var house = new Shape("oak");
      for (int x : new int[] {9, 13}) {
        house.column(x, 9, 6, 9).column(x, 13, 6, 9);
      }
      for (int i = 10; i <= 12; i++) {
        house.logs(i, 9, 9, i, 9, 13, 9, 9, i, 13, 9, i);
      }
      var limb = new Shape("oak").logs(7, 10, 8, 8, 10, 8).tuft(7, 10, 8);
      place(house);
      place(limb);

      assertTakes(at(7, 10, 8), limb, house);
    }

    /// One wall of logs is one column wide, and longer than a trunk either way it runs.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void straightWallOfLogsTakesNoLimb(boolean runsEast) {
      var wall = new Shape("oak");
      for (int i = 9; i <= 11; i++) {
        wall.column(runsEast ? i : 9, runsEast ? 9 : i, 6, 8);
      }
      var limb = leftLimb();
      place(wall);
      place(limb);

      assertTakes(at(7, 9, 8), limb, wall);
    }

    /// The corner posts of a spruce cabin are of oak: each is one column that touches spruce.
    @Test
    void cornerPostOfACabinOfAnotherKindTakesNoLimb() {
      var walls = new Shape("spruce");
      for (int i = 10; i <= 12; i++) {
        walls.column(i, 9, 6, 8).column(9, i, 6, 8);
      }
      var post = new Shape("oak").column(9, 9, 6, 9);
      var limb = new Shape("oak").logs(7, 10, 8, 8, 10, 8).tuft(7, 10, 8);
      place(walls);
      place(post);
      place(limb);

      assertTakes(at(7, 10, 8), limb, post);
    }

    @Test
    void postBesideSomethingBuiltTakesNoLimb() {
      var post = new Shape("oak").column(5, 5, 6, 9);
      var limb = new Shape("oak").logs(6, 10, 5).tuft(6, 10, 5);
      place(post);
      place(limb);
      world.captureBlock(at(4, 7, 5), "minecraft:oak_fence");

      assertTakes(FOOT, post, limb);
    }

    /// The wall beside the limb is no trunk, but it still leads to it, so felling the tree on the
    /// other side leaves the limb.
    @Test
    void limbBetweenATreeAndALogWallStays() {
      var tree = new Shape("oak").column(5, 5, 6, 8);
      var wall = new Shape("oak").column(7, 4, 6, 8).column(7, 5, 6, 8).column(7, 6, 6, 8);
      var limb = new Shape("oak").logs(6, 9, 5).tuft(6, 9, 5);
      place(limb);
      place(tree);
      place(wall);

      assertTakes(FOOT, tree, limb, wall);
    }

    /// A beam from a birch post to the air, corner to corner with an oak that it does not touch.
    @Test
    void beamHeldByAPostOfAnotherKindStays() {
      var tree = new Shape("oak").column(5, 5, 6, 10).tuft(5, 10, 5);
      var post = new Shape("birch").column(6, 9, 6, 8);
      var beam = new Shape("oak").logs(6, 8, 6, 6, 8, 7, 6, 8, 8).leaf(6, 9, 6);
      place(tree);
      place(post);
      place(beam);

      assertTakes(FOOT, tree, beam, post);
    }

    /// An arbor: a beam of oak between two posts of birch, one of which the oak touches.
    @Test
    void arborBeamBetweenBirchPostsStays() {
      var tree = new Shape("oak").column(7, 5, 6, 10).tuft(7, 10, 5);
      var posts = new Shape("birch").column(7, 6, 6, 8).column(11, 6, 6, 8);
      var beam = new Shape("oak").logs(8, 8, 6, 9, 8, 6, 10, 8, 6).leaf(8, 9, 6);
      place(tree);
      place(posts);
      place(beam);

      assertTakes(at(7, 6, 5), tree, beam, posts);
    }

    /// A bridge of logs from bank to bank over an oak, which reaches it over an edge.
    @Test
    void logBridgeFromBankToBankStays() {
      build("minecraft:stone", 1, 2, 6, 6, 6, 9);
      build("minecraft:stone", 13, 14, 6, 6, 6, 9);
      build("minecraft:grass_block", 1, 2, 6, 6, 10, 10);
      build("minecraft:grass_block", 13, 14, 6, 6, 10, 10);
      var bridge = new Shape("oak");
      for (int x = 3; x <= 12; x++) {
        bridge.logs(x, 10, 6);
      }
      bridge.leaf(7, 11, 6);
      var tree = new Shape("oak").column(7, 5, 6, 9).tuft(7, 9, 5);
      place(bridge);
      place(tree);

      assertTakes(at(7, 6, 5), tree, bridge);
    }

    /// A beam of acacia logs between two walls of sandstone, beside an acacia, and one log of the
    /// acacia that the wall holds too.
    @Test
    void beamBetweenSandstoneWallsStays() {
      build("minecraft:sandstone", 8, 8, 6, 8, 6, 9);
      build("minecraft:sandstone", 12, 12, 6, 8, 6, 9);
      var beam = new Shape("acacia").logs(9, 9, 6, 10, 9, 6, 11, 9, 6).leaf(9, 10, 6);
      var tree = new Shape("acacia").column(7, 4, 6, 7);
      var limb = new Shape("acacia").logs(8, 8, 5).leaf(8, 9, 5);
      place(beam);
      place(limb);
      place(tree);

      assertTakes(at(7, 6, 4), tree, beam, limb);
    }

    /// Ice is solid, so a cabin on it stands. Only dirt under the oak.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "minecraft:ice",
          "minecraft:packed_ice",
          "minecraft:blue_ice",
          "minecraft:frosted_ice"
        })
    void logCabinOnIceStays(String ice) {
      build(ice, 9, 13, 9, 13, 5, 5);
      var walls = cabin("oak");
      var tree = new Shape("oak").column(8, 8, 6, 10).tuft(8, 10, 8).leaf(9, 9, 9);
      place(walls);
      place(tree);

      assertTakes(at(8, 6, 8), tree, walls);
    }

    /// Ground that touches a limb holds it there, also where the limb does grow from the tree.
    @ParameterizedTest
    @ValueSource(strings = {"minecraft:stone", "minecraft:dirt", "minecraft:birch_log"})
    void rockSoilAndOtherLogsHoldALimbThatTheyTouch(String beside) {
      var tree = acacia();
      place(tree);
      world.captureBlock(at(6, 9, 6), beside);

      assertTrue(!cleared(FOOT).contains(at(6, 9, 5)));
    }

    @Test
    void earthworkLeavesALimbThatRockHolds() throws Exception {
      place(acacia());
      world.captureBlock(at(6, 9, 6), "minecraft:stone");
      clearAbove(1, FOOT);

      var changed = world.apply(solved(world.solve()));

      assertTrue(changed.containsKey(at(5, 8, 5)), changed::toString);
      assertTrue(!changed.containsKey(at(6, 9, 5)), changed::toString);
    }
  }

  /// What an earthwork has felled stays felled when it solves again, whatever stands around it.
  @Nested
  class SolvedAgain {
    private void fell() throws Exception {
      clearAbove(1, FOOT);
      world.acceptProposal(solved(world.solve()));
      world.build();
    }

    private Map<Position, String> solvedAgain() throws Exception {
      return world.apply(solved(world.solve()));
    }

    /// A branch that goes up and out past X 8, the last column of the Areas.
    private Shape branchToTheAreasEdge() {
      return new Shape("acacia")
          .column(5, 5, 6, 8)
          .logs(6, 9, 5, 7, 10, 5, 8, 11, 5, 8, 12, 5)
          .leaf(7, 12, 5)
          .leaf(8, 13, 5)
          .leaf(8, 12, 4);
    }

    @Test
    void wallBuiltAgainstAFelledLimbBringsNothingBack() throws Exception {
      var tree = branchToTheAreasEdge();
      place(tree);
      world.limitAreaTo(new Box(at(0, 0, 0), at(8, 30, 15)));
      fell();
      for (int y = 6; y <= 12; y++) {
        world.captureBlock(at(9, y, 5), "minecraft:oak_planks");
      }

      assertEquals(Map.of(), solvedAgain());
    }

    /// A plank in a Keep, right under a log of the limb that was felled.
    @Test
    void blockBuiltUnderAFelledLimbBringsNothingBack() throws Exception {
      place(acacia());
      fell();
      world.captureBlock(at(6, 8, 5), "minecraft:oak_planks");
      world.keep(new Box(at(6, 8, 5), at(6, 8, 5)));

      assertEquals(Map.of(), solvedAgain());
    }

    @Test
    void postRaisedCornerToCornerWithAFelledLimbBringsNothingBack() throws Exception {
      place(acacia());
      fell();
      for (int y = 6; y <= 10; y++) {
        world.captureBlock(at(8, y, 4), "minecraft:acacia_log");
      }

      assertEquals(Map.of(), solvedAgain());
    }

    /// The neighbor's trunk holds up the only leaf of the limb, so felling leaves it. Then someone
    /// fells the neighbor, and the leaf decays.
    @Test
    void limbStaysFelledWhenTheLeafThatShowedItIsGone() throws Exception {
      var tree = new Shape("acacia").column(5, 5, 6, 8).logs(6, 9, 5, 7, 10, 5, 7, 11, 5);
      var neighbor = new Shape("acacia").column(10, 5, 6, 11).leaf(8, 11, 5).leaf(9, 11, 5);
      place(tree);
      place(neighbor);
      fell();
      neighbor.cells().forEach(cell -> world.captureBlock(cell, Ground.AIR));

      assertEquals(Map.of(), solvedAgain());
    }

    /// A frame raised where the tree stood: posts of spruce and a beam of the tree's own kind, over
    /// an edge from where a limb was and beside where its leaf was. Leaves that the new logs hold
    /// up come back, as they do beside any tree.
    @Test
    void beamOfAFrameRaisedWhereTheTreeStoodStays() throws Exception {
      place(acacia().leaf(8, 11, 6));
      fell();
      var posts = new Shape("spruce").column(7, 6, 6, 10).column(10, 6, 6, 10);
      var beam = new Shape("acacia").logs(8, 10, 6, 9, 10, 6);
      place(posts);
      place(beam);

      var changed = solvedAgain();

      assertTrue(beam.cells().stream().noneMatch(changed::containsKey), changed::toString);
      assertTrue(changed.values().stream().noneMatch(block -> block.endsWith("_log")));
    }

    /// The cells of `shape`, all emptied.
    private static Map<Position, String> emptied(Shape shape) {
      var cells = new HashMap<Position, String>();
      shape.cells().forEach(cell -> cells.put(cell, Ground.AIR));
      return cells;
    }

    /// Logs added to a felled foot go with the trunk that is in the way, as logs against a trunk
    /// always did. The rest of the tree stays felled.
    @Test
    void logsLaidAgainstAFelledFootGoWithItAndTheTreeStaysFelled() throws Exception {
      place(acacia());
      fell();
      var added = new Shape("acacia").logs(5, 6, 6, 5, 6, 7);
      place(added);

      assertEquals(emptied(added), solvedAgain());
    }

    /// A post that the earthwork newly needs the place of goes. The log that it touches is one of
    /// the felled tree, so that tree stays felled on this solve. A later one reads the post, taken
    /// by then, as part of it (the reference's limits).
    @Test
    void postInTheWayBesideAFelledLimbGoesAndTheTreeStaysFelled() throws Exception {
      fellForTheTip();
      var post = new Shape("acacia").column(6, 4, 6, 9);
      place(post);
      clearAbove(4, at(6, 6, 4));

      assertEquals(emptied(post), solvedAgain());
    }

    /// An upright tree has no limbs, so what is added against it is one group with it, as 0.1.4
    /// read it: here only its crown is in the way, and the logs against its foot go.
    @Test
    void logsAgainstAFelledUprightTrunkGoWhereItsCrownIsInTheWay() throws Exception {
      place(new Shape("oak").column(5, 5, 6, 10).tuft(5, 10, 5));
      clearAbove(5, at(6, 6, 5));
      world.acceptProposal(solved(world.solve()));
      world.build();
      var added = new Shape("oak").logs(5, 6, 6, 5, 6, 7);
      place(added);

      assertEquals(emptied(added), solvedAgain());
    }

    private static Stream<Arguments> builtAgainstAFelledTree() {
      var pillar = new Shape("acacia");
      for (int x = 6; x <= 7; x++) {
        pillar.column(x, 3, 6, 9).column(x, 4, 6, 9);
      }
      return Stream.of(
          Arguments.of("post against a limb", new Shape("acacia").column(6, 4, 6, 9)),
          Arguments.of("pillar against a limb", pillar),
          Arguments.of("post against the trunk", new Shape("acacia").column(5, 4, 6, 8)),
          Arguments.of("log hung on a limb", new Shape("acacia").logs(4, 7, 4)));
    }

    /// Each of these hid the way from the trunk to the limb in the way, or made a trunk of what had
    /// come back. The third solve then took the post with the limb.
    @ParameterizedTest(name = "{0}")
    @MethodSource("builtAgainstAFelledTree")
    void whatIsBuiltAgainstAFelledTreeStaysThroughFourSolves(String name, Shape built)
        throws Exception {
      fellForTheTip();
      place(built);

      var changes = new ArrayList<Map<Position, String>>();
      for (int solve = 2; solve <= 4; solve++) {
        world.acceptProposal(solved(world.solve()));
        changes.add(world.build());
      }

      built
          .logCells()
          .forEach(cell ->
              assertEquals(
                  "minecraft:acacia_log",
                  world.block(cell.x(), cell.y(), cell.z()),
                  changes::toString));
      assertEquals(List.of(Map.of(), Map.of(), Map.of()), changes);
    }

    /// A wall that runs through the cell of the felled lower limb. The log there is the wall's now,
    /// so it is not parted from the wall and cleared again.
    @Test
    void wallThroughTheCellOfAFelledLimbStaysWhole() throws Exception {
      fellForTheTip();
      var wall = new Shape("acacia");
      for (int z = 5; z <= 8; z++) {
        wall.column(6, z, 6, 9);
      }
      place(wall);

      assertStays(wall);
    }

    /// Logs that run on past the Areas are no part of the tree that they were set against.
    @Test
    void logsThatRunOutOfTheAreasFromAFelledTrunkStopNothing() throws Exception {
      var tree =
          new Shape("acacia").column(5, 5, 6, 8).logs(6, 9, 5, 7, 10, 5, 7, 11, 5).leaf(7, 12, 5);
      place(tree);
      world.limitAreaTo(new Box(at(5, 0, 0), at(15, 30, 15)));
      clearAbove(5, at(7, 6, 5));
      world.acceptProposal(solved(world.solve()));
      assertEquals(tree.cells(), world.build().keySet());
      place(new Shape("acacia").logs(4, 6, 5, 3, 6, 5, 4, 7, 5, 3, 7, 5));

      assertEquals(Map.of(), solvedAgain());
    }

    /// A beam on a felled lower limb, over a corner from the trunk, with a leaf: the beam is no
    /// limb of the trunk.
    @Test
    void beamSetOnAFelledLimbIsNoLimbOfItsTrunk() throws Exception {
      fellForTheTip();
      var beam = new Shape("acacia").logs(6, 9, 6, 6, 9, 7).leaf(6, 10, 7);
      place(beam);

      assertStays(beam);
    }

    /// The history still shows the felled crown beside what was added. A post takes none of it, so
    /// it is not felled for a felled leaf in the way: the solve stops, as the post would hold that
    /// leaf up.
    @Test
    void postUnderAFelledLeafInTheWayIsNotFelledForIt() throws Exception {
      place(acacia().leaf(5, 7, 6).leaf(6, 7, 6).leaf(7, 7, 6).leaf(7, 7, 5));
      clearAbove(5, at(7, 6, 5));
      world.acceptProposal(solved(world.solve()));
      world.build();
      place(new Shape("acacia").logs(5, 6, 6));

      var reason = stopReason(world.solve());

      assertTrue(reason.contains("trunk at X 5, Y 6, Z 6 holds up the leaves"), reason);
    }

    /// What was added has its own crown, where no other trunk reaches it, and takes that along.
    @Test
    void crownOfAPostNewlyInTheWayGoesWithIt() throws Exception {
      fellForTheTip();
      var post = new Shape("acacia").column(6, 4, 6, 9).leaf(6, 10, 4);
      place(post);
      clearAbove(4, at(6, 6, 4));

      assertEquals(emptied(post), solvedAgain());
    }

    /// A felled trunk that nothing was added to is read as it was, so it takes a limb that it did
    /// not have before.
    @Test
    void felledTrunkWithNothingAgainstItTakesANewLog() throws Exception {
      fellForTheTip();
      var hung = new Shape("acacia").logs(4, 9, 6).leaf(4, 10, 6);
      place(hung);

      assertEquals(emptied(hung), solvedAgain());
    }

    /// The left limb of this acacia runs along faces, so the narrowed Areas cut through the logs
    /// that the history holds of it, or leave the whole limb out.
    private static Stream<Arguments> areasShrunkOverAFelledTree() {
      var beam = new Shape("acacia").logs(5, 9, 4, 4, 9, 4, 3, 9, 4).column(3, 4, 6, 8);
      return Stream.of(
          Arguments.of(
              "through a limb with a post against it", 4, new Shape("acacia").column(4, 4, 6, 9)),
          Arguments.of("past a limb with a beam from inside against it", 5, beam));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("areasShrunkOverAFelledTree")
    void areasShrunkOverAFelledTreeStopTheSolve(String name, int fromX, Shape built)
        throws Exception {
      fellALimbThatRunsAlongFaces();
      place(built);
      world.limitAreaTo(new Box(at(fromX, 0, 0), at(15, 30, 15)));

      var reason = stopReason(world.solve());

      assertTrue(reason.startsWith("No Area covers the terrain change at X 1, Z 5."), reason);
    }

    /// A structure that is built in the trunk's place with the tree's own logs: what it claims is
    /// its own, and the tree stays felled.
    @Test
    void structureOfTheSameLogsInAFelledTrunkBringsNothingBack() throws Exception {
      fellForTheTip();
      var air = new BlockState(Ground.AIR, Map.of());
      var formation = Formation.builder();
      formation.column(7, 5, CapturedWorld.GRASS_TOP, 5);
      formation.column(5, 5, CapturedWorld.GRASS_TOP, 0);
      formation.hold(5, 5, 6, 7, air);
      world.fitFormations(world.registerFormation("pier", formation));
      place(new Shape("acacia").column(5, 5, 6, 7));

      var changes = new ArrayList<Map<Position, String>>();
      for (int solve = 2; solve <= 4; solve++) {
        world.acceptProposal(solved(world.solve()));
        changes.add(world.build());
      }

      var back = changes.stream().flatMap(change -> change.values().stream()).toList();
      assertTrue(back.stream().allMatch(Ground.AIR::equals), changes::toString);
    }

    /// One wall against the trunk and against the limb, which are two groups of felled logs. It
    /// goes where a felled log that either touches is in the way.
    @Test
    void wallAgainstTwoFelledGroupsGoesWhereTheSecondIsInTheWay() throws Exception {
      fellForTheTip();
      var wall = new Shape("acacia").column(5, 4, 6, 9).column(6, 4, 6, 9);
      place(wall);
      clearAbove(5, at(6, 6, 5), at(7, 6, 5));

      assertEquals(emptied(wall), solvedAgain());
    }

    /// Snow that has since fallen where the trunk was is no log, so the trunk is still emptied, and
    /// a new post beside it is no part of the tree.
    @Test
    void postBesideSnowInAFelledTrunkStays() throws Exception {
      fellForTheTip();
      for (int y = 6; y <= 8; y++) {
        world.captureBlock(at(5, y, 5), "minecraft:snow");
      }
      var post = new Shape("acacia").column(6, 4, 6, 9);
      place(post);

      var changed = solvedAgain();

      assertTrue(post.cells().stream().noneMatch(changed::containsKey), changed::toString);
      assertTrue(changed.values().stream().allMatch(Ground.AIR::equals), changed::toString);
    }

    private void fellALimbThatRunsAlongFaces() throws Exception {
      var tree =
          new Shape("acacia")
              .column(5, 5, 6, 8)
              .logs(6, 9, 5, 7, 9, 5, 8, 10, 5, 4, 9, 5, 3, 9, 5, 2, 9, 5)
              .tuft(8, 10, 5)
              .tuft(2, 9, 5);
      place(tree);
      clearAbove(5, at(8, 6, 5));
      world.acceptProposal(solved(world.solve()));
      assertEquals(tree.cells(), world.build().keySet());
    }

    /// One wall between two felled trunks, and logs past the Areas beside the second: the second
    /// tree knows them for added too, and is not taken to run on past the Areas.
    @Test
    void logsPastTheAreasFromTheSecondOfTwoFelledTrunksStopNothing() throws Exception {
      var trees =
          new Shape("acacia")
              .column(5, 5, 6, 8)
              .logs(6, 9, 5, 7, 10, 5, 7, 11, 5)
              .leaf(7, 12, 5)
              .column(5, 10, 6, 8)
              .logs(6, 9, 10, 7, 10, 10, 7, 11, 10)
              .leaf(7, 12, 10);
      place(trees);
      world.limitAreaTo(new Box(at(5, 0, 0), at(15, 30, 15)));
      clearAbove(5, at(7, 6, 5), at(7, 6, 10));
      world.acceptProposal(solved(world.solve()));
      assertEquals(trees.cells(), world.build().keySet());
      var wall = new Shape("acacia").logs(4, 6, 10);
      for (int z = 5; z <= 10; z++) {
        wall.logs(6, 6, z);
      }
      place(wall);

      assertEquals(Map.of(), solvedAgain());
    }

    /// The trunk that a post was set against takes no log that was hung beside it since.
    @Test
    void trunkWithAPostAgainstItTakesNoNewLog() throws Exception {
      fellForTheTip();
      var post = new Shape("acacia").column(5, 4, 6, 8);
      var hung = new Shape("acacia").logs(4, 9, 6).leaf(4, 10, 6);
      place(post);
      place(hung);

      assertStays(hung);
    }

    /// Only a limb was in the way, so the trunk and the wall beside it are left as they are.
    @Test
    void wallOfTheSameLogsAgainstAFelledTrunkStaysWhereALimbIsInTheWay() throws Exception {
      fellForTheTip();
      var wall = new Shape("acacia");
      for (int z = 1; z <= 4; z++) {
        wall.column(5, z, 6, 7);
      }
      place(wall);

      assertStays(wall);
    }

    /// The new log and the felled limb are one group of which not all was taken, so it is judged as
    /// any limb, and the birch beside it holds it.
    @Test
    void logLaidAgainstAFelledLimbIsNotTaken() throws Exception {
      place(acacia());
      fell();
      world.captureBlock(at(8, 10, 5), "minecraft:acacia_log");
      world.captureBlock(at(9, 10, 5), "minecraft:birch_log");

      var changed = solvedAgain();

      assertTrue(!changed.containsKey(at(8, 10, 5)), changed::toString);
    }

    /// Fells the acacia for the tip of its higher limb, the only part over the cleared column.
    private void fellForTheTip() throws Exception {
      place(acacia());
      clearAbove(5, at(7, 6, 5));
      world.acceptProposal(solved(world.solve()));
      assertEquals(acacia().cells(), world.build().keySet());
    }

    private void assertStays(Shape built) throws Exception {
      var changed = solvedAgain();

      assertTrue(built.cells().stream().noneMatch(changed::containsKey), changed::toString);
    }

    /// A wall of the tree's own logs, face to face with the cell of the felled lower limb.
    @Test
    void wallOfTheSameLogsAgainstAFelledLimbStays() throws Exception {
      fellForTheTip();
      var wall = new Shape("acacia");
      for (int x = 6; x <= 9; x++) {
        wall.column(x, 4, 6, 9);
      }
      place(wall);

      assertStays(wall);
    }

    @Test
    void cabinOfTheSameLogsAgainstAFelledLimbStays() throws Exception {
      fellForTheTip();
      var cabin = new Shape("acacia");
      for (int z = 0; z <= 4; z++) {
        cabin.column(6, z, 6, 9).column(10, z, 6, 9);
      }
      for (int x = 7; x <= 9; x++) {
        cabin.column(x, 0, 6, 9).column(x, 4, 6, 9);
      }
      place(cabin);

      assertStays(cabin);
    }

    @Test
    void postOfTheSameLogsAgainstAFelledLimbStays() throws Exception {
      fellForTheTip();
      var post = new Shape("acacia").column(6, 4, 6, 9);
      place(post);

      assertStays(post);
    }

    /// The same wall past the edge of the Areas, in a Keep: the solve must not stop at it.
    @Test
    void wallOfTheSameLogsInAKeepDoesNotStopTheSolve() throws Exception {
      place(acacia());
      world.limitAreaTo(new Box(at(0, 0, 4), at(15, 30, 15)));
      clearAbove(5, at(7, 6, 5));
      world.acceptProposal(solved(world.solve()));
      world.build();
      var wall = new Shape("acacia");
      for (int z = 6; z <= 9; z++) {
        wall.column(6, z, 6, 9);
      }
      place(wall);
      world.keep(new Box(at(6, 6, 6), at(6, 9, 9)));

      assertStays(wall);
    }

    /// Walls of the tree's own logs under a plank roof with a door, all in a Keep.
    @Test
    void furnishedHouseOfTheSameLogsInAKeepDoesNotStopTheSolve() throws Exception {
      fellForTheTip();
      var walls = new Shape("acacia");
      for (int z = 0; z <= 4; z++) {
        walls.column(6, z, 6, 9).column(10, z, 6, 9);
      }
      for (int x = 7; x <= 9; x++) {
        walls.column(x, 0, 6, 9).column(x, 4, 6, 9);
      }
      place(walls);
      for (int x = 6; x <= 10; x++) {
        for (int z = 0; z <= 4; z++) {
          world.captureBlock(at(x, 10, z), "minecraft:oak_planks");
        }
      }
      world.captureBlock(at(10, 6, 2), "minecraft:oak_door");
      world.keep(new Box(at(6, 6, 0), at(10, 10, 4)));

      assertStays(walls);
    }

    /// One new log hung in the air against a felled limb, with nothing else beside it.
    @Test
    void newLogHungOnAFelledLimbStays() throws Exception {
      place(acacia());
      fell();
      var hung = new Shape("acacia").logs(8, 10, 5);
      place(hung);

      assertStays(hung);
    }

    /// The post holds a felled log and new ones, so it is no trunk for a log hung beside it.
    @Test
    void postAgainstAFelledLimbTakesNoLogBesideIt() throws Exception {
      fellForTheTip();
      var post = new Shape("acacia").column(6, 4, 6, 9);
      var hung = new Shape("acacia").logs(7, 9, 3).leaf(7, 10, 3);
      place(post);
      place(hung);
      clearAbove(5, at(6, 6, 4), at(7, 6, 5));

      var changed = solvedAgain();

      assertTrue(!changed.containsKey(at(7, 9, 3)), changed::toString);
    }

    /// Roots hold this mangrove's trunk over air, and hold it still when it has been felled.
    @Test
    void mangroveThatItsRootsHeldKeepsItsFelledLimbs() throws Exception {
      var tree = new Shape("mangrove").column(5, 5, 8, 11).logs(6, 10, 5, 7, 11, 5).leaf(7, 12, 5);
      place(tree);
      world.captureBlock(at(4, 7, 5), "minecraft:mangrove_roots");
      world.captureBlock(at(4, 6, 5), "minecraft:mangrove_roots");
      // The roots are no vegetation, so the Areas end beside them.
      world.limitAreaTo(new Box(at(5, 0, 0), at(15, 30, 15)));
      clearAbove(3, FOOT);
      world.acceptProposal(solved(world.solve()));
      assertEquals(tree.cells(), world.build().keySet());
      world.captureBlock(at(7, 10, 5), "minecraft:oak_planks");
      world.keep(new Box(at(7, 10, 5), at(7, 10, 5)));

      assertEquals(Map.of(), solvedAgain());
    }

    /// An earthwork took a limb that two trunks led to, because it stood in the way itself. Solving
    /// again draws neither trunk into it.
    @Test
    void limbFelledByItselfDrawsNoTrunkInLater() throws Exception {
      var first = new Shape("acacia").column(5, 5, 6, 8);
      var second = new Shape("acacia").column(7, 5, 6, 8);
      var limb = new Shape("acacia").logs(6, 9, 5).leaf(6, 10, 5);
      place(limb);
      place(first);
      place(second);
      clearAbove(4, at(6, 6, 5));
      world.acceptProposal(solved(world.solve()));
      assertEquals(limb.cells(), world.build().keySet());

      assertEquals(Map.of(), solvedAgain());
    }

    /// A solve that gave the tree back holds no taking of it, so its limbs are judged anew.
    @Test
    void treeThatTheHistoryGaveBackIsJudgedAnew() throws Exception {
      place(acacia());
      fell();
      clearAbove(1, at(12, 6, 12));
      world.acceptProposal(solved(world.solve()));
      world.captureBlock(at(6, 9, 6), "minecraft:stone");
      clearAbove(1, FOOT);

      var changed = solvedAgain();

      assertEquals("minecraft:acacia_log", changed.get(at(6, 9, 5)), changed::toString);
    }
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
