package earthworks.authoring;

import static earthworks.authoring.Ground.AIR;
import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.designInt;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.IntactGround.Write;
import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Restoration;
import earthworks.authoring.SolvedWriter.SourceGuard;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;

/// Carries accepted original ground into a solve and tracks the new write footprint.
final class SolveHistory {
  /// Exposes captured states and unaccepted proposals, never a writable site path.
  interface StoreJob {
    /// Returns captured accepted history, if this element has any.
    Optional<ByteBuffer> accepted();

    /// Returns the exact captured state.
    ///
    /// @throws IllegalStateException if the cell was not captured
    BlockState state(int x, int y, int z);

    /// Identifies captured cells that cannot be restored from a block state alone.
    boolean hasBlockEntity(int x, int y, int z);
  }

  private static final BlockState CLEAR = new BlockState(AIR, Map.of());
  private final IntactGround acceptedOriginals;
  private final StoreJob job;
  private final AcceptedSolution acceptedSolution;
  private final PlantingPredecessors acceptedPlantings;
  private final DefaultBlockStates defaults;
  // Job-local membership keeps the first captured-state check separate from persisted history.
  private final Map<Long, Set<Integer>> currentWriteYByColumn = new HashMap<>();
  private final List<SourceGuard> sourceGuards = new ArrayList<>();

  /// Retired targets and guard changes for writes that remain in the design.
  record HistoryEdits(List<Restoration> restorations, List<SourceGuard> sourceGuards) {}

  private SolveHistory(
      IntactGround acceptedOriginals,
      StoreJob job,
      AcceptedSolution acceptedSolution,
      Problem problem) {
    this.acceptedOriginals = acceptedOriginals;
    this.job = job;
    this.acceptedSolution = acceptedSolution;
    acceptedPlantings = new PlantingPredecessors(acceptedSolution, acceptedOriginals);
    defaults = new DefaultBlockStates(problem);
  }

  /// Admits accepted originals only with their matching payload and captured height range.
  static SolveHistory openForSolve(Problem problem, StoreJob job) {
    Element element = problem.element();
    var solved = name("solved");
    var accepted = job.accepted();
    boolean hasSolved = element.has(solved);
    if (hasSolved != accepted.isPresent()) {
      var refused =
          new Refusal(
              hasSolved
                  ? "Restore the Saved ground paired with the Saved solution before solving again."
                      + " Details: cannot re-solve "
                      + element.name().text()
                      + ": matching accepted intact-ground store unavailable."
                  : "Restore the Saved solution paired with the Saved ground before solving again."
                      + " Details: intact-ground store without its solved file.",
              problem.bounds());
      // Saved ground is a companion store file, not a member of the earthwork.
      if (hasSolved) {
        throw refused;
      }
      throw refused.at(new StopSubject(element.name(), solved));
    }

    Box bounds = problem.bounds();
    int minY = designInt("Min Y in Site bounds", bounds.min().y(), bounds);
    int maxY = designInt("Max Y in Site bounds", bounds.max().y(), bounds);
    try {
      if (accepted.isEmpty()) {
        return new SolveHistory(new IntactGround(minY, maxY), job, null, problem);
      }
      var payload = element.dataFile(solved);
      var intact = IntactGround.decode(accepted.get(), payload, minY, maxY);
      var acceptedSolution = new AcceptedSolution(payload);
      acceptedSolution.releaseCompletedRetirements(intact);
      return new SolveHistory(intact, job, acceptedSolution, problem);
    } catch (IllegalArgumentException invalidHistory) {
      String reason =
          accepted.isEmpty()
              ? "Site bounds run from Y "
                  + minY
                  + " to "
                  + maxY
                  + ", outside the supported height range."
              : "Saved ground could not be loaded with the Saved solution.";
      throw new Refusal(reason + " Details: " + invalidHistory.getMessage(), bounds);
    }
  }

  /// Reads accepted originals at prior writes and current ground at unowned elevations.
  String originalBlock(int x, int y, int z, WorldView current) {
    return acceptedOriginals.block(x, y, z, current);
  }

  /// Uses the final targets and verified capture witnesses after restorations have been selected.
  void checkSupport(Problem problem, List<Restoration> restorations) {
    TerrainSupport.check(problem, acceptedOriginals, restorations, defaults);
  }

  /// Records the survey inputs that produced the proposed grading.
  void recordSurvey(Ground ground, int[] candidate, BitSet terracePins) {
    acceptedOriginals.surveyed(ground, candidate, terracePins);
  }

  /// Binds the proposed history to the frozen solution without changing the accepted store.
  ByteBuffer encodeProposal(ByteBuffer solved) throws IOException {
    return acceptedOriginals.encode(solved);
  }

  /// Checks each effective guard on the captured state before selecting retired cells.
  HistoryEdits recordWritesAndPlanRestorations(
      Ground survey, List<Layered> rows, List<Placement> clears, List<Placement> placements) {
    var placementCells = new HashSet<Cell>();
    for (var placement : placements) {
      placementCells.add(placement.cell());
    }
    recordLayeredWrites(survey, rows, placementCells);

    // An exact placement can replace a cell of a cut. Store its final block after the cut.
    recordClears(survey, clears);
    recordPlacements(survey, placements);
    var restorations = planRestorations(survey);
    LeafWriteStates.record(acceptedOriginals, job);
    return new HistoryEdits(restorations, List.copyOf(sourceGuards));
  }

  /// A placement consumes the cut at its cell, so only the placement's guard applies there.
  private void recordLayeredWrites(Ground survey, List<Layered> rows, Set<Cell> placementCells) {
    for (var row : rows) {
      recordCut(survey, row, placementCells);
      for (var run : row.runs()) {
        var target = defaults.forWrite(run.material(), new Cell(row.x(), row.z(), run.low()));
        for (long y = run.low(); y <= run.high(); y++) {
          var captured = touch(survey, row.x(), (int) y, row.z(), target);
          if (!fillAllows(survey, captured.block())) {
            requireGuard(survey, new Cell(row.x(), row.z(), (int) y), captured, target);
          }
        }
      }
    }
  }

  /// A planting guard needs accepted ownership as well as the permission and exact state checked by
  /// touch. A placement that consumes the cut still uses its own guard.
  private void recordCut(Ground survey, Layered row, Set<Cell> placementCells) {
    if (row.targetY() >= row.intactY()) return;
    var column = acceptedOriginals.columns.get(key(row.x(), row.z()));
    for (long y = (long) row.targetY() + 1; y <= row.intactY(); y++) {
      var previous = column == null ? null : column.writes().get((int) y);
      var captured = touch(survey, row.x(), (int) y, row.z(), CLEAR);
      if (cutAllows(survey, captured.block())) continue;
      var cell = new Cell(row.x(), row.z(), (int) y);
      if (placementCells.contains(cell)) continue;
      if (previous != null
          && !captured.equals(column.original(cell.y()))
          && matchesFormerPlanting(cell, captured, previous)) {
        sourceGuards.add(new SourceGuard(cell, captured));
      } else {
        requireGuard(survey, cell, captured, CLEAR);
      }
    }
  }

  /// The paired cut must already contain the cell. A paired planting and its saved target establish
  /// ownership independently of the applied state. A pending cut instead needs the paired guard and
  /// an exact saved witness for its air target.
  private boolean matchesFormerPlanting(Cell cell, BlockState captured, Write previous) {
    if (acceptedSolution == null
        || !acceptedSolution.containsCut(cell)
        || captured.properties().isEmpty()) {
      return false;
    }
    if (acceptedSolution.placesPlanting(cell, previous.target().block())
        && captured.equals(acceptedAppliedState(cell, previous))) {
      return true;
    }
    return CLEAR.equals(previous.target())
        && captured.equals(previous.witnessed())
        && captured.equals(acceptedSolution.plantingCutPredecessor(cell));
  }

  /// Records the resulting air, rather than the expected material, for each removal.
  private void recordClears(Ground survey, List<Placement> clears) {
    for (var clear : clears) {
      var cell = clear.cell();
      var captured = touch(survey, cell.x(), cell.y(), cell.z(), CLEAR);
      if (!clear.material().block().equals(captured.block())) {
        requireGuard(survey, cell, captured, CLEAR);
      }
    }
  }

  /// Records the replacement block for each exact placement.
  private void recordPlacements(Ground survey, List<Placement> placements) {
    for (var placement : placements) {
      var cell = placement.cell();
      var target = defaults.forWrite(placement.material(), cell);
      var captured = touch(survey, cell.x(), cell.y(), cell.z(), target);
      if (!fillAllows(survey, captured.block())) {
        requireGuard(survey, cell, captured, target);
      }
    }
  }

  /// These predicates mirror the lowerer's ordinary cut and fill allowlists.
  private static boolean cutAllows(Ground survey, String block) {
    return Ground.air(block) || survey.natural.contains(block);
  }

  private static boolean fillAllows(Ground survey, String block) {
    return cutAllows(survey, block) || block.startsWith("minecraft:") && Forest.organism(block);
  }

  /// A guard miss is harmless when the cell is already at its target. A source that differs from
  /// the saved original can only reach here through accepted predecessor evidence.
  private void requireGuard(Ground survey, Cell cell, BlockState captured, BlockState target) {
    if (captured.equals(target) && defaults.isExact(target)) {
      return;
    }
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    if (captured.equals(WaterBodies.SOURCE) && !captured.equals(column.original(cell.y()))) {
      sourceGuards.add(new SourceGuard(cell, captured));
      return;
    }
    throw new Refusal(
            "The planned change cannot replace "
                + describe(captured)
                + " with "
                + describe(target)
                + ".",
            cell(cell.x(), cell.y(), cell.z()))
        .at(survey.subject("solved"));
  }

  /// An unclaimed cell that already equals its original needs no write permission or history. For a
  /// pending restoration, retain the exact predecessor that this solve witnessed there.
  private List<Restoration> planRestorations(Ground survey) {
    var restorations = new ArrayList<Restoration>();
    var columns = acceptedOriginals.columns.entrySet().iterator();
    while (columns.hasNext()) {
      var entry = columns.next();
      long columnKey = entry.getKey();
      int x = (int) (columnKey >> 32);
      int z = (int) columnKey ^ Integer.MIN_VALUE;
      var column = entry.getValue();
      var currentWrites = currentWriteYByColumn.get(columnKey);

      var writes = column.writes().entrySet().iterator();
      while (writes.hasNext()) {
        var previous = writes.next();
        int y = previous.getKey();
        if (currentWrites != null && currentWrites.contains(y)) {
          continue;
        }
        var original = column.original(y);
        var captured = state(x, y, z);
        if (original.equals(captured)) {
          writes.remove();
          continue;
        }
        verifyPermission(survey, x, y, z);
        verifyPredecessor(survey, x, y, z, original, captured, previous.getValue());
        restorations.add(new Restoration(Cell.fromWorldCoordinates(x, y, z), captured, original));
        previous.setValue(new Write(original, captured));
      }
      if (column.writes().isEmpty()) {
        columns.remove();
      }
    }
    return List.copyOf(restorations);
  }

  /// Checks each write once and saves the current exact state when it first enters the footprint.
  private BlockState touch(Ground survey, int x, int y, int z, BlockState target) {
    long columnKey = key(x, z);
    var column = acceptedOriginals.columns.get(columnKey);
    if (column == null) {
      column = captureColumn(survey, x, z);
      acceptedOriginals.columns.put(columnKey, column);
    }
    var currentWrites = currentWriteYByColumn.computeIfAbsent(columnKey, _ -> new HashSet<>());
    var previous = column.writes().get(y);
    if (!currentWrites.add(y)) {
      column.writes().put(y, new Write(target, previous.witnessed()));
      return previous.witnessed();
    }

    verifyPermission(survey, x, y, z);
    var witnessed = state(x, y, z);
    var original = previous == null ? witnessed : column.original(y);
    verifyPredecessor(survey, x, y, z, original, witnessed, previous);
    if (previous == null) {
      column = column.withOriginal(survey.minY, y, witnessed);
      acceptedOriginals.columns.put(columnKey, column);
    }
    column.writes().put(y, new Write(target, witnessed));
    return witnessed;
  }

  /// Initializes the complete column runs required by the store format.
  private IntactGround.Column captureColumn(Ground survey, int x, int z) {
    var runs = new ArrayList<IntactGround.Run>();
    BlockState previous = null;
    for (long y = survey.minY; y <= survey.maxY; y++) {
      var captured = state(x, (int) y, z);
      if (previous != null && !previous.equals(captured)) {
        runs.add(new IntactGround.Run((int) (y - 1), previous));
      }
      previous = captured;
    }
    runs.add(new IntactGround.Run(survey.maxY, previous));
    return new IntactGround.Column(runs, new TreeMap<>());
  }

  /// Locates missing state evidence at the cell that could not be read.
  private BlockState state(int x, int y, int z) {
    BlockState captured;
    try {
      captured = job.state(x, y, z);
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to track changes."
              + " Details: missing captured state: "
              + unknown.getMessage(),
          cell(x, y, z));
    }
    return captured != null
        ? captured
        : Objects.requireNonNull(
            captured, "StoreJob returned no captured state at (" + x + ", " + y + ", " + z + ")");
  }

  /// Refuses data-bearing or independently changed predecessors.
  private void verifyPredecessor(
      Ground survey,
      int x,
      int y,
      int z,
      BlockState original,
      BlockState captured,
      Write previous) {
    verifyRestorable(x, y, z, original);
    if (captured.equals(original)
        || matchesAcceptedWrite(Cell.fromWorldCoordinates(x, y, z), captured, original, previous)) {
      return;
    }

    throw new Refusal(
            "This block changed since the Saved solution was accepted."
                + " Details: changed since accepted earthwork: captured "
                + describe(captured)
                + "; expected "
                + describeAlternatives(original, previous)
                + ".",
            cell(x, y, z))
        .at(survey.subject("solved"));
  }

  /// Applies the same area and protection rules to active and retired writes.
  private static void verifyPermission(Ground survey, int x, int y, int z) {
    int column = survey.at(x, z);
    if (column < 0 || !survey.writable(column, y)) {
      var refused = column < 0 ? survey.noAreaCovers(x, y, z) : survey.refusedWrite(column, y);
      throw refused.withReason(
          refused.getMessage()
              + " Details: history write outside areas or inside keep/protection.");
    }
  }

  /// Neither the captured cell nor its original may need data a block state cannot restore.
  private void verifyRestorable(int x, int y, int z, BlockState original) {
    if (job.hasBlockEntity(x, y, z)
        || VanillaTraits.BLOCK_ENTITY.contains(shortId(original.block()))) {
      throw new Refusal(
          "The work cannot safely change a block that can hold data."
              + " Details: cannot restore data-bearing cell.",
          cell(x, y, z));
    }
  }

  /// A witness and a saved prediction match exactly. Only writes without a prediction fall back to
  /// their paired planting or fixed bare-target rules.
  private boolean matchesAcceptedWrite(
      Cell cell, BlockState captured, BlockState original, Write previous) {
    if (previous == null) return false;
    if (captured.equals(previous.witnessed())) return true;
    var applied = acceptedAppliedState(cell, previous);
    if (previous.applied().isPresent()) return captured.equals(applied);

    var target = previous.target();
    if (target.equals(original)) return false;
    if (applied != null) {
      // Legacy history also accepts the bare state it stored.
      return captured.equals(applied) || (target.properties().isEmpty() && captured.equals(target));
    }
    return captured.equals(target)
        || (target.block().equals(captured.block())
            && target.properties().isEmpty()
            && captured.properties().equals(VanillaTraits.TERRAIN_DEFAULTS.get(target.block())));
  }

  /// A stored prediction supersedes legacy inference from the paired planting layout. Neither
  /// source depends on the current capture or registry.
  private BlockState acceptedAppliedState(Cell cell, Write previous) {
    return previous
        .applied()
        .orElseGet(() -> acceptedPlantings.appliedState(cell.x(), cell.y(), cell.z()));
  }

  private static String describeAlternatives(BlockState original, Write previous) {
    String alternatives = "original " + describe(original);
    if (previous == null) return alternatives;
    var applied = previous.applied().orElse(previous.target());
    if (!applied.equals(original)) {
      String label =
          previous.applied().isPresent()
              ? " or the expected state after planning "
              : " or the former authored state of ";
      alternatives += label + describe(applied);
    }
    if (!previous.witnessed().equals(original) && !previous.witnessed().equals(applied)) {
      alternatives += " or the previously captured state " + describe(previous.witnessed());
    }
    return alternatives;
  }

  private static String describe(BlockState state) {
    return state.block() + (state.properties().isEmpty() ? "" : " " + state.properties());
  }
}
