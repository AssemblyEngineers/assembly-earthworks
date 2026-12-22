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
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.space.BlockState;

/// Plans vegetation clearance and planting against the checked terrain intervention.
final class Landscape {
  private static final int MAX_TREE_CELLS = 2_500;
  private static final int MAX_CLEAR_REACH = 24;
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
  /// the state that the ground held at a cell before this earthwork wrote there.
  void plan(Element element, List<Layered> terrain, Function<Cell, BlockState> original) {
    var replant = name("replant");
    clearAll = ClearPolicy.fromSchemaChoice(element.choiceOrSetting(CLEAR)) == ClearPolicy.ALL;
    // Clear-all suppresses only the site setting, not an explicit request to match vegetation.
    boolean match =
        element.has(replant)
            ? ReplantPolicy.fromSchemaChoice(element.choice(replant)) == ReplantPolicy.MATCH
            : !clearAll
                && ReplantPolicy.fromSchemaChoice(element.setting(replant).choiceOrDefault())
                    == ReplantPolicy.MATCH;

    captureForest();
    takeWholePlants(original);
    var obstructionColumnsByTree = selectTrees();
    var supported = retainUnsafeTrees(obstructionColumnsByTree);
    clearFelledTrees(supported);
    clearUnownedPlants();
    if (match) {
      new Replant(this, element).place(terrain);
    }

    displacedVegetation.addAll(exactClears.keySet());
    coalesceRemovals(terrain);
  }

  /// Captures intact vegetation before deciding which cells the new terrain will displace.
  private void captureForest() {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      for (int y = surveyedGround.minY; y <= surveyedGround.maxY; y++) {
        forest.capture(
            surveyedGround.worldX[i], y, surveyedGround.worldZ[i], surveyedGround.block(i, y));
      }
    }
    forest.partition();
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
          requireRemovable(part, column, entry.getValue(), standing.contains(part));
          beyondOpenings.add(part);
        }
      }
    }
  }

  /// The other cells of the plant at a cell: the other half of a two-block plant, or the rest of
  /// its column.
  private static List<ForestCell> restOfPlant(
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

  /// Refuses a part of a plant outside its opening that cannot be removed with the rest.
  private void requireRemovable(ForestCell part, int column, String plant, boolean standing) {
    String reason = "The opening takes " + plant + " whole, and cannot remove this part of it. ";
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
  private String obstacle(ForestCell part, int column, boolean standing) {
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
        String reason = unsafeTree(tree, supported, obstructionColumns);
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

  /// Checks only cells that would be removed for exemptions and reach, not the supported crown.
  private String unsafeTree(Tree tree, Set<ForestCell> supported, Set<Long> obstructionColumns) {
    if (tree.incomplete) {
      return "This tree cannot be cleared because part of it lies beyond the ground capture or a"
          + " boundary set by Areas."
          + " Details: tree crosses capture or areas edge.";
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
      if (exempt(position) || surveyedGround.waterAt(position.x(), position.y(), position.z())) {
        return "Clearing this tree would reach outside Areas or touch Keep areas, fitted ground,"
            + " existing water or a protection."
            + " Details: tree reaches keep, fitted ground, water, protection or areas edge at "
            + position
            + ".";
      }
      long reach = excessReach(position, tree.root, obstructionColumns);
      if (reach > MAX_CLEAR_REACH) {
        String origin = obstructionColumns == null ? "its root" : "the nearest obstructed column";
        return "This tree reaches too far to clear safely. Details: tree reaches "
            + reach
            + " columns from "
            + origin
            + " at "
            + position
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
      ForestCell position, ForestCell root, Set<Long> obstructionColumns) {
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
