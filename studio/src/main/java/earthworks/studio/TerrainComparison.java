package earthworks.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// Summarizes the same comparison for the full review and the narrow dock. The location scan runs
/// once on the preview worker. Exact writes are counted separately from earth volume.
record TerrainComparison(String summary, String compact) {
  static TerrainComparison of(FrozenSurface proposed, Optional<FrozenSurface> saved) {
    String totals = "Cut " + proposed.cut() + " · Fill " + proposed.fill();
    if (saved.isEmpty()) {
      int restored = proposed.exact().restored().size();
      if (restored > 0) totals += " · Restore " + restored;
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
    compareLocations(changes, "Clear", "removal", before.cleared(), after.cleared());
    compareLocations(changes, "Place", "placement", before.placed(), after.placed());
    compareLocations(changes, "Restore", "restoration", before.restored(), after.restored());
    if (!cut && !fill) return equalVolumes(prior, proposed, changes, totals);

    String compact = String.join(" · ", changes);
    if (!cut) changes.add("Cut " + proposed.cut() + " unchanged");
    if (!fill) changes.add("Fill " + proposed.fill() + " unchanged");
    return new TerrainComparison(String.join(" · ", changes), compact);
  }

  private static void compareLocations(
      List<String> changes, String label, String noun, CellLocations before, CellLocations after) {
    if (before.size() != after.size()) {
      changes.add(change(label, before.size(), after.size()));
      return;
    }
    int moved = after.movedFrom(before);
    if (moved != 0) changes.add(moved + " " + noun + (moved == 1 ? "" : "s") + " moved");
  }

  private static TerrainComparison equalVolumes(
      FrozenSurface prior, FrozenSurface proposed, List<String> changes, String totals) {
    long moved = FrozenSurface.cellsMoved(prior, proposed);
    if (moved > 0) {
      String movement = moved + (moved == 1 ? " cell" : " cells") + " moved";
      changes.add(changes.isEmpty() ? "Same counts, different cells: " + movement : movement);
    }
    if (changes.isEmpty()
        && !proposed.content().isEmpty()
        && !prior.content().isEmpty()
        && !proposed.content().equals(prior.content()))
      changes.add("Same cells, different terrain details");
    if (changes.isEmpty())
      return new TerrainComparison(
          "Same result as before: cut " + proposed.cut() + ", fill " + proposed.fill(),
          "Same result as before");
    String compact = String.join(" · ", changes);
    return new TerrainComparison(compact + " · " + totals, compact);
  }

  private static String change(String name, long was, long now) {
    return name + " " + was + " → " + now;
  }
}
