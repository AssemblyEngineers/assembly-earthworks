package earthworks.authoring;

import static earthworks.authoring.Forest.DOWN;
import static earthworks.authoring.Forest.FACE_NEIGHBOURS;
import static earthworks.authoring.Ground.air;
import static earthworks.authoring.Ground.fluid;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.Forest.Tree;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/// Joins to a trunk the parts of it that touch it only over an edge or a corner, as the steps of an
/// acacia do.
///
/// Logs of one kind that touch face to face are one piece. A piece with a log on something solid
/// stands by itself, so two trees that stand corner to corner stay two. Any other piece is a limb
/// of the standing piece that leads to it by steps that go up or stay level, as the game grows
/// them, where the limb looks grown: no built block touches it, and a leaf of its kind that no
/// player placed is beside it, or beside a limb further along from it.
///
/// Where two standing pieces lead to one limb, neither takes it, so that felling a tree does not
/// take what may be its neighbor's.
final class SlantingTrunks {
  /// The leaves of each kind of log that the game grows on a slant. Cherry branches run along
  /// faces, and birch and spruce trunks stand upright, so those kinds are left out.
  private static final Map<String, Set<String>> LEAVES_BY_LOG =
      Map.of(
          "acacia_log", Set.of("acacia_leaves"),
          "dark_oak_log", Set.of("dark_oak_leaves"),
          "jungle_log", Set.of("jungle_leaves"),
          "mangrove_log", Set.of("mangrove_leaves"),
          "oak_log", Set.of("oak_leaves", "azalea_leaves", "flowering_azalea_leaves"));

  /// Blocks that are no vegetation or natural ground, and still grow where these trees do.
  private static final Set<String> GROWN_BESIDE_TREES =
      Set.of(
          "bee_nest",
          "brown_mushroom_block",
          "cocoa",
          "mangrove_propagule",
          "mangrove_roots",
          "moss_block",
          "muddy_mangrove_roots",
          "mushroom_stem",
          "red_mushroom_block");

  private static final Set<String> ROOTS =
      Set.of("minecraft:mangrove_roots", "minecraft:muddy_mangrove_roots");

  /// The offsets to the cells that share only an edge or a corner with a cell, as X, Y and Z.
  private static final List<int[]> SLANTS = slants();

  /// One piece of a kind that grows on a slant.
  private static final class Piece {
    final String species;

    /// Null for a piece that the capture does not hold.
    final Tree tree;

    final NavigableSet<ForestCell> logs = new TreeSet<>();

    /// The pieces that a step up or level leads to, over an edge or a corner.
    final List<Piece> steps = new ArrayList<>();

    /// For a limb that one standing piece alone leads to, that piece. Null otherwise.
    Piece trunk;

    Piece(String species, Tree tree) {
      this.species = species;
      this.tree = tree;
    }
  }

  private final Forest forest;
  private final Forest.Blocks blocks;
  private final Predicate<ForestCell> placedByHand;
  private final List<Piece> pieces = new ArrayList<>();
  private final Map<ForestCell, Piece> pieceByCell = new HashMap<>();
  private final Map<Piece, Boolean> standing = new HashMap<>();
  private final Map<Piece, Boolean> limbs = new HashMap<>();

  private SlantingTrunks(Forest forest, Forest.Blocks blocks, Predicate<ForestCell> placedByHand) {
    this.forest = forest;
    this.blocks = blocks;
    this.placedByHand = placedByHand;
  }

  /// Whether the game grows trunks or branches of this kind of log on a slant.
  static boolean grows(String block) {
    return block.startsWith("minecraft:") && LEAVES_BY_LOG.containsKey(shortId(block));
  }

  /// The cells that share only an edge or a corner with a cell, where the next step of a slanting
  /// trunk can stand.
  static List<ForestCell> around(ForestCell cell) {
    return SLANTS.stream().map(slant -> cell.shift(slant[0], slant[1], slant[2])).toList();
  }

  /// Moves the limbs of a forest's trunks into them. A trunk that goes on past the capture is
  /// marked incomplete. `placedByHand` tells whether a player placed the leaf at a cell.
  static void join(Forest forest, Forest.Blocks blocks, Predicate<ForestCell> placedByHand) {
    var trunks = new SlantingTrunks(forest, blocks, placedByHand);
    trunks.collectPieces();
    trunks.linkPieces();
    trunks.merge(trunks.claimLimbs());
  }

  /// The captured pieces, each followed past the capture as far as it goes there.
  private void collectPieces() {
    for (Tree tree : forest.trees) {
      String species = forest.capturedVegetation.get(tree.root);
      if (grows(species)) {
        var piece = new Piece(species, tree);
        tree.logs().forEach(log -> pieceByCell.put(log, piece));
        pieces.add(piece);
      }
    }
    for (Piece piece : pieces) {
      follow(piece, piece.tree.logs());
    }
  }

  /// Fills a piece with the logs of its kind that touch face to face, starting from `seeds`. It
  /// stops once the piece is too large to be felled in any case.
  private void follow(Piece piece, List<ForestCell> seeds) {
    var found = new ArrayList<>(seeds);
    piece.logs.addAll(seeds);
    for (int i = 0; i < found.size() && found.size() <= Forest.MAX_TREE_CELLS; i++) {
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell next = found.get(i).step(direction);
        if (piece.species.equals(peek(next)) && piece.logs.add(next)) {
          found.add(next);
          pieceByCell.putIfAbsent(next, piece);
        }
      }
    }
  }

  /// Links every captured piece with the pieces around it, and goes on from those past the capture
  /// that do not stand by themselves.
  private void linkPieces() {
    for (int i = 0; i < pieces.size(); i++) {
      Piece piece = pieces.get(i);
      if (piece.tree == null && stands(piece)) {
        continue;
      }
      for (ForestCell log : piece.logs) {
        for (ForestCell next : around(log)) {
          Piece other = pieceAt(next, piece.species);
          if (other != null && other != piece) {
            link(piece, log, other, next);
            link(other, next, piece, log);
          }
        }
      }
    }
  }

  private Piece pieceAt(ForestCell cell, String species) {
    Piece known = pieceByCell.get(cell);
    if (known != null) {
      return species.equals(known.species) ? known : null;
    }
    if (!species.equals(peek(cell))) {
      return null;
    }
    var piece = new Piece(species, null);
    pieceByCell.put(cell, piece);
    pieces.add(piece);
    follow(piece, List.of(cell));
    return piece;
  }

  /// Records the step between two pieces, unless it goes down.
  private static void link(Piece from, ForestCell at, Piece to, ForestCell next) {
    if (next.y() >= at.y()) {
      from.steps.add(to);
    }
  }

  /// Gives each limb that one standing piece leads to, and no other, to that piece.
  private List<Piece> claimLimbs() {
    var claimed = new ArrayList<Piece>();
    for (var reached : reach().entrySet()) {
      Set<Piece> trunks = reached.getValue();
      if (trunks.size() == 1) {
        reached.getKey().trunk = trunks.iterator().next();
        claimed.add(reached.getKey());
      }
    }
    return claimed;
  }

  /// Every limb that a standing piece leads to, nearest first, with the pieces that lead to it. It
  /// stops counting them at two, which is enough to leave the limb.
  private Map<Piece, Set<Piece>> reach() {
    var reached = new LinkedHashMap<Piece, Set<Piece>>();
    var frontier = new ArrayDeque<Piece>();
    for (Piece piece : pieces) {
      if (!piece.steps.isEmpty() && stands(piece)) {
        frontier.add(piece);
      }
    }
    while (!frontier.isEmpty()) {
      Piece from = frontier.remove();
      Set<Piece> trunks = stands(from) ? Set.of(from) : reached.get(from);
      for (Piece limb : from.steps) {
        if (!isLimb(limb)) {
          continue;
        }
        Set<Piece> known = reached.computeIfAbsent(limb, _ -> new HashSet<>());
        if (known.size() < 2 && known.addAll(trunks)) {
          frontier.add(limb);
        }
      }
    }
    return reached;
  }

  private boolean stands(Piece piece) {
    return standing.computeIfAbsent(piece, p -> restsOnSomething(p) || isHeldByRoots(p));
  }

  /// Air, water, leaves, vines and plants hold no log up. A cell that the capture misses may.
  private boolean restsOnSomething(Piece piece) {
    for (ForestCell log : piece.logs) {
      ForestCell below = log.step(DOWN);
      if (piece.logs.contains(below)) {
        continue;
      }
      String under = blocks.present(below.x(), below.y(), below.z());
      if (under == null
          || !(air(under) || fluid(under) || Forest.crown(under) || Forest.foliage(under))) {
        return true;
      }
    }
    return false;
  }

  /// A mangrove's trunk can start over air, held by the roots around it. A log with roots below it,
  /// straight or at a slant, stands.
  private boolean isHeldByRoots(Piece piece) {
    if (!shortId(piece.species).equals("mangrove_log")) {
      return false;
    }
    for (ForestCell log : piece.logs) {
      for (int x = -1; x <= 1; x++) {
        for (int z = -1; z <= 1; z++) {
          String under = blocks.present(log.x() + x, log.y() - 1, log.z() + z);
          if (under != null && ROOTS.contains(under)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /// Whether a piece can belong to a tree that reaches it over an edge or a corner.
  private boolean isLimb(Piece piece) {
    return limbs.computeIfAbsent(piece, limb -> !stands(limb) && !touchesBuiltBlock(limb));
  }

  private boolean touchesBuiltBlock(Piece piece) {
    for (ForestCell log : piece.logs) {
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell next = log.step(direction);
        String block = blocks.present(next.x(), next.y(), next.z());
        if (block != null && built(block)) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean built(String block) {
    return !(air(block)
        || fluid(block)
        || Forest.organism(block)
        || blocks.isGround(block)
        || GROWN_BESIDE_TREES.contains(shortId(block)));
  }

  private boolean hasGrownLeaf(Piece piece) {
    Set<String> leaves = LEAVES_BY_LOG.get(shortId(piece.species));
    for (ForestCell log : piece.logs) {
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell next = log.step(direction);
        String block = peek(next);
        if (block != null
            && block.startsWith("minecraft:")
            && leaves.contains(shortId(block))
            && !placedByHand.test(next)) {
          return true;
        }
      }
    }
    return false;
  }

  /// Drops the claimed limbs that lead to no leaves, then moves the rest into their trunks. A trunk
  /// of which a part is not captured cannot be felled whole.
  private void merge(List<Piece> claimed) {
    Set<Piece> leading = leadingToLeaves(claimed);
    for (Piece limb : claimed) {
      if (!leading.contains(limb)) {
        continue;
      }
      Tree trunk = limb.trunk.tree;
      if (trunk != null && limb.tree != null) {
        forest.absorb(trunk, limb.tree);
      } else if (trunk != null) {
        trunk.incomplete = true;
      } else if (limb.tree != null) {
        limb.tree.incomplete = true;
      }
    }
  }

  /// The claimed limbs that have a grown leaf beside them, or that a step leads from to such a limb
  /// of the same trunk. Without leaves, logs that touch a tree are more likely built.
  private Set<Piece> leadingToLeaves(List<Piece> claimed) {
    var leading = new HashSet<Piece>();
    claimed.stream().filter(this::hasGrownLeaf).forEach(leading::add);
    boolean hasGrown = true;
    while (hasGrown) {
      hasGrown = false;
      for (Piece limb : claimed.reversed()) {
        if (!leading.contains(limb)
            && limb.steps.stream()
                .anyMatch(next -> next.trunk == limb.trunk && leading.contains(next))) {
          leading.add(limb);
          hasGrown = true;
        }
      }
    }
    return leading;
  }

  private String peek(ForestCell cell) {
    return blocks.peek(cell.x(), cell.y(), cell.z());
  }

  private static List<int[]> slants() {
    var slants = new ArrayList<int[]>();
    for (int x = -1; x <= 1; x++) {
      for (int y = -1; y <= 1; y++) {
        for (int z = -1; z <= 1; z++) {
          if (Math.abs(x) + Math.abs(y) + Math.abs(z) > 1) {
            slants.add(new int[] {x, y, z});
          }
        }
      }
    }
    return List.copyOf(slants);
  }
}
