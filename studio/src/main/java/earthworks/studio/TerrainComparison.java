package earthworks.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// Summarizes the same comparison for the full review and the narrow dock. The location scan runs
/// once on the preview worker. Exact writes are counted separately from earth volume.
record TerrainComparison(String summary, String compact) {
  /// A first proposal lists its totals. Only a saved solve supplies a baseline for differences.
  static TerrainComparison of(FrozenSurface proposed, Optional<FrozenSurface> saved) {
    if (saved.isEmpty()) {
      String totals = proposalTotals(proposed);
      return new TerrainComparison(totals, totals);
    }
    var prior = saved.orElseThrow();
    var changes = new ArrayList<String>();
    boolean cut = proposed.cut() != prior.cut();
    boolean fill = proposed.fill() != prior.fill();
    if (cut) changes.add(change("Cut", prior.cut(), proposed.cut()));
    if (fill) changes.add(change("Fill", prior.fill(), proposed.fill()));
    var before = prior.exact();
    var after = proposed.exact();
    compareLocations(changes, "Clear", before.cleared(), after.cleared());
    compareLocations(changes, "Place", before.placed(), after.placed());
    compareLocations(changes, "Restore", before.restored(), after.restored());
    if (!cut && !fill) return equalVolumes(prior, proposed, changes);

    String compact = String.join(" · ", changes);
    if (!cut) changes.add("Cut " + proposed.cut() + " unchanged");
    if (!fill) changes.add("Fill " + proposed.fill() + " unchanged");
    return new TerrainComparison(String.join(" · ", changes), compact);
  }

  /// An exact edit can change a block below an unchanged surface, outside the grading volumes.
  private static String proposalTotals(FrozenSurface surface) {
    var totals = new ArrayList<String>();
    totals.add(gradingTotals(surface));
    var exact = surface.exact();
    addExactCount(totals, "Clear", exact.cleared());
    addExactCount(totals, "Place", exact.placed());
    addExactCount(totals, "Restore", exact.restored());
    return String.join(" · ", totals);
  }

  private static void addExactCount(List<String> totals, String label, CellLocations cells) {
    if (cells.size() > 0) totals.add(label + " " + cells.size());
  }

  private static String gradingTotals(FrozenSurface surface) {
    return "Cut " + surface.cut() + " · Fill " + surface.fill();
  }

  /// When exact counts match, new locations distinguish the two sets of intended edits.
  private static void compareLocations(
      List<String> changes, String label, CellLocations before, CellLocations after) {
    if (before.size() != after.size()) {
      changes.add(change(label, before.size(), after.size()));
      return;
    }
    int newCells = after.movedFrom(before);
    if (newCells > 0) changes.add(atNewCells(label, newCells));
  }

  /// Equal volumes can target different cells. The fingerprint also covers details that the
  /// location comparison cannot describe, such as material runs and source guards.
  private static TerrainComparison equalVolumes(
      FrozenSurface prior, FrozenSurface proposed, List<String> changes) {
    long newCells = FrozenSurface.cellsMoved(prior, proposed);
    if (newCells > 0) changes.add(atNewCells("Cut or fill", newCells));
    if (changes.isEmpty()
        && !proposed.content().isEmpty()
        && !prior.content().isEmpty()
        && !proposed.content().equals(prior.content())) changes.add("Solution details changed");
    if (changes.isEmpty()) {
      String compact = "Same as the saved solve";
      return new TerrainComparison(compact + " · " + proposalTotals(proposed), compact);
    }
    String compact = String.join(" · ", changes);
    return new TerrainComparison(compact + " · " + gradingTotals(proposed), compact);
  }

  private static String atNewCells(String label, long cells) {
    return label + " at " + cells + (cells == 1 ? " new cell" : " new cells");
  }

  private static String change(String name, long was, long now) {
    return name + " " + was + " → " + now;
  }
}
