package earthworks.authoring;

import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/// Tracks no-ops that could be legacy completed restorations or still-active authored writes.
final class AcceptedFootprint {
  static final AcceptedFootprint NONE = new AcceptedFootprint(Map.of());

  private final Map<Long, NavigableSet<Integer>> candidates;

  private AcceptedFootprint(Map<Long, NavigableSet<Integer>> candidates) {
    this.candidates = candidates;
  }

  /// Only a write with both states equal to its original needs the solution to decide ownership.
  static AcceptedFootprint retirementCandidates(IntactGround ground) {
    var candidates = new TreeMap<Long, NavigableSet<Integer>>();
    for (var entry : ground.columns.entrySet()) {
      var column = entry.getValue();
      for (var cell : column.writes().entrySet()) {
        int y = cell.getKey();
        var original = column.original(y);
        var write = cell.getValue();
        if (original.equals(write.target()) && original.equals(write.witnessed())) {
          candidates.computeIfAbsent(entry.getKey(), _ -> new TreeSet<>()).add(y);
        }
      }
    }
    return new AcceptedFootprint(candidates);
  }

  boolean isEmpty() {
    return candidates.isEmpty();
  }

  /// Intersects the authored interval with candidate heights without expanding it into cells.
  void claim(long key, int low, int high) {
    var column = candidates.get(key);
    if (column != null) {
      column.subSet(low, true, high, true).clear();
      if (column.isEmpty()) candidates.remove(key);
    }
  }

  /// Mutates the accepted ground only after the paired solution has been read successfully.
  void releaseUnclaimed(IntactGround ground) {
    for (var entry : candidates.entrySet()) {
      var writes = Objects.requireNonNull(ground.columns.get(entry.getKey())).writes();
      writes.keySet().removeAll(entry.getValue());
      if (writes.isEmpty()) {
        ground.columns.remove(entry.getKey());
      }
    }
  }
}
