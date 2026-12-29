package earthworks.authoring;

import static earthworks.authoring.Ground.SOIL;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Run;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Builds exact layers from untouched ground or from the specified bed and bank lining.
final class Materials {
  // Survey-indexed donor slots start UNSAMPLED. Flooding marks changed columns IN_PATCH,
  // then replaces that marker with the winning donor's survey index. BASIN excludes
  // columns reserved for water lining from both the flood and donor votes.
  private static final int UNSAMPLED = -1;
  private static final int IN_PATCH = -2;
  private static final int BASIN = -3;

  private Materials() {}

  /// Emits sorted changed columns and face witnesses; skips untouched columns without a face.
  static List<Layered> choose(Ground ground, int[] target, Grade grade) {
    int[] donors = ringDonors(ground, target, grade);
    var rows = new ArrayList<Layered>();
    var states = new HashMap<String, BlockState>();
    for (int i = 0; i < ground.columnCount; i++) {
      int y = target[i];
      int before = ground.intactTopY[i];
      int faces = grade.faceMask[i];
      if (grade.hasOpening[i]) {
        rows.add(openedRow(ground, grade, i, y, donors[i], states));
      } else if (grade.water != null
          && grade.water.usesStandaloneLining(i, y, grade.isFittedFormation[i])) {
        var lining = grade.water.lining(i, y);
        if (y != before || faces != 0 || !lining.isEmpty()) {
          rows.add(new Layered(ground.worldX[i], ground.worldZ[i], before, y, faces, lining));
        }
      } else if (y != before || faces != 0) {
        List<Run> runs =
            y == before ? List.of() : materialRuns(ground, grade, i, y, donors[i], states);
        rows.add(new Layered(ground.worldX[i], ground.worldZ[i], before, y, faces, runs));
      }
    }
    rows.replaceAll(row -> keepingOpen(ground, row));
    return rows;
  }

  /// Names the cells of a row's cut or fill that are kept open, which the row passes over. The
  /// independent check stops a surface that is one of them.
  private static Layered keepingOpen(Ground ground, Layered row) {
    int low = Math.min(row.intactY(), row.targetY());
    int high = Math.max(row.intactY(), row.targetY());
    if (low == high) {
      return row;
    }
    var gaps = ground.keptOpenGaps(ground.at(row.x(), row.z()), low + 1, high);
    return gaps.isEmpty() ? row : row.keeping(gaps);
  }

  /// Builds the row of a fitted column that keeps a band clear: the usual fill, with the band's
  /// cells taken out of every run, and the bed lining just under the band where a channel crosses.
  private static Layered openedRow(
      Ground ground, Grade grade, int column, int y, int donor, Map<String, BlockState> states) {
    int before = ground.intactTopY[column];
    int from = grade.openingFromY[column];
    int to = grade.openingToY[column];
    List<Run> fill =
        y == before ? List.of() : materialRuns(ground, grade, column, y, donor, states);
    List<Run> runs = withoutCells(fill, from, to);
    if (grade.water != null && grade.water.isBedColumn(column)) {
      int bedY = from - 1;
      // The lining reaches below the bed only where a structure's footing raises it off the ground.
      runs = new ArrayList<>(withoutCells(runs, Math.min(bedY, before + 1), bedY));
      runs.addAll(grade.water.lining(column, bedY));
      runs.sort(Comparator.comparingInt(Run::low));
    }
    return new Layered(
        ground.worldX[column],
        ground.worldZ[column],
        before,
        y,
        grade.faceMask[column],
        from,
        to,
        List.copyOf(runs));
  }

  /// Removes the inclusive cells `low` through `high` from each run, splitting a run around them.
  private static List<Run> withoutCells(List<Run> runs, int low, int high) {
    var kept = new ArrayList<Run>();
    for (var run : runs) {
      if (run.high() < low || run.low() > high) {
        kept.add(run);
        continue;
      }
      if (run.low() < low) {
        kept.add(new Run(run.low(), low - 1, run.material()));
      }
      if (run.high() > high) {
        kept.add(new Run(high + 1, run.high(), run.material()));
      }
    }
    return kept;
  }

  /// Lists the exact removals that clear natural ground out of every opening.
  ///
  /// A cell that a water source replaces needs no removal. A plant in an opening is cleared with
  /// the rest of the vegetation, so a cell above the natural ground needs nothing here.
  static List<Placement> openingClears(Ground ground, Grade grade, Set<Cell> sources) {
    var clears = new ArrayList<Placement>();
    for (int column = 0; column < ground.columnCount; column++) {
      if (!grade.hasOpening[column]) {
        continue;
      }
      int top = Math.min(grade.openingToY[column], ground.intactTopY[column]);
      for (int y = grade.openingFromY[column]; y <= top; y++) {
        String block = ground.block(column, y);
        var cell = Cell.fromWorldCoordinates(ground.worldX[column], y, ground.worldZ[column]);
        if (!Ground.air(block)
            && ground.natural.contains(block)
            && !sources.contains(cell)
            && !ground.holdsNoGround(column, y)) {
          clears.add(new Placement(cell, new BlockState(block, Map.of())));
        }
      }
    }
    return clears;
  }

  /// Copies the donor's soil profile above stable backing, joining adjacent equal writes.
  private static List<Run> materialRuns(
      Ground ground, Grade grade, int column, int y, int donor, Map<String, BlockState> states) {
    if (donor < 0) {
      throw ground
          .stop(
              "There is no unchanged ground to copy soil and rock from at this spot."
                  + " Details: no untouched material donor.",
              column,
              y)
          .at(ground.areaSubject(column));
    }
    int before = ground.intactTopY[column];
    int donorTop = ground.intactTopY[donor];
    int donorBase = soilBase(ground, donor);
    String rock = ground.block(donor, donorBase);
    int bottom = Math.min(before + 1, y - (donorTop - donorBase));
    if (bottom < ground.minY) {
      throw ground
          .stop(
              "The reshaped ground would need support at Y "
                  + bottom
                  + ", below Min Y "
                  + ground.minY
                  + " in Site bounds."
                  + " Details: material backing outside bounds.",
              column,
              bottom)
          .at(ground.areaSubject(column));
    }

    // Retire buried topsoil so a fill has the same soil depth as its donor.
    while (bottom > ground.minY && SOIL.contains(shortId(ground.block(column, bottom - 1)))) {
      bottom--;
    }

    var runs = new ArrayList<Run>();
    for (int elevation = bottom; elevation <= y; elevation++) {
      long source = (long) donorTop - y + elevation;
      String id = source < donorBase ? rock : ground.block(donor, (int) source);
      if (!ground.natural.contains(id)) {
        throw ground
            .stop(
                "The sampled ground cannot provide a complete soil and rock profile."
                    + " Details: soil donor lacks solid backing.",
                donor,
                donorBase)
            .at(ground.areaSubject(donor));
      }
      boolean changes = elevation > before || !ground.block(column, elevation).equals(id);
      boolean isOpenedBelow = grade.isOpened(column, elevation - 1);
      var kept = ground.keptUnderStructure(column, elevation, y, isOpenedBelow);
      if (ground.holdsNoGround(column, elevation)) {
        continue;
      }
      if (kept.isPresent()) {
        // A structure that gives the cell back may still have its own block here.
        if (!ground.captured(column, elevation).equals(kept.get().block())) {
          appendRun(runs, elevation, kept.get());
        }
      } else if (changes) {
        BlockState state = states.computeIfAbsent(id, block -> new BlockState(block, Map.of()));
        appendRun(runs, elevation, state);
      }
    }
    return List.copyOf(runs);
  }

  /// Extends the previous run only when the writes are adjacent and share the pooled state.
  private static void appendRun(List<Run> runs, int y, BlockState state) {
    if (!runs.isEmpty()) {
      var last = runs.getLast();
      if (last.high() == y - 1 && last.material() == state) {
        runs.set(runs.size() - 1, new Run(last.low(), y, state));
        return;
      }
    }
    runs.add(new Run(y, y, state));
  }

  /// Assigns one donor to each connected patch, using each eligible ring column only once.
  private static int[] ringDonors(Ground ground, int[] target, Grade grade) {
    int[] donors = new int[ground.columnCount];
    int[] queue = new int[ground.columnCount];
    int[] lastPatchVisitedByRingColumn = new int[ground.columnCount];
    Arrays.fill(donors, UNSAMPLED);
    if (grade.water != null) {
      for (int i = 0; i < ground.columnCount; i++) {
        if (grade.water.usesStandaloneLining(i, target[i], grade.isFittedFormation[i])) {
          donors[i] = BASIN;
        }
      }
    }

    for (int start = 0; start < ground.columnCount; start++) {
      if (target[start] != ground.intactTopY[start] && donors[start] == UNSAMPLED) {
        samplePatch(ground, target, start, donors, queue, lastPatchVisitedByRingColumn);
      }
    }
    return donors;
  }

  /// Floods one changed patch, collects its boundary votes, then assigns the shared donor.
  private static void samplePatch(
      Ground ground,
      int[] target,
      int start,
      int[] donors,
      int[] queue,
      int[] lastPatchVisitedByRingColumn) {
    int tail = 1;
    queue[0] = start;
    donors[start] = IN_PATCH;
    // Survey indexes are zero-based; reserving zero distinguishes a never-sampled ring slot.
    int patchTicket = start + 1;
    var surfaces = new TreeMap<String, Integer>();
    var profiles = new TreeMap<String, Integer>();
    var examples = new HashMap<String, Integer>();

    for (int head = 0; head < tail; head++) {
      for (int adjacent : ground.neighbour[queue[head]]) {
        if (adjacent < 0 || donors[adjacent] == BASIN) {
          continue;
        }
        if (target[adjacent] != ground.intactTopY[adjacent]) {
          if (donors[adjacent] == UNSAMPLED) {
            donors[adjacent] = IN_PATCH;
            queue[tail++] = adjacent;
          }
          continue;
        }
        if (lastPatchVisitedByRingColumn[adjacent] == patchTicket) {
          continue;
        }
        lastPatchVisitedByRingColumn[adjacent] = patchTicket;
        if (!usableDonor(ground, adjacent)) {
          continue;
        }

        String surface = ground.block(adjacent, ground.intactTopY[adjacent]);
        String profile = profileSignature(ground, adjacent, surface);
        surfaces.merge(surface, 1, Integer::sum);
        profiles.merge(profile, 1, Integer::sum);
        examples.putIfAbsent(profile, adjacent);
      }
    }

    if (surfaces.isEmpty()) {
      throw ground
          .stop(
              "No nearby ground can supply soil and rock for this changed patch."
                  + " Details: no untouched material donor on patch ring: wet, changed, lined, or"
                  + " incomplete backing.",
              start,
              target[start])
          .at(ground.areaSubject(start));
    }

    String winningSurface = bestVote(surfaces, null);
    String winningCompleteProfile = bestVote(profiles, winningSurface);
    // The vote has a winner, since the stop above covers an empty one, and each has an example.
    int donor = Objects.requireNonNull(examples.get(winningCompleteProfile));
    for (int i = 0; i < tail; i++) {
      donors[queue[i]] = donor;
    }
  }

  /// Includes every soil layer down to the first backing block in a donor's vote.
  private static String profileSignature(Ground ground, int column, String surface) {
    // NUL is not a block ID character, so one surface ID cannot match only part of another.
    var layers = new StringBuilder(surface);
    for (int y = ground.intactTopY[column];
        y > ground.minY && SOIL.contains(shortId(ground.block(column, y)));
        y--) {
      layers.append('\0').append(ground.block(column, y - 1));
    }
    return layers.toString();
  }

  /// Settles ties lexically for the surface vote or the complete-profile vote restricted to that
  /// surface. Block IDs and the NUL separator are ASCII, so lexical order is stable.
  private static @Nullable String bestVote(
      SortedMap<String, Integer> votes, @Nullable String requiredSurface) {
    String best = null;
    String prefix = requiredSurface == null ? null : requiredSurface + '\0';
    int maximum = 0;
    for (var vote : votes.entrySet()) {
      String candidate = vote.getKey();
      if (vote.getValue() > maximum
          && (requiredSurface == null
              || candidate.equals(requiredSurface)
              || candidate.startsWith(prefix))) {
        best = candidate;
        maximum = vote.getValue();
      }
    }
    return best;
  }

  /// Samples only dry columns that reach complete natural backing under their soil.
  static boolean usableDonor(Ground ground, int column) {
    if (ground.wet[column]) {
      return false;
    }
    String backing = ground.block(column, soilBase(ground, column));
    return ground.natural.contains(backing) && !SOIL.contains(shortId(backing));
  }

  private static int soilBase(Ground ground, int column) {
    int y = ground.intactTopY[column];
    while (y > ground.minY && SOIL.contains(shortId(ground.block(column, y)))) {
      y--;
    }
    return y;
  }
}
