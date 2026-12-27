package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Stop;

/// The proposed terrain writes before history adds restorations of retired writes.
record TerrainEdits(
    List<Layered> rows,
    Vegetation vegetation,
    List<Placement> openingClears,
    List<Placement> sources) {

  TerrainEdits {
    rows = List.copyOf(rows);
    openingClears = List.copyOf(openingClears);
    sources = List.copyOf(sources);
  }

  /// Captures displaced vegetation separately from explicit clears, since a fill may replace it.
  record Vegetation(
      boolean clearAll,
      Set<ForestCell> displaced,
      Set<ForestCell> beyondOpenings,
      List<Placement> clears,
      List<Placement> plantings,
      Set<ForestCell> retainedAttachedData,
      List<Stop> stops) {
    static final Vegetation NONE =
        new Vegetation(false, Set.of(), Set.of(), List.of(), List.of(), Set.of(), List.of());

    Vegetation {
      displaced = Collections.unmodifiableSet(new TreeSet<>(displaced));
      beyondOpenings = Set.copyOf(beyondOpenings);
      clears = List.copyOf(clears);
      plantings = List.copyOf(plantings);
      retainedAttachedData = Set.copyOf(retainedAttachedData);
      stops = List.copyOf(stops);
    }
  }

  /// Captures the openings after reserving the cells that water will replace directly.
  static TerrainEdits capture(Ground ground, Grade grade, List<Layered> rows, Landscape land) {
    Set<ForestCell> retained =
        land.clearAll
            ? land.forest.attachedData.stream()
                .filter(position -> !land.obstructs(position))
                .collect(Collectors.toUnmodifiableSet())
            : Set.of();
    var vegetation =
        new Vegetation(
            land.clearAll,
            land.displacedVegetation,
            land.beyondOpenings,
            Landscape.toExactCellEdits(land.exactClears),
            Landscape.toExactCellEdits(land.planted),
            retained,
            land.optionalClearanceStops);
    var sources = grade.water == null ? List.<Placement>of() : grade.water.sources();
    Set<Cell> sourceCells = sources.stream().map(Placement::cell).collect(Collectors.toSet());
    var openingClears = Materials.openingClears(ground, grade, sourceCells);
    return new TerrainEdits(rows, vegetation, openingClears, sources);
  }

  /// The same edits with other rows.
  TerrainEdits withRows(List<Layered> other) {
    return new TerrainEdits(other, vegetation, openingClears, sources);
  }

  /// Combines the authored placement sections in their replay order.
  List<Placement> placementsForFreeze() {
    var placements = new ArrayList<>(vegetation.plantings());
    placements.addAll(sources);
    return placements;
  }
}
