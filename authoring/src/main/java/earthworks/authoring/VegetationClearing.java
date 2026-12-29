package earthworks.authoring;

import static earthworks.authoring.Forest.crown;
import static earthworks.authoring.Forest.log;
import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.Forest.Tree;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Clears the trees and plants that stand where a dependent's structure needs room, by the rules
/// that an earthwork follows in an [opening][Formation.Opening]. It reads the capture of the solve
/// and changes nothing: it returns the blocks for the dependent's own lowerer to remove.
///
/// A tree is the logs of one kind that touch face to face, with the leaves and vines that are
/// nearest to them. Acacia, dark oak, jungle, mangrove and oak trees also grow on a slant, so a
/// piece of those logs that touches a trunk only over an edge or a corner can be part of it. It is
/// where all of this holds: the piece rests on nothing; it touches no built block, no log of
/// another kind and no rock or soil; leaves of its kind that the game grew are beside it or further
/// along; no other trunk leads to it; and the trunk rests on at most two columns each way, or is a
/// mangrove on its roots, and touches no built block and no log of another kind. A tree with a log,
/// leaf or vine in a cell to clear is felled, so a crown that only reaches into those cells takes
/// its trunk too, and one that hangs wholly above or beside them stays.
///
/// Leaves that a standing tree holds up stay. A standing tree can have leaves that only the felled
/// one holds up, joined to it by a vine or by other leaves, and the solve stops where felling would
/// leave such leaves with no log. A plant in a cell to clear goes whole: both halves of a two-block
/// plant, or the whole column of bamboo, cactus, sugar cane, cave vines or a big dripleaf.
///
/// With [Crowns#CUT] only a log in a cell to clear fells its tree. The other trees stay, and lose
/// the leaves and vines in those cells and the leaves that would then decay.
///
/// Only the vegetation of Minecraft [VanillaTraits#gameVersion()] is known. Every other block in a
/// cell to clear is left to the caller, as is one that the site counts as natural ground, a plant
/// that `extra_natural` lists included.
public final class VegetationClearing {
  /// One block to remove.
  ///
  /// @param cell the block's cell
  /// @param predecessor the state that the solve captured there, which the removal should guard
  public record Clear(Position cell, BlockState predecessor) {}

  /// What becomes of a crown that reaches into the cells to clear.
  public enum Crowns {
    /// A tree with a log, leaf or vine in a cell to clear is felled. Leaves that a standing tree
    /// holds up stay, and the solve stops if one of them is in a cell to clear.
    KEEP,

    /// Only a tree with a log in a cell to clear is felled. Every other tree stays, with a hole
    /// where its leaves and vines were in those cells. Leaves that the cut or a felling leaves with
    /// no log within six steps go too, outside the cells as well, since the game would let them
    /// decay. A persistent leaf never decays and stays outside the cells.
    CUT
  }

  /// Far enough for everything that a call removes and for what decides it.
  ///
  /// A felled tree has no block more than [Forest#MAX_CLEAR_REACH] columns from the cells to clear,
  /// and a cut takes leaves and vines in those cells. A leaf loses its last log only where every
  /// path of up to six steps from it to a log ran through a removed block, so it is at most six
  /// steps from one. Removing it too strands nothing more: a leaf on another's path to a log is
  /// nearer to that log than the other is, and so is still held. The log that holds such a leaf is
  /// at most six steps from it, which makes six, six and the clear reach.
  private static final int READ_REACH = Forest.MAX_CLEAR_REACH + 2 * Forest.LEAF_SUPPORT_DISTANCE;

  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());

  private static final Forest.Wording WORDING =
      new Forest.Wording(
          "This tree cannot be cleared whole, because part of it lies beyond Site bounds or more"
              + " than "
              + READ_REACH
              + " columns from the cells to clear. Details: tree crosses capture edge.",
          "Clearing this tree would reach outside Site bounds, into a protection or into existing"
              + " water. Details: tree reaches water, protection or site edge at ");

  private final SnapshotWorld world;
  private final Box bounds;
  private final List<Box> protections;
  private final Predicate<Position> own;
  private final Crowns crowns;
  private final NaturalGround ground;
  private final Forest forest;
  private final NavigableSet<ForestCell> needed = new TreeSet<>();
  private final NavigableSet<ForestCell> cleared = new TreeSet<>();
  private final NavigableSet<Long> neededColumns = new TreeSet<>();
  private final Map<Long, Boolean> columnsRead = new HashMap<>();
  private final Map<Long, Boolean> columnsPeeked = new HashMap<>();
  private Set<Tree> felled = Set.of();

  private VegetationClearing(Problem problem, Predicate<Position> own, Crowns crowns) {
    world = problem.world();
    bounds = problem.bounds();
    protections = problem.protections();
    this.own = own;
    this.crowns = Objects.requireNonNull(crowns);
    ground = NaturalGround.read(problem);
    forest = new Forest(forestBlocks());
  }

  /// Plans the removals that leave the cells free of vegetation, for a structure that has no blocks
  /// standing yet.
  ///
  /// @param problem the dependent's solve
  /// @param cells the cells that the structure needs free of vegetation, in any order
  /// @return the blocks to remove, ordered by X, then Z, then Y, which can lie outside `cells`
  /// @throws Refusal as [#plan(Problem, Collection, Predicate)] does
  public static List<Clear> plan(Problem problem, Collection<Position> cells) {
    return plan(problem, cells, _ -> false);
  }

  /// Plans the removals that leave the cells free of vegetation, reading the structure's own blocks
  /// as air. A structure of logs or leaves passes the cells that it has built, so that it is not
  /// felled as a tree. The check for a last log still counts those blocks, since felling leaves
  /// them where they stand.
  ///
  /// The reason of a refusal names no member. Add one with [Refusal#at] before you return
  /// [Refusal#stopped()].
  ///
  /// @param problem the dependent's solve
  /// @param cells the cells that the structure needs free of vegetation, in any order
  /// @param own whether a cell holds a block of this structure. It may be asked about any cell that
  ///   the capture covers within 37 columns of `cells`, just past the Site bounds included
  /// @return the blocks to remove, ordered by X, then Z, then Y, which can lie outside `cells`
  /// @throws Refusal if a cell lies outside the Site bounds, the capture misses a block that is
  ///   needed, or some vegetation in a cell cannot be taken: a tree that is incomplete, too large,
  ///   reaches too far or stands against a block that can hold data, leaves that a standing tree
  ///   holds up or whose trunk was not found, leaves that felling would leave with no log, a plant
  ///   or tree with a block in a protection, or one with a block that holds water or can be
  ///   waterlogged and has water against it. The reason of a stop at leaves that a standing tree
  ///   holds up names them and its trunk
  public static List<Clear> plan(
      Problem problem, Collection<Position> cells, Predicate<Position> own) {
    return plan(problem, cells, own, Crowns.KEEP);
  }

  /// Plans the removals that leave the cells free of vegetation, keeping or cutting the crowns of
  /// the trees that stay. With [Crowns#KEEP] this is [#plan(Problem, Collection, Predicate)].
  ///
  /// With [Crowns#CUT] the removals outside `cells` are those of the felled trees, the rest of a
  /// plant, and leaves that would decay. Each of those leaves is at most six steps from another
  /// removed block, so a cut ends at most six columns past the reach of felling, and removing them
  /// strands no further leaves. Vines are removed where felling removes them, with their tree, and
  /// in `cells`. A vine or other hanging block of a tree that stays is left even where the block it
  /// hangs on goes, so ask [Problem#stranded(List)] about your whole edit. A leaf or vine that it
  /// names can be added to `cells`, which fells nothing. A persistent leaf then stops the solve.
  ///
  /// @param problem the dependent's solve
  /// @param cells the cells that the structure needs free of vegetation, in any order
  /// @param own whether a cell holds a block of this structure. Pass `_ -> false` for none
  /// @param crowns what becomes of the crowns that reach into `cells`
  /// @return the blocks to remove, ordered by X, then Z, then Y, which can lie outside `cells`
  /// @throws Refusal as [#plan(Problem, Collection, Predicate)] does, except that with [Crowns#CUT]
  ///   a standing tree's leaves stop the solve only where they cannot be removed: persistent in a
  ///   cell to clear, outside Site bounds, in a protection, holding or touching water, with no
  ///   trunk found, or with support that the capture cannot show
  public static List<Clear> plan(
      Problem problem, Collection<Position> cells, Predicate<Position> own, Crowns crowns) {
    var clearing = new VegetationClearing(problem, own, crowns);
    clearing.need(cells);
    clearing.read();
    var supported = clearing.fellTrees();
    if (crowns == Crowns.KEEP) {
      clearing.requireCrownsHeld(supported);
    }
    clearing.takePlants();
    if (crowns == Crowns.CUT) {
      clearing.cutCrowns();
      clearing.cutStrandedLeaves();
    }
    clearing.requireAllTaken();
    return clearing.clears();
  }

  private void need(Collection<Position> cells) {
    for (Position at : cells) {
      if (!Ground.contains(bounds, at.x(), at.y(), at.z())) {
        throw new Refusal(
            "The cell to clear at X "
                + at.x()
                + ", Y "
                + at.y()
                + ", Z "
                + at.z()
                + " is outside Site bounds.",
            new Box(at, at));
      }
      var position =
          new ForestCell(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
      needed.add(position);
      neededColumns.add(key(position.x(), position.z()));
    }
  }

  /// Captures the plants in the cells to clear and every log, leaf and vine that joins them within
  /// the reach. Blocks join face to face, and logs of a kind that grows on a slant over edges and
  /// corners too, so up to the reach this reads the same trees as a survey of the whole
  /// neighborhood.
  private void read() {
    var frontier = new ArrayDeque<ForestCell>();
    var seen = new HashSet<ForestCell>();
    for (ForestCell position : needed) {
      String block = block(position.x(), position.y(), position.z());
      forest.capture(position.x(), position.y(), position.z(), block);
      if (partOfTree(block) && seen.add(position)) {
        frontier.add(position);
      }
    }

    while (!frontier.isEmpty()) {
      ForestCell from = frontier.remove();
      for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
        ForestCell next = from.step(direction);
        if (!inReach(next) || seen.contains(next)) {
          continue;
        }
        // A missing column here is the same fringe that partition inspects outside Site bounds.
        // The cells to clear were already read strictly before the flood.
        String block =
            direction < Forest.DOWN
                ? peek(next.x(), next.y(), next.z())
                : block(next.x(), next.y(), next.z());
        if (block != null && partOfTree(block)) {
          seen.add(next);
          forest.capture(next.x(), next.y(), next.z(), block);
          frontier.add(next);
        }
      }
      readSlants(from, seen, frontier);
    }
    forest.partition(this::persistent);
  }

  /// Captures the logs that may be the next step of a slanting trunk at `from`.
  private void readSlants(ForestCell from, Set<ForestCell> seen, Deque<ForestCell> frontier) {
    String species = forest.capturedVegetation.get(from);
    if (species == null || !SlantingTrunks.grows(species)) {
      return;
    }
    for (ForestCell next : SlantingTrunks.around(from)) {
      if (!seen.contains(next)
          && inReach(next)
          && species.equals(peek(next.x(), next.y(), next.z()))) {
        seen.add(next);
        forest.capture(next.x(), next.y(), next.z(), species);
        frontier.add(next);
      }
    }
  }

  private static boolean partOfTree(String block) {
    return log(block) || crown(block);
  }

  /// Whether a block in a cell has to go: it is vegetation that the site does not count as ground.
  private boolean obstructs(ForestCell position) {
    String block = forest.capturedVegetation.get(position);
    return needed.contains(position)
        && block != null
        && ground.kindOf(new BlockState(block, Map.of())) == NaturalGround.Kind.VEGETATION;
  }

  /// The trees to fell, each with the columns of its parts in the cells to clear. A cut leaves
  /// every tree that has no log there.
  private Map<Tree, Set<Long>> treesToFell() {
    var obstructed = new HashMap<Tree, Set<Long>>();
    var trunks = new HashSet<Tree>();
    for (Tree tree : forest.trees) {
      for (ForestCell position : tree.cells()) {
        if (obstructs(position)) {
          obstructed
              .computeIfAbsent(tree, _ -> new HashSet<>())
              .add(key(position.x(), position.z()));
          if (log(Objects.requireNonNull(forest.capturedVegetation.get(position)))) {
            trunks.add(tree);
          }
        }
      }
    }
    if (crowns == Crowns.CUT) {
      obstructed.keySet().retainAll(trunks);
    }
    return obstructed;
  }

  /// Fells those trees, leaving the leaves that others hold up, and returns those leaves.
  private Set<ForestCell> fellTrees() {
    var obstructed = treesToFell();
    felled = obstructed.keySet();
    var supported = forest.protectedLeaves(felled);
    for (Tree tree : forest.trees) {
      Set<Long> columns = obstructed.get(tree);
      if (columns == null) {
        continue;
      }
      String reason = Forest.refusalToFell(tree, supported, columns, this::untouchable, WORDING);
      if (reason != null) {
        ForestCell root = tree.root;
        throw new Refusal(reason, cell(root.x(), root.y(), root.z()));
      }
      for (ForestCell position : tree.cells()) {
        if (!supported.contains(position)) {
          cleared.add(position);
        }
      }
    }
    return supported;
  }

  /// Stops where felling would take the last log that holds leaves up, as an earthwork stops there.
  /// Those leaves are not cleared, because they are not the felled tree's: a vine joins them to a
  /// tree that stays, or they were held up through leaves that go. Leaves that no log held up
  /// before stop nothing.
  private void requireCrownsHeld(Set<ForestCell> held) {
    for (ForestCell leaf : leavesNearCleared()) {
      // The structure answers for its own leaves, which `block` reads as air.
      if (!held.contains(leaf)
          && Forest.leaf(block(leaf.x(), leaf.y(), leaf.z()))
          && !logHolds(leaf, cleared)
          && logHolds(leaf, Set.of())
          && !persistent(leaf)) {
        throw refuse(
            "Clearing here would leave the leaves at X "
                + leaf.x()
                + ", Y "
                + leaf.y()
                + ", Z "
                + leaf.z()
                + " with no log to hold them up. They stay, and what holds them up is felled here."
                + " Details: crown loses its last log.",
            leaf);
      }
    }
  }

  /// The leaves that stay within six steps of a removed log or leaf, through leaves that stay. The
  /// removals can take the log of no others: a path that holds a leaf up runs through leaves to a
  /// log, so a removed plant or vine was on none. A cut must see every one of these leaves, so it
  /// stops where the capture misses one of these cells.
  private NavigableSet<ForestCell> leavesNearCleared() {
    var frontier = new ArrayDeque<ForestCell>();
    for (ForestCell position : cleared) {
      String block = Objects.requireNonNull(standing(position));
      if (Forest.leaf(block) || Forest.supportsLeaves(block)) {
        frontier.add(position);
      }
    }
    var leaves = new TreeSet<ForestCell>();
    for (int step = 0; step < Forest.LEAF_SUPPORT_DISTANCE; step++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        ForestCell from = frontier.remove();
        for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
          ForestCell next = from.step(direction);
          if (cleared.contains(next)) {
            continue;
          }
          String block =
              crowns == Crowns.CUT ? captured(next.x(), next.y(), next.z()) : standing(next);
          if (block != null && Forest.leaf(block) && leaves.add(next)) {
            frontier.add(next);
          }
        }
      }
    }
    return leaves;
  }

  private boolean logHolds(ForestCell leaf, Set<ForestCell> gone) {
    return support(leaf, gone).isHeld();
  }

  /// The support of a leaf once the blocks in `gone` are removed. The structure's own blocks count
  /// too, since felling leaves them where they stand.
  private Forest.Support support(ForestCell leaf, Set<ForestCell> gone) {
    return Forest.support(leaf, at -> gone.contains(at) ? Ground.AIR : standing(at));
  }

  /// The block that stands at a cell, the structure's own included, or null where the capture
  /// misses it.
  private @Nullable String standing(ForestCell position) {
    try {
      return world.block(position.x(), position.y(), position.z());
    } catch (IllegalStateException unknown) {
      return null;
    }
  }

  /// Whether a player placed a leaf, which the game then never lets decay.
  private boolean persistent(ForestCell position) {
    return Forest.persistent(state(position));
  }

  /// Takes what the trees that stay have in the cells to clear, which is leaves and vines.
  private void cutCrowns() {
    for (ForestCell position : needed) {
      if (obstructs(position) && !cleared.contains(position)) {
        String obstacle = obstacleToCut(position);
        if (obstacle != null) {
          String part =
              Forest.leaf(block(position.x(), position.y(), position.z())) ? "leaves" : "vine";
          throw refuseCut(
              "The "
                  + part
                  + " at "
                  + position.coordinates()
                  + " cannot be cut from the cells to clear, because "
                  + obstacle
                  + ".",
              "crown cannot be cut",
              position);
        }
        cleared.add(position);
      }
    }
  }

  /// Takes the leaves that the removals so far leave to decay. They are all judged before any is
  /// added, since removing one strands no other.
  private void cutStrandedLeaves() {
    var stranded = new ArrayList<ForestCell>();
    for (ForestCell leaf : leavesNearCleared()) {
      if (!stranded(leaf)) {
        continue;
      }
      String obstacle = obstacleToCut(leaf);
      if (obstacle != null) {
        throw refuseCut(
            "The cut would leave the leaves at "
                + leaf.coordinates()
                + " to decay and cannot remove them, because "
                + obstacle
                + ".",
            "stranded leaves cannot be removed",
            leaf);
      }
      stranded.add(leaf);
    }
    cleared.addAll(stranded);
  }

  /// Whether a leaf has a log now and would have none after the removals. A leaf that no log held
  /// before is left as it is.
  private boolean stranded(ForestCell leaf) {
    // The structure answers for its own leaves, which `block` reads as air.
    if (!Forest.leaf(block(leaf.x(), leaf.y(), leaf.z()))) {
      return false;
    }
    Forest.Support after = support(leaf, cleared);
    // A leaf that no captured log held before is left, even where a cell past the capture could
    // hold it. leavesNearCleared has refused every path from a removed block to such a cell, so
    // the removals are on no path to it, and what may hold the leaf there holds it still.
    if (after.isHeld() || persistent(leaf) || !logHolds(leaf, Set.of())) {
      return false;
    }
    if (after.missed().isPresent()) {
      throw refuseCut(
          "The cut cannot tell whether a log holds up the leaves at "
              + leaf.coordinates()
              + ", because the ground capture is missing a block near them.",
          "leaf support past the capture",
          leaf);
    }
    return true;
  }

  /// Why a leaf or vine of a tree that stays cannot be removed, or null.
  private @Nullable String obstacleToCut(ForestCell position) {
    if (persistent(position)) {
      return "a player placed that block (persistent=true)";
    }
    if (!Ground.contains(bounds, position.x(), position.y(), position.z())) {
      return "that cell is outside Site bounds";
    }
    if (!writable(position)) {
      return "that cell is in a protection";
    }
    if (wet(position)) {
      return "that block holds or touches water";
    }
    return forest.treeByCell.containsKey(position) ? null : "no trunk was found for that block";
  }

  /// A refusal at a crown, which names the trunk of the standing tree that holds it up, or else of
  /// the one that it belongs to.
  private Refusal refuseCut(String reason, String details, ForestCell position) {
    Tree owner = forest.treeByCell.get(position);
    String tree =
        forest
            .holderOf(position, felled, this::standing)
            .map(holder -> trunkAt(holder) + " holds them up.")
            .orElseGet(() ->
                owner == null || felled.contains(owner)
                    ? ""
                    : " That block belongs to the tree with its trunk at "
                        + owner.root.coordinates()
                        + ".");
    return refuse(reason + tree + " Details: " + details + ".", position);
  }

  private static String trunkAt(Tree tree) {
    return " The tree with its trunk at " + tree.root.coordinates();
  }

  private boolean untouchable(ForestCell position) {
    return !writable(position) || wet(position);
  }

  /// Takes each plant that is in a cell to clear and belongs to no tree, whole.
  private void takePlants() {
    for (var entry : forest.capturedVegetation.entrySet()) {
      ForestCell position = entry.getKey();
      if (forest.treeByCell.containsKey(position) || !obstructs(position)) {
        continue;
      }
      if (crown(entry.getValue())) {
        throw refuse(
            "These leaves or vines cannot be cleared, because no trunk of theirs was found."
                + " Details: cannot remove crown without captured trunk.",
            position);
      }
      var plant = new ArrayList<ForestCell>();
      plant.add(position);
      plant.addAll(Landscape.restOfPlant(position, this::state));
      for (ForestCell part : plant) {
        if (!writable(part)) {
          throw refuse(
              "Clearing this plant would reach outside Site bounds or into a protection.", part);
        }
        if (wet(part)) {
          throw refuse("This plant holds or touches water, so it cannot be cleared.", part);
        }
        cleared.add(part);
      }
    }
  }

  private void requireAllTaken() {
    for (ForestCell position : needed) {
      if (obstructs(position) && !cleared.contains(position)) {
        // Felling keeps nothing else in a cell to clear, so a tree that stays holds this leaf.
        Tree holder =
            forest.holderOf(position, felled, forest.capturedVegetation::get).orElseThrow();
        throw refuse(
            "A standing tree holds up the leaves at "
                + position.coordinates()
                + ", so they stay. Its trunk is at "
                + holder.root.coordinates()
                + ". Details: supported leaves in a cell to clear.",
            position);
      }
    }
  }

  private List<Clear> clears() {
    var clears = new ArrayList<Clear>(cleared.size());
    for (ForestCell position : cleared) {
      var at = new Position(position.x(), position.y(), position.z());
      clears.add(new Clear(at, state(position)));
    }
    return List.copyOf(clears);
  }

  private boolean writable(ForestCell position) {
    if (!Ground.contains(bounds, position.x(), position.y(), position.z())) {
      return false;
    }
    for (Box box : protections) {
      if (Ground.contains(box, position.x(), position.y(), position.z())) {
        return false;
      }
    }
    return true;
  }

  /// Water at a block, in it or, for a block that can be waterlogged, against one of its faces.
  private boolean wet(ForestCell position) {
    BlockState state = state(position);
    if (Ground.fluid(state.block()) || "true".equals(state.properties().get("waterlogged"))) {
      return true;
    }
    if (!VanillaTraits.WATERLOGGABLE.contains(shortId(state.block()))) {
      return false;
    }
    for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
      ForestCell next = position.step(direction);
      if (Ground.fluid(block(next.x(), next.y(), next.z()))) {
        return true;
      }
    }
    return false;
  }

  private boolean inReach(ForestCell position) {
    return Ground.contains(bounds, position.x(), position.y(), position.z())
        && columnsRead.computeIfAbsent(
            key(position.x(), position.z()),
            _ -> nearNeeded(position.x(), position.z(), READ_REACH));
  }

  /// Column keys sort by X, then Z, so each X in reach is one range of them.
  private boolean nearNeeded(int x, int z, int reach) {
    for (int nearX = x - reach; nearX <= x + reach; nearX++) {
      Long column = neededColumns.ceiling(key(nearX, z - reach));
      if (column != null && column <= key(nearX, z + reach)) {
        return true;
      }
    }
    return false;
  }

  private String block(int x, int y, int z) {
    String captured = captured(x, y, z);
    return own.test(new Position(x, y, z)) ? Ground.AIR : captured;
  }

  /// The exact captured state, which the solve records as one of its inputs.
  private BlockState state(ForestCell position) {
    int x = position.x();
    int y = position.y();
    int z = position.z();
    captured(x, y, z);
    return own.test(new Position(x, y, z)) ? AIR : world.blockState(x, y, z);
  }

  /// Read before `own` is asked, so that a test of the caller's which reads the capture too is
  /// never asked about a cell that the capture misses.
  private String captured(int x, int y, int z) {
    try {
      return world.block(x, y, z);
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to clear vegetation. Details: "
              + unknown.getMessage(),
          cell(x, y, z));
    }
  }

  /// As [#block], but null where the capture misses a cell that nothing has to be read from, and
  /// past the columns that a tree in reach can lie in.
  private @Nullable String peek(int x, int y, int z) {
    if (!columnsPeeked.computeIfAbsent(key(x, z), _ -> nearNeeded(x, z, READ_REACH + 1))) {
      return null;
    }
    try {
      world.block(x, y, z);
    } catch (IllegalStateException unknown) {
      return null;
    }
    return block(x, y, z);
  }

  private static Refusal refuse(String reason, ForestCell position) {
    return new Refusal(reason, cell(position.x(), position.y(), position.z()));
  }

  private Forest.Blocks forestBlocks() {
    return new Forest.Blocks() {
      @Override
      public String read(int x, int y, int z) {
        return block(x, y, z);
      }

      @Override
      public @Nullable String peek(int x, int y, int z) {
        return VegetationClearing.this.peek(x, y, z);
      }

      @Override
      public @Nullable String present(int x, int y, int z) {
        return VegetationClearing.this.standing(new ForestCell(x, y, z));
      }

      @Override
      public boolean isGround(String id) {
        var kind = ground.kindOf(new BlockState(id, Map.of()));
        return kind == NaturalGround.Kind.ROCK || kind == NaturalGround.Kind.SOIL;
      }

      @Override
      public boolean holdsData(int x, int y, int z, String id) {
        return !Ground.air(id)
            && (VanillaTraits.BLOCK_ENTITY.contains(shortId(id)) || world.hasBlockEntity(x, y, z));
      }
    };
  }
}
