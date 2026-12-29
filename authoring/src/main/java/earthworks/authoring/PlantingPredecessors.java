package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Reconstructs planted tree states for legacy writes that lacked an applied-state prediction.
///
/// The physics pack derives leaf distance along faces from the nearest supporting log. Only
/// accepted placements can supply that legacy evidence. Current observations are reserved for
/// predicting the next plan, where they cannot widen the states recognized for a previous write.
final class PlantingPredecessors {
  private final Map<ForestCell, BlockState> applied;

  /// Freeze the planting evidence before the next solve can overwrite any of its history entries.
  PlantingPredecessors(@Nullable AcceptedSolution solved, IntactGround accepted) {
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
        // The table covers every block that a 1.20.1 world can have planted here.
        var state =
            target.properties().isEmpty()
                ? new BlockState(
                    target.block(),
                    Objects.requireNonNull(
                        VanillaTraits.legacyDefaults(target.block()),
                        "a block state needs its properties"))
                : target;
        states.put(cell, state);
      }
    }
    return states;
  }

  @Nullable BlockState appliedState(int x, int y, int z) {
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

  /// Legacy derivation requires the saved persistence and distance properties.
  private static BlockState atDistance(BlockState leaf, int distance) {
    if (!"false".equals(leaf.properties().get("persistent"))
        || !leaf.properties().containsKey("distance")) {
      return leaf;
    }
    return LeafWriteStates.withDistance(leaf, distance);
  }
}
