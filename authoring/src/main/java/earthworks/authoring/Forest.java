package earthworks.authoring;

import static earthworks.authoring.Ground.shortId;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/// Collects captured vegetation, then partitions it once into trunks and their assigned crowns.
final class Forest {
  static final int FACE_NEIGHBOURS = 6;
  static final int LEAF_SUPPORT_DISTANCE = 6;
  static final int UP = 5;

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
        case 4 -> new ForestCell(x, y - 1, z);
        case UP -> new ForestCell(x, y + 1, z);
        default ->
            throw new IllegalArgumentException("unknown vegetation face direction " + direction);
      };
    }

    ForestCell shift(int offsetX, int offsetY, int offsetZ) {
      return new ForestCell(x + offsetX, y + offsetY, z + offsetZ);
    }
  }

  /// A connected trunk with its assigned crown and any evidence that makes it unsafe to move.
  static final class Tree {
    private final List<ForestCell> logs = new ArrayList<>();
    private final List<ForestCell> crown = new ArrayList<>();

    /// The lowest log by Y, with ties ordered by signed x then z.
    ForestCell root;

    boolean incomplete;
    boolean containsData;

    private List<ForestCell> cells;

    /// The read-only trunk followed by crown, available after partitioning.
    List<ForestCell> cells() {
      return cells;
    }
  }

  final Ground surveyedGround;

  /// Captured block IDs include unowned plants as well as tree cells.
  final NavigableMap<ForestCell, String> capturedVegetation = new TreeMap<>();

  /// Ownership covers each connected same-ID trunk and the leaves or vines assigned to it.
  final NavigableMap<ForestCell, Tree> treeByCell = new TreeMap<>();

  final List<Tree> trees = new ArrayList<>();
  final Set<ForestCell> attachedData = new HashSet<>();

  Forest(Ground ground) {
    surveyedGround = ground;
  }

  static boolean log(String id) {
    return VanillaTraits.LOG.contains(shortId(id));
  }

  static boolean leaf(String id) {
    return VanillaTraits.LEAVES.contains(shortId(id));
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

  /// Claims trunks first so leaf traversal cannot join neighbouring trees.
  void partition() {
    for (var entry : capturedVegetation.entrySet()) {
      ForestCell seed = entry.getKey();
      String species = entry.getValue();
      if (log(species) && !treeByCell.containsKey(seed)) {
        trees.add(collectTrunk(seed, species));
      }
    }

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

  /// Floods face-connected logs of the same species to find the lowest root log.
  private Tree collectTrunk(ForestCell seed, String species) {
    var tree = new Tree();
    tree.root = seed;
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

  /// Uses a shared breadth-first frontier so the nearest captured trunk first claims a crown cell.
  ///
  /// Equal distances go to the first claim: trunks enter in their canonical seed order, logs in
  /// each trunk's discovery order, and both floods visit faces in `step` order.
  private void assignCrowns() {
    var frontier = new ArrayDeque<ForestCell>();
    for (var tree : trees) {
      frontier.addAll(tree.logs);
    }

    while (!frontier.isEmpty()) {
      ForestCell cell = frontier.remove();
      Tree tree = treeByCell.get(cell);
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell neighbour = cell.step(direction);
        String block = capturedVegetation.get(neighbour);
        if (block == null) {
          inspectFringe(tree, neighbour);
        } else if (crown(block) && treeByCell.putIfAbsent(neighbour, tree) == null) {
          tree.crown.add(neighbour);
          frontier.add(neighbour);
        }
      }
    }
  }

  /// Detects vegetation outside the capture and data-bearing neighbours that make copying unsafe.
  private void inspectFringe(Tree tree, ForestCell neighbour) {
    String block = surveyedGround.read(neighbour.x, neighbour.y, neighbour.z);
    if (log(block) || crown(block)) {
      tree.incomplete = true;
    }
    if (VanillaTraits.BLOCK_ENTITY.contains(shortId(block))) {
      tree.containsData = true;
      attachedData.add(neighbour);
    }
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
  private Set<ForestCell> supportedLeaves(ArrayDeque<ForestCell> frontier, Tree assignedCrown) {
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
