package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.IntactGround.Write;
import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;

/// Predicts the required Vanilla pack's leaf distance for this earthwork's combined edits.
///
/// The Engine sees a cell's authored target before its captured state. It walks through all leaf
/// cells, including retained and persistent leaves. It masks distance when deciding whether to
/// write a leaf, and a leaf's stored distance supplies no evidence of support.
final class LeafWriteStates {
  private static final int REACH = Forest.LEAF_SUPPORT_DISTANCE;
  private static final int UNSUPPORTED_DISTANCE = REACH + 1;
  private static final String DISTANCE = "distance";

  private enum Role {
    LOG,
    LEAF,
    NONE
  }

  private final IntactGround history;
  private final SolveHistory.StoreJob capture;
  private final Set<Cell> setAside;
  private final ArrayList<ForestCell> leavesToDerive = new ArrayList<>();
  private final HashSet<ForestCell> nearbyLeaves = new HashSet<>();

  private LeafWriteStates(IntactGround history, SolveHistory.StoreJob capture, Set<Cell> setAside) {
    this.history = history;
    this.capture = capture;
    this.setAside = setAside;
  }

  /// Takes the final footprint, including selected restorations, without adding any new writes. A
  /// cell set aside plans nothing: its record stays as it is and its captured block stands.
  static void record(IntactGround history, SolveHistory.StoreJob capture, Set<Cell> setAside) {
    var states = new LeafWriteStates(history, capture, setAside);
    states.prepareLeafWrites();
    if (!states.leavesToDerive.isEmpty()) {
      states.recordAppliedStates(states.distancesFrom(states.supportingLogs()));
    }
  }

  /// Records leaf states that are already known and collects the writes that need a support path. A
  /// bare legacy target cannot establish any exact applied properties.
  private void prepareLeafWrites() {
    for (var entry : history.columns.entrySet()) {
      long key = entry.getKey();
      int x = (int) (key >> 32);
      int z = (int) key ^ Integer.MIN_VALUE;
      for (var cell : entry.getValue().writes().entrySet()) {
        var write = cell.getValue();
        var target = write.target();
        if (!leaf(target.block()) || !target.properties().containsKey(DISTANCE)) continue;
        if (setAside.contains(new Cell(x, z, cell.getKey()))) continue;
        if (inPlace(write)) {
          cell.setValue(write.withApplied(write.witnessed()));
        } else if ("true".equals(target.properties().get("persistent"))) {
          cell.setValue(write.withApplied(target));
        } else {
          leavesToDerive.add(new ForestCell(x, cell.getKey(), z));
        }
      }
    }
  }

  /// Vanilla's equality mask omits just distance, leaving an in-place leaf's exact capture intact.
  private static boolean inPlace(Write write) {
    if (!write.target().block().equals(write.witnessed().block())) return false;
    if (write.target().equals(write.witnessed())) return true;
    var captured = new HashMap<>(write.witnessed().properties());
    captured.put(DISTANCE, write.target().properties().get(DISTANCE));
    return captured.equals(write.target().properties());
  }

  /// Every intermediate leaf on a path of length at most six is within five steps of an edited
  /// leaf. Discover their union once, along with the log endpoints, before assigning distances.
  private ArrayDeque<ForestCell> supportingLogs() {
    var frontier = new ArrayDeque<>(leavesToDerive);
    var seen = new HashSet<>(leavesToDerive);
    var logs = new ArrayDeque<ForestCell>();
    nearbyLeaves.addAll(leavesToDerive);
    for (int distance = 1; distance <= REACH && !frontier.isEmpty(); distance++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        var cell = frontier.remove();
        for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
          var adjacent = adjacent(cell, direction);
          if (adjacent == null || !seen.add(adjacent)) continue;
          var role = effectiveRole(adjacent);
          if (role == Role.LOG) {
            logs.add(adjacent);
          } else if (distance < REACH && role == Role.LEAF) {
            nearbyLeaves.add(adjacent);
            frontier.add(adjacent);
          }
        }
      }
    }
    return logs;
  }

  /// One frontier from all log endpoints assigns the shortest distance through the same leaves.
  private Map<ForestCell, Integer> distancesFrom(ArrayDeque<ForestCell> frontier) {
    var distances = new HashMap<ForestCell, Integer>();
    for (int distance = 1; distance <= REACH && !frontier.isEmpty(); distance++) {
      for (int remaining = frontier.size(); remaining > 0; remaining--) {
        var cell = frontier.remove();
        for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
          var adjacent = adjacent(cell, direction);
          if (nearbyLeaves.remove(adjacent)) {
            distances.put(adjacent, distance);
            frontier.add(adjacent);
          }
        }
      }
    }
    return distances;
  }

  /// Missing snapshot cells have no role, as in Engine planning. Use the exact captured-state read
  /// so a change to any observed part of a support path invalidates its saved prediction.
  private Role effectiveRole(ForestCell cell) {
    var column = history.columns.get(Ground.key(cell.x(), cell.z()));
    boolean planned = column != null && !setAside.contains(new Cell(cell.x(), cell.z(), cell.y()));
    var write = planned ? column.writes().get(cell.y()) : null;
    if (write != null) {
      return role(write.target().block());
    }
    try {
      return role(capture.state(cell.x(), cell.y(), cell.z()).block());
    } catch (IllegalStateException unknown) {
      return Role.NONE;
    }
  }

  private static Role role(String block) {
    if (!block.startsWith("minecraft:")) return Role.NONE;
    String id = Ground.shortId(block);
    if (VanillaTraits.LEAVES.contains(id)) return Role.LEAF;
    return supportLog(id) ? Role.LOG : Role.NONE;
  }

  /// Coordinates outside the capture's integer address space cannot wrap into a path.
  private static ForestCell adjacent(ForestCell cell, int direction) {
    var next = cell.step(direction);
    long distance =
        Math.abs((long) next.x() - cell.x())
            + Math.abs((long) next.y() - cell.y())
            + Math.abs((long) next.z() - cell.z());
    return distance == 1 ? next : null;
  }

  /// The pack's log role also covers wood, stripped variants, and Nether stems and hyphae.
  private static boolean supportLog(String id) {
    if (id.startsWith("stripped_")) {
      id = id.substring("stripped_".length());
    }
    if (id.endsWith("_wood")) {
      id = id.substring(0, id.length() - "_wood".length()) + "_log";
    }
    return VanillaTraits.LOG.contains(id)
        || switch (id) {
          case "crimson_stem", "crimson_hyphae", "warped_stem", "warped_hyphae" -> true;
          default -> false;
        };
  }

  private static boolean leaf(String block) {
    return block.startsWith("minecraft:") && Forest.leaf(block);
  }

  /// Keep the target, witness and original even when Engine applies different leaf properties.
  private void recordAppliedStates(Map<ForestCell, Integer> distances) {
    for (var leaf : leavesToDerive) {
      var writes = history.columns.get(Ground.key(leaf.x(), leaf.z())).writes();
      var write = writes.get(leaf.y());
      int distance = distances.getOrDefault(leaf, UNSUPPORTED_DISTANCE);
      var applied = withDistance(write.target(), distance);
      writes.put(leaf.y(), write.withApplied(applied));
    }
  }

  /// The Vanilla pack leaves persistence, waterlogging and all other target properties intact.
  static BlockState withDistance(BlockState leaf, int distance) {
    var properties = new HashMap<>(leaf.properties());
    properties.put(DISTANCE, Integer.toString(distance));
    return new BlockState(leaf.block(), properties);
  }
}
