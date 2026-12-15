package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.IntactGround.Write;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;

/// Recognizes the normalized states of bare vanilla trees planted by the accepted solve.
///
/// The pinned vanilla 1.20.1 registry gives planted logs axis y and leaves with persistence and
/// waterlogging disabled. The physics pack derives leaf distance along faces from the nearest
/// supporting log. Infer only distances one through six within the accepted planting footprint.
/// Nearby captured vegetation cannot expand that footprint or supply support for recognition.
final class PlantingPredecessors {
  private static final Map<String, String> LOG_PROPERTIES = Map.of("axis", "y");

  private final AcceptedSolution solved;
  private Map<ForestCell, BlockState> normalized;

  /// The store verifies the payload digest before construction. A first solve has no payload.
  PlantingPredecessors(AcceptedSolution solved) {
    this.solved = solved;
  }

  /// Requires the same bare target in history and at the exact placement, then a full state match.
  boolean matches(int x, int y, int z, BlockState captured, BlockState original, Write previous) {
    if (solved == null || previous == null) {
      return false;
    }
    var target = previous.target();
    if (target.equals(original)
        || !target.properties().isEmpty()
        || !target.block().equals(captured.block())
        || captured.properties().isEmpty()
        || !Forest.vanillaTreeBlock(target.block())) {
      return false;
    }
    if (normalized == null) {
      normalized = normalize(solved.plantingPlacements());
    }
    return captured.equals(normalized.get(new ForestCell(x, y, z)));
  }

  /// Leaving the cell out of a removal check must preserve the captured support. Require the same
  /// exact planting in the saved solution and its bare or normalized vertical state.
  boolean retainsTrunk(ForestCell cell, String planting, BlockState captured) {
    return solved != null
        && planting.equals(captured.block())
        && (captured.properties().isEmpty() || captured.properties().equals(LOG_PROPERTIES))
        && planting.equals(solved.plantingPlacements().get(cell));
  }

  /// A shared frontier assigns each planted leaf its shortest face-connected distance.
  private static Map<ForestCell, BlockState> normalize(Map<ForestCell, String> plantings) {
    var states = new HashMap<ForestCell, BlockState>();
    var frontier = new ArrayDeque<ForestCell>();
    for (var entry : plantings.entrySet()) {
      if (Forest.log(entry.getValue())) {
        states.put(entry.getKey(), new BlockState(entry.getValue(), LOG_PROPERTIES));
        frontier.add(entry.getKey());
      }
    }

    for (int distance = 1;
        distance <= Forest.LEAF_SUPPORT_DISTANCE && !frontier.isEmpty();
        distance++) {
      var properties =
          Map.of(
              "distance",
              Integer.toString(distance),
              "persistent",
              "false",
              "waterlogged",
              "false");
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        var cell = frontier.remove();
        addAdjacentLeaves(cell, plantings, states, frontier, properties);
      }
    }
    return states;
  }

  /// Only planted leaves can carry support onward. Integer coordinate wrap is not adjacency.
  private static void addAdjacentLeaves(
      ForestCell cell,
      Map<ForestCell, String> plantings,
      Map<ForestCell, BlockState> states,
      ArrayDeque<ForestCell> frontier,
      Map<String, String> properties) {
    for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
      var adjacent = cell.step(direction);
      String leaf = plantings.get(adjacent);
      if (leaf != null
          && Forest.leaf(leaf)
          && !states.containsKey(adjacent)
          && Math.abs((long) adjacent.x() - cell.x())
                  + Math.abs((long) adjacent.y() - cell.y())
                  + Math.abs((long) adjacent.z() - cell.z())
              == 1) {
        states.put(adjacent, new BlockState(leaf, properties));
        frontier.add(adjacent);
      }
    }
  }
}
