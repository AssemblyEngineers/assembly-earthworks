package earthworks.authoring;

import static earthworks.authoring.Ground.shortId;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Collects captured vegetation, then partitions it once into trunks and their assigned crowns.
final class Forest {
  static final int FACE_NEIGHBOURS = 6;
  static final int LEAF_SUPPORT_DISTANCE = 6;
  static final int DOWN = 4;
  static final int UP = 5;
  private static final List<String> SIDES = List.of("west", "east", "north", "south");
  static final int MAX_TREE_CELLS = 2_500;
  static final int MAX_CLEAR_REACH = 24;

  /// What a forest reads of the blocks around the vegetation that it captured.
  interface Blocks {
    /// The block ID at a cell, refusing a cell that the capture misses.
    String read(int x, int y, int z);

    /// The block ID at a cell, or null where the capture misses it.
    @Nullable String peek(int x, int y, int z);

    /// What stands at a cell, a caller's own block included, or null where the capture misses it.
    default @Nullable String present(int x, int y, int z) {
      return peek(x, y, z);
    }

    /// Whether a block is natural ground.
    boolean isGround(String id);

    /// Whether the block that [#read] gave at a cell can hold data.
    default boolean holdsData(int x, int y, int z, String id) {
      return VanillaTraits.BLOCK_ENTITY.contains(shortId(id));
    }
  }

  /// Whether a log holds a leaf up, and the first cell on the way to one that the capture misses.
  record Support(boolean isHeld, Optional<ForestCell> missed) {}

  /// How a refusal to fell names what bounds the caller's work. `untouchable` ends just before the
  /// cell that the tree reaches.
  record Wording(String incomplete, String untouchable) {}

  /// A vegetation cell ordered by column first and height second.
  record ForestCell(int x, int y, int z) implements Comparable<ForestCell> {
    @Override
    public int compareTo(ForestCell other) {
      int byX = Integer.compare(x, other.x);
      if (byX != 0) {
        return byX;
      }
      int byZ = Integer.compare(z, other.z);
      return byZ == 0 ? Integer.compare(y, other.y) : byZ;
    }

    /// Steps to a face neighbour in west, east, north, south, down, up order.
    ForestCell step(int direction) {
      return switch (direction) {
        case 0 -> new ForestCell(x - 1, y, z);
        case 1 -> new ForestCell(x + 1, y, z);
        case 2 -> new ForestCell(x, y, z - 1);
        case 3 -> new ForestCell(x, y, z + 1);
        case DOWN -> new ForestCell(x, y - 1, z);
        case UP -> new ForestCell(x, y + 1, z);
        default ->
            throw new IllegalArgumentException("unknown vegetation face direction " + direction);
      };
    }

    /// The cell as a refusal names it.
    String coordinates() {
      return "X " + x + ", Y " + y + ", Z " + z;
    }

    ForestCell shift(int offsetX, int offsetY, int offsetZ) {
      return new ForestCell(x + offsetX, y + offsetY, z + offsetZ);
    }
  }

  /// Logs that touch face to face and are in more than one tree: those that a caller felled before,
  /// and those added to them since.
  record Parted(List<ForestCell> added, List<ForestCell> felled) {}

  /// A trunk and its limbs, their crown, and any evidence that makes it unsafe to move.
  static final class Tree {
    private final List<ForestCell> logs = new ArrayList<>();
    private final List<ForestCell> crown = new ArrayList<>();

    /// The lowest log by Y, with ties ordered by signed x then z.
    ForestCell root;

    private Tree(ForestCell root) {
      this.root = root;
    }

    boolean incomplete;
    boolean containsData;
    private final Set<String> missingSides = new LinkedHashSet<>();

    /// Logs added against this tree since it was felled, which are no part of it.
    private final Set<ForestCell> addedSince = new HashSet<>();

    /// Whether this tree is what was added against a felled one.
    private boolean isAddition;

    private @Nullable List<ForestCell> cells;

    /// The trunk alone, without the crown.
    List<ForestCell> logs() {
      return Collections.unmodifiableList(logs);
    }

    /// The read-only trunk followed by crown, available after partitioning.
    List<ForestCell> cells() {
      return Objects.requireNonNull(cells);
    }
  }

  private final Blocks blocks;

  /// Captured block IDs include unowned plants as well as tree cells.
  final NavigableMap<ForestCell, String> capturedVegetation = new TreeMap<>();

  /// Ownership covers each same-ID trunk and the leaves or vines assigned to it.
  final NavigableMap<ForestCell, Tree> treeByCell = new TreeMap<>();

  final List<Tree> trees = new ArrayList<>();
  final List<Parted> parted = new ArrayList<>();
  final Set<ForestCell> attachedData = new HashSet<>();

  Forest(Blocks blocks) {
    this.blocks = blocks;
  }

  static boolean log(String id) {
    return VanillaTraits.LOG.contains(shortId(id));
  }

  static boolean leaf(String id) {
    return VanillaTraits.LEAVES.contains(shortId(id));
  }

  /// Whether a player placed a leaf, which the game then never lets decay.
  static boolean persistent(BlockState state) {
    return "true".equals(state.properties().get("persistent"));
  }

  static boolean vanillaLeaf(String id) {
    return id.startsWith("minecraft:") && leaf(id);
  }

  /// Whether a block holds leaves up as a log does, which wood, stripped logs and stems do too.
  static boolean supportsLeaves(String block) {
    return block.startsWith("minecraft:") && LeafWriteStates.supportLog(shortId(block));
  }

  /// The leaves within the support distance of a cell, counted through leaves. A change at the cell
  /// can take the hold from no other leaf. `blocks` is that of [#support].
  static List<ForestCell> leavesAround(
      ForestCell cell, Function<ForestCell, @Nullable String> blocks) {
    var found = new ArrayList<ForestCell>();
    var seen = new HashSet<>(List.of(cell));
    var frontier = List.of(cell);
    for (int step = 0; step < LEAF_SUPPORT_DISTANCE; step++) {
      var reached = new ArrayList<ForestCell>();
      for (var from : frontier) {
        for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
          var next = from.step(direction);
          String block = blocks.apply(next);
          if (block != null && leaf(block) && seen.add(next)) {
            reached.add(next);
          }
        }
      }
      found.addAll(reached);
      frontier = reached;
    }
    return found;
  }

  /// Whether a log holds a leaf up by the Engine's rule: within six steps through leaves. `blocks`
  /// gives the block ID that stands at a cell, or null where the capture misses it. A miss says
  /// nothing about a log there, so a leaf that no captured log holds may still be held where
  /// [Support#missed] names a cell.
  static Support support(ForestCell leaf, Function<ForestCell, @Nullable String> blocks) {
    var frontier = new ArrayDeque<>(List.of(leaf));
    var seen = new HashSet<>(List.of(leaf));
    ForestCell missed = null;
    for (int step = 0; step < LEAF_SUPPORT_DISTANCE; step++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        ForestCell from = frontier.remove();
        for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
          ForestCell next = from.step(direction);
          String block = blocks.apply(next);
          if (block == null) {
            missed = missed == null ? next : missed;
          } else if (supportsLeaves(block)) {
            return new Support(true, Optional.empty());
          } else if (leaf(block) && seen.add(next)) {
            frontier.add(next);
          }
        }
      }
    }
    return new Support(false, Optional.ofNullable(missed));
  }

  /// Only these tree blocks have known normalization in the pinned vanilla registry.
  static boolean vanillaTreeBlock(String id) {
    return id.startsWith("minecraft:") && (log(id) || leaf(id));
  }

  static boolean crown(String id) {
    return leaf(id) || id.equals("minecraft:vine");
  }

  static boolean foliage(String id) {
    return VanillaTraits.FOLIAGE.contains(shortId(id));
  }

  static boolean organism(String id) {
    return log(id) || crown(id) || foliage(id);
  }

  /// Records vegetation before the one partition pass; later queries use that fixed capture.
  void capture(int x, int y, int z, String id) {
    if (organism(id)) {
      capturedVegetation.put(new ForestCell(x, y, z), id);
    }
  }

  /// Claims trunks first so leaf traversal cannot join neighbouring trees. `placedByHand` tells
  /// whether a player placed the leaf at a cell, which shows no limb of a tree.
  void partition(Predicate<ForestCell> placedByHand) {
    partition(placedByHand, SlantingTrunks.Felled.NONE);
  }

  /// [#partition] for a caller with a history of what it has felled.
  void partition(Predicate<ForestCell> placedByHand, SlantingTrunks.Felled felled) {
    for (var entry : capturedVegetation.entrySet()) {
      ForestCell seed = entry.getKey();
      String species = entry.getValue();
      if (log(species) && !treeByCell.containsKey(seed)) {
        trees.add(collectTrunk(seed, species));
      }
    }

    SlantingTrunks.join(this, blocks, placedByHand, felled);
    assignCrowns();
    for (Tree tree : trees) {
      var cells = new ArrayList<ForestCell>(tree.logs.size() + tree.crown.size());
      for (ForestCell log : tree.logs) {
        cells.add(log);
      }
      for (ForestCell part : tree.crown) {
        cells.add(part);
      }
      tree.cells = Collections.unmodifiableList(cells);
    }
  }

  /// Moves a limb into the trunk that it grew from, which keeps its own root.
  void absorb(Tree trunk, Tree limb) {
    for (ForestCell log : limb.logs) {
      treeByCell.put(log, trunk);
      trunk.logs.add(log);
    }
    trees.remove(limb);
  }

  /// Moves logs of a tree into a tree of their own, next in the order, and returns it. A tree that
  /// keeps no log goes.
  Tree part(Tree tree, Set<ForestCell> logs) {
    var moved = tree.logs.stream().filter(logs::contains).toList();
    var apart = new Tree(lowest(moved));
    for (ForestCell log : moved) {
      apart.logs.add(log);
      treeByCell.put(log, apart);
    }
    trees.add(trees.indexOf(tree) + 1, apart);

    tree.logs.removeAll(logs);
    if (tree.logs.isEmpty()) {
      trees.remove(tree);
    } else {
      tree.root = lowest(tree.logs);
    }
    return apart;
  }

  /// Notes what [#part] took apart, once the felled logs are in the trees that they belong to. The
  /// capture holds every felled log, and may miss some of those added.
  void recordParted(Collection<ForestCell> added, List<ForestCell> felled) {
    var record = new Parted(List.copyOf(added), felled);
    parted.add(record);
    record.felled().stream()
        .map(treeByCell::get)
        .distinct()
        .forEach(tree -> tree.addedSince.addAll(record.added()));
    for (ForestCell log : record.added()) {
      Tree tree = treeByCell.get(log);
      if (tree != null) {
        tree.isAddition = true;
      }
    }
  }

  private static ForestCell lowest(List<ForestCell> logs) {
    return Collections.min(
        logs, Comparator.comparingInt(ForestCell::y).thenComparing(Comparator.naturalOrder()));
  }

  /// Floods face-connected logs of the same species to find the lowest root log.
  private Tree collectTrunk(ForestCell seed, String species) {
    var tree = new Tree(seed);
    tree.logs.add(seed);
    treeByCell.put(seed, tree);

    for (int i = 0; i < tree.logs.size(); i++) {
      ForestCell log = tree.logs.get(i);
      if (log.y < tree.root.y || log.y == tree.root.y && log.compareTo(tree.root) < 0) {
        tree.root = log;
      }
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell neighbour = log.step(direction);
        if (species.equals(capturedVegetation.get(neighbour))
            && treeByCell.putIfAbsent(neighbour, tree) == null) {
          tree.logs.add(neighbour);
        }
      }
    }
    return tree;
  }

  /// What was added against a felled tree claims only the crown that no other trunk reaches. A leaf
  /// that the history still shows beside it is the felled tree's, and must not fell it.
  private void assignCrowns() {
    claimCrowns(trees.stream().filter(tree -> !tree.isAddition).toList());
    claimCrowns(trees.stream().filter(tree -> tree.isAddition).toList());
  }

  /// Uses a shared breadth-first frontier so the nearest of the trunks first claims a crown cell.
  ///
  /// Equal distances go to the first claim: trunks enter in their canonical seed order, logs in
  /// each trunk's discovery order, and both floods visit faces in `step` order.
  private void claimCrowns(List<Tree> claiming) {
    var frontier = new ArrayDeque<ForestCell>();
    for (var tree : claiming) {
      frontier.addAll(tree.logs);
    }

    while (!frontier.isEmpty()) {
      ForestCell cell = frontier.remove();
      // Every cell on the frontier has its tree already.
      Tree tree = Objects.requireNonNull(treeByCell.get(cell));
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell neighbour = cell.step(direction);
        String block = capturedVegetation.get(neighbour);
        if (block == null) {
          inspectFringe(tree, neighbour, direction);
        } else if (crown(block) && treeByCell.putIfAbsent(neighbour, tree) == null) {
          tree.crown.add(neighbour);
          frontier.add(neighbour);
        }
      }
    }
  }

  /// A missing horizontal neighbor may continue the tree. Only felling or copying needs the whole
  /// tree, so record the gap here and let the caller decide whether it matters.
  private void inspectFringe(Tree tree, ForestCell neighbour, int direction) {
    String block =
        direction < DOWN
            ? blocks.peek(neighbour.x, neighbour.y, neighbour.z)
            : blocks.read(neighbour.x, neighbour.y, neighbour.z);
    if (block == null) {
      tree.incomplete = true;
      tree.missingSides.add(SIDES.get(direction));
      return;
    }
    if (crown(block) || log(block) && !tree.addedSince.contains(neighbour)) {
      tree.incomplete = true;
    }
    if (blocks.holdsData(neighbour.x, neighbour.y, neighbour.z, block)) {
      tree.containsData = true;
      attachedData.add(neighbour);
    }
  }

  /// Why a tree cannot be felled, or null. Only the cells that would go are judged, not the leaves
  /// in `supported`, which stay. A tree that has to be felled is measured from the columns that it
  /// obstructs, and one that is felled by choice, which has none, from its root.
  static @Nullable String refusalToFell(
      Tree tree,
      Set<ForestCell> supported,
      @Nullable Set<Long> obstructionColumns,
      Predicate<ForestCell> untouchable,
      Wording wording) {
    if (tree.incomplete) {
      if (tree.missingSides.isEmpty()) {
        return wording.incomplete();
      }
      return wording.incomplete()
          + " Capture more chunks to the "
          + String.join(", ", tree.missingSides)
          + ".";
    }
    if (tree.containsData) {
      return "Clearing this tree could disturb a block that can hold data."
          + " Details: tree contains data-capable block.";
    }
    int treeCells = tree.cells().size();
    if (treeCells > MAX_TREE_CELLS) {
      return "This tree is too large to clear safely. Details: tree exceeds "
          + MAX_TREE_CELLS
          + " cells; captured "
          + treeCells
          + ".";
    }

    for (ForestCell position : tree.cells()) {
      if (supported.contains(position)) {
        continue;
      }
      if (untouchable.test(position)) {
        return wording.untouchable() + position.coordinates() + ".";
      }
      long reach = excessReach(position, tree.root, obstructionColumns);
      if (reach > MAX_CLEAR_REACH) {
        String origin = obstructionColumns == null ? "its root" : "the nearest obstructed column";
        return "This tree reaches too far to clear safely. Details: tree reaches "
            + reach
            + " columns from "
            + origin
            + " at "
            + position.coordinates()
            + "; maximum reach is "
            + MAX_CLEAR_REACH
            + ".";
      }
    }
    return null;
  }

  /// Returns the nearest reach on failure, or an in-range value as soon as one is found.
  ///
  /// A mandatory felling is justified only near the work it obstructs. Optional clearing has no
  /// obstruction to anchor that limit, so it must stay within reach of the root.
  private static long excessReach(
      ForestCell position, ForestCell root, @Nullable Set<Long> obstructionColumns) {
    if (obstructionColumns == null) {
      return columnDistance(position, root.x(), root.z());
    }
    long nearest = Long.MAX_VALUE;
    for (long key : obstructionColumns) {
      int x = (int) (key >> 32);
      int z = (int) key ^ Integer.MIN_VALUE;
      long distance = columnDistance(position, x, z);
      if (distance <= MAX_CLEAR_REACH) {
        return distance;
      }
      nearest = Math.min(nearest, distance);
    }
    return nearest;
  }

  private static long columnDistance(ForestCell position, int x, int z) {
    long distanceX = Math.abs((long) position.x() - x);
    long distanceZ = Math.abs((long) position.z() - z);
    return Math.max(distanceX, distanceZ);
  }

  /// Preserves leaves within six leaf steps of any retained log, regardless of crown ownership.
  Set<ForestCell> protectedLeaves(Set<Tree> removed) {
    var frontier = new ArrayDeque<ForestCell>();
    for (var tree : trees) {
      if (!removed.contains(tree)) {
        frontier.addAll(tree.logs);
      }
    }
    return supportedLeaves(frontier, null);
  }

  /// The tree that holds a leaf up among those that stay: the one with a log the fewest leaf steps
  /// away, and of those the one whose root comes first by X, then Z, then Y. A refusal names it, so
  /// the choice must not depend on the order of a set. `blocks` gives the block ID that a path
  /// meets at a cell, or null. Empty for a cell that holds no leaf, and where no such tree has a
  /// log within six steps.
  Optional<Tree> holderOf(
      ForestCell leaf, Set<Tree> removed, Function<ForestCell, @Nullable String> blocks) {
    String start = blocks.apply(leaf);
    if (start == null || !leaf(start)) {
      return Optional.empty();
    }
    var frontier = new ArrayDeque<>(List.of(leaf));
    var seen = new HashSet<>(List.of(leaf));
    for (int step = 0; step < LEAF_SUPPORT_DISTANCE; step++) {
      var holders = new TreeMap<ForestCell, Tree>();
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        ForestCell from = frontier.remove();
        for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
          ForestCell next = from.step(direction);
          Tree tree = treeByCell.get(next);
          String block = blocks.apply(next);
          if (tree != null
              && log(Objects.requireNonNull(capturedVegetation.get(next)))
              && !removed.contains(tree)) {
            holders.put(tree.root, tree);
          } else if (block != null && leaf(block) && seen.add(next)) {
            frontier.add(next);
          }
        }
      }
      if (!holders.isEmpty()) {
        return Optional.of(holders.firstEntry().getValue());
      }
    }
    return Optional.empty();
  }

  /// Refuses a partial copy when any assigned crown cell lacks support from its own trunk.
  boolean hasWholeCrown(Tree tree) {
    if (tree.crown.isEmpty()) {
      return true;
    }
    var frontier = new ArrayDeque<>(tree.logs);
    return supportedLeaves(frontier, tree).size() == tree.crown.size();
  }

  /// Follows at most six face-connected leaf steps from the supplied logs.
  ///
  /// An assigned crown limits traversal to that tree's leaves; `null` permits any captured leaf for
  /// clearance, since a different retained trunk can support it.
  private Set<ForestCell> supportedLeaves(
      ArrayDeque<ForestCell> frontier, @Nullable Tree assignedCrown) {
    var supported = new HashSet<ForestCell>();

    for (int step = 0; step < LEAF_SUPPORT_DISTANCE; step++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        ForestCell cell = frontier.remove();
        for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
          ForestCell neighbour = cell.step(direction);
          String block = capturedVegetation.get(neighbour);
          if (block != null
              && leaf(block)
              && (assignedCrown == null || treeByCell.get(neighbour) == assignedCrown)
              && supported.add(neighbour)) {
            frontier.add(neighbour);
          }
        }
      }
    }
    return supported;
  }
}
