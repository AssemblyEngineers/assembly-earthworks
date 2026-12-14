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

    /// Returns the exact captured state, including block properties.
    BlockState state(int x, int y, int z);

    /// Identifies captured cells that cannot be restored from a block state alone.
    boolean hasBlockEntity(int x, int y, int z);
  }

  private static final BlockState CLEAR = new BlockState(AIR, Map.of());
  private final IntactGround acceptedOriginals;
  private final StoreJob job;
  // Job-local membership keeps the first captured-state check separate from persisted history.
  private final Map<Long, Set<Integer>> currentWriteYByColumn = new HashMap<>();

  private SolveHistory(IntactGround acceptedOriginals, StoreJob job) {
    this.acceptedOriginals = acceptedOriginals;
    this.job = job;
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
      var intact =
          accepted.isEmpty()
              ? new IntactGround(minY, maxY)
              : IntactGround.decode(accepted.get(), element.dataFile(solved), minY, maxY);
      return new SolveHistory(intact, job);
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

  /// Records the survey inputs that produced the proposed grading.
  void recordSurvey(Ground ground, int[] candidate, BitSet terracePins) {
    acceptedOriginals.surveyed(ground, candidate, terracePins);
  }

  /// Binds the proposed history to the frozen solution without changing the accepted store.
  ByteBuffer encodeProposal(ByteBuffer solved) throws IOException {
    return acceptedOriginals.encode(solved);
  }

  /// Records every authored write before selecting retired cells outside that footprint.
  List<Restoration> recordWritesAndPlanRestorations(
      Ground survey, List<Layered> rows, List<Placement> clears, List<Placement> placements) {
    recordLayeredWrites(survey, rows);

    // An exact placement can replace a cell of a cut. Store its final block after the cut.
    recordClears(survey, clears);
    recordPlacements(survey, placements);
    return planRestorations(survey);
  }

  /// Records cuts before material runs so the final target matches the lowered terrain.
  private void recordLayeredWrites(Ground survey, List<Layered> rows) {
    for (var row : rows) {
      for (long y = (long) row.targetY() + 1; y <= row.intactY(); y++) {
        touch(survey, row.x(), (int) y, row.z(), CLEAR);
      }
      for (var run : row.runs()) {
        for (long y = run.low(); y <= run.high(); y++) {
          touch(survey, row.x(), (int) y, row.z(), run.material());
        }
      }
    }
  }

  /// Records the resulting air, rather than the expected material, for each removal.
  private void recordClears(Ground survey, List<Placement> clears) {
    for (var clear : clears) {
      var cell = clear.cell();
      touch(survey, cell.x(), cell.y(), cell.z(), CLEAR);
    }
  }

  /// Records the replacement block for each exact placement.
  private void recordPlacements(Ground survey, List<Placement> placements) {
    for (var placement : placements) {
      var cell = placement.cell();
      touch(survey, cell.x(), cell.y(), cell.z(), placement.material());
    }
  }

  /// A retired cell returns to its original. Until that happens, the next solve must still
  /// recognize the exact predecessor that this solve found there.
  private List<Restoration> planRestorations(Ground survey) {
    var restorations = new ArrayList<Restoration>();
    for (var entry : acceptedOriginals.columns.entrySet()) {
      long columnKey = entry.getKey();
      int x = (int) (columnKey >> 32);
      int z = (int) columnKey ^ Integer.MIN_VALUE;
      var column = entry.getValue();
      var currentWrites = currentWriteYByColumn.get(columnKey);

      for (var previous : column.writes().entrySet()) {
        int y = previous.getKey();
        if (currentWrites != null && currentWrites.contains(y)) {
          continue;
        }
        var original = column.original(y);
        var captured = verifyPredecessor(survey, x, y, z, column, previous.getValue());
        if (!original.equals(captured)) {
          restorations.add(new Restoration(Cell.fromWorldCoordinates(x, y, z), captured, original));
        }
        previous.setValue(new Write(original, captured));
      }
    }
    return List.copyOf(restorations);
  }

  /// Checks each write once and saves the current exact state when it first enters the footprint.
  private void touch(Ground survey, int x, int y, int z, BlockState target) {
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
      return;
    }

    var witnessed = verifyPredecessor(survey, x, y, z, column, previous);
    if (previous == null) {
      column = column.withOriginal(survey.minY, y, witnessed);
      acceptedOriginals.columns.put(columnKey, column);
    }
    column.writes().put(y, new Write(target, witnessed));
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

  /// Refuses writes into protected, data-bearing or independently changed cells.
  private BlockState verifyPredecessor(
      Ground survey, int x, int y, int z, IntactGround.Column column, Write previous) {
    verifyPermission(survey, x, y, z);
    var captured = state(x, y, z);
    var original = previous == null ? captured : column.original(y);
    verifyRestorable(x, y, z, original);
    if (captured.equals(original) || matchesAcceptedWrite(captured, original, previous)) {
      return captured;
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

  /// A preceding capture matches exactly. A bare authored material may match the known vanilla
  /// defaults it acquires when applied. A restoration target already matches as exact original.
  private static boolean matchesAcceptedWrite(
      BlockState captured, BlockState original, Write previous) {
    if (previous == null) return false;
    if (captured.equals(previous.witnessed())) return true;

    var target = previous.target();
    if (target.equals(original)) return false;
    return captured.equals(target)
        || (target.block().equals(captured.block())
            && target.properties().isEmpty()
            && captured.properties().equals(VanillaTraits.TERRAIN_DEFAULTS.get(target.block())));
  }

  private static String describeAlternatives(BlockState original, Write previous) {
    String alternatives = "original " + describe(original);
    if (previous == null) return alternatives;
    if (!previous.target().equals(original)) {
      alternatives += " or the former authored state of " + describe(previous.target());
    }
    if (!previous.witnessed().equals(original) && !previous.witnessed().equals(previous.target())) {
      alternatives += " or the previously captured state " + describe(previous.witnessed());
    }
    return alternatives;
  }

  private static String describe(BlockState state) {
    return state.block() + (state.properties().isEmpty() ? "" : " " + state.properties());
  }
}
