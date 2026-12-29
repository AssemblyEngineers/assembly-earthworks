package earthworks.authoring;

import static earthworks.authoring.Forest.crown;
import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.Forest.Tree;
import earthworks.authoring.SiteDefaults.ClearPolicy;
import earthworks.authoring.SiteDefaults.ReplantPolicy;
import earthworks.authoring.SolveHistory.Under;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Plans vegetation clearance and planting against the checked terrain intervention.
final class Landscape {
  private static final Forest.Wording WORDING =
      new Forest.Wording(
          "This tree cannot be cleared because part of it lies beyond the ground capture or a"
              + " boundary set by Areas."
              + " Details: tree crosses capture or areas edge.",
          "Clearing this tree would reach outside Areas or touch Keep areas, fitted ground,"
              + " existing water or a protection."
              + " Details: tree reaches keep, fitted ground, water, protection or areas edge at ");
  private static final Member CLEAR =
      Member.optional(Member.choice(name("clear"), "changed", "all"));

  final Ground surveyedGround;
  final Grade grade;
  final int[] target;

  /// Starts as proposed vegetation clears; coalescing leaves only explicit wire clears.
  final NavigableMap<ForestCell, String> exactClears = new TreeMap<>();

  /// Final after replanting, before coalescing clears against replacement writes.
  final NavigableMap<ForestCell, String> planted = new TreeMap<>();

  /// Stops for optional trees that could not be safely cleared, final after retention stabilizes.
  final List<Stop> optionalClearanceStops = new ArrayList<>();

  final Forest forest;

  /// All vegetation vacated by the solve, including cells filled or replanted instead of cleared.
  /// Final before coalescing clears, so verification can reconstruct the surface before placement.
  final Set<ForestCell> displacedVegetation = new HashSet<>();

  /// The cells outside their column's opening that it takes with the rest of a plant in it.
  final Set<ForestCell> beyondOpenings = new HashSet<>();

  /// Plants and snow on this earthwork's own ground that go because that ground does.
  private final Set<ForestCell> lostCover = new HashSet<>();

  /// By column, the block under snow that stays, as the capture holds it with the game's mark.
  private final Map<Long, Placement> snowedOn = new HashMap<>();

  private final Set<Tree> felled = new HashSet<>();
  boolean clearAll;

  Landscape(Ground ground, Grade grade, int[] target) {
    surveyedGround = ground;
    this.grade = grade;
    this.target = target;
    forest = new Forest(ground);
  }

  int column(ForestCell position) {
    return surveyedGround.at(position.x(), position.z());
  }

  /// Requires clearance where vegetation conflicts with water, moving terrain, an opening or
  /// formation space.
  boolean obstructs(ForestCell position) {
    int column = column(position);
    if (column < 0) {
      return false;
    }
    int y = position.y();
    if (openingTakes(column, position)) {
      return true;
    }
    int before = surveyedGround.intactTopY[column];
    int after = target[column];
    if (grade.water != null
        && (grade.water.isSourceCell(column, y)
            || y == before + 1 && grade.water.replacesSurface(column, grade, after))) {
      return true;
    }
    return after != before && y == before + 1
        || y > Math.min(before, after) && y <= after + grade.clearanceAbove[column];
  }

  /// Keeps vegetation that Areas, keep and protections put out of reach, and what a fitted column
  /// holds below both its formation and the intact ground, unless its opening takes it. A raised
  /// formation fills the space above that ground, so the vegetation there is cleared as in any
  /// other filled column.
  boolean exempt(ForestCell position) {
    int column = column(position);
    if (column < 0 || !surveyedGround.writable(column, position.y())) {
      return true;
    }
    return grade.isFittedFormation[column]
        && position.y() <= Math.min(grade.pinnedTopY[column], surveyedGround.intactTopY[column])
        && !openingTakes(column, position);
  }

  private boolean openingTakes(int column, ForestCell position) {
    return inOpening(column, position.y()) || beyondOpenings.contains(position);
  }

  /// Whether an opening takes the vegetation at this height. A block that the site counts as ground
  /// is left to the opening's own removals.
  private boolean inOpening(int column, int y) {
    return grade.hasOpening[column]
        && y >= grade.openingFromY[column]
        && y <= grade.openingToY[column]
        && !surveyedGround.natural.contains(surveyedGround.block(column, y));
  }

  /// Plans whole-tree clearance and planting while preserving supported leaves. `original` gives
  /// the state that the ground held at a cell before this earthwork wrote there, `coveredAt` the
  /// block under a plant or snow that has since come to stand where nothing was, and `felled` what
  /// this earthwork has felled before.
  void plan(
      Element element,
      List<Layered> terrain,
      Function<Cell, BlockState> original,
      Function<Cell, Optional<Under>> coveredAt,
      SlantingTrunks.Felled felled) {
    var replant = name("replant");
    clearAll = ClearPolicy.fromSchemaChoice(element.choiceOrSetting(CLEAR)) == ClearPolicy.ALL;
    // Clear-all suppresses only the site setting, not an explicit request to match vegetation.
    boolean match =
        element.has(replant)
            ? ReplantPolicy.fromSchemaChoice(element.choice(replant)) == ReplantPolicy.MATCH
            : !clearAll
                && ReplantPolicy.fromSchemaChoice(element.setting(replant).choiceOrDefault())
                    == ReplantPolicy.MATCH;

    settleCover(terrain, coveredAt);
    captureForest(original, felled);
    takeWholePlants(original);
    var obstructionColumnsByTree = selectTrees();
    var supported = retainUnsafeTrees(obstructionColumnsByTree);
    clearFelledTrees(supported);
    clearUnownedPlants();
    takeHalvesAtWater(original);
    if (match) {
      new Replant(this, element).place(terrain);
    }

    // The structure that keeps a cell open clears it itself.
    exactClears
        .keySet()
        .removeIf(position ->
            column(position) >= 0 && surveyedGround.holdsNoGround(column(position), position.y()));
    displacedVegetation.addAll(exactClears.keySet());
    coalesceRemovals(terrain);
  }

  /// What grew or fell on finished ground is no part of the site. The cover stays while the block
  /// under it does: this earthwork's own ground that the design keeps, or a block that a structure
  /// holds. The survey then reads its cell as empty, so that the solve is the same as without it.
  /// Otherwise it goes with the ground.
  private void settleCover(List<Layered> terrain, Function<Cell, Optional<Under>> coveredAt) {
    var rows =
        terrain.stream()
            .collect(Collectors.toMap(row -> key(row.x(), row.z()), Function.identity()));
    var kept = new LinkedHashSet<ForestCell>();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      for (int y = surveyedGround.minY; y <= surveyedGround.maxY; y++) {
        if (!GroundCover.stands(surveyedGround.block(i, y))) {
          continue;
        }
        var position = new ForestCell(surveyedGround.worldX[i], y, surveyedGround.worldZ[i]);
        var under = coveredAt.apply(new Cell(position.x(), position.z(), y));
        if (under.isEmpty()) {
          continue;
        }
        int support = under.get().y();
        boolean isHeld = under.get().isHeld();
        // A cell over cover that goes, or over a cell that history takes back, has nothing left.
        boolean stays =
            (y - 1 == support || kept.contains(new ForestCell(position.x(), y - 1, position.z())))
                && (isHeld
                    || keepsBlock(rows.get(key(position.x(), position.z())), position, support))
                && !obstructs(position)
                && (!clearAll || grade.isFittedFormation[i]);
        (stays ? kept : lostCover).add(position);
        if (stays && !isHeld) {
          keepSnowMark(position, support);
        }
      }
    }
    dropSplitPlants(kept);
    for (var position : kept) {
      surveyedGround.cells[column(position)][position.y() - surveyedGround.minY] = Ground.AIR;
    }
  }

  /// A two-block plant goes whole: a lower half that would stay without its upper half goes too.
  private void dropSplitPlants(Set<ForestCell> kept) {
    var split = new ArrayList<ForestCell>();
    for (var position : kept) {
      var above = new ForestCell(position.x(), position.y() + 1, position.z());
      var lower = surveyedGround.standing(position.x(), position.y(), position.z());
      if ("lower".equals(lower.properties().get("half"))
          && !kept.contains(above)
          && surveyedGround
              .standing(above.x(), above.y(), above.z())
              .block()
              .equals(lower.block())) {
        split.add(position);
      }
    }
    split.forEach(kept::remove);
    lostCover.addAll(split);
  }

  private void keepSnowMark(ForestCell cover, int y) {
    var below = surveyedGround.standing(cover.x(), y, cover.z());
    if (!below.equals(GroundCover.withoutSnowMark(below))) {
      var cell = new Cell(cover.x(), cover.z(), y);
      snowedOn.put(key(cover.x(), cover.z()), new Placement(cell, below));
    }
  }

  /// The rows as the solve writes them. A block under snow that stays is written with the mark that
  /// the game put on it: without it the plan would write the block again and leave the snow on
  /// ground that does not show it.
  List<Layered> keepingSnowMarks(List<Layered> rows) {
    return rows.stream().map(this::keepingSnowMark).toList();
  }

  private Layered keepingSnowMark(Layered row) {
    var marked = snowedOn.get(key(row.x(), row.z()));
    // A planting takes the snow's place, and the block under it keeps no mark.
    if (marked == null
        || planted.containsKey(new ForestCell(row.x(), marked.cell().y() + 1, row.z()))) {
      return row;
    }
    return GroundCover.withMaterial(row, marked.cell().y(), marked.material());
  }

  /// Whether the new surface is the block that stands there now.
  private boolean keepsBlock(@Nullable Layered row, ForestCell above, int y) {
    if (row == null || row.targetY() != y) {
      return false;
    }
    String standing = surveyedGround.standing(above.x(), y, above.z()).block();
    return row.runs().stream()
        .anyMatch(
            run -> run.low() <= y && y <= run.high() && run.material().block().equals(standing));
  }

  /// Captures intact vegetation before deciding which cells the new terrain will displace.
  private void captureForest(Function<Cell, BlockState> original, SlantingTrunks.Felled felled) {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      for (int y = surveyedGround.minY; y <= surveyedGround.maxY; y++) {
        forest.capture(
            surveyedGround.worldX[i], y, surveyedGround.worldZ[i], surveyedGround.block(i, y));
      }
    }
    forest.partition(
        at -> Forest.persistent(original.apply(new Cell(at.x(), at.z(), at.y()))), felled);
  }

  /// Extends each opening over the whole of a plant that has a cell in it, so that no half is left
  /// standing and the game breaks nothing that no write names. Trees are taken whole below.
  ///
  /// The plant is read both as the saved ground holds it, which a later solve would otherwise put
  /// back, and as it stands, which can be another one.
  private void takeWholePlants(Function<Cell, BlockState> original) {
    Function<ForestCell, BlockState> before =
        at -> original.apply(new Cell(at.x(), at.z(), at.y()));
    Function<ForestCell, BlockState> now = at -> surveyedGround.standing(at.x(), at.y(), at.z());
    for (var entry : forest.capturedVegetation.entrySet()) {
      int column = column(entry.getKey());
      if (!inOpening(column, entry.getKey().y())) {
        continue;
      }
      // A structure's door has two halves too, and is no plant.
      var standing =
          Forest.organism(now.apply(entry.getKey()).block())
              ? restOfPlant(entry.getKey(), now)
              : List.<ForestCell>of();
      var parts = new TreeSet<>(restOfPlant(entry.getKey(), before));
      parts.addAll(standing);
      for (ForestCell part : parts) {
        if (!inOpening(column, part.y())) {
          requireRemovable("The opening", part, column, entry.getValue(), standing.contains(part));
          beyondOpenings.add(part);
        }
      }
    }
  }

  /// At a water body, takes the other half of a two-block plant with the half that goes: the lining
  /// of a bank reaches no higher than the lower half, and would leave the upper one on air. A half
  /// in a cell that a structure claims is left to the structure.
  private void takeHalvesAtWater(Function<Cell, BlockState> original) {
    if (grade.water == null) {
      return;
    }

    Function<ForestCell, BlockState> before =
        at -> original.apply(new Cell(at.x(), at.z(), at.y()));
    Function<ForestCell, BlockState> now = at -> surveyedGround.standing(at.x(), at.y(), at.z());
    for (var entry : List.copyOf(exactClears.entrySet())) {
      ForestCell position = entry.getKey();
      int column = column(position);
      boolean atWater = grade.water.isBedColumn(column) || grade.water.isBankColumn(column);
      if (!atWater || !GroundCover.halfOfPlant(before.apply(position))) {
        continue;
      }
      var standing = restOfPlant(position, now);
      for (ForestCell other : restOfPlant(position, before)) {
        if (exactClears.containsKey(other)
            || surveyedGround.claim(other.x(), other.y(), other.z()).isPresent()) {
          continue;
        }
        requireRemovable("The work", other, column, entry.getValue(), standing.contains(other));
        exactClears.put(other, entry.getValue());
      }
    }
  }

  /// The other cells of the plant at a cell: the other half of a two-block plant, or the rest of
  /// its column.
  static List<ForestCell> restOfPlant(
      ForestCell position, Function<ForestCell, BlockState> states) {
    BlockState state = states.apply(position);
    String plant = VanillaTraits.COLUMN_PLANTS.get(shortId(state.block()));
    if (plant != null) {
      var parts = new ArrayList<ForestCell>();
      addColumn(parts, position, -1, plant, states);
      addColumn(parts, position, 1, plant, states);
      return parts;
    }

    var at = new Cell(position.x(), position.z(), position.y());
    return GroundHistory.otherHalf(at, state)
        .map(other -> new ForestCell(other.x(), other.y(), other.z()))
        .filter(other -> GroundHistory.completes(at, state, states.apply(other)))
        .map(List::of)
        .orElse(List.of());
  }

  private static void addColumn(
      List<ForestCell> parts,
      ForestCell from,
      int step,
      String plant,
      Function<ForestCell, BlockState> states) {
    ForestCell next = from.shift(0, step, 0);
    while (plant.equals(VanillaTraits.COLUMN_PLANTS.get(shortId(states.apply(next).block())))) {
      parts.add(next);
      next = next.shift(0, step, 0);
    }
  }

  /// Refuses a part of a plant that cannot be removed with the rest, where `taker` is what takes
  /// the plant.
  private void requireRemovable(
      String taker, ForestCell part, int column, String plant, boolean standing) {
    String reason = taker + " takes " + plant + " whole, and cannot remove this part of it. ";
    if (!surveyedGround.writable(column, part.y())) {
      Refusal refused = surveyedGround.refusedWrite(column, part.y());
      throw refused.withReason(reason + refused.getMessage());
    }
    String obstacle = obstacle(part, column, standing);
    if (obstacle != null) {
      throw surveyedGround.stop(reason + obstacle, column, part.y());
    }
  }

  /// Why a cell that may be written still cannot lose its part of a plant, or null.
  ///
  /// A claim counts only where it can strand a half: where this part of the plant stands now, or
  /// where the structure found it and will put it back.
  private @Nullable String obstacle(ForestCell part, int column, boolean standing) {
    int y = part.y();
    BlockState there = surveyedGround.standing(part.x(), y, part.z());
    String surveyed = surveyedGround.block(column, y);
    boolean stands = standing || there.block().equals(surveyed);
    var claim = surveyedGround.claim(part.x(), y, part.z());
    if (claim.isPresent() && (stands || claim.get().original().block().equals(surveyed))) {
      return "A structure claims this cell.";
    }
    if (standing && !there.block().equals(surveyed)) {
      return "The Saved ground holds another block here.";
    }
    boolean wet =
        stands && "true".equals(there.properties().get("waterlogged"))
            || surveyedGround.waterAt(part.x(), y, part.z());
    return wet ? "It holds or touches water." : null;
  }

  /// Logs that touch face to face go together, also where the felled ones among them are read as
  /// part of a tree of their own. So what was added goes where it is in the way, or a felled log
  /// that it touches is, and the felled tree goes with it.
  private void selectTouching(Map<Tree, Set<Long>> obstructionColumnsByTree) {
    for (var parted : forest.parted) {
      var columns = new HashSet<Long>();
      var trees = new ArrayList<Tree>();
      for (ForestCell position : parted.felled()) {
        trees.add(forest.treeByCell.get(position));
        if (obstructs(position)) {
          columns.add(key(position.x(), position.z()));
        }
      }
      for (ForestCell position : parted.added()) {
        Tree added = forest.treeByCell.get(position);
        if (added != null) {
          trees.add(added);
          columns.addAll(obstructionColumnsByTree.getOrDefault(added, Set.of()));
        }
      }
      if (columns.isEmpty()) {
        continue;
      }
      for (Tree tree : trees) {
        obstructionColumnsByTree.computeIfAbsent(tree, _ -> new HashSet<>()).addAll(columns);
        felled.add(tree);
      }
    }
  }

  /// Selects trees to fell, storing obstruction columns only for mandatory removals.
  private Map<Tree, Set<Long>> selectTrees() {
    var obstructionColumnsByTree = new HashMap<Tree, Set<Long>>();
    for (Tree tree : forest.trees) {
      Set<Long> obstructionColumns = null;
      for (ForestCell position : tree.cells()) {
        if (!obstructs(position)) {
          continue;
        }
        if (obstructionColumns == null) {
          obstructionColumns = new HashSet<>();
        }
        obstructionColumns.add(key(position.x(), position.z()));
      }

      int root = column(tree.root);
      if (obstructionColumns != null) {
        obstructionColumnsByTree.put(tree, obstructionColumns);
        felled.add(tree);
      } else if (clearAll && !grade.isFittedFormation[root] && !exempt(tree.root)) {
        felled.add(tree);
      }
    }
    selectTouching(obstructionColumnsByTree);
    return obstructionColumnsByTree;
  }

  /// Refuses unsafe mandatory removals and recomputes leaf support after retaining optional trees.
  ///
  /// A newly retained trunk can support a neighbouring crown, so run leaf support again before
  /// clearing the remaining trees. No obstruction entry means optional clearing.
  private Set<ForestCell> retainUnsafeTrees(Map<Tree, Set<Long>> obstructionColumnsByTree) {
    Set<ForestCell> supported;
    boolean retry;
    do {
      retry = false;
      supported = forest.protectedLeaves(felled);
      for (Tree tree : forest.trees) {
        if (!felled.contains(tree)) {
          continue;
        }
        Set<Long> obstructionColumns = obstructionColumnsByTree.get(tree);
        String reason =
            Forest.refusalToFell(tree, supported, obstructionColumns, this::untouchable, WORDING);
        if (reason == null) {
          continue;
        }

        ForestCell root = tree.root;
        if (obstructionColumns != null) {
          throw surveyedGround
              .stop(reason, column(root), root.y())
              .at(obstructedArea(obstructionColumns));
        }
        optionalClearanceStops.add(
            new Stop(
                "Vegetation to clear is set to Clear throughout work areas. " + reason,
                cell(root.x(), root.y(), root.z()),
                surveyedGround.subject("clear")));
        felled.remove(tree);
        retry = true;
      }
    } while (retry);
    return supported;
  }

  private boolean untouchable(ForestCell position) {
    return exempt(position) || surveyedGround.waterAt(position.x(), position.y(), position.z());
  }

  /// Locates the work area requiring the clearance, rather than the area at the tree root.
  private StopSubject obstructedArea(Set<Long> obstructionColumns) {
    int area = -1;
    for (long key : obstructionColumns) {
      int x = (int) (key >> 32);
      int z = (int) key ^ Integer.MIN_VALUE;
      int currentArea = surveyedGround.areaId[surveyedGround.at(x, z)];
      if (area >= 0 && area != currentArea) {
        return surveyedGround.subject("areas");
      }
      area = currentArea;
    }
    return surveyedGround.subject("areas", area, "box");
  }

  /// Names the trunk in a refusal at a leaf that stays because a standing tree holds it up. The
  /// checks of the terrain see only a block in the way.
  Refusal namingHolder(Refusal refused) {
    var at = refused.box.min();
    var leaf =
        new ForestCell(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
    return forest
        .holderOf(leaf, felled, forest.capturedVegetation::get)
        .map(tree ->
            refused.withReason(
                refused.getMessage()
                    + " The tree with its trunk at "
                    + tree.root.coordinates()
                    + " holds up the leaves at "
                    + leaf.coordinates()
                    + "."))
        .orElse(refused);
  }

  /// Removes trunks and only the crown cells that will lose all nearby log support.
  private void clearFelledTrees(Set<ForestCell> supported) {
    for (Tree tree : forest.trees) {
      if (!felled.contains(tree)) {
        continue;
      }
      for (ForestCell position : tree.cells()) {
        if (!supported.contains(position)) {
          exactClears.put(position, forest.capturedVegetation.get(position));
        }
      }
    }
  }

  /// Clears independent plants but refuses to trim an obstructing crown without its trunk.
  private void clearUnownedPlants() {
    for (var entry : forest.capturedVegetation.entrySet()) {
      ForestCell position = entry.getKey();
      int column = column(position);
      int y = position.y();
      if (forest.treeByCell.containsKey(position)
          || exempt(position)
          || surveyedGround.waterAt(position.x(), y, position.z())) {
        continue;
      }
      String block = entry.getValue();
      if (crown(block)) {
        if (obstructs(position)) {
          throw surveyedGround
              .stop(
                  "The work cannot remove these leaves because the tree's trunk was not captured."
                      + " Details: cannot remove crown without captured trunk.",
                  column,
                  y)
              .at(surveyedGround.areaSubject(column));
        }
        continue;
      }
      if (obstructs(position)
          || lostCover.contains(position)
          || target[column] != surveyedGround.intactTopY[column]
              && y > surveyedGround.intactTopY[column]
          || clearAll && !grade.isFittedFormation[column]) {
        exactClears.put(position, block);
      }
    }
  }

  /// Leaves vegetation replaced by another exact write to that write, without a duplicate clear.
  private void coalesceRemovals(List<Layered> terrain) {
    if (grade.water != null) {
      exactClears
          .keySet()
          .removeIf(position -> grade.water.isSourceCell(column(position), position.y()));
    }
    for (ForestCell position : planted.keySet()) {
      exactClears.remove(position);
    }
    for (var row : terrain) {
      for (var run : row.runs()) {
        for (int y = run.low(); y <= run.high(); y++) {
          exactClears.remove(new ForestCell(row.x(), y, row.z()));
        }
      }
    }
  }

  /// Converts the proposed block IDs in `planted` or expected old IDs in `exactClears` to wire
  /// cells.
  static List<Placement> toExactCellEdits(Map<ForestCell, String> blockByCell) {
    var edits = new ArrayList<Placement>(blockByCell.size());
    var states = new HashMap<String, BlockState>();
    blockByCell.forEach((position, id) -> {
      Cell cell = Cell.fromWorldCoordinates(position.x(), position.y(), position.z());
      BlockState state = states.computeIfAbsent(id, block -> new BlockState(block, Map.of()));
      edits.add(new Placement(cell, state));
    });
    return edits;
  }
}
