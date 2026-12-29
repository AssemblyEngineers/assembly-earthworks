package earthworks.authoring;

import static earthworks.authoring.Ground.AIR;
import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.designInt;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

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

    /// Returns the captured block ID. Unlike its state, it is no input of the solve.
    ///
    /// @throws IllegalStateException if the cell was not captured
    String block(int x, int y, int z);

    /// Identifies captured cells that cannot be restored from a block state alone.
    boolean hasBlockEntity(int x, int y, int z);
  }

  private static final BlockState CLEAR = new BlockState(AIR, Map.of());
  private static final String NOT_LOADED =
      "Saved ground could not be loaded with the Saved solution.";
  // An older pair matches by digest and stops nothing, but its ground does not list what later
  // plans wrote. So every request for the files says which plan they belong to.
  private static final String RESTORE_PAIR =
      "Restore the Saved solution and Saved ground accepted for the last applied plan. Before"
          + " restoring older ones, roll back the plans applied since.";
  private final IntactGround acceptedOriginals;
  private final StoreJob job;
  private final @Nullable AcceptedSolution acceptedSolution;
  // Set when an earthwork has a solved payload that cannot be read. The evidence in it then counts
  // as absent: no legacy record is released as finished and no tree is taken for earlier planting.
  private final boolean lostEvidence;
  // Only an earthwork takes dirt where it laid grass. A dependent's blocks are judged as they are.
  private final boolean isEarthwork;
  // What an earthwork's solve writes, which says what a plan leaves on a cell.
  private RefilledSpills.@Nullable Written written;
  private final PlantingPredecessors acceptedPlantings;
  private final DefaultBlockStates defaults;
  // Job-local membership keeps the first captured-state check separate from persisted history.
  private final Map<Long, Set<Integer>> currentWriteYByColumn = new HashMap<>();
  private final List<SourceGuard> sourceGuards = new ArrayList<>();
  // The spill cells whose sources the game makes again. History reads them as air, so that the
  // solve does for such a cell what it does for a dry one.
  private Set<Cell> refilled = Set.of();
  // The cells that an accepted write left or found empty, into which water now runs from a spill.
  // History reads them as that air, so that the solve does for such a cell what it does for a dry
  // one.
  private Set<Cell> running = Set.of();
  // Cells that this solve empties, or leaves empty, in place of a part of a plant that could not
  // stand beside a structure.
  private final Set<Cell> heldBack = new HashSet<>();
  // Records taken out of the history until a capture settles them: a dependent's pending
  // restorations, and an earthwork's records of blocks that a structure has yet to give back.
  private final Map<Cell, Waiting> waiting = new HashMap<>();
  // The cells of a dependent's owed plants that natural ground has filled. This solve leaves them
  // alone, but their records stay, so that a write there keeps the plant as the original.
  private final Set<Cell> filled = new HashSet<>();
  // The accepted record of each tracked cell, apart from what this solve writes over it.
  private final Map<Cell, Write> acceptedWrites = new HashMap<>();
  // What history reads in each cell that a building of the design holds, in place of its block.
  private final NavigableMap<Cell, BlockState> built = new TreeMap<>(SolvedWriter.CELL_ORDER);
  // A floor can look exactly like the rock that a cut removed. Its survey is the same either
  // way. The new grade tells us which of these cells need an ownership check.
  private final List<Cell> possibleFloors = new ArrayList<>();
  private final Set<Long> clearedColumns = new HashSet<>();
  private final List<Cell> exposedBlocks = new ArrayList<>();

  /// A record that waits, and the column that holds its original.
  private record Waiting(IntactGround.Column column, Write write) {}

  /// Retired targets, the design's removals as history names them, guard changes for writes that
  /// remain in the design, and the cells whose plant waits for a structure to go.
  record HistoryEdits(
      List<Restoration> restorations,
      List<Placement> clears,
      List<SourceGuard> sourceGuards,
      Set<Cell> heldBack) {}

  private SolveHistory(
      IntactGround acceptedOriginals,
      StoreJob job,
      @Nullable AcceptedSolution acceptedSolution,
      boolean lostEvidence,
      SavedSolution kind,
      Problem problem) {
    this.acceptedOriginals = acceptedOriginals;
    this.job = job;
    this.acceptedSolution = acceptedSolution;
    this.lostEvidence = lostEvidence;
    isEarthwork = kind == SavedSolution.EARTHWORK;
    acceptedPlantings = new PlantingPredecessors(acceptedSolution, acceptedOriginals);
    defaults = new DefaultBlockStates(problem);
    for (var cell : trackedCells()) {
      acceptedWrites.put(cell, writeAt(cell));
    }
  }

  /// What the history may take from the solved payload beside it.
  enum SavedSolution {
    /// An earthwork's own. The history binds to it while it is intact, and [AcceptedSolution] reads
    /// it while it is readable.
    EARTHWORK,
    /// A dependent's. Its layout is its own, so the digest is all that binds it to the history.
    DEPENDENT,
    /// A dependent's that is incomplete or has a wrong checksum, so it binds nothing.
    DAMAGED_DEPENDENT
  }

  /// Opens an earthwork's history beside its own solved payload.
  static SolveHistory openForSolve(Problem problem, StoreJob job, List<Formation.Claim> claims) {
    var history = open(problem, job, name("solved"), SavedSolution.EARTHWORK, claims);
    history.findRunningWater(claims);
    history.releaseChangesOfNature(claims);
    return history;
  }

  /// Admits accepted originals only with their solved payload beside them and at the captured
  /// height range. The payload must also match by digest unless it is incomplete or has a wrong
  /// checksum. Any other payload was written whole, so the store beside it holds its digest whether
  /// or not this solver reads it. Without the match, the store is the only record of what was
  /// replaced, and each of its cells is still checked against the capture. Only an earthwork's
  /// payload holds the footprint and planting evidence that [AcceptedSolution] reads, and only an
  /// earthwork has fitted structures, so a dependent passes no claims.
  static SolveHistory open(
      Problem problem,
      StoreJob job,
      Name solved,
      SavedSolution kind,
      List<Formation.Claim> claims) {
    Element element = problem.element();
    var accepted = job.accepted();
    requirePair(problem, solved, accepted.isPresent());

    Box bounds = problem.bounds();
    int minY = designInt("Min Y in Site bounds", bounds.min().y(), bounds);
    int maxY = designInt("Max Y in Site bounds", bounds.max().y(), bounds);
    if (accepted.isEmpty()) {
      var ground = emptyGround(minY, maxY, bounds);
      return new SolveHistory(ground, job, null, false, kind, problem);
    }

    var payload = element.dataFile(solved);
    boolean lostEvidence = kind == SavedSolution.EARTHWORK && !AcceptedSolution.readable(payload);
    boolean compared =
        kind == SavedSolution.DEPENDENT
            || kind == SavedSolution.EARTHWORK && AcceptedSolution.intact(payload);
    var intact =
        savedGround(
            accepted.get(), compared ? Optional.of(payload) : Optional.empty(), minY, maxY, bounds);

    AcceptedSolution acceptedSolution = null;
    if (kind == SavedSolution.EARTHWORK && !lostEvidence) {
      acceptedSolution = new AcceptedSolution(payload);
      try {
        acceptedSolution.releaseCompletedRetirements(intact, claims);
      } catch (IllegalArgumentException invalidSolution) {
        throw unloadable(NOT_LOADED, invalidSolution, bounds);
      }
    }
    return new SolveHistory(intact, job, acceptedSolution, lostEvidence, kind, problem);
  }

  /// The solved member and the store file are accepted together, so one without the other stops.
  private static void requirePair(Problem problem, Name solved, boolean hasGround) {
    Element element = problem.element();
    boolean hasSolved = element.has(solved);
    if (hasSolved == hasGround) {
      return;
    }
    var refused =
        new Refusal(
            RESTORE_PAIR
                + (hasSolved
                    ? " The Saved ground is missing. Details: cannot re-solve "
                        + element.name().text()
                        + ": matching accepted intact-ground store unavailable."
                    : " The Saved solution is missing. Details: intact-ground store without its"
                        + " solved file."),
            problem.bounds());
    // Saved ground is a companion store file, not a member of the earthwork.
    if (hasSolved) {
      throw refused;
    }
    throw refused.at(new StopSubject(element.name(), solved));
  }

  private static IntactGround emptyGround(int minY, int maxY, Box bounds) {
    try {
      return new IntactGround(minY, maxY);
    } catch (IllegalArgumentException unsupported) {
      String reason =
          "Site bounds run from Y "
              + minY
              + " to "
              + maxY
              + ", outside the supported height range.";
      throw unloadable(reason, unsupported, bounds);
    }
  }

  /// Loads the accepted store, and says what to do about each way that it can fail. A digest is
  /// compared only when a payload is passed.
  private static IntactGround savedGround(
      ByteBuffer accepted, Optional<ByteBuffer> solved, int minY, int maxY, Box bounds) {
    try {
      return solved.isPresent()
          ? IntactGround.decode(accepted, solved.get(), minY, maxY)
          : IntactGround.decodeWithoutDigest(accepted, minY, maxY);
    } catch (IntactGround.Unusable unusable) {
      String reason =
          switch (unusable.cause) {
            case LATER_VERSION ->
                "Update Earthworks, or restore an older Saved solution and Saved ground after rolling"
                    + " back the plans applied since they were accepted. A later version of"
                    + " Earthworks wrote the Saved ground.";
            case OTHER_PAYLOAD -> RESTORE_PAIR + " " + NOT_LOADED;
            case OTHER_HEIGHTS -> NOT_LOADED;
          };
      throw unloadable(reason, unusable, bounds);
    } catch (IllegalArgumentException damaged) {
      String reason =
          RESTORE_PAIR
              + " If there is no pair to restore, delete both and solve again. The blocks there now"
              + " then count as original ground, so a later removal does not bring back what was"
              + " first replaced. The Saved ground is damaged.";
      throw unloadable(reason, damaged, bounds);
    }
  }

  private static Refusal unloadable(String reason, IllegalArgumentException cause, Box bounds) {
    return new Refusal(reason + " Details: " + cause.getMessage(), bounds);
  }

  /// Judges each pending restoration of a dependent's accepted solution by what the capture shows
  /// at its cell alone. A pending restoration is a tracked cell that the solution puts back instead
  /// of writing. A cell that shows what that solve witnessed still holds this element's block and
  /// stays. Any other pending restoration leaves the history. Its cell is done where it shows its
  /// original, or other air or natural ground such as the plan of an earthwork put there. At any
  /// other block the record waits for a later capture, out of the history, so that this solve
  /// treats the cell as one that it never wrote. Judging therefore runs before anything reads the
  /// history. A solve reads every tracked cell by its finish, so reading them here refuses no other
  /// capture.
  ///
  /// A cell that [#owe] marked is judged the same way, but only its original ends its record. It
  /// stays in the history while it shows air, and any block that came since makes it wait. The
  /// record then forgets the block it saw when it was owed, so that the same block coming back is
  /// not taken for a plan that has yet to run.
  ///
  /// An owed half of a two-block plant differs in two ways. Natural ground there is left alone as
  /// well, but the record stays in the history ([#isFilled]), so that a write there still has the
  /// plant as its original. And while the accepted solution wrote over the other half, any other
  /// block keeps the record in place too, where the solve stops at it as at a written cell.
  void judgePendingRestorations(HistoryRules rules) {
    var columns = acceptedOriginals.columns.entrySet().iterator();
    while (columns.hasNext()) {
      var entry = columns.next();
      long columnKey = entry.getKey();
      int x = (int) (columnKey >> 32);
      int z = (int) columnKey ^ Integer.MIN_VALUE;
      var column = entry.getValue();

      var writes = column.writes().entrySet().iterator();
      while (writes.hasNext()) {
        var previous = writes.next();
        var cell = new Cell(x, z, previous.getKey());
        var original = column.original(cell.y());
        var record = previous.getValue();
        boolean owed = isMarkedOwed(record);
        if (!owed && !isPendingRestoration(rules, original, record)) {
          continue;
        }
        var captured = capturedState(cell);
        if (!isOriginal(rules, original, captured)) {
          if (isOriginal(rules, record.witnessed(), captured)
              || isMeltedOff(original, captured, record)
              || owed
                  && (Ground.air(captured.block())
                      || keepsOwedHalf(rules, column, previous, cell, captured))) {
            continue;
          }
          if (owed || !cutAllows(rules, captured.block())) {
            waiting.put(cell, new Waiting(column, owed ? owedRecord(CLEAR) : record));
          }
        }
        writes.remove();
      }
      if (column.writes().isEmpty()) {
        columns.remove();
      }
    }
  }

  /// Whether the record of an owed cell stays where it is for being half of a plant, over a block
  /// that is neither air nor its original. Natural ground marks the cell filled. Any other block
  /// keeps the record while the accepted solution wrote over the other half, which the structure
  /// then still covers: a half that it let go along with this one is owed too, since neither half
  /// stands alone.
  private boolean keepsOwedHalf(
      HistoryRules rules,
      IntactGround.Column column,
      Map.Entry<Integer, Write> previous,
      Cell cell,
      BlockState captured) {
    var half = column.original(cell.y());
    if (!GroundCover.halfOfPlant(half)) {
      return false;
    }
    if (cutAllows(rules, captured.block())) {
      previous.setValue(owedRecord(CLEAR));
      filled.add(cell);
      return true;
    }
    var other = column.writes().get(GroundHistory.otherHalf(cell, half).orElseThrow().y());
    return other != null && !isMarkedOwed(other);
  }

  /// Whether [#judgePendingRestorations] found natural ground over an owed plant here.
  boolean isFilled(Cell cell) {
    return filled.contains(cell);
  }

  /// A restoration records the original as its target over another block. A write of the original
  /// over another block records the same and counts as one, since the store cannot tell them apart.
  /// A write of the original over itself stays a write.
  private static boolean isPendingRestoration(
      HistoryRules rules, BlockState original, Write previous) {
    return previous.target().equals(original) && !isOriginal(rules, original, previous.witnessed());
  }

  /// Counts as this element's own result the flowing water in a cell that an accepted write left or
  /// found empty, where its path leads back to a spill. A write that no plan has applied still
  /// records the air that its solve found, and water may run there since. This comes before every
  /// other read of the capture at a tracked cell.
  private void findRunningWater(List<Formation.Claim> claims) {
    var spills = byColumn(claims.stream().filter(Formation.Claim::spill).toList());
    if (spills.isEmpty()) {
      return;
    }
    var flowing = new HashSet<Cell>();
    acceptedWrites.forEach((cell, write) -> {
      boolean wasEmpty =
          Ground.air(write.target().block()) || Ground.air(write.witnessed().block());
      // The block comes first: the state of a structure's block is no input of a dry solve.
      if (wasEmpty && showsWater(cell) && waterLevel(cell) > RunningWater.SOURCE) {
        flowing.add(cell);
      }
    });
    running =
        RunningWater.fromSpills(
            flowing,
            cell -> isClaimed(spills.getOrDefault(key(cell.x(), cell.z()), List.of()), cell.y()),
            this::waterLevel);
  }

  private boolean showsWater(Cell cell) {
    try {
      return WaterBodies.SOURCE.block().equals(job.block(cell.x(), cell.y(), cell.z()));
    } catch (IllegalStateException unknown) {
      return false;
    }
  }

  /// The water level that the capture shows at a cell, where a block that holds a source counts as
  /// one. A cell that the capture misses is dry, so a path of water stays within the capture.
  private int waterLevel(Cell cell) {
    try {
      // Only the block of a cell with air is read, which is no input of the solve.
      if (Ground.air(job.block(cell.x(), cell.y(), cell.z()))) {
        return RunningWater.DRY;
      }
      var state = job.state(cell.x(), cell.y(), cell.z());
      if (RefilledSpills.holdsSource(state)) {
        return RunningWater.SOURCE;
      }
      return WaterBodies.SOURCE.block().equals(state.block())
          ? Integer.parseInt(state.properties().getOrDefault("level", "0"))
          : RunningWater.DRY;
    } catch (IllegalStateException unknown) {
      return RunningWater.DRY;
    }
  }

  private static Map<Long, List<Formation.Claim>> byColumn(List<Formation.Claim> claims) {
    var claimed = new HashMap<Long, List<Formation.Claim>>();
    for (var claim : claims) {
      claimed.computeIfAbsent(key(claim.x(), claim.z()), _ -> new ArrayList<>()).add(claim);
    }
    return claimed;
  }

  /// Takes out of the history each tracked cell that weather or growth alone has changed, so that
  /// it is read like ground that no design has touched. A cell that a structure claims keeps its
  /// record. This comes before the survey, which reads the saved original of every tracked cell.
  private void releaseChangesOfNature(List<Formation.Claim> claims) {
    var claimed = byColumn(claims);
    var changed = new HashSet<Cell>();
    for (var cell : trackedCells()) {
      long columnKey = key(cell.x(), cell.z());
      var column = columnOf(cell);
      var inColumn = claimed.getOrDefault(columnKey, List.of());
      if (!isClaimed(inColumn, cell.y()) && isChangeOfNature(column, inColumn, cell)) {
        changed.add(cell);
      }
    }

    changed.addAll(emptyUpperHalves(changed, claimed));

    for (var cell : changed) {
      if (partsPlant(changed, cell)) {
        continue;
      }
      long columnKey = key(cell.x(), cell.z());
      var column = columnOf(cell);
      column.writes().remove(cell.y());
      acceptedWrites.remove(cell);
      if (column.writes().isEmpty()) {
        acceptedOriginals.columns.remove(columnKey);
      }
    }
  }

  /// The empty upper cells over tall plants in whose lower cell a new plant now stands. No
  /// structure claims such a cell and the design gives it back, so it is released with the lower
  /// one, as the cell of a plant of one block is when another plant takes its place.
  private List<Cell> emptyUpperHalves(Set<Cell> changed, Map<Long, List<Formation.Claim>> claimed) {
    var upperHalves = new ArrayList<Cell>();
    for (var cell : changed) {
      long columnKey = key(cell.x(), cell.z());
      var column = columnOf(cell);
      var inColumn = claimed.getOrDefault(columnKey, List.of());
      GroundHistory.otherHalf(cell, column.original(cell.y()))
          .filter(other -> other.y() > cell.y() && !isClaimed(inColumn, other.y()))
          .filter(other -> isGivenBackAndEmpty(column, other))
          .ifPresent(upperHalves::add);
    }
    return upperHalves;
  }

  private boolean isGivenBackAndEmpty(IntactGround.Column column, Cell cell) {
    var previous = column.writes().get(cell.y());
    return previous != null
        && previous.target().equals(column.original(cell.y()))
        && Ground.air(capturedState(cell).block());
  }

  /// Whether releasing the cell alone would part the halves of a plant that the saved ground holds.
  /// The half that stayed tracked would come back without the other one.
  private boolean partsPlant(Set<Cell> changed, Cell cell) {
    var column = columnOf(cell);
    return GroundHistory.otherHalf(cell, column.original(cell.y()))
        .filter(other -> column.writes().containsKey(other.y()) && !changed.contains(other))
        .isPresent();
  }

  private static boolean isClaimed(List<Formation.Claim> inColumn, int y) {
    return inColumn.stream().anyMatch(claim -> claim.fromY() <= y && y <= claim.toY());
  }

  /// Whether the cell holds a state that history does not have, and that makes it ground to read
  /// anew. It is the original without its snow mark, since the snow has melted; or air where snow
  /// was; or a plant or snow on the first ground. The last two need a record that gives the cell
  /// back. Air and snow also pass where history has never seen the cell changed, as weather does
  /// that before a plan runs. A plant does not: the plan may have run since, and a design that
  /// still clears or fills the cell would remove what was planted there.
  ///
  /// Nothing shows that a plan ran. So air where a plant was does not release the cell: its record
  /// stays ([#keepsRecordWhileEmpty]).
  private boolean isChangeOfNature(
      IntactGround.Column column, List<Formation.Claim> inColumn, Cell cell) {
    var original = column.original(cell.y());
    var found = capturedState(cell);
    var previous = Objects.requireNonNull(column.writes().get(cell.y()));
    if (found.equals(original) || matchesAcceptedWrite(cell, found, original, previous)) {
      return false;
    }
    if (found.equals(GroundCover.withoutSnowMark(original))) {
      return true;
    }
    boolean isGivenBack = previous.target().equals(original);
    boolean isUnseen = previous.witnessed().equals(original);
    if (Ground.air(found.block())) {
      return (isGivenBack || isUnseen) && GroundCover.snow(original.block());
    }
    boolean isVacant = isGivenBack || isUnseen && GroundCover.snow(found.block());
    return isVacant && isCoverOnFirstGround(inColumn, cell, original, found);
  }

  /// Whether a plant or snow stands on the first ground where it can be new: a plant or snow where
  /// nothing was, or a plant where another one was.
  private boolean isCoverOnFirstGround(
      List<Formation.Claim> inColumn, Cell cell, BlockState original, BlockState found) {
    if (!GroundCover.stands(found.block())) {
      return false;
    }
    boolean replacesPlant =
        GroundCover.stands(original.block()) && !GroundCover.snow(found.block());
    if (!Ground.air(original.block()) && !replacesPlant) {
      return false;
    }
    int y = below(cell);
    return y >= acceptedOriginals.minY
        && !isClaimed(inColumn, y)
        && isFirstGround(new Cell(cell.x(), cell.z(), y));
  }

  /// Whether the cell holds what the column saved at its height, but for the snow mark.
  private boolean isFirstGround(Cell cell) {
    var column = columnOf(cell);
    return GroundCover.withoutSnowMark(capturedState(cell))
        .equals(GroundCover.withoutSnowMark(column.original(cell.y())));
  }

  /// Reads accepted originals at prior writes and current ground at unowned elevations. The survey
  /// passes a `current` view that shows claims over the capture, so that it follows the order of
  /// [#originalState].
  String originalBlock(int x, int y, int z, WorldView current) {
    return acceptedOriginals.block(x, y, z, current);
  }

  /// What a cell held before this element first wrote there. Both the saved state and the captured
  /// one are inputs of the solve, unlike the read of [#originalBlock].
  BlockState originalState(HistoryRules rules, Cell cell) {
    return originalState(rules, cell, () -> state(cell.x(), cell.y(), cell.z()));
  }

  /// The saved original of a tracked cell comes first. A cell without one may hold a structure's
  /// block already, so its original then comes from the claim on it, and only an unclaimed cell
  /// takes what it holds now. A plant or snow that has since come to stand on a block of this
  /// element or of a structure is no part of the first ground, so its cell was empty.
  private BlockState originalState(HistoryRules rules, Cell cell, Supplier<BlockState> captured) {
    return acceptedOriginals
        .saved(cell.x(), cell.y(), cell.z())
        .orElseGet(() -> {
          var found = claimedOr(rules, cell, captured);
          return coveredGround(rules, cell, found.block()).isPresent() ? CLEAR : found;
        });
  }

  /// The logs that the accepted history shows this element to have felled, which trees that grow on
  /// a slant are read with.
  SlantingTrunks.Felled felledLogs(HistoryRules rules) {
    return new SlantingTrunks.Felled(
        this::tookLog, at -> holdsNoTreeLog(rules, at), this::savedBlock);
  }

  /// Whether this element wrote something else over a log, and has not given the log back.
  private boolean tookLog(ForestCell at) {
    var write = acceptedWrites.get(new Cell(at.x(), at.z(), at.y()));
    return write != null
        && acceptedOriginals
            .saved(at.x(), at.y(), at.z())
            .map(BlockState::block)
            .filter(log -> Forest.log(log) && !log.equals(write.target().block()))
            .isPresent();
  }

  /// Whether no log of a felled tree stands at a cell. A log that a structure claims is the
  /// structure's. Opening the history has read every other cell that it tracks.
  private boolean holdsNoTreeLog(HistoryRules rules, ForestCell at) {
    return rules.claim(at.x(), at.y(), at.z()).isPresent()
        || !Forest.log(job.block(at.x(), at.y(), at.z()));
  }

  /// The block ID that the history saved for a cell of a column that it holds, or null.
  private @Nullable String savedBlock(ForestCell at) {
    var column = acceptedOriginals.columns.get(key(at.x(), at.z()));
    boolean isInside = at.y() >= acceptedOriginals.minY && at.y() <= acceptedOriginals.maxY;
    return column != null && isInside ? column.original(at.y()).block() : null;
  }

  /// What a cell held before this element first wrote there, also where its record waits and the
  /// rest of this solve treats the cell as one that it never wrote. A cell that has left the
  /// history still has what its column saved, for as long as the column holds another record. That
  /// is the block that a plant above it stood on. Where the column saved air, as once the cell has
  /// entered the history empty, the cell counts as holding what it holds now.
  BlockState rememberedState(HistoryRules rules, Cell cell) {
    var waits = waiting.get(cell);
    if (waits != null) {
      return waits.column().original(cell.y());
    }
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    return column != null && !Ground.air(column.original(cell.y()).block())
        ? column.original(cell.y())
        : originalState(rules, cell);
  }

  private static BlockState claimedOr(
      HistoryRules rules, Cell cell, Supplier<BlockState> captured) {
    return rules
        .claim(cell.x(), cell.y(), cell.z())
        .map(ClaimColumn.Span::countsAs)
        .orElseGet(captured);
  }

  /// The block that cover stands on: its height, and whether a structure holds it.
  record Under(int y, boolean isHeld) {}

  /// The block under a plant or snow that is no part of the first ground, for a survey to ask about
  /// any cell. It reads no state where history recorded something else than air, so that the plants
  /// of a site do not become inputs of the solve.
  Optional<Under> groundUnderCover(HistoryRules rules, Cell cell) {
    if (!recordedBare(cell)) {
      return Optional.empty();
    }
    var found =
        rules
            .claim(cell.x(), cell.y(), cell.z())
            .map(span -> span.original().block())
            .or(() -> Optional.ofNullable(built.get(cell)).map(BlockState::block))
            .orElseGet(() -> capturedBlock(cell));
    return coveredGround(rules, cell, found);
  }

  /// A column keeps what the capture that created it held at every height. Cover where that capture
  /// saw nothing has come since. On a block that a structure holds or that this element put there
  /// it is no part of the first ground. On any other block it is, like a plant that history found.
  private Optional<Under> coveredGround(HistoryRules rules, Cell cell, String found) {
    if (!recordedBare(cell) || !GroundCover.stands(found)) {
      return Optional.empty();
    }
    int y = below(claimedLowerHalf(rules, cell).orElse(cell));
    if (y < rules.minY()) {
      return Optional.empty();
    }
    boolean isHeld = held(rules, cell.x(), y, cell.z());
    return isHeld || holdsOwnBlock(rules, new Cell(cell.x(), cell.z(), y))
        ? Optional.of(new Under(y, isHeld))
        : Optional.empty();
  }

  /// The cell under an upper half, where claims name that half and the lower one of the same plant.
  /// A structure or a fill may stand in the lower cell by now. The upper half stood on its own
  /// plant, not on that, so what is under the lower half decides for both.
  private static Optional<Cell> claimedLowerHalf(HistoryRules rules, Cell cell) {
    var under = new Cell(cell.x(), cell.z(), cell.y() - 1);
    var lower = rules.claim(under.x(), under.y(), under.z()).map(ClaimColumn.Span::original);
    return rules
        .claim(cell.x(), cell.y(), cell.z())
        .map(ClaimColumn.Span::original)
        .filter(upper -> "upper".equals(upper.properties().get("half")))
        .filter(upper -> lower.filter(it -> GroundHistory.completes(cell, upper, it)).isPresent())
        .map(_ -> under);
  }

  private boolean recordedBare(Cell cell) {
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    return column != null && Ground.air(column.original(cell.y()).block());
  }

  /// The height of the block that cover at this cell stands on. It may stand through other cover,
  /// as the upper half of tall grass does.
  private int below(Cell cell) {
    int y = cell.y() - 1;
    while (y >= acceptedOriginals.minY
        && GroundCover.stands(capturedBlock(new Cell(cell.x(), cell.z(), y)))) {
      y--;
    }
    return y;
  }

  /// Whether the cell holds a block that this element put there: what an accepted write of it left,
  /// other than the first ground.
  private boolean holdsOwnBlock(HistoryRules rules, Cell cell) {
    var placed = acceptedWrites.get(cell);
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    if (placed == null || column == null || held(rules, cell.x(), cell.y(), cell.z())) {
      return false;
    }
    var original = column.original(cell.y());
    var standing = asRecorded(rules, cell, original, capturedState(cell), placed);
    return !Ground.air(standing.block())
        && !isOriginal(rules, original, standing)
        && isRecorded(rules, cell, original, standing, placed);
  }

  /// The captured state as history compares it. The game marks a block that snow lies on, and the
  /// mark is no change of the block.
  private BlockState asRecorded(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    var bare = GroundCover.withoutSnowMark(captured);
    if (previous == null
        || bare.equals(captured)
        || cell.y() >= rules.maxY()
        || isRecorded(rules, cell, original, captured, previous)) {
      return captured;
    }
    var above = capturedState(new Cell(cell.x(), cell.z(), cell.y() + 1));
    return GroundCover.snow(above.block()) && isRecorded(rules, cell, original, bare, previous)
        ? bare
        : captured;
  }

  /// Whether the capture shows a water source in a cell, in a block that holds one too. The state
  /// of an empty cell is no input of the solve.
  boolean showsSource(Cell cell) {
    return !Ground.air(capturedBlock(cell)) && RefilledSpills.holdsSource(capturedState(cell));
  }

  /// Whether the accepted solve put a water source in a cell.
  boolean placedSource(Cell cell) {
    var write = acceptedWrites.get(cell);
    return write != null && WaterBodies.SOURCE.equals(write.target());
  }

  /// The state that this solve captured at a cell.
  BlockState capturedState(Cell cell) {
    return state(cell.x(), cell.y(), cell.z());
  }

  /// The block at a cell, for a question that its state has no part in.
  private String capturedBlock(Cell cell) {
    try {
      return job.block(cell.x(), cell.y(), cell.z());
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to track changes."
              + " Details: missing captured block: "
              + unknown.getMessage(),
          cell(cell.x(), cell.y(), cell.z()));
    }
  }

  /// Uses the final targets and verified capture witnesses after restorations have been selected. A
  /// cell being given back that this element never tracked still loses the structure's block.
  void checkSupport(Problem problem, SurveyClaims claims, List<Restoration> restorations) {
    var untouched = new LinkedHashMap<Position, TerrainSupport.GivenBack>();
    for (var at : claims.givingBack()) {
      var cell = Cell.fromWorldCoordinates((int) at.x(), (int) at.y(), (int) at.z());
      if (!tracks(cell)) {
        var original = claims.at(cell.x(), cell.y(), cell.z()).orElseThrow().leaves();
        untouched.put(at, new TerrainSupport.GivenBack(capturedState(cell), original));
      }
    }
    TerrainSupport.check(problem, acceptedOriginals, claims, restorations, untouched, defaults);
  }

  /// The heights that the accepted history writes in each column, keyed as [Ground#key] packs it.
  Map<Long, NavigableSet<Integer>> writtenCells() {
    var cells = new HashMap<Long, NavigableSet<Integer>>();
    for (var column : acceptedOriginals.columns.entrySet()) {
      var heights = new TreeSet<>(column.getValue().writes().keySet());
      cells.put(column.getKey(), Collections.unmodifiableNavigableSet(heights));
    }
    return cells;
  }

  private boolean tracks(Cell cell) {
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    return column != null && column.writes().containsKey(cell.y());
  }

  /// The column of a cell that the history holds. Every tracked cell has one.
  private IntactGround.Column columnOf(Cell cell) {
    return Objects.requireNonNull(acceptedOriginals.columns.get(key(cell.x(), cell.z())));
  }

  /// The record of a tracked cell.
  private Write writeAt(Cell cell) {
    return Objects.requireNonNull(columnOf(cell).writes().get(cell.y()));
  }

  /// Every cell in the history, ordered by X, then Z, then Y.
  List<Cell> trackedCells() {
    var cells = new ArrayList<Cell>();
    for (var column : acceptedOriginals.columns.entrySet()) {
      long columnKey = column.getKey();
      int x = (int) (columnKey >> 32);
      int z = (int) columnKey ^ Integer.MIN_VALUE;
      for (int y : column.getValue().writes().keySet()) {
        cells.add(Cell.fromWorldCoordinates(x, y, z));
      }
    }
    return cells;
  }

  /// Records the survey inputs that produced the proposed grading.
  void recordSurvey(Ground ground, int[] candidate, BitSet terracePins) {
    acceptedOriginals.surveyed(ground, candidate, terracePins);
  }

  /// Binds the proposed history to the frozen solution without changing the accepted store. The
  /// store keeps each record that waits, unless this solve wrote its cell. Those records go into
  /// copies of their columns for the encoding only, so no later read of this solve finds them.
  ByteBuffer encodeProposal(ByteBuffer solved) throws IOException {
    var columns = acceptedOriginals.columns;
    var history = new TreeMap<>(columns);
    waiting.forEach(this::putBack);
    try {
      return acceptedOriginals.encode(solved);
    } finally {
      columns.clear();
      columns.putAll(history);
    }
  }

  private void putBack(Cell cell, Waiting record) {
    long columnKey = key(cell.x(), cell.z());
    var column = acceptedOriginals.columns.getOrDefault(columnKey, record.column());
    if (column.writes().containsKey(cell.y())) {
      return;
    }
    var writes = new TreeMap<>(column.writes());
    writes.put(cell.y(), record.write());
    var original = record.column().original(cell.y());
    acceptedOriginals.columns.put(
        columnKey,
        new IntactGround.Column(column.runs(), writes)
            .withOriginal(acceptedOriginals.minY, cell.y(), original));
  }

  /// Checks each effective guard on the captured state before selecting retired cells.
  HistoryEdits recordWritesAndPlanRestorations(
      Ground survey,
      List<Layered> rows,
      List<Placement> plantClears,
      List<Placement> openingClears,
      List<Placement> placements) {
    var placementCells = new HashSet<Cell>();
    for (var placement : placements) {
      placementCells.add(placement.cell());
    }
    var clears = new ArrayList<>(plantClears);
    clears.addAll(openingClears);
    refilled = refilledSpills(survey, new RefilledSpills.Written(rows, clears, placements));
    recordLayeredWrites(survey, rows, placementCells);

    // An exact placement can replace a cell of a cut. Store its final block after the cut.
    clears.replaceAll(removal -> removalOfStandingBlock(survey, removal));
    recordClears(survey, clears);
    recordPlacements(survey, placements);
    written = new RefilledSpills.Written(rows, clears, placements);
    var restorations = finishFootprint(survey);
    guardRunningWater(survey);
    return new HistoryEdits(
        overRunningWater(restorations),
        List.copyOf(clears),
        List.copyOf(sourceGuards),
        Set.copyOf(heldBack));
  }

  /// The rows as the solve writes them. Where grass or mycelium stays dirt ([#staysDirt]), the dirt
  /// is written in its place, or every plan would lay grass that the game turns again. The history
  /// goes on naming the grass, so it is laid once the cell is open.
  List<Layered> keepingDirt(HistoryRules rules, List<Layered> rows) {
    return rows.stream().map(row -> keepingDirt(rules, row)).toList();
  }

  private Layered keepingDirt(HistoryRules rules, Layered row) {
    var column = acceptedOriginals.columns.get(key(row.x(), row.z()));
    var kept = row;
    for (var run : row.runs()) {
      if (!GroundCover.turnsToDirt(run.material().block())) {
        continue;
      }
      for (int y = run.low(); y <= run.high(); y++) {
        if (staysDirt(
            rules, new Cell(row.x(), row.z(), y), Objects.requireNonNull(column).original(y))) {
          kept = GroundCover.withMaterial(kept, y, GroundCover.DIRT);
        }
      }
    }
    return kept;
  }

  /// A bearing claim covers the soil from the first plan. A building covers it once the Engine
  /// knows its blocks. Elsewhere only dirt that the game made of our grass stays dirt, and only
  /// while it would turn again.
  private boolean staysDirt(HistoryRules rules, Cell cell, BlockState original) {
    if (cell.y() >= rules.maxY()) {
      return false;
    }
    int above = cell.y() + 1;
    if (rules instanceof Ground ground && GroundCover.underStructure(ground, cell)) {
      return true;
    }
    if (!isTurnedToDirt(rules, cell, original, capturedState(cell), acceptedWrites.get(cell))) {
      return false;
    }
    // A clearance can still show the old block. The plan empties it, just as it opens a dry
    // passage or spill. A water source that stays in the latter two still covers the soil.
    var cover = new Cell(cell.x(), cell.z(), above);
    if (rules.claim(cell.x(), above, cell.z()).filter(ClaimColumn.Span::cleared).isPresent()) {
      return false;
    }
    // Only an earthwork comes this far, after it has recorded its writes.
    return !GroundCover.leavesOpen(
        leftBySolve(rules, Objects.requireNonNull(written), cover).block());
  }

  /// Whether a restoration of grass or mycelium waits, since the game would turn it again.
  private boolean waitsAsDirt(HistoryRules rules, Cell cell, BlockState original) {
    return GroundCover.turnsToDirt(original.block()) && staysDirt(rules, cell, original);
  }

  /// Whether the cell holds dirt where this earthwork laid grass or mycelium, which the game turns
  /// to dirt under a block. The accepted write says so, or its witness does where that is another
  /// block than the first ground: a later solve has asked for something else there, and no plan has
  /// run it yet. A record looks the same once that plan has run and a person has put dirt into the
  /// emptied cell, so the witness counts only while the cell is covered. First ground that nothing
  /// was laid on, as in a dug cell, is not meant. Nor is a cell that a structure claims, where dirt
  /// may be the structure's own block.
  private boolean isTurnedToDirt(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    if (!isEarthwork
        || previous == null
        || !captured.equals(GroundCover.DIRT)
        || rules.claim(cell.x(), cell.y(), cell.z()).isPresent()) {
      return false;
    }
    var seen = previous.witnessed().block();
    return GroundCover.turnsToDirt(previous.target().block())
        || GroundCover.turnsToDirt(seen)
            && !seen.equals(original.block())
            && isCovered(rules, cell);
  }

  /// Whether something other than air, a plant or snow lies on a cell in the capture, or a
  /// structure holds the cell above.
  private boolean isCovered(HistoryRules rules, Cell cell) {
    int above = cell.y() + 1;
    return held(rules, cell.x(), above, cell.z())
        || !GroundCover.leavesOpen(capturedOrAir(new Cell(cell.x(), cell.z(), above)).block());
  }

  /// A plan replaces only the blocks that a write names. So where water runs into a cell that this
  /// solve read as empty, a write of a block there takes a guard that names water, and so does any
  /// guard that the cell already has. A cell that stays empty takes none: the plan leaves the
  /// water. So does the guard of a cell that a structure owes and this solve leaves empty, since no
  /// plan puts a block there. A cell being given back is different: its guard takes the water, so
  /// that the structure's restoration does not take the cell.
  private void guardRunningWater(HistoryRules rules) {
    var guarded = new HashSet<Cell>();
    sourceGuards.replaceAll(guard -> {
      guarded.add(guard.cell());
      var cell = guard.cell();
      return running.contains(cell) && !(isOwedByStructure(rules, cell) && staysEmpty(cell))
          ? new SourceGuard(cell, WaterBodies.SOURCE, guard.givenBack())
          : guard;
    });
    for (var cell : running) {
      boolean isWritten =
          currentWriteYByColumn.getOrDefault(key(cell.x(), cell.z()), Set.of()).contains(cell.y());
      if (isWritten && !guarded.contains(cell) && !staysEmpty(cell)) {
        sourceGuards.add(new SourceGuard(cell, WaterBodies.SOURCE));
      }
    }
  }

  /// Whether what this solve wrote at the cell is air.
  private boolean staysEmpty(Cell cell) {
    return Ground.air(writeAt(cell).target().block());
  }

  private static boolean isOwedByStructure(HistoryRules rules, Cell cell) {
    var claim = rules.claim(cell.x(), cell.y(), cell.z());
    return claim.isPresent() && claim.get().holding() == Formation.Holding.OWED;
  }

  /// A restoration over running water names the water as what it replaces.
  private List<Restoration> overRunningWater(List<Restoration> restorations) {
    return restorations.stream()
        .map(it ->
            running.contains(it.cell())
                ? new Restoration(it.cell(), WaterBodies.SOURCE, it.original())
                : it)
        .toList();
  }

  /// Retires the cells that no write of this solve claimed, then predicts the applied leaf states
  /// over the whole footprint. Every write must be recorded first.
  List<Restoration> finishFootprint(HistoryRules rules) {
    var restorations = planRestorations(rules);
    LeafWriteStates.record(acceptedOriginals, job);
    return restorations;
  }

  /// Leaves empty a cell that [#finishFootprint] gave back, and keeps its original for a later
  /// solve. An applied state of air marks the record, which otherwise reads as a write of air: such
  /// a write stops at what comes into the cell.
  void owe(Cell cell) {
    var writes = columnOf(cell).writes();
    writes.put(cell.y(), owedRecord(writeAt(cell).witnessed()));
  }

  private static Write owedRecord(BlockState witnessed) {
    return new Write(CLEAR, witnessed, Optional.of(CLEAR));
  }

  /// Whether the record of a cell carries the mark of [#owe]. Only a dependent's history makes such
  /// a record.
  boolean isOwed(Cell cell) {
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    return column != null && isMarkedOwed(column.writes().get(cell.y()));
  }

  /// Whether the accepted history had the mark of [#owe] on a cell, whatever this solve has
  /// recorded there since.
  boolean wasOwed(Cell cell) {
    return isMarkedOwed(acceptedWrites.get(cell));
  }

  /// Whether the accepted solution only put back what stood at a cell, so that no capture has shown
  /// a plan of it since.
  boolean wasPendingRestoration(HistoryRules rules, Cell cell) {
    var write = acceptedWrites.get(cell);
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    return write != null
        && column != null
        && isPendingRestoration(rules, column.original(cell.y()), write);
  }

  /// Whether the record carries the mark of [#owe]: a dependent left its cell empty, such as for a
  /// leaf that nothing would hold, and still owes it the saved original.
  private static boolean isMarkedOwed(@Nullable Write record) {
    return record != null && CLEAR.equals(record.target()) && record.applied().isPresent();
  }

  /// Whether the record is one that [#owe] marked and its cell still shows the air left there.
  private static boolean isMarkedOwedAndEmpty(Write record, BlockState captured) {
    return isMarkedOwed(record) && Ground.air(captured.block());
  }

  /// The state that history records for an authored write, which for a bare block is the registry's
  /// default.
  BlockState targetFor(BlockState authored, Cell at) {
    return defaults.forWrite(authored, at);
  }

  /// The authored state with every property it leaves out taken from the registry's default.
  BlockState completeTargetFor(BlockState authored, Cell at) {
    return defaults.complete(authored, at);
  }

  /// Runs every test that a write of this target would face, changing nothing, and returns the
  /// captured state that the write replaces. An air target is a cut and any other a fill.
  BlockState checkWrite(HistoryRules rules, Cell cell, BlockState target) {
    rules.verifyPermission(cell.x(), cell.y(), cell.z());
    var captured = checkPredecessor(rules, cell);
    boolean allowed =
        Ground.air(target.block())
            ? cutAllows(rules, captured.block())
            : fillAllows(rules, captured.block());
    if (!allowed) {
      requireGuard(rules, cell, originalState(rules, cell, () -> captured), captured, target);
    }
    return captured;
  }

  /// The survey uses the earlier ground to distinguish new blocks from terrain and trees.
  @Nullable IntactGround previousGround() {
    return acceptedOriginals;
  }

  /// Asks the Engine which cells a building of the design holds, among the candidates from the
  /// survey and each written cell that holds something history cannot account for. Returns the
  /// block that the survey reads in each building cell: the first one that stood there, or the
  /// saved original of a cell that this element wrote.
  ///
  /// From here on history reads a building cell as if nothing had been built over it: as this
  /// element left it where it wrote there, and as the first block elsewhere.
  Map<Cell, BlockState> findBuilt(Problem problem, HistoryRules rules, List<Cell> unexplained) {
    var asked = new ArrayList<Cell>();
    for (var cell : unexplained) {
      if (!tracks(cell)) {
        asked.add(cell);
      }
    }
    for (var cell : trackedCells()) {
      if (!isExplained(rules, cell)) {
        asked.add(cell);
      }
    }
    var surveyed = new HashMap<Cell, BlockState>();
    if (asked.isEmpty()) {
      return surveyed;
    }
    var positions = asked.stream().map(cell -> position(cell)).toList();
    var first = problem.firstBlocks(positions);
    var own = ownWrites(problem, asked, first);
    for (var cell : asked) {
      var found = first.get(position(cell));
      if (found == null || own.contains(position(cell))) {
        continue;
      }
      if (tracks(cell)) {
        var column = columnOf(cell);
        var write = writeAt(cell);
        built.put(cell, write.applied().orElse(write.target()));
        surveyed.put(cell, column.original(cell.y()));
      } else {
        built.put(cell, found);
        surveyed.put(cell, found);
      }
    }
    return surveyed;
  }

  /// The cells whose present block is this element's own, from a plan that the saved ground does
  /// not know: the solved files are older than the world. The Engine has a first block for them
  /// too, and they hold no building.
  private Set<Position> ownWrites(
      Problem problem, List<Cell> asked, Map<Position, BlockState> first) {
    var written = asked.stream().map(cell -> position(cell)).filter(first::containsKey).toList();
    return written.isEmpty() ? Set.of() : problem.ownBlocks(written);
  }

  /// Whether what stands at a written cell is a structure's or one that history accounts for.
  private boolean isExplained(HistoryRules rules, Cell cell) {
    if (rules.claim(cell.x(), cell.y(), cell.z()).isPresent()) {
      return true;
    }
    var column = columnOf(cell);
    var previous = writeAt(cell);
    var original = column.original(cell.y());
    var captured = asRecorded(rules, cell, original, capturedState(cell), previous);
    if (Ground.air(previous.target().block()) && rules.isNatural(original.block())) {
      if (captured.equals(original)) {
        possibleFloors.add(cell);
      } else if (Ground.air(captured.block())) {
        clearedColumns.add(key(cell.x(), cell.z()));
      }
    }
    return isAccounted(rules, cell, original, captured, previous);
  }

  /// A matching floor can mask a clearing form until its declaration is removed. Where the column
  /// shows the cut ran, keep a building or an ambiguous block in an unchanged cut out of the form.
  void protectCutFloors(Problem problem, Grade grade, int[] target) {
    var ground = grade.surveyedGround;
    for (var cell : possibleFloors) {
      int column = ground.at(cell.x(), cell.z());
      if (column < 0
          || grade.isFittedFormation[column]
          || cell.y() <= target[column]
          || !showsAppliedCut(cell)) {
        continue;
      }
      var at = position(cell);
      var positions = List.of(at);
      boolean known = problem.firstBlocks(positions).containsKey(at);
      boolean unchanged =
          acceptedSolution != null && acceptedSolution.keepsCutLevel(cell, target[column]);
      if ((known || unchanged) && !problem.ownBlocks(positions).contains(at)) {
        ground.keepFloor(cell, known);
      }
    }
  }

  boolean showsAppliedCut(Cell cell) {
    return clearedColumns.contains(key(cell.x(), cell.z()));
  }

  /// Checks only the old cuts that a new grade would change. A pending cut on untouched ground can
  /// otherwise make every block in the cut a new input on each solve.
  List<Cell> possibleFloors() {
    return Collections.unmodifiableList(possibleFloors);
  }

  /// A changed pad can reach a post outside its new footprint. Only a new write above the earlier
  /// surface can take a block that the survey had no reason to ask about.
  List<Cell> exposedBlocks() {
    return Collections.unmodifiableList(exposedBlocks);
  }

  /// An unapplied cut can still show the old footing. Compare with the accepted target to tell
  /// whether the new grade moves that footing.
  BlockState previousFooting(Cell cell) {
    var previous = acceptedWrites.get(cell);
    return previous == null ? capturedOrAir(cell) : previous.target();
  }

  static Position position(Cell cell) {
    return new Position(cell.x(), cell.y(), cell.z());
  }

  /// The cells that a building of the design holds, ordered by X, then Z, then Y, each with what
  /// history reads there.
  NavigableMap<Cell, BlockState> built() {
    return Collections.unmodifiableNavigableMap(built);
  }

  /// The block that this solve writes at a cell, or empty where it writes none.
  Optional<BlockState> currentTarget(Cell cell) {
    var writes = currentWriteYByColumn.get(key(cell.x(), cell.z()));
    if (writes == null || !writes.contains(cell.y())) {
      return Optional.empty();
    }
    return Optional.of(writeAt(cell).target());
  }

  /// Verifies the captured state of a cell against the accepted history, changing nothing.
  BlockState checkPredecessor(HistoryRules rules, Cell cell) {
    var column = acceptedOriginals.columns.get(key(cell.x(), cell.z()));
    var previous = column == null ? null : column.writes().get(cell.y());
    var found = state(cell.x(), cell.y(), cell.z());
    var original = originalState(rules, cell, () -> found);
    var captured = asRecorded(rules, cell, original, found, previous);
    verifyPredecessor(rules, cell.x(), cell.y(), cell.z(), original, captured, previous);
    return captured;
  }

  /// Claims a cell for this solve and returns the captured state that its write replaces. This
  /// applies no block rule, so the caller runs [#checkWrite] for the target first.
  BlockState record(HistoryRules rules, Cell cell, BlockState target) {
    return touch(rules, cell.x(), cell.y(), cell.z(), target);
  }

  /// A placement consumes the cut at its cell, so only the placement's guard applies there.
  private void recordLayeredWrites(Ground survey, List<Layered> rows, Set<Cell> placementCells) {
    for (var row : rows) {
      recordCut(survey, row, placementCells);
      for (var run : row.runs()) {
        var target = defaults.forWrite(run.material(), new Cell(row.x(), row.z(), run.low()));
        for (long y = run.low(); y <= run.high(); y++) {
          var captured = touch(survey, row.x(), (int) y, row.z(), target);
          var cell = new Cell(row.x(), row.z(), (int) y);
          if (needsGuard(survey, cell, captured, fillAllows(survey, captured.block()))) {
            guardRecorded(survey, cell, captured, target);
          }
        }
      }
    }
  }

  /// A planting guard needs accepted ownership as well as the permission and exact state checked by
  /// touch. A claimed cell never takes one: the tree state there is the structure's, so the cell
  /// stays guarded as given back on every solve. A placement that consumes the cut still uses its
  /// own guard.
  private void recordCut(Ground survey, Layered row, Set<Cell> placementCells) {
    if (row.targetY() >= row.intactY()) return;
    var column = acceptedOriginals.columns.get(key(row.x(), row.z()));
    for (long y = (long) row.targetY() + 1; y <= row.intactY(); y++) {
      // The cut writes nothing in a cell that is kept open, so it claims no history there.
      if (row.keepsOpen(y)) {
        if (survey.keepsFloor(survey.at(row.x(), row.z()), (int) y)) {
          currentWriteYByColumn
              .computeIfAbsent(key(row.x(), row.z()), _ -> new HashSet<>())
              .add((int) y);
        }
        continue;
      }
      var previous = column == null ? null : column.writes().get((int) y);
      var captured = touch(survey, row.x(), (int) y, row.z(), CLEAR);
      var cell = new Cell(row.x(), row.z(), (int) y);
      boolean ordinary = cutAllows(survey, captured.block());
      if (!needsGuard(survey, cell, captured, ordinary) || placementCells.contains(cell)) continue;
      if (previous != null
          && survey.claim(cell.x(), cell.y(), cell.z()).isEmpty()
          && !captured.equals(Objects.requireNonNull(column).original(cell.y()))
          && matchesFormerPlanting(cell, captured, previous)) {
        sourceGuards.add(new SourceGuard(cell, captured));
      } else {
        guardCut(survey, cell, captured, previous);
      }
    }
  }

  /// A cut is the one write that asks the solved payload about planting, in
  /// [#matchesFormerPlanting]. Where the payload cannot be read, a stop on a tree that it could
  /// have named says how to get it back: a tree of the recorded block, or the pending removal of
  /// one. Every other write stops on a tree with a payload that can be read too.
  private void guardCut(Ground survey, Cell cell, BlockState captured, @Nullable Write previous) {
    try {
      guardRecorded(survey, cell, captured, CLEAR);
    } catch (Refusal refused) {
      var original = columnOf(cell).original(cell.y());
      boolean undecided =
          lostEvidence
              && previous != null
              && !captured.equals(original)
              && (isTreeOf(previous.target(), captured)
                  || CLEAR.equals(previous.target()) && Forest.vanillaTreeBlock(captured.block()));
      throw undecided ? explainLostEvidence(refused) : refused;
    }
  }

  /// Whether the paired payload planted what stands here. It takes the placement, the saved target
  /// and the state that the plan gives it. A log or leaf needs its saved or derived applied state,
  /// since its recorded target can leave out what the plan adds.
  private boolean standsAsPlanted(Cell cell, BlockState captured, Write previous) {
    var block = previous.target().block();
    // Both callers ask only with an accepted solution.
    if (!captured.block().equals(block)
        || !Objects.requireNonNull(acceptedSolution).placesPlanting(cell, block)) {
      return false;
    }
    var planted =
        Forest.vanillaTreeBlock(block)
            ? acceptedAppliedState(cell, previous)
            : previous.applied().orElse(previous.target());
    return captured.equals(planted);
  }

  /// Whether the accepted solve already removed this planting, and its plan has not taken effect.
  /// The paired removal and an exact saved witness for its air target show that.
  private boolean awaitsRemoval(Cell cell, BlockState captured, Write previous) {
    return CLEAR.equals(previous.target())
        && captured.equals(previous.witnessed())
        && Objects.requireNonNull(acceptedSolution).removesPlanting(cell, captured);
  }

  /// Whether a cut may take what stands here as this element's former planting. A planting that
  /// still stands has to lie in the paired cut.
  private boolean matchesFormerPlanting(Cell cell, BlockState captured, Write previous) {
    if (acceptedSolution == null) {
      return false;
    }
    return acceptedSolution.containsCut(cell) && standsAsPlanted(cell, captured, previous)
        || awaitsRemoval(cell, captured, previous);
  }

  /// Records the resulting air, rather than the expected material, for each removal.
  private void recordClears(Ground survey, List<Placement> clears) {
    for (var clear : clears) {
      var cell = clear.cell();
      var captured = touch(survey, cell.x(), cell.y(), cell.z(), CLEAR);
      boolean ordinary = clear.material().block().equals(captured.block());
      if (needsGuard(survey, cell, captured, ordinary)) {
        guardRecorded(survey, cell, captured, CLEAR);
      }
    }
  }

  /// The removal of a plant or of an opening's ground takes the block that stands there where this
  /// element could have put it, at a cell that no structure claims: natural ground, or its own
  /// planting. The survey reads the removal's name from the saved ground, while this element's own
  /// fill, lining or planting may stand in the cell, which [#recordClears] then verifies against
  /// history. Any other block keeps the survey's name, so the guard rule stops on it: history can
  /// hold a structure's block that this element only saw while the cell was given back.
  private Placement removalOfStandingBlock(HistoryRules rules, Placement removal) {
    var cell = removal.cell();
    if (rules.claim(cell.x(), cell.y(), cell.z()).isPresent()) {
      return removal;
    }
    var standing = capturedState(cell);
    boolean ownGround = rules.isNatural(standing.block()) && !Ground.fluid(standing.block());
    return ownGround || isOwnPlant(rules, cell, standing)
        ? new Placement(cell, new BlockState(standing.block(), Map.of()))
        : removal;
  }

  /// Whether what stands at a tracked cell outside a cut is this element's planting, or cover that
  /// has come to stand on its ground.
  private boolean isOwnPlant(HistoryRules rules, Cell cell, BlockState standing) {
    var previous = acceptedWrites.get(cell);
    if (previous == null) {
      return false;
    }
    var original = columnOf(cell).original(cell.y());
    return acceptedSolution != null
            && (standsAsPlanted(cell, standing, previous)
                || awaitsRemoval(cell, standing, previous))
        || isNewCover(rules, cell, original, standing, previous);
  }

  /// Records the replacement block for each exact placement.
  private void recordPlacements(Ground survey, List<Placement> placements) {
    for (var placement : placements) {
      var cell = placement.cell();
      var target = defaults.forWrite(placement.material(), cell);
      var captured = touch(survey, cell.x(), cell.y(), cell.z(), target);
      if (needsGuard(survey, cell, captured, fillAllows(survey, captured.block()))) {
        guardRecorded(survey, cell, captured, target);
      }
    }
  }

  /// These predicates mirror the lowerer's ordinary cut and fill allowlists.
  static boolean cutAllows(HistoryRules rules, String block) {
    return Ground.air(block) || rules.isNatural(block);
  }

  static boolean fillAllows(HistoryRules rules, String block) {
    return cutAllows(rules, block) || block.startsWith("minecraft:") && Forest.organism(block);
  }

  /// The spill cells that hold a source which this solve would clear and the game would make again.
  /// Every other source that the solve leaves stands from the start, those that it may not write
  /// included.
  private Set<Cell> refilledSpills(HistoryRules rules, RefilledSpills.Written written) {
    var doubtful = new TreeSet<>(SolvedWriter.CELL_ORDER);
    for (var at : ((Ground) rules).claims.spillCells()) {
      var cell = Cell.fromWorldCoordinates((int) at.x(), (int) at.y(), (int) at.z());
      boolean isCleared = written.at(cell).isPresent() || isRestoredToAir(rules, cell);
      if (isCleared && WaterBodies.SOURCE.equals(capturedOrAir(cell))) {
        doubtful.add(cell);
      }
    }
    return RefilledSpills.among(
        doubtful,
        cell -> RefilledSpills.holdsSource(leftBySolve(rules, written, cell)),
        cell ->
            isSealing(rules, cell)
                || RefilledSpills.solid(leftBySolve(rules, written, cell).block()));
  }

  /// Whether [#planRestorations] would put air back at a cell, should it hold old water.
  private boolean isRestoredToAir(HistoryRules rules, Cell cell) {
    var original = acceptedOriginals.saved(cell.x(), cell.y(), cell.z());
    return original.isPresent()
        && Ground.air(original.get().block())
        && rules.permits(cell.x(), cell.y(), cell.z());
  }

  /// What a cell holds once the solve is applied. A structure's block wins a held cell, a sealing
  /// one is solid before it is built, and a spill is open whatever stands in it now. Water that
  /// already stands in a spill stays, since the structure writes nothing over it. In any other cell
  /// that is not written, the saved original that the solve puts back comes before the block that a
  /// structure's claim names, which may be an earlier fill of this element.
  private BlockState leftBySolve(HistoryRules rules, RefilledSpills.Written written, Cell cell) {
    var claim = rules.claim(cell.x(), cell.y(), cell.z());
    if (held(rules, cell.x(), cell.y(), cell.z())) {
      if (isSealing(rules, cell)) {
        return CLEAR;
      }
      var captured = capturedOrAir(cell);
      var span = claim.orElseThrow();
      boolean isOpened = (span.spill() || span.keptOpen()) && !WaterBodies.SOURCE.equals(captured);
      return isOpened ? CLEAR : captured;
    }
    if (built.containsKey(cell)) {
      return capturedOrAir(cell);
    }
    return written
        .at(cell)
        .or(() -> acceptedOriginals.saved(cell.x(), cell.y(), cell.z()))
        .or(() -> claim.map(ClaimColumn.Span::leaves))
        .orElseGet(() -> capturedOrAir(cell));
  }

  private static boolean isSealing(HistoryRules rules, Cell cell) {
    return rules.claim(cell.x(), cell.y(), cell.z()).filter(ClaimColumn.Span::sealing).isPresent();
  }

  /// The captured state, or air where the capture does not reach.
  BlockState capturedOrAir(Cell cell) {
    try {
      return job.state(cell.x(), cell.y(), cell.z());
    } catch (IllegalStateException unknown) {
      return CLEAR;
    }
  }

  /// Whether old water stands in a spill. A held cell takes no guard, yet nothing else clears this
  /// one: the structure keeps the cell open and writes nothing there, so a source that an earlier
  /// design left would stay. A source that the game makes again reads as air here.
  private boolean holdsOldSource(HistoryRules rules, Cell cell) {
    return rules.claim(cell.x(), cell.y(), cell.z()).filter(ClaimColumn.Span::spill).isPresent()
        && WaterBodies.SOURCE.equals(capturedState(cell));
  }

  /// Puts the air back where old water stands in a spill that this solve does not write. Ground
  /// that belongs there stays out, since it would fill the spill. Water stays where the earthwork
  /// may not write, and stops nothing.
  private Optional<Restoration> clearOldSource(
      HistoryRules rules, Cell cell, BlockState original, Map.Entry<Integer, Write> record) {
    if (!Ground.air(original.block())
        || !rules.permits(cell.x(), cell.y(), cell.z())
        || !holdsOldSource(rules, cell)) {
      return Optional.empty();
    }
    record.setValue(new Write(original, WaterBodies.SOURCE));
    return Optional.of(new Restoration(cell, WaterBodies.SOURCE, original));
  }

  /// Whether a recorded write needs a source guard: the lowerer's ordinary guard does not admit
  /// what stands there, or a structure is giving the cell back or owes it. Such a cell takes a
  /// guard for whatever stands there, air included, since the plan otherwise lets the structure's
  /// yielding restoration take the cell from a write of air. No guard can name water that flows. A
  /// held cell takes no guard, apart from a spill that [#holdsOldSource].
  private boolean needsGuard(
      HistoryRules rules, Cell cell, BlockState captured, boolean ordinaryAdmits) {
    if (holdsOldSource(rules, cell)) {
      return true;
    }
    var claim = rules.claim(cell.x(), cell.y(), cell.z());
    if (claim.isEmpty()) {
      return !ordinaryAdmits;
    }
    return claim.get().holding() != Formation.Holding.HELD && (!ordinaryAdmits || !flows(captured));
  }

  private static boolean flows(BlockState state) {
    return WaterBodies.SOURCE.block().equals(state.block()) && !WaterBodies.SOURCE.equals(state);
  }

  /// Collects the source guard that a recorded write needs, if any.
  private void guardRecorded(Ground survey, Cell cell, BlockState captured, BlockState target) {
    var column = columnOf(cell);
    requireGuard(survey, cell, column.original(cell.y()), captured, target)
        .ifPresent(sourceGuards::add);
  }

  /// A guard miss is harmless when the cell is already at its target, or held it when this element
  /// first claimed the cell and only the game changed it since. A source that is no longer the
  /// saved original can only reach here through accepted predecessor evidence.
  ///
  /// A held cell takes no guard and stops nothing: the structure wins it in the plan, and naming
  /// its block would change the solved payload once it stands. Old water in a spill is the one
  /// exception, since no structure builds a source. A cell being given back takes a guard for
  /// whatever stands there, even its target, so that the plan replaces the structure's block and
  /// the structure's restoration does not take the cell.
  private Optional<SourceGuard> requireGuard(
      HistoryRules rules, Cell cell, BlockState original, BlockState captured, BlockState target) {
    var claim = rules.claim(cell.x(), cell.y(), cell.z());
    if (held(rules, cell.x(), cell.y(), cell.z())) {
      return holdsOldSource(rules, cell)
          ? Optional.of(new SourceGuard(cell, WaterBodies.SOURCE))
          : Optional.empty();
    }
    if (claim.isPresent() && !flows(captured)) {
      return Optional.of(new SourceGuard(cell, captured, true));
    }
    boolean unchanged = isOriginal(rules, original, captured);
    boolean atTarget = captured.equals(target) || unchanged && original.equals(target);
    if (atTarget && defaults.isExact(target)) {
      return Optional.empty();
    }
    if (rules.guardsPredecessor(captured) && !unchanged) {
      return Optional.of(new SourceGuard(cell, captured));
    }
    throw cannotReplace(rules, cell, captured, target);
  }

  private static boolean isTreeOf(BlockState recorded, BlockState captured) {
    return recorded.block().equals(captured.block()) && Forest.vanillaTreeBlock(captured.block());
  }

  /// Only the Saved solution identifies earlier planting. A stop on a block that it could have
  /// identified says how to get it back. Elsewhere the saved ground has already answered, and
  /// following that advice would gain nothing.
  private static Refusal explainLostEvidence(Refusal refused) {
    return refused.withReason(
        RESTORE_PAIR
            + " The Saved solution cannot be read, so Earthworks cannot tell whether it planted this"
            + " block. "
            + refused.getMessage());
  }

  private static Refusal cannotReplace(
      HistoryRules rules, Cell cell, BlockState captured, BlockState target) {
    return new Refusal(
            "The planned change cannot replace "
                + describe(captured)
                + " with "
                + describe(target)
                + ".",
            cell(cell.x(), cell.y(), cell.z()))
        .at(rules.solvedSubject());
  }

  /// An unwritten cell that already equals its original needs no write permission or history. A
  /// claim decides instead at a claimed cell: a held one keeps its entry, and one being given back
  /// needs no restoration here when the structure's restores the same original. For a pending
  /// restoration, retain the exact predecessor that this solve witnessed there.
  ///
  /// A part of a plant that could not stand beside a held cell is not put back. Its cell is emptied
  /// and stays tracked, so the plant returns whole once the structure goes ([HeldPlants]). Grass
  /// that would turn to dirt again stays dirt and tracked in the same way, until its cell is open.
  private List<Restoration> planRestorations(HistoryRules rules) {
    var restorations = new ArrayList<Restoration>();
    var plants = new HeldPlants(rules, cell -> originalState(rules, cell));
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
        var cell = Cell.fromWorldCoordinates(x, y, z);
        if (isLeftAlone(currentWrites, cell)) {
          continue;
        }
        var original = column.original(y);
        if (held(rules, x, y, z)) {
          leaveHeld(rules, cell, original, previous).ifPresent(restorations::add);
          continue;
        }
        var captured = asRecorded(rules, cell, original, state(x, y, z), previous.getValue());
        // A structure that gives the cell back restores the block it claims, in the plan that
        // replaces its own block. Where that is not this element's original, only a restoration
        // here puts the original back, even over a cell that shows it now.
        var claim = rules.claim(x, y, z);
        if (isReleased(rules, claim, original, captured)) {
          if (awaitsGiveBack(rules, claim, original, captured)) {
            waiting.put(cell, new Waiting(column, new Write(original, original)));
          }
          writes.remove();
          continue;
        }
        restore(rules, plants, cell, original, captured, previous, restorations);
      }
      if (column.writes().isEmpty()) {
        columns.remove();
      }
    }
    return List.copyOf(restorations);
  }

  /// Keep the original in history even when the restoration must put dirt under a structure. A cell
  /// that waits without a write can be outside the Areas, but must still be accounted for.
  private void restore(
      HistoryRules rules,
      HeldPlants plants,
      Cell cell,
      BlockState original,
      BlockState captured,
      Map.Entry<Integer, Write> previous,
      List<Restoration> restorations) {
    int x = cell.x();
    int y = cell.y();
    int z = cell.z();
    var claim = rules.claim(x, y, z);
    boolean waits = waitsAsDirt(rules, cell, original);
    if (waits && captured.equals(GroundCover.DIRT)) {
      verifyPredecessor(rules, x, y, z, original, captured, previous.getValue());
      return;
    }
    var target = waits ? GroundCover.DIRT : original;
    boolean isWritten = true;
    if (plants.cutsOff(cell, original)) {
      target = CLEAR;
      isWritten = !isLeftEmpty(claim, captured);
      heldBack.add(cell);
    }
    // A cell that only waits needs no permission, and may be outside the Areas by now. An
    // owed one that is empty is such a cell: its dependent asks before it writes there.
    if (isWritten && !isMarkedOwedAndEmpty(previous.getValue(), captured)) {
      rules.verifyPermission(x, y, z);
    }
    verifyPredecessor(rules, x, y, z, original, captured, previous.getValue());
    // A restoration guards on the block that stands here, which water that flows cannot be.
    if (flows(captured) && !rules.guardsPredecessor(captured)) {
      throw cannotReplace(rules, cell, captured, original);
    }
    previous.setValue(new Write(waits ? original : target, captured));
    if (isWritten) {
      restorations.add(new Restoration(cell, captured, target));
    }
  }

  /// A structure holds this cell, so putting the original back would take its block. The entry
  /// stays, which keeps the saved original until the structure gives the cell back or the block is
  /// gone without a claim. A cell kept open is left to the structure's plan to empty. Old water in
  /// a spill still goes, where air is what goes back.
  private Optional<Restoration> leaveHeld(
      HistoryRules rules, Cell cell, BlockState original, Map.Entry<Integer, Write> previous) {
    var claim = rules.claim(cell.x(), cell.y(), cell.z());
    if (claim.filter(ClaimColumn.Span::keptOpen).isPresent()) {
      giveUp(previous, capturedOrAir(cell));
      return Optional.empty();
    }
    return clearOldSource(rules, cell, original, previous);
  }

  /// Records that this element has left a cell to the structure that keeps it open: the plan of the
  /// structure empties it, and nothing goes back while the claim stands. The record then reads as a
  /// write of air that saw what this element had written, so that either is expected there once the
  /// claim is gone, and the saved original goes back. An accepted write that was never built left
  /// what it witnessed standing, and that is then the block to expect.
  private static void giveUp(Map.Entry<Integer, Write> record, BlockState captured) {
    var write = record.getValue();
    if (Ground.air(write.target().block())) {
      return;
    }
    var standing =
        captured.equals(write.witnessed()) ? captured : write.applied().orElse(write.target());
    record.setValue(new Write(CLEAR, standing));
  }

  /// Whether this solve writes the cell, or leaves the ground that fills its owed plant.
  private boolean isLeftAlone(@Nullable Set<Integer> currentWrites, Cell cell) {
    return filled.contains(cell) || currentWrites != null && currentWrites.contains(cell.y());
  }

  /// Whether a record that this solve does not write is done. A claim that holds or gives back the
  /// cell decides, by whether it names the same original. Nothing puts an owed block back in this
  /// plan, so such a claim releases no record, and the capture alone does.
  private static boolean isReleased(
      HistoryRules rules,
      Optional<ClaimColumn.Span> claim,
      BlockState original,
      BlockState captured) {
    return claim.isPresent() && claim.get().holding() != Formation.Holding.OWED
        ? claim.get().original().equals(original)
        : isOriginal(rules, original, captured);
  }

  /// Whether a record that a give-back releases must be remembered for now. The structure's plan
  /// has yet to put the block back, and the structure may come to owe it instead, when this element
  /// is again the one that has to restore it. Such a record waits out of the history, as if it were
  /// gone, until the capture shows the block. It is remembered with the original as what was
  /// written and seen, so that [AcceptedFootprint] also drops it once no structure claims the cell:
  /// the game may have given the block another distance by then, or somebody another block. A block
  /// that is never owed needs no memory.
  private static boolean awaitsGiveBack(
      HistoryRules rules,
      Optional<ClaimColumn.Span> claim,
      BlockState original,
      BlockState captured) {
    return claim.isPresent()
        && claim.get().holding() == Formation.Holding.GIVING_BACK
        && GroundHistory.mayBeOwed(original)
        && !isOriginal(rules, original, captured);
  }

  /// Whether air stays in the cell by itself: no structure is about to write its own original
  /// there.
  private static boolean isLeftEmpty(Optional<ClaimColumn.Span> claim, BlockState captured) {
    return Ground.air(captured.block())
        && claim.map(span -> Ground.air(span.leaves().block())).orElse(true);
  }

  /// Checks each write once and saves the current exact state when it first enters the footprint.
  private BlockState touch(HistoryRules rules, int x, int y, int z, BlockState target) {
    long columnKey = key(x, z);
    var column = acceptedOriginals.columns.get(columnKey);
    if (column == null) {
      column = captureColumn(rules, x, z);
      acceptedOriginals.columns.put(columnKey, column);
    }
    var currentWrites = currentWriteYByColumn.computeIfAbsent(columnKey, _ -> new HashSet<>());
    var previous = column.writes().get(y);
    if (!currentWrites.add(y)) {
      var again = Objects.requireNonNull(previous);
      column.writes().put(y, new Write(target, again.witnessed()));
      return again.witnessed();
    }

    rules.verifyPermission(x, y, z);
    var found = state(x, y, z);
    var cell = Cell.fromWorldCoordinates(x, y, z);
    if (previous == null) {
      rememberExposedBlock(rules, cell, found);
    }
    var original = originalState(rules, cell, () -> found);
    if (previous == null) {
      original = originalToSave(rules, cell, original, found);
    }
    var captured = asRecorded(rules, cell, original, found, previous);
    verifyPredecessor(rules, x, y, z, original, captured, previous);
    if (previous == null) {
      column = column.withOriginal(rules.minY(), y, original);
      acceptedOriginals.columns.put(columnKey, column);
    }
    var witnessed = captured;
    // A block in a held cell that history cannot account for is the structure's, and is no evidence
    // of what this element left there.
    if (held(rules, x, y, z) && !isAccounted(rules, cell, original, captured, previous)) {
      witnessed = lastStood(rules, cell, original, previous);
    }
    column.writes().put(y, new Write(target, witnessed));
    return witnessed;
  }

  /// A slope can take a block beyond a pad's new edge. At a new write, retain the candidate until
  /// the last target is known, since a placement can replace an earlier cut.
  private void rememberExposedBlock(HistoryRules rules, Cell cell, BlockState found) {
    var surveyed = acceptedOriginals.survey.get(key(cell.x(), cell.z()));
    String id = found.block();
    if (isEarthwork
        && surveyed != null
        && cell.y() > surveyed.intact()
        && !built.containsKey(cell)
        && rules.claim(cell.x(), cell.y(), cell.z()).isEmpty()
        && (Forest.log(id) || Forest.leaf(id) || rules.isNatural(id))) {
      exposedBlocks.add(cell);
    }
  }

  /// What stood in a held cell before the structure's block. The claim's original is what the
  /// structure found, which is the answer when history accounts for it, such as an earlier fill of
  /// this element. Otherwise the saved original means that the structure's block, still standing
  /// after its claim is gone, is reported as a change and not restored over.
  private BlockState lastStood(
      HistoryRules rules, Cell cell, BlockState original, @Nullable Write previous) {
    var found = rules.claim(cell.x(), cell.y(), cell.z()).orElseThrow().original();
    return isAccounted(rules, cell, original, found, previous) ? found : original;
  }

  private static boolean held(HistoryRules rules, int x, int y, int z) {
    var claim = rules.claim(x, y, z);
    return claim.isPresent() && claim.get().holding() == Formation.Holding.HELD;
  }

  /// Initializes the complete column runs required by the store format.
  private IntactGround.Column captureColumn(HistoryRules rules, int x, int z) {
    var runs = new ArrayList<IntactGround.Run>();
    BlockState previous = null;
    for (long y = rules.minY(); y <= rules.maxY(); y++) {
      var captured = originalState(rules, new Cell(x, z, (int) y));
      if (previous != null && !previous.equals(captured)) {
        runs.add(new IntactGround.Run((int) (y - 1), previous));
      }
      previous = captured;
    }
    runs.add(new IntactGround.Run(rules.maxY(), Objects.requireNonNull(previous)));
    return new IntactGround.Column(runs, new TreeMap<>());
  }

  /// The original to save for a cell that enters the history. Air replaces half of a plant that
  /// only a claim names, as an earthwork's can, where its other half is not known: the plant could
  /// not be put back whole, and half of one standing alone stops every plan. A half that stands in
  /// its cell is saved as it is, or its own block would read as changed.
  private BlockState originalToSave(
      HistoryRules rules, Cell cell, BlockState original, BlockState found) {
    if (!GroundCover.halfOfPlant(original) || found.block().equals(original.block())) {
      return original;
    }
    var other = GroundHistory.otherHalf(cell, original).orElseThrow();
    if (other.y() < rules.minY() || other.y() > rules.maxY()) {
      return original;
    }
    // A state may come without its half, so only another block or the same half again shows that
    // the plant is not whole.
    var there = originalState(rules, other);
    var half = Objects.requireNonNull(original.properties().get("half"));
    boolean isWhole =
        there.block().equals(original.block()) && !half.equals(there.properties().get("half"));
    return isWhole ? original : CLEAR;
  }

  /// Locates missing state evidence at the cell that could not be read. A spill cell that the game
  /// refills reads as air, and so does a cell that water runs into from a spill.
  private BlockState state(int x, int y, int z) {
    var cell = Cell.fromWorldCoordinates(x, y, z);
    if (refilled.contains(cell) || running.contains(cell)) {
      return CLEAR;
    }
    var stands = built.get(cell);
    if (stands != null) {
      return stands;
    }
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
      HistoryRules rules,
      int x,
      int y,
      int z,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    verifyRestorable(x, y, z, original);
    var cell = Cell.fromWorldCoordinates(x, y, z);
    if (rules.claim(x, y, z).isPresent()
        || isAccounted(rules, cell, original, captured, previous)) {
      return;
    }

    var changed =
        new Refusal(
                "This block changed since the Saved solution was accepted."
                    + " Details: changed since accepted "
                    + rules.acceptedWork()
                    + ": captured "
                    + describe(captured)
                    + "; expected "
                    + describeAlternatives(original, previous)
                    + ".",
                cell(x, y, z))
            .at(rules.solvedSubject());
    // The payload answers only for planting over another block that has no saved prediction. It
    // recomputes a leaf's distance and fills in a state saved without properties, and changes no
    // other recorded state.
    boolean undecided =
        lostEvidence
            && previous != null
            && previous.applied().isEmpty()
            && isTreeOf(previous.target(), captured)
            && !previous.target().equals(original)
            && (previous.target().properties().isEmpty() || Forest.leaf(captured.block()));
    throw undecided ? explainLostEvidence(changed) : changed;
  }

  /// Whether the captured state is one that history records, ground over an owed plant, or cover
  /// that [#isNewCover] accepts.
  private boolean isAccounted(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    return isRecorded(rules, cell, original, captured, previous)
        || filled.contains(cell)
        || isNewCover(rules, cell, original, captured, previous)
        || keepsRecordWhileEmpty(rules, cell, original, captured, previous);
  }

  /// Whether a cell that first held a plant, or part of a tree, is empty and keeps its record: what
  /// stood there first may not be back, and comes back when the design lets go. Nothing shows that
  /// a plan ran, so a plant also comes back where a player picked it. A plant too many can be
  /// picked again, while one that is forgotten is lost. This is about any record, an earthwork's
  /// included, and does not ask for the mark of [#owe].
  private static boolean keepsRecordWhileEmpty(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    if (previous == null
        || !Ground.air(captured.block())
        || rules.claim(cell.x(), cell.y(), cell.z()).isPresent()) {
      return false;
    }
    if (isMeltedOff(original, captured, previous)) {
      return true;
    }
    // Given back, or never seen changed.
    boolean mayBeEmpty =
        previous.target().equals(original) || previous.witnessed().equals(original);
    return mayBeEmpty && GroundCover.stands(original.block());
  }

  /// Whether snow that history saw on a plant or part of a tree has melted.
  private static boolean isMeltedOff(BlockState original, BlockState captured, Write previous) {
    return Ground.air(captured.block())
        && GroundCover.snow(previous.witnessed().block())
        && Forest.organism(original.block());
  }

  /// Whether the captured state is the original, or what an accepted write of this element or the
  /// game after it left there, such as the dirt that covered grass turns to.
  private boolean isRecorded(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    return isOriginal(rules, original, captured)
        || matchesAcceptedWrite(cell, captured, original, previous)
        || matchesSettledWrite(rules, captured, previous)
        || isTurnedToDirt(rules, cell, original, captured, previous);
  }

  /// Whether a plant or snow has come to stand in an empty cell. An untracked cell that history saw
  /// empty takes it on any block. A tracked one takes it only where the first ground was air or a
  /// plant, since a cell that was dug out of soil or rock keeps refusing what appears in it. There
  /// it takes cover on this element's own ground, in a cell that it leaves empty or is giving back.
  /// Where the first ground was a plant or part of a tree, it also takes snow on the first ground,
  /// which can fall there before that is put back.
  private boolean isNewCover(
      HistoryRules rules,
      Cell cell,
      BlockState original,
      BlockState captured,
      @Nullable Write previous) {
    if (previous == null) {
      return recordedBare(cell) && GroundCover.stands(captured.block());
    }
    boolean wasOpen = Ground.air(original.block()) || Forest.organism(original.block());
    if (!wasOpen || !GroundCover.stands(captured.block())) {
      return false;
    }
    int y = below(cell);
    if (y < rules.minY()) {
      return false;
    }

    // A cell that holds its original needs no leave, and asking would make the block under it an
    // input of the solve.
    var under = new Cell(cell.x(), cell.z(), y);
    boolean isUnclaimed = rules.claim(cell.x(), cell.y(), cell.z()).isEmpty();
    boolean mayBeNew = isUnclaimed && !captured.equals(original);
    boolean isLeftEmpty =
        Ground.air(previous.target().block()) || mayBeNew && previous.target().equals(original);
    if (isLeftEmpty && holdsOwnBlock(rules, under)) {
      return true;
    }
    return mayBeNew && isSnowWherePlantWas(rules, original, captured, under);
  }

  /// Whether snow stands on the first ground in a cell that first held a plant or part of a tree.
  private boolean isSnowWherePlantWas(
      HistoryRules rules, BlockState original, BlockState captured, Cell under) {
    return GroundCover.snow(captured.block())
        && Forest.organism(original.block())
        && rules.claim(under.x(), under.y(), under.z()).isEmpty()
        && isFirstGround(under);
  }

  private static boolean isOriginal(HistoryRules rules, BlockState original, BlockState captured) {
    return captured.equals(original) || rules.isSettledForm(original, captured);
  }

  /// The witness counts too, since a neighbor can change the old block before the accepted write is
  /// applied.
  private static boolean matchesSettledWrite(
      HistoryRules rules, BlockState captured, @Nullable Write previous) {
    return previous != null
        && (rules.isSettledForm(previous.target(), captured)
            || rules.isSettledForm(previous.witnessed(), captured));
  }

  /// Neither the captured cell nor its original may need data a block state cannot restore. The
  /// data in a building cell is the building's, which keeps it.
  private void verifyRestorable(int x, int y, int z, BlockState original) {
    var cell = Cell.fromWorldCoordinates(x, y, z);
    if (!built.containsKey(cell) && job.hasBlockEntity(x, y, z)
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
      Cell cell, BlockState captured, BlockState original, @Nullable Write previous) {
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

  private static String describeAlternatives(BlockState original, @Nullable Write previous) {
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

  static String describe(BlockState state) {
    return state.block() + (state.properties().isEmpty() ? "" : " " + state.properties());
  }
}
