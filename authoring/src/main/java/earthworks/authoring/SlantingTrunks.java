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
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Joins to a trunk the parts of it that touch it only over an edge or a corner, as the steps of an
/// acacia do.
///
/// Logs of one kind that touch face to face are one piece. A piece with a log on something solid
/// stands by itself, so two trees that stand corner to corner stay two. Any other piece is a limb
/// of the standing piece that leads to it by steps that go up or stay level, as the game grows
/// them, where the limb looks grown: nothing that was built, no log of another kind and no rock or
/// soil touches it, and a leaf of its kind that no player placed is beside it, or beside a limb
/// further along from it. The standing piece takes it only where it looks like a trunk: what it
/// rests on spans at most two columns each way, or it is a mangrove on its roots, and nothing that
/// was built and no log of another kind touches it.
///
/// Where two standing pieces lead to one limb, neither takes it, so that felling a tree does not
/// take what may be its neighbor's. A log that somebody built stays in any case of doubt. A limb
/// that the caller has taken with its trunk before is the exception: it stays with that trunk, so
/// that solving again does not put it back. A piece that holds both logs that the caller took and
/// logs that it did not was added to since, so it takes no limb and is none.
///
/// A felled tree stays felled while any of it is in the way. So before the pieces are linked, the
/// logs that the caller felled of a trunk with limbs are parted from the logs added against them,
/// and read as they were. Else what was added would hide the way from the trunk to a limb, the
/// trunk would come back, and a later solve would take what was added for its trunk. That holds
/// while what was added stands: once it has been taken too, the history cannot tell it from the
/// tree.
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

  /// Ice counts as water to the ground, and still holds up what lies on it.
  private static final Set<String> ICE =
      Set.of(
          "minecraft:ice", "minecraft:packed_ice", "minecraft:blue_ice", "minecraft:frosted_ice");

  /// The offsets to the cells that share only an edge or a corner with a cell, as X, Y and Z.
  private static final List<int[]> SLANTS = slants();

  /// What a caller's history holds of the trees that it has felled. `took` tells whether the caller
  /// took the log at a cell and has not given it back, `isEmpty` whether no log of the tree stands
  /// now in such a cell, and `saved` gives the block ID that its history saved for a cell, or null
  /// where it saved none.
  record Felled(
      Predicate<ForestCell> took,
      Predicate<ForestCell> isEmpty,
      Function<ForestCell, @Nullable String> saved) {
    static final Felled NONE = new Felled(_ -> false, _ -> false, _ -> null);
  }

  /// One piece of a kind that grows on a slant.
  private static final class Piece {
    final String species;

    /// Null for a piece that the capture does not hold.
    final @Nullable Tree tree;

    final NavigableSet<ForestCell> logs = new TreeSet<>();

    /// The pieces that a step up or level leads to, over an edge or a corner.
    final List<Piece> steps = new ArrayList<>();

    /// For a limb that one standing piece alone leads to, that piece. Null otherwise.
    @Nullable Piece trunk;

    /// Whether the felled logs of a group were parted from those added to it, and this is one of
    /// the two sides. Neither takes a limb or is one, but what the caller felled with it before.
    boolean isParted;

    Piece(String species, @Nullable Tree tree) {
      this.species = species;
      this.tree = tree;
    }
  }

  private final Forest forest;
  private final Forest.Blocks blocks;
  private final Predicate<ForestCell> placedByHand;
  private final Felled felled;
  private final List<Piece> pieces = new ArrayList<>();
  private final Map<ForestCell, Piece> pieceByCell = new HashMap<>();
  private final Map<Piece, Boolean> standing = new HashMap<>();
  private final Map<Piece, Boolean> limbs = new HashMap<>();
  private final Map<Piece, Boolean> trunkShapes = new HashMap<>();

  private SlantingTrunks(
      Forest forest, Forest.Blocks blocks, Predicate<ForestCell> placedByHand, Felled felled) {
    this.forest = forest;
    this.blocks = blocks;
    this.placedByHand = placedByHand;
    this.felled = felled;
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
  static void join(
      Forest forest, Forest.Blocks blocks, Predicate<ForestCell> placedByHand, Felled felled) {
    var trunks = new SlantingTrunks(forest, blocks, placedByHand, felled);
    trunks.collectPieces();
    var parted = trunks.partFelled();
    trunks.linkPieces();
    var takenBefore = trunks.takenBefore(trunks.pieces);
    trunks.merge(trunks.claimLimbs(takenBefore), takenBefore.keySet());
    parted.forEach((added, felledParts) ->
        forest.recordParted(
            added.logs, felledParts.stream().flatMap(p -> p.logs.stream()).toList()));
  }

  /// The captured pieces, each followed past the capture as far as it goes there.
  private void collectPieces() {
    for (Tree tree : forest.trees) {
      String species = Objects.requireNonNull(forest.capturedVegetation.get(tree.root));
      if (grows(species)) {
        var piece = new Piece(species, tree);
        tree.logs().forEach(log -> pieceByCell.put(log, piece));
        pieces.add(piece);
      }
    }
    for (Piece piece : pieces) {
      follow(piece, Objects.requireNonNull(piece.tree).logs());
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

  /// Parts the logs that the caller felled from the logs added to them since, wherever the felled
  /// ones, read by themselves, are a limb or a trunk with one. An upright tree has neither, so what
  /// is added to it stays one piece with it. Felled logs that the Areas no longer hold in full stay
  /// too, and the history refuses them. Returns each piece that lost logs, with what it lost.
  private Map<Piece, List<Piece>> partFelled() {
    var hostByGroup = emptiedGroups();
    linkAmong(hostByGroup.keySet());
    var trunkByLimb = takenBefore(hostByGroup.keySet());
    var ofSlantingTrees = new HashSet<>(trunkByLimb.keySet());
    ofSlantingTrees.addAll(trunkByLimb.values());

    var parted = new LinkedHashMap<Piece, List<Piece>>();
    hostByGroup.forEach((group, host) -> {
      if (ofSlantingTrees.contains(group)
          && group.logs.size() < host.logs.size()
          && group.logs.stream().allMatch(forest.treeByCell::containsKey)) {
        parted.computeIfAbsent(host, _ -> new ArrayList<>()).add(part(host, group.logs));
      }
    });
    return parted;
  }

  /// The logs that the caller took and that have not come back, in groups that touch face to face,
  /// each with the captured piece that it lies in.
  private Map<Piece, Piece> emptiedGroups() {
    var hostByGroup = new LinkedHashMap<Piece, Piece>();
    var grouped = new HashSet<ForestCell>();
    for (Piece host : pieces) {
      for (ForestCell seed : host.logs) {
        if (pieceByCell.get(seed) != host || !isEmptied(seed) || !grouped.add(seed)) {
          continue;
        }
        var found = new ArrayList<>(List.of(seed));
        for (int i = 0; i < found.size(); i++) {
          for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
            ForestCell next = found.get(i).step(direction);
            if (pieceByCell.get(next) == host && isEmptied(next) && grouped.add(next)) {
              found.add(next);
            }
          }
        }
        var group = new Piece(host.species, null);
        group.logs.addAll(found);
        hostByGroup.put(group, host);
      }
    }
    return hostByGroup;
  }

  /// Whether the caller took the log at a cell and no log of the tree stands there now. One stands
  /// there while the plan that fells it has yet to run, and where somebody has set one since.
  private boolean isEmptied(ForestCell log) {
    return felled.took().test(log) && felled.isEmpty().test(log);
  }

  /// Links pieces with each other alone.
  private static void linkAmong(Set<Piece> among) {
    var byCell = new HashMap<ForestCell, Piece>();
    among.forEach(piece -> piece.logs.forEach(log -> byCell.put(log, piece)));
    for (Piece piece : among) {
      for (ForestCell log : piece.logs) {
        for (ForestCell next : around(log)) {
          Piece other = byCell.get(next);
          if (other != null && other != piece && other.species.equals(piece.species)) {
            link(piece, log, other, next);
          }
        }
      }
    }
  }

  /// Moves felled logs out of a captured piece into a piece and a tree of their own.
  private Piece part(Piece host, Set<ForestCell> logs) {
    var parted = new Piece(host.species, forest.part(Objects.requireNonNull(host.tree), logs));
    parted.logs.addAll(logs);
    parted.isParted = true;
    for (Piece piece : pieces) {
      // A piece that follows the same logs past the capture loses them too.
      if (piece.logs.removeAll(logs)) {
        piece.isParted = true;
      }
    }
    pieces.add(parted);
    logs.forEach(log -> pieceByCell.put(log, parted));
    return parted;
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

  private @Nullable Piece pieceAt(ForestCell cell, String species) {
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

  /// Of the pieces in `among`, the limbs that the caller has taken before, each with a trunk that
  /// it took whole and that stands on the ground that it saved. What stands around them now does
  /// not part them again. A piece with a log that the caller did not take takes none back, so that
  /// what somebody added to a felled trunk does not go with a limb that is in the way.
  private Map<Piece, Piece> takenBefore(Iterable<Piece> among) {
    var trunkByLimb = new LinkedHashMap<Piece, Piece>();
    var frontier = new ArrayDeque<Piece>();
    for (Piece piece : among) {
      if (!piece.steps.isEmpty() && piece.logs.stream().allMatch(felled.took()) && stands(piece)) {
        frontier.add(piece);
      }
    }
    while (!frontier.isEmpty()) {
      Piece from = frontier.remove();
      Piece trunk = trunkByLimb.getOrDefault(from, from);
      for (Piece limb : from.steps) {
        if (!stands(limb)
            && limb.logs.stream().allMatch(felled.took())
            && trunkByLimb.putIfAbsent(limb, trunk) == null) {
          frontier.add(limb);
        }
      }
    }
    return trunkByLimb;
  }

  /// Gives each limb taken before to its trunk, and each other limb that one standing piece leads
  /// to, and no other, to that piece where it looks like a trunk.
  private List<Piece> claimLimbs(Map<Piece, Piece> takenBefore) {
    var claimed = new ArrayList<Piece>();
    for (var reached : reach(takenBefore.keySet()).entrySet()) {
      Piece limb = reached.getKey();
      Piece trunk = takenBefore.get(limb);
      Set<Piece> trunks = reached.getValue();
      if (trunk == null && trunks.size() == 1) {
        Piece only = trunks.iterator().next();
        trunk = looksLikeTrunk(only) ? only : null;
      }
      if (trunk != null) {
        limb.trunk = trunk;
        claimed.add(limb);
      }
    }
    return claimed;
  }

  /// Every limb that a standing piece leads to, nearest first, with the pieces that lead to it. It
  /// stops counting them at two, which is enough to leave the limb.
  private Map<Piece, Set<Piece>> reach(Set<Piece> takenBefore) {
    var reached = new LinkedHashMap<Piece, Set<Piece>>();
    var frontier = new ArrayDeque<Piece>();
    for (Piece piece : pieces) {
      if (!piece.steps.isEmpty() && stands(piece)) {
        frontier.add(piece);
      }
    }
    while (!frontier.isEmpty()) {
      Piece from = frontier.remove();
      Set<Piece> trunks = stands(from) ? Set.of(from) : Objects.requireNonNull(reached.get(from));
      for (Piece limb : from.steps) {
        if (!takenBefore.contains(limb) && !isLimb(limb)) {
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
    return standing.computeIfAbsent(
        piece, p -> p.logs.stream().anyMatch(log -> rests(p, log)) || isHeldByRoots(p));
  }

  /// Air, water, leaves, vines and plants hold no log up. A cell that the capture misses may.
  private boolean rests(Piece piece, ForestCell log) {
    ForestCell below = log.step(DOWN);
    if (piece.logs.contains(below)) {
      return false;
    }
    String under = under(log, below);
    return under == null
        || ICE.contains(under)
        || !(air(under) || fluid(under) || Forest.crown(under) || Forest.foliage(under));
  }

  /// What holds the log at `log` from `cell`: for a log that the caller took, what its history
  /// saved there, so that what was built since does not count. Otherwise what stands there.
  private @Nullable String under(ForestCell log, ForestCell cell) {
    String saved = felled.took().test(log) ? felled.saved().apply(cell) : null;
    return saved != null ? saved : blocks.present(cell.x(), cell.y(), cell.z());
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
          String under = under(log, log.shift(x, -1, z));
          if (under != null && ROOTS.contains(under)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /// Whether a standing piece has the shape and the surroundings of a trunk. A wall of logs or the
  /// frame of a house rests on more columns than a trunk does, or touches what else was built.
  private boolean looksLikeTrunk(Piece piece) {
    return trunkShapes.computeIfAbsent(
        piece,
        p ->
            !p.isParted
                && !isAddedTo(p)
                && !touches(p, block -> isBuilt(block, p.species))
                && (isHeldByRoots(p) || restsOnTwoByTwo(p)));
  }

  /// Whether a piece holds both logs that the caller took and logs that it did not.
  private boolean isAddedTo(Piece piece) {
    return piece.logs.stream().anyMatch(felled.took())
        && !piece.logs.stream().allMatch(felled.took());
  }

  private boolean restsOnTwoByTwo(Piece piece) {
    var feet = piece.logs.stream().filter(log -> rests(piece, log)).toList();
    var across = feet.stream().mapToInt(ForestCell::x).summaryStatistics();
    var along = feet.stream().mapToInt(ForestCell::z).summaryStatistics();
    return across.getMax() - across.getMin() <= 1 && along.getMax() - along.getMin() <= 1;
  }

  /// Whether a piece can belong to a tree that reaches it over an edge or a corner.
  private boolean isLimb(Piece piece) {
    return limbs.computeIfAbsent(
        piece,
        limb ->
            !limb.isParted
                && !stands(limb)
                && !isAddedTo(limb)
                && !touches(limb, block -> holds(block, limb.species)));
  }

  /// Whether a face of one of the piece's logs has a block that `counts` beside it.
  private boolean touches(Piece piece, Predicate<String> counts) {
    for (ForestCell log : piece.logs) {
      for (int direction = 0; direction < FACE_NEIGHBOURS; direction++) {
        ForestCell next = log.step(direction);
        String block = blocks.present(next.x(), next.y(), next.z());
        if (block != null && counts.test(block)) {
          return true;
        }
      }
    }
    return false;
  }

  /// Whether a block beside a limb of `species` holds it where it is, so that it is no limb.
  private boolean holds(String block, String species) {
    return isBuilt(block, species)
        || blocks.isGround(block) && !GROWN_BESIDE_TREES.contains(shortId(block));
  }

  /// Whether somebody is likely to have laid a block beside a log of `species`: a log of another
  /// kind, or what is no vegetation, no natural ground and nothing that grows by these trees.
  private boolean isBuilt(String block, String species) {
    if (Forest.log(block)) {
      return !block.equals(species);
    }
    return !(air(block)
        || fluid(block)
        || Forest.organism(block)
        || blocks.isGround(block)
        || GROWN_BESIDE_TREES.contains(shortId(block)));
  }

  private boolean hasGrownLeaf(Piece piece) {
    Set<String> leaves = Objects.requireNonNull(LEAVES_BY_LOG.get(shortId(piece.species)));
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
  private void merge(List<Piece> claimed, Set<Piece> takenBefore) {
    Set<Piece> leading = leadingToLeaves(claimed, takenBefore);
    for (Piece limb : claimed) {
      if (!leading.contains(limb)) {
        continue;
      }
      Tree trunk = Objects.requireNonNull(limb.trunk).tree;
      if (trunk != null && limb.tree != null) {
        forest.absorb(trunk, limb.tree);
      } else if (trunk != null) {
        trunk.incomplete = true;
      } else if (limb.tree != null) {
        limb.tree.incomplete = true;
      }
    }
  }

  /// The claimed limbs that were taken before or have a grown leaf beside them, or that a step
  /// leads from to such a limb of the same trunk. Without leaves, logs that touch a tree are more
  /// likely built.
  private Set<Piece> leadingToLeaves(List<Piece> claimed, Set<Piece> takenBefore) {
    var leading = new HashSet<Piece>();
    claimed.stream()
        .filter(limb -> takenBefore.contains(limb) || hasGrownLeaf(limb))
        .forEach(leading::add);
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

  private @Nullable String peek(ForestCell cell) {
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
