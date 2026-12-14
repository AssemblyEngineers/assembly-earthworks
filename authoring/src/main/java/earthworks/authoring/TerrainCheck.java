package earthworks.authoring;

import static earthworks.authoring.Grade.heldGround;
import static earthworks.authoring.Grade.heldGroundSubject;
import static earthworks.authoring.Grade.numberText;
import static earthworks.authoring.Ground.AIR;
import static earthworks.authoring.Ground.DX;
import static earthworks.authoring.Ground.DZ;
import static earthworks.authoring.Ground.SOIL;
import static earthworks.authoring.Ground.air;
import static earthworks.authoring.Ground.fluid;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.Run;
import earthworks.authoring.TerrainEdits.Vegetation;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Rational;

/// Reconstructs terrain from final operations using constraints frozen before grading.
final class TerrainCheck {
  private final Ground surveyedGround;
  private final Element design;
  private final Rational cutSlope;
  private final Rational fillSlope;
  private final boolean[] hasPin;
  private final boolean[] holdIntactHeight;
  private final int[] pinnedTopY;
  private final int[] faceMask;
  private final int[] clearanceAbove;
  private final boolean changeShore;
  private final boolean[] isFittedFormation;
  private final boolean[] hasOpening;
  private final int[] openingFromY;
  private final int[] openingToY;
  private final Rational[] terraceSlopeByColumn;
  private final Map<Rational, Integer> terraceSlopeRows;
  private final WaterBodies water;

  /// Snapshots the grade arrays, indexed as in [Ground], before clamping can change the rules. The
  /// survey and water footprints are shared, not copied: the capture belongs to Ground, and
  /// freezing the footprint owner forbids adding another bed or bank after this point.
  TerrainCheck(Ground ground, Grade rules) {
    this.surveyedGround = ground;
    design = rules.design;
    cutSlope = rules.cutSlope;
    fillSlope = rules.fillSlope;

    hasPin = rules.hasPin.clone();
    holdIntactHeight = rules.holdIntactHeight.clone();
    pinnedTopY = rules.pinnedTopY.clone();
    faceMask = rules.faceMask.clone();
    clearanceAbove = rules.clearanceAbove.clone();
    changeShore = rules.changeShore;
    isFittedFormation = rules.isFittedFormation.clone();
    hasOpening = rules.hasOpening.clone();
    openingFromY = rules.openingFromY.clone();
    openingToY = rules.openingToY.clone();
    terraceSlopeByColumn = rules.terraceSlopeByColumn.clone();
    terraceSlopeRows =
        rules.terraceSlopeRows.isEmpty() ? Map.of() : new IdentityHashMap<>(rules.terraceSlopeRows);

    water = rules.water;
    if (water != null) {
      water.freezeFootprints();
    }
  }

  void verify(List<Layered> rows) {
    verify(
        new TerrainEdits(rows, Vegetation.NONE, List.of(), List.of()),
        (x, y, z) -> WaterBodies.Climate.UNKNOWN);
  }

  /// Checks reconstructed writes first, then support, profiles and soil in the final surface.
  WriteFootprint verify(TerrainEdits edits, WaterBodies.Biomes biomes) {
    var vegetation = edits.vegetation();
    verifyStructures(vegetation);
    var exact = verifyFootprint(edits);
    // Replay owns the outer array. Columns still belong to the capture until a write
    // detaches one; the water-source replay observes the same copy-on-write rule.
    String[][] reconstructedCells = surveyedGround.cells.clone();
    int[] finalTopY = surveyedGround.intactTopY.clone();
    boolean[] soilCheckColumns = new boolean[surveyedGround.columnCount];

    removeVegetation(reconstructedCells, vegetation);
    for (var row : edits.rows()) {
      applyColumn(reconstructedCells, finalTopY, soilCheckColumns, row, exact);
    }
    if (!exact.openingClears().isEmpty()) {
      throw stopped(
          exact.openingClears().keySet().iterator().next(),
          "An opening clear is outside its opening.");
    }
    applyPlantings(reconstructedCells, vegetation.plantings());

    if (water != null) {
      water.verify(reconstructedCells, edits.sources(), biomes);
    }

    // Support applies to every changed surface. Only after checking it may a lined bed
    // leave the soil mask: its specified shore material is not terrestrial soil.
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      verifySurface(reconstructedCells[i], finalTopY, i);
      if (water != null && water.isBedColumn(i)) {
        soilCheckColumns[i] = false;
      }
    }
    verifySoil(finalTopY, reconstructedCells, soilCheckColumns);
    return exact;
  }

  /// Tracks ownership across all writes, including restorations added after the terrain replay.
  record WriteFootprint(
      Map<Long, Layered> rows,
      Set<Cell> claimed,
      Map<Cell, Placement> openingClears,
      Set<Cell> sources) {}

  /// Restorations must be disjoint from every terrain edit. The replay already incorporates their
  /// original terrain, so applying them again would leave the reconstructed terrain intact.
  void verifyRestorations(WriteFootprint footprint, List<Restoration> restorations) {
    for (var restoration : restorations) {
      var cell = restoration.cell();
      claim(footprint.claimed(), footprint.rows(), cell, false);
      if (!restoration
          .original()
          .block()
          .equals(surveyedGround.read(cell.x(), cell.y(), cell.z()))) {
        throw stopped(cell, "A restoration does not match the original ground.");
      }
    }
  }

  /// Establishes a single owner per exact write. Placements can replace cuts.
  private WriteFootprint verifyFootprint(TerrainEdits edits) {
    var rows = indexRows(edits.rows());
    var claimed = new HashSet<Cell>();
    var openings = new LinkedHashMap<Cell, Placement>();
    var sources = new HashSet<Cell>();
    var land = edits.vegetation();
    for (var clear : land.clears()) {
      Cell cell = clear.cell();
      claim(claimed, rows, cell, false);
      if (!land.displaced().contains(new ForestCell(cell.x(), cell.y(), cell.z()))
          || !expectedClear(clear, surveyedGround.read(cell.x(), cell.y(), cell.z()))) {
        throw stopped(cell, "A vegetation clear does not match the displaced plant.");
      }
    }
    for (var clear : edits.openingClears()) {
      claim(claimed, rows, clear.cell(), false);
      openings.put(clear.cell(), clear);
    }
    for (var planting : land.plantings()) {
      claim(claimed, rows, planting.cell(), true);
    }
    for (var source : edits.sources()) {
      claim(claimed, rows, source.cell(), true);
      if (water == null) {
        throw stopped(source.cell(), "The proposed water source cannot be placed here.");
      }
      sources.add(source.cell());
    }
    for (var plant : land.displaced()) {
      var cell = Cell.fromWorldCoordinates(plant.x(), plant.y(), plant.z());
      if (!claimed.contains(cell) && !inRun(rows.get(key(cell.x(), cell.z())), cell.y())) {
        throw stopped(cell, "Displaced vegetation has no clear or replacement.");
      }
    }
    return new WriteFootprint(rows, claimed, openings, sources);
  }

  /// Checks row order and interval ownership before indexing rows for the exact edits.
  private Map<Long, Layered> indexRows(List<Layered> edits) {
    var rows = new HashMap<Long, Layered>();
    long previous = Long.MIN_VALUE;
    for (var row : edits) {
      long column = key(row.x(), row.z());
      if (!rows.isEmpty() && column <= previous) {
        throw stopped(
            new Cell(row.x(), row.z(), row.intactY()), "Terrain rows overlap or are out of order.");
      }
      verifyRuns(row);
      rows.put(column, row);
      previous = column;
    }
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (hasOpening[i]
          && !rows.containsKey(key(surveyedGround.worldX[i], surveyedGround.worldZ[i]))) {
        throw surveyedGround.stop(
            "The proposed terrain is missing its opening row.", i, openingFromY[i]);
      }
    }
    return rows;
  }

  /// Assigns an exact cell without allowing a run or another exact operation to write it too.
  private void claim(Set<Cell> claimed, Map<Long, Layered> rows, Cell cell, boolean canReplaceCut) {
    int column = surveyedGround.at(cell.x(), cell.z());
    if (column < 0) {
      throw surveyedGround.noAreaCovers(cell.x(), cell.y(), cell.z());
    }
    writeAllowed(column, cell.y());
    var row = rows.get(key(cell.x(), cell.z()));
    boolean inCut = row != null && cell.y() > row.targetY() && cell.y() <= row.intactY();
    if (!claimed.add(cell) || inRun(row, cell.y()) || !canReplaceCut && inCut) {
      throw stopped(cell, "The terrain change has conflicting edits at this cell.");
    }
  }

  private static boolean inRun(Layered row, int y) {
    return row != null && row.runs().stream().anyMatch(run -> run.low() <= y && y <= run.high());
  }

  /// Ensures each interval has one owner and ends within the row's declared surface.
  private void verifyRuns(Layered row) {
    long previous = Long.MIN_VALUE;
    for (var run : row.runs()) {
      if (run.low() <= previous || run.high() < run.low() || run.high() > row.targetY()) {
        throw stopped(
            new Cell(row.x(), row.z(), run.low()),
            "Material runs overlap or extend beyond the terrain.");
      }
      previous = run.high();
    }
  }

  private Refusal stopped(Cell cell, String reason) {
    return new Refusal(reason, Ground.cell(cell.x(), cell.y(), cell.z()));
  }

  private static boolean expectedClear(Placement clear, String block) {
    return clear.material().block().equals(block) && clear.material().properties().isEmpty();
  }

  /// Retires only captured organisms; aquatic blocks remain part of the protected survey.
  private void removeVegetation(String[][] reconstructedCells, Vegetation land) {
    for (var plant : land.displaced()) {
      int column = surveyedGround.at(plant.x(), plant.z());
      int y = plant.y();
      if (column < 0) {
        throw surveyedGround.noAreaCovers(plant.x(), y, plant.z());
      }
      writeAllowed(column, y);
      String original = surveyedGround.block(column, y);
      if (!Forest.organism(original) || surveyedGround.waterAt(plant.x(), y, plant.z())) {
        String policy = land.clearAll() ? "Clear throughout work areas" : "Clear only where needed";
        throw surveyedGround
            .stop(
                "Vegetation to clear set to " + policy + " cannot remove " + original + " here.",
                column,
                y)
            .at(surveyedGround.subject("clear"));
      }
      editableColumn(reconstructedCells, column)[y - surveyedGround.minY] = AIR;
    }
  }

  /// Replays a column's natural cut and material writes before measuring its actual new surface.
  private void applyColumn(
      String[][] reconstructedCells,
      int[] finalTopY,
      boolean[] soilCheckColumns,
      Layered row,
      WriteFootprint exact) {
    int column = surveyedGround.at(row.x(), row.z());
    if (column < 0) {
      throw surveyedGround.noAreaCovers(row.x(), row.intactY(), row.z());
    }
    int intact = surveyedGround.intactTopY[column];
    int target = row.targetY();
    validateRow(row, column, intact, target);

    // A witness-only row makes no edit and can be verified against the shared column.
    String[] blocks =
        target < intact || !row.runs().isEmpty() || hasOpening[column]
            ? editableColumn(reconstructedCells, column)
            : reconstructedCells[column];
    applyCut(blocks, column, target, intact);
    applyOpening(blocks, column, row, exact);
    for (var run : row.runs()) {
      for (int y = run.low(); y <= run.high(); y++) {
        if (isOpen(column, y)) {
          throw surveyedGround.stop(
              "The terrain change would write " + run.material().block() + " into an opening.",
              column,
              y);
        }
        applyMaterial(blocks, column, y, run, intact, target);
      }
    }

    int top = verifyReplayedHeight(blocks, column, intact, target);
    finalTopY[column] = top;
    soilCheckColumns[column] = intact != top;
    if (soilCheckColumns[column] && target < surveyedGround.maxY) {
      String above = blocks[target + 1 - surveyedGround.minY];
      if (!air(above) && !fluid(above) && !Forest.crown(above)) {
        throw surveyedGround.stop(
            "A non-ground block (" + above + ") sits directly above the changed surface.",
            column,
            target + 1);
      }
    }
  }

  private boolean isOpen(int column, int y) {
    return hasOpening[column] && y >= openingFromY[column] && y <= openingToY[column];
  }

  /// Checks the captured removals against the opening. A source can replace natural ground there.
  private void applyOpening(String[] blocks, int column, Layered row, WriteFootprint exact) {
    if (!hasOpening[column]) {
      return;
    }
    for (int y = openingFromY[column]; y <= openingToY[column]; y++) {
      String existing = blocks[y - surveyedGround.minY];
      var cell = new Cell(row.x(), row.z(), y);
      var clear = exact.openingClears().remove(cell);
      boolean isClearable =
          air(existing) || y <= row.intactY() && surveyedGround.natural.contains(existing);
      if (!isClearable) {
        throw surveyedGround.stop(
            "The opening cannot clear this block: " + existing + ".", column, y);
      }
      if (air(existing)) {
        if (clear != null) {
          throw stopped(cell, "An opening clear has no ground to remove.");
        }
        continue;
      }
      if (clear == null ? !exact.sources().contains(cell) : !expectedClear(clear, existing)) {
        throw stopped(cell, "An opening clear is missing or does not match the surveyed ground.");
      }
      writeAllowed(column, y);
      blocks[y - surveyedGround.minY] = AIR;
    }
  }

  /// Checks the stored survey witness and constraints before any row writes are replayed.
  private void validateRow(Layered row, int column, int intact, int target) {
    boolean sameOpening =
        row.hasOpening() == hasOpening[column]
            && (!row.hasOpening()
                || row.openingFromY() == openingFromY[column]
                    && row.openingToY() == openingToY[column]);
    if (!sameOpening) {
      throw surveyedGround.stop(
          "The proposed terrain records a different opening here than the fitted surface asks for.",
          column,
          intact);
    }
    if (row.intactY() != intact) {
      throw surveyedGround.stop(
          "The proposed terrain records the original ground at Y "
              + row.intactY()
              + ", but the survey found it at Y "
              + intact
              + ".",
          column,
          intact);
    }
    if (row.faceMask() != faceMask[column]) {
      throw surveyedGround.stop(
          "The proposed terrain records different retaining faces here. Expected face mask "
              + faceMask[column]
              + ", found "
              + row.faceMask()
              + ".",
          column,
          intact);
    }
    if (target < surveyedGround.minY || target > surveyedGround.maxY) {
      throw surveyedGround.stop(
          "The proposed surface is at Y "
              + target
              + ", outside the surveyed range of Y "
              + surveyedGround.minY
              + " to Y "
              + surveyedGround.maxY
              + ".",
          column,
          intact);
    }
  }

  /// Requires backing all the way up to the declared fill height and measures the top
  /// independently.
  private int verifyReplayedHeight(String[] blocks, int column, int intact, int target) {
    for (int y = intact + 1; y <= target; y++) {
      if (isOpen(column, y)) {
        continue;
      }
      if (!surveyedGround.natural.contains(blocks[y - surveyedGround.minY])) {
        throw surveyedGround.stop("The fill has a gap below its surface.", column, y);
      }
    }

    int top = surveyedGround.maxY;
    while (top > surveyedGround.minY
        && !surveyedGround.natural.contains(blocks[top - surveyedGround.minY])) {
      top--;
    }
    if (top != target) {
      throw surveyedGround.stop(
          "The terrain does not match the proposed surface. The proposal sets Y "
              + target
              + ", but the terrain reaches Y "
              + top
              + ".",
          column,
          top);
    }
    return top;
  }

  /// Allows a cut only through dry natural ground or an already empty cell.
  private void applyCut(String[] blocks, int column, int target, int intact) {
    for (int y = target + 1; y <= intact; y++) {
      writeAllowed(column, y);
      verifyDryCut(column, y);
      String existing = blocks[y - surveyedGround.minY];
      if (!surveyedGround.natural.contains(existing) && !air(existing)) {
        throw surveyedGround.stop("The cut cannot remove this block: " + existing + ".", column, y);
      }
      blocks[y - surveyedGround.minY] = AIR;
    }
  }

  /// Allows natural material writes without filling a cave or replacing protected fluid.
  private void applyMaterial(String[] blocks, int column, int y, Run run, int intact, int target) {
    writeAllowed(column, y);
    int offset = y - surveyedGround.minY;
    String existing = blocks[offset];
    String material = run.material().block();
    verifyReplaceableGround(column, y, existing);

    if (!surveyedGround.natural.contains(material) || fluid(material)) {
      throw surveyedGround.stop(
          "The fill must use a natural ground block. It uses " + material + ".", column, y);
    }
    if (y <= intact && air(existing) && y < target) {
      throw surveyedGround.stop(
          "The terrain change would fill part of an existing cave.", column, y);
    }
    blocks[offset] = material;
  }

  /// Keeps wet cells unless shoreline changes allow replacement of a non-lava fluid.
  private void verifyReplaceableGround(int column, int y, String existing) {
    if (surveyedGround.waterAt(surveyedGround.worldX[column], y, surveyedGround.worldZ[column])) {
      if (!changeShore || !fluid(existing) || existing.equals("minecraft:lava")) {
        var refusal =
            surveyedGround.stop(
                "The terrain change cannot replace this wet block: "
                    + existing
                    + ". Existing shorelines is set to "
                    + (changeShore ? "Allow shoreline changes" : "Keep the shore")
                    + ".",
                column,
                y);
        if (!changeShore && fluid(existing) && !existing.equals("minecraft:lava")) {
          refusal.at(surveyedGround.subject("shoreline"));
        }
        throw refusal;
      }
    } else if (!air(existing) && !surveyedGround.natural.contains(existing)) {
      throw surveyedGround.stop(
          "The terrain change cannot replace this block: " + existing + ".", column, y);
    }
  }

  /// Replants organisms only into empty, unpinned columns after grading has finished.
  private void applyPlantings(String[][] reconstructedCells, List<Placement> plantings) {
    for (var planting : plantings) {
      var cell = planting.cell();
      int column = surveyedGround.at(cell.x(), cell.z());
      int y = cell.y();
      String material = planting.material().block();
      writeAllowed(column, y);
      if (!Forest.organism(material)
          || hasPin[column]
          || !air(reconstructedCells[column][y - surveyedGround.minY])) {
        throw surveyedGround
            .stop(
                "Replanting set to Match sampled vegetation cannot place " + material + " here.",
                column,
                y)
            .at(surveyedGround.subject("replant"));
      }
      editableColumn(reconstructedCells, column)[y - surveyedGround.minY] = material;
    }
  }

  /// Detaches a borrowed column on its first edit; later edits reuse that private copy.
  private String[] editableColumn(String[][] reconstructedCells, int column) {
    if (reconstructedCells[column] == surveyedGround.cells[column]) {
      reconstructedCells[column] = reconstructedCells[column].clone();
    }
    return reconstructedCells[column];
  }

  /// Validates the final surface against held heights, formation clearance and its joins.
  private void verifySurface(String[] blocks, int[] finalTopY, int column) {
    int y = finalTopY[column];
    if (holdIntactHeight[column] && y != surveyedGround.intactTopY[column]) {
      throw surveyedGround
          .stop(
              "The proposed surface is at Y "
                  + y
                  + ", but "
                  + heldGround(surveyedGround, column)
                  + " must stay at Y "
                  + surveyedGround.intactTopY[column]
                  + ".",
              column,
              y)
          .at(heldGroundSubject(surveyedGround, column));
    }
    if (hasPin[column] && y != pinnedTopY[column]) {
      throw surveyedGround.stop(
          "The proposed surface does not keep its required height. It is at Y "
              + y
              + ", but must be at Y "
              + pinnedTopY[column]
              + ".",
          column,
          y);
    }
    for (int offset = 1; offset <= clearanceAbove[column]; offset++) {
      if (!air(blocks[y + offset - surveyedGround.minY])) {
        throw surveyedGround
            .stop(
                "Fitted surface data under Landforms to fit requires "
                    + clearanceAbove[column]
                    + " clear blocks above Y "
                    + y
                    + ", but found "
                    + blocks[y + offset - surveyedGround.minY]
                    + " at Y "
                    + (y + offset)
                    + ".",
                column,
                y + offset)
            .at(surveyedGround.subject("fits"));
      }
    }

    verifyShape(finalTopY, column, y);
    // Every column is a start, so east and south cover each straight pair once in
    // the orientation used to select the destination's cut or fill grade.
    profile(column, 1, finalTopY);
    profile(column, 3, finalTopY);
    if (y != surveyedGround.intactTopY[column]
        && (y <= surveyedGround.minY
            || !surveyedGround.natural.contains(blocks[y - 1 - surveyedGround.minY]))) {
      throw surveyedGround.stop("The changed surface has no solid ground beneath it.", column, y);
    }
  }

  /// A recess or fin needs four connected neighbours; a declared face breaks that check.
  private void verifyShape(int[] finalTopY, int column, int y) {
    int lowest = Integer.MAX_VALUE;
    int highest = Integer.MIN_VALUE;
    for (int direction = 0; direction < 4; direction++) {
      int adjacent = surveyedGround.neighbour[column][direction];
      if (!linked(column, adjacent, direction)) {
        return;
      }
      lowest = Math.min(lowest, finalTopY[adjacent]);
      highest = Math.max(highest, finalTopY[adjacent]);
    }
    if ((long) y - lowest <= -2) {
      throw surveyedGround.stop(
          "The surface has a dip at least two blocks below all its neighbours.", column, y);
    }
    if ((long) y - highest >= 2) {
      throw surveyedGround.stop(
          "The surface has a spike at least two blocks above all its neighbours.", column, y);
    }
  }

  /// Refuses unknown or data-bearing blocks except at protected formations or retained trees.
  private void verifyStructures(Vegetation land) {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      for (int y = surveyedGround.minY; y <= surveyedGround.maxY; y++) {
        verifyStructureAt(land, i, y);
      }
    }
  }

  /// Identifies an unsafe structure at its first surveyed cell and owning area.
  private void verifyStructureAt(Vegetation land, int column, int y) {
    String block = surveyedGround.block(column, y);
    boolean hasData = VanillaTraits.BLOCK_ENTITY.contains(shortId(block));
    if (air(block) || !hasData && isOrdinaryGround(block)) {
      return;
    }
    int areaNumber = surveyedGround.boxNumberAt(surveyedGround.areas, column, y);
    if (areaNumber == 0
        || surveyedGround.boxNumberAt(surveyedGround.keep, column, y) > 0
        || isFittedFormation[column] && y <= pinnedTopY[column]) {
      return;
    }
    var plant = new ForestCell(surveyedGround.worldX[column], y, surveyedGround.worldZ[column]);
    if (hasData && land.retainedAttachedData().contains(plant)) {
      return;
    }
    String kind = hasData ? "a block that can store data" : "a built or unknown block";
    throw surveyedGround
        .stop("The survey found " + kind + " in Area " + areaNumber + ": " + block + ".", column, y)
        .at(surveyedGround.subject("areas", areaNumber - 1, "box"));
  }

  /// Recognizes the non-data-bearing survey contents that need no structure refusal.
  private boolean isOrdinaryGround(String block) {
    return surveyedGround.natural.contains(block) || fluid(block) || Forest.organism(block);
  }

  /// A cut may not meet fluid on any of its six faces, even below the surface.
  private void verifyDryCut(int column, int y) {
    int x = surveyedGround.worldX[column];
    int z = surveyedGround.worldZ[column];
    if (surveyedGround.waterAt(x, y, z)
        || surveyedGround.waterAt(x, y + 1, z)
        || surveyedGround.waterAt(x, y - 1, z)) {
      throw surveyedGround.stop("The cut touches water, lava or another wet block.", column, y);
    }
    for (int direction = 0; direction < 4; direction++) {
      if (surveyedGround.waterAt(x + DX[direction], y, z + DZ[direction])) {
        throw surveyedGround.stop("The cut touches water, lava or another wet block.", column, y);
      }
    }
  }

  /// Attributes a refused write to the area or keep that determined its permission.
  private void writeAllowed(int column, int y) {
    if (!surveyedGround.writable(column, y)) {
      throw surveyedGround.refusedWrite(column, y);
    }
  }

  private boolean linked(int column, int adjacent, int direction) {
    return adjacent >= 0
        && (faceMask[column] & (1 << direction)) == 0
        && (faceMask[adjacent] & (1 << (direction ^ 1))) == 0;
  }

  /// Checks every prefix from this start. A missing neighbour, face, pair of kept columns, or
  /// change of effective grade ends the run. At an override boundary the base grade applies.
  private void profile(int start, int direction, int[] heights) {
    int column = start;
    int distance = 0;
    Rational rule = null;
    while (true) {
      int adjacent = surveyedGround.neighbour[column][direction];
      if (!linked(column, adjacent, direction)
          || (surveyedGround.kept[column] && surveyedGround.kept[adjacent])) {
        return;
      }

      boolean terraceGrade =
          terraceSlopeByColumn[column] != null
              && terraceSlopeByColumn[column] == terraceSlopeByColumn[adjacent];
      Rational next =
          terraceGrade
              ? terraceSlopeByColumn[column]
              : (heights[adjacent] < surveyedGround.intactTopY[adjacent] ? cutSlope : fillSlope);
      if (rule != null && !rule.equals(next)) {
        return;
      }
      rule = next;
      distance++;

      long rise = Math.abs((long) heights[adjacent] - heights[start]);
      if (tooSteep(rise, distance, rule)) {
        boolean cut = heights[adjacent] < surveyedGround.intactTopY[adjacent];
        String slopeLabel = terraceGrade ? "Terrace slope" : cut ? "Cut slope" : "Fill slope";
        Refusal refusal =
            surveyedGround.stop(
                "The terrain exceeds the "
                    + slopeLabel
                    + " of "
                    + numberText(rule)
                    + ". The ground goes from Y "
                    + heights[start]
                    + " to Y "
                    + heights[adjacent]
                    + " over "
                    + distance
                    + " columns.",
                adjacent,
                heights[adjacent]);
        if (terraceGrade) {
          throw refusal.at(Grade.terraceSlopeSubject(surveyedGround, terraceSlopeRows, rule));
        }
        throw Grade.attributeSetting(
            refusal, surveyedGround, design, cut ? "cut_slope" : "fill_slope");
      }
      column = adjacent;
    }
  }

  /// Compares the rise against the exact rational grade's ceiling without overflowing products.
  private static boolean tooSteep(long rise, int distance, Rational rule) {
    if (rise == 0) {
      return false;
    }
    var roundedRise = BigInteger.valueOf(rise - 1).multiply(BigInteger.valueOf(rule.denominator()));
    var allowedRise = BigInteger.valueOf(distance).multiply(BigInteger.valueOf(rule.numerator()));
    return roundedRise.compareTo(allowedRise) >= 0;
  }

  /// Independently votes for the soil profile of each changed patch from its intact dry rim.
  private void verifySoil(
      int[] finalTopY, String[][] reconstructedCells, boolean[] soilCheckColumns) {
    boolean[] seen = new boolean[surveyedGround.columnCount];
    int[] patch = new int[surveyedGround.columnCount];
    var rim = new BitSet(surveyedGround.columnCount);
    for (int start = 0; start < surveyedGround.columnCount; start++) {
      if (seen[start] || !soilCheckColumns[start]) {
        continue;
      }
      rim.clear();
      int count = changedPatch(start, soilCheckColumns, seen, patch, rim);
      List<String> reference = referenceSoil(rim, finalTopY, start);
      for (int i = 0; i < count; i++) {
        int column = patch[i];
        verifyLayers(column, finalTopY[column], reference, reconstructedCells);
      }
    }
  }

  /// Queues every changed column once and counts each untouched cardinal neighbour once.
  private int changedPatch(
      int start, boolean[] soilCheckColumns, boolean[] seen, int[] patch, BitSet rim) {
    int count = 1;
    patch[0] = start;
    seen[start] = true;
    for (int i = 0; i < count; i++) {
      for (int adjacent : surveyedGround.neighbour[patch[i]]) {
        if (adjacent < 0) {
          continue;
        }
        if (!soilCheckColumns[adjacent]) {
          rim.set(adjacent);
        } else if (!seen[adjacent]) {
          seen[adjacent] = true;
          patch[count++] = adjacent;
        }
      }
    }
    return count;
  }

  /// Breaks vote ties lexically, first by surface ID and then by the complete profile.
  private List<String> referenceSoil(BitSet rim, int[] finalTopY, int start) {
    Map<List<String>, Integer> profiles = new HashMap<>();
    Map<String, Integer> surfaces = new HashMap<>();
    for (int i = rim.nextSetBit(0); i >= 0; i = rim.nextSetBit(i + 1)) {
      if (surveyedGround.wet[i] || isLining(i, finalTopY[i])) {
        continue;
      }
      int y = surveyedGround.intactTopY[i];
      var profile = new ArrayList<String>();
      while (y >= surveyedGround.minY && SOIL.contains(shortId(surveyedGround.block(i, y)))) {
        profile.add(surveyedGround.block(i, y--));
      }
      if (y < surveyedGround.minY || !surveyedGround.natural.contains(surveyedGround.block(i, y))) {
        continue;
      }
      profile.add(surveyedGround.block(i, y));
      surfaces.merge(profile.getFirst(), 1, Integer::sum);
      profiles.merge(profile, 1, Integer::sum);
    }
    if (profiles.isEmpty()) {
      throw surveyedGround.stop(
          "The changed ground has no complete soil profile to copy from nearby unchanged dry"
              + " ground.",
          start,
          finalTopY[start]);
    }

    // Block IDs use an ASCII alphabet, so Java's lexical order is also their byte order.
    // Compare surface votes before the complete profile; neither choice consults Materials.
    var order =
        Comparator.<List<String>>comparingInt(profile -> -surfaces.get(profile.getFirst()))
            .thenComparing(List::getFirst)
            .thenComparingInt(profile -> -profiles.get(profile))
            .thenComparing(TerrainCheck::compareProfiles);
    return profiles.keySet().stream().min(order).orElseThrow();
  }

  /// Excludes deliberate linings: the water design supplies their material, so they cannot testify
  /// to the soil profile of intact dry ground.
  private boolean isLining(int column, int target) {
    return water != null
        && (water.isBedColumn(column)
            || water.isBankColumn(column)
                && !isFittedFormation[column]
                && target == surveyedGround.intactTopY[column]
                && !surveyedGround.kept[column]);
  }

  /// Compares layers in surface-to-backing order, giving a strict order even for tied votes.
  private static int compareProfiles(List<String> first, List<String> second) {
    int commonLength = Math.min(first.size(), second.size());
    for (int i = 0; i < commonLength; i++) {
      int order = first.get(i).compareTo(second.get(i));
      if (order != 0) {
        return order;
      }
    }
    return Integer.compare(first.size(), second.size());
  }

  /// Requires every expected layer through backing and checks support under falling soil.
  private void verifyLayers(
      int column, int y, List<String> reference, String[][] reconstructedCells) {
    for (String expected : reference) {
      if (isOpen(column, y)) {
        // A roof thinner than the soil profile ends at the opening instead of at backing.
        return;
      }
      if (y < surveyedGround.minY) {
        throw surveyedGround.stop("The soil is missing its solid base.", column, y);
      }
      String actual = reconstructedCells[column][y - surveyedGround.minY];
      if (!expected.equals(actual)) {
        throw surveyedGround.stop(
            "The soil should use " + expected + " here, but uses " + actual + ".", column, y);
      }
      boolean falling =
          expected.endsWith(":sand")
              || expected.endsWith(":red_sand")
              || expected.endsWith(":gravel");
      if (falling
          && (y == surveyedGround.minY
              || !surveyedGround.natural.contains(
                  reconstructedCells[column][y - surveyedGround.minY - 1]))) {
        throw surveyedGround.stop("The soil can fall because it has no solid base.", column, y);
      }
      y--;
    }
  }
}
