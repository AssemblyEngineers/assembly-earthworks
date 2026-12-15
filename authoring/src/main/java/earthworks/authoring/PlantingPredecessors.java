package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;

/// Reconstructs the states of bare vanilla tree placements from accepted evidence alone.
///
/// The physics pack derives leaf distance along faces from the nearest supporting log. Only
/// accepted placements can supply that evidence. A different registry or live tree cannot change
/// the predecessor we recognize.
final class PlantingPredecessors {
  private final Map<ForestCell, BlockState> applied;

  /// Freeze the planting evidence before the next solve can overwrite any of its history entries.
  PlantingPredecessors(AcceptedSolution solved, IntactGround accepted) {
    applied = solved == null ? Map.of() : normalize(defaults(solved, accepted));
  }

  /// Requires both a bare placement in the paired payload and the corresponding saved target.
  private static Map<ForestCell, BlockState> defaults(
      AcceptedSolution solved, IntactGround accepted) {
    var states = new HashMap<ForestCell, BlockState>();
    for (var placement : solved.plantingPlacements().entrySet()) {
      var cell = placement.getKey();
      var column = accepted.columns.get(Ground.key(cell.x(), cell.z()));
      var write = column == null ? null : column.writes().get(cell.y());
      if (write != null && write.target().block().equals(placement.getValue())) {
        var target = write.target();
        var state =
            target.properties().isEmpty()
                ? new BlockState(target.block(), VanillaTraits.legacyDefaults(target.block()))
                : target;
        states.put(cell, state);
      }
    }
    return states;
  }

  BlockState appliedState(int x, int y, int z) {
    return applied.isEmpty() ? null : applied.get(new ForestCell(x, y, z));
  }

  /// A shared frontier assigns each planted leaf its shortest face-connected distance. Kept leaves
  /// still carry the path onward, but the Engine keeps their own properties.
  private static Map<ForestCell, BlockState> normalize(Map<ForestCell, BlockState> plantings) {
    var states = new HashMap<ForestCell, BlockState>();
    var frontier = new ArrayDeque<ForestCell>();
    for (var entry : plantings.entrySet()) {
      if (Forest.log(entry.getValue().block())) {
        states.put(entry.getKey(), entry.getValue());
        frontier.add(entry.getKey());
      }
    }

    for (int distance = 1;
        distance <= Forest.LEAF_SUPPORT_DISTANCE && !frontier.isEmpty();
        distance++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        addAdjacentLeaves(frontier.remove(), plantings, states, frontier, distance);
      }
    }
    return Map.copyOf(states);
  }

  /// Only planted leaves can carry support onward. Integer coordinate wrap is not adjacency.
  private static void addAdjacentLeaves(
      ForestCell cell,
      Map<ForestCell, BlockState> plantings,
      Map<ForestCell, BlockState> states,
      ArrayDeque<ForestCell> frontier,
      int distance) {
    for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
      var adjacent = cell.step(direction);
      var leaf = plantings.get(adjacent);
      if (leaf != null
          && Forest.leaf(leaf.block())
          && !states.containsKey(adjacent)
          && Math.abs((long) adjacent.x() - cell.x())
                  + Math.abs((long) adjacent.y() - cell.y())
                  + Math.abs((long) adjacent.z() - cell.z())
              == 1) {
        states.put(adjacent, atDistance(leaf, distance));
        frontier.add(adjacent);
      }
    }
  }

  /// Distance is the only derived property. Preservation and waterlogging use the saved default.
  private static BlockState atDistance(BlockState leaf, int distance) {
    if (!"false".equals(leaf.properties().get("persistent"))
        || !leaf.properties().containsKey("distance")) {
      return leaf;
    }
    var properties = new HashMap<>(leaf.properties());
    properties.put("distance", Integer.toString(distance));
    return new BlockState(leaf.block(), properties);
  }
}
