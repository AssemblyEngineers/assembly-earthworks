package earthworks.authoring;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.SolvedWriter.Cell;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The original ground under a dependent's structure, kept in the dependent's own store, so that a
/// moved or redrawn structure gives back what it covered and replaces only natural ground and its
/// own earlier blocks. It tracks ground with the code and store format that earthworks use.
///
/// A cell that the accepted solution only put back is judged by what [#open] finds there. Showing
/// its original, or other air or natural ground, it leaves the history and is like any cell that
/// the structure never wrote. Showing what the accepted solve saw, it is given back again. Showing
/// any other block, its record waits in the store, and the solve treats the cell as one that the
/// structure never wrote: a write there takes the captured block as the original and replaces the
/// record.
///
/// A cell whose original would not stand is left empty, as [#finish()] describes. It stays tracked
/// until a capture shows the original there or a later solve can put it back. While it waits for
/// that, a block that comes into it is left alone.
///
/// A solver opens one per solve, tells it every cell it will write, and calls [#finish()] once. It
/// then writes the returned restorations and source guards into its own payload, and returns
/// [#encode(ByteBuffer)] of that payload as a store file of the same solution. The payload and the
/// store are accepted together: the store binds to the payload by digest, and a solve that finds
/// one without the other stops.
///
/// A cell may be written when it lies inside the site bounds and outside every protection, and its
/// captured block passes the block rule for the write ([#cutAllows(String)] for air,
/// [#fillAllows(String)] for anything else) or is an earlier write of this structure, verified
/// against the accepted history. A cell that already holds exactly its target is also accepted,
/// since the plan changes nothing there. Every other write raises a [Refusal] whose box is the cell
/// and whose subject is the dependent's solved member. A block that can hold data is refused even
/// where a block rule would admit it.
///
/// This checks which cells may change. It does not check that the remaining blocks stay supported.
public final class GroundHistory {
  /// A cell that the structure no longer writes, with the captured block its plan removes and the
  /// original it puts back. An original of air is a removal.
  ///
  /// @param cell the vacated cell
  /// @param predecessor the state that the solve captured there, which guards the write
  /// @param original the state the cell held before the structure first wrote it, or air where that
  ///   could not stand
  public record Restoration(Position cell, BlockState predecessor, BlockState original) {}

  /// The one block that a write may replace: the state the solve captured at its cell. A lowerer
  /// guards the write with this block's ID and so needs no list of natural blocks of its own.
  ///
  /// @param cell the written cell
  /// @param predecessor the captured state that the write replaces
  public record SourceGuard(Position cell, BlockState predecessor) {}

  /// What a finished history asks of the lowerer, each list ordered by X, then Z, then Y.
  ///
  /// @param restorations the vacated cells to put back
  /// @param sourceGuards one guard for each cell passed to [GroundHistory#write]
  public record Changes(List<Restoration> restorations, List<SourceGuard> sourceGuards) {
    /// Copies both lists.
    public Changes {
      restorations = List.copyOf(restorations);
      sourceGuards = List.copyOf(sourceGuards);
    }
  }

  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());

  // The plants that hold on to the faces of blocks, each face a property that is true where they
  // do.
  private static final String VINE = "minecraft:vine";
  private static final Set<String> CLINGING = Set.of(VINE, "minecraft:glow_lichen");
  // In the order of ForestCell#step.
  private static final List<String> FACES = List.of("west", "east", "north", "south", "down", "up");

  /// Properties that the plan or the game sets on a standing block: how it joins its neighbors, the
  /// snow on it, its distance from a log, its redstone power, and whether a door or gate is open.
  /// They are no evidence that something else replaced the block. A stair's `shape` also belongs
  /// here, but a rail's does not, since it is the way the builder laid the rail.
  private static final Set<String> SETTLED_PROPERTIES =
      Set.of(
          "north",
          "east",
          "south",
          "west",
          "up",
          "down",
          "in_wall",
          "snowy",
          "distance",
          "power",
          "powered",
          "lit",
          "open");

  private final Problem problem;
  private final StoreName store;
  private final SolveHistory history;
  private final Rules rules;
  // History records nothing until the finish, so every check reads the accepted record.
  private final NavigableMap<Cell, BlockState> writes = new TreeMap<>(SolvedWriter.CELL_ORDER);
  // Cells that the plan empties without this history.
  private final Set<Cell> removals = new HashSet<>();
  private boolean closed;
  private boolean finished;

  private GroundHistory(Problem problem, StoreName store, SolveHistory history, Rules rules) {
    this.problem = problem;
    this.store = store;
    this.history = history;
    this.rules = rules;
  }

  /// Loads the accepted history, or starts an empty one when neither the solved member nor the
  /// store file exists yet. Loading judges the cells that the accepted solution only put back, so
  /// it reads captured blocks and every later call agrees on which cells are tracked.
  ///
  /// The height range of the site bounds is part of the store. A store saved under another range
  /// cannot be loaded.
  ///
  /// A payload that was written whole still matches its store, whether or not you can read it, so a
  /// complete payload of a type or version that you do not know comes here too. Only for one that
  /// is incomplete or has a wrong checksum, call [#openWithoutDigestCheck] instead.
  ///
  /// @param problem the dependent's solve
  /// @param solved the dependent's solved data-file member, whose payload the store binds to
  /// @param store the dependent's own store file
  /// @param replaceable block IDs this structure may replace beyond natural ground, which is the
  ///   built-in rock and soil and the site's `extra_natural` blocks
  /// @return the history of this solve
  /// @throws Refusal if only one of the pair exists, the two do not match, the store is damaged or
  ///   from a later version of Earthworks, or the capture misses a cell being given back, which
  ///   would stop [#finish()] too
  public static GroundHistory open(
      Problem problem, Name solved, StoreName store, Collection<String> replaceable) {
    return load(problem, solved, store, replaceable, SolveHistory.SavedSolution.DEPENDENT);
  }

  /// Loads the accepted history as [#open] does, without comparing the digest that binds the store
  /// to the solved payload. It lets a solve replace a payload that is damaged.
  ///
  /// Call it only when the payload at `solved` is incomplete or has a wrong checksum, so that its
  /// digest means nothing. Your lowerer refuses such a payload as `stale_solution`, since the
  /// Engine runs no solver while a lowerer refuses in other words. Earthworks cannot read your
  /// payload and takes your answer on trust.
  ///
  /// Do not call it for a complete payload, including one whose type or version you do not know, as
  /// after a downgrade. Its store holds its digest, and a digest that does not match means that one
  /// of the two files was restored without the other, where [#open] stops. Do not call it to get
  /// past another stop of [#open] either, which this gives too.
  ///
  /// The store is the only record left of what the structure replaced. A block that does not fit
  /// its cell there stops the solve, but nothing shows that the store came from the same solve as
  /// the payload: a cell that an older store does not list is taken as never written. Whatever you
  /// would have read from the payload counts as absent, so do not remove a block that only the
  /// payload could show to be yours.
  ///
  /// @param problem the dependent's solve
  /// @param solved the dependent's solved data-file member, whose payload is damaged
  /// @param store the dependent's own store file
  /// @param replaceable block IDs this structure may replace beyond natural ground
  /// @return the history of this solve
  /// @throws Refusal if only one of the pair exists, the store is damaged or from a later version
  ///   of Earthworks, or the capture misses a cell being given back
  public static GroundHistory openWithoutDigestCheck(
      Problem problem, Name solved, StoreName store, Collection<String> replaceable) {
    return load(problem, solved, store, replaceable, SolveHistory.SavedSolution.DAMAGED_DEPENDENT);
  }

  private static GroundHistory load(
      Problem problem,
      Name solved,
      StoreName store,
      Collection<String> replaceable,
      SolveHistory.SavedSolution kind) {
    var subject = new StopSubject(problem.element().name(), solved);
    try {
      var job = new CapturedStore(problem, store);
      var history = SolveHistory.open(problem, job, solved, kind, List.of());
      var natural = Ground.naturalGround(SiteDefaults.extraNatural(problem));
      natural.addAll(replaceable);
      var rules = new Rules(problem, natural, subject);
      history.judgePendingRestorations(rules);
      return new GroundHistory(problem, store, history, rules);
    } catch (Refusal refused) {
      throw refused.at(subject);
    }
  }

  /// The block at a cell before this structure ever wrote there: the saved original at a tracked
  /// cell and the current capture elsewhere. A read of the capture counts as an input of the solve,
  /// so the solution goes stale when that block changes. A plant or snow that has since come to
  /// stand on a block of this structure reads as air.
  ///
  /// @param cell the cell to read
  /// @return the block ID
  /// @throws Refusal if the capture does not cover an untracked cell
  public String originalBlock(Position cell) {
    var at = cellAt(cell);
    return located(() -> history.originalState(rules, at).block());
  }

  /// Whether the block rule lets a write of air remove this block: it is air or natural ground.
  ///
  /// @param block a block ID
  /// @return whether the block can be cut
  public boolean cutAllows(String block) {
    return SolveHistory.cutAllows(rules, block);
  }

  /// Whether the block rule lets a write other than air replace this block: it can be cut, or it is
  /// vanilla vegetation.
  ///
  /// @param block a block ID
  /// @return whether the block can be filled over
  public boolean fillAllows(String block) {
    return SolveHistory.fillAllows(rules, block);
  }

  /// Checks that a cell lies inside the site bounds and outside every protection.
  ///
  /// @param cell the cell to write or restore
  /// @throws Refusal if it does not
  public void verifyPermission(Position cell) {
    rules.verifyPermission(cell);
  }

  /// Checks that the captured block at a cell can be restored from a block state, and that it is
  /// the original or what the accepted solve left there. A cell without history passes unless it
  /// holds data.
  ///
  /// @param cell the cell to check
  /// @throws Refusal if the block holds data or changed since the saved solution was accepted
  /// @throws IllegalStateException after [#finish()]
  public void verifyPredecessor(Position cell) {
    requireOpen();
    var at = cellAt(cell);
    located(() -> history.checkPredecessor(rules, at));
  }

  /// Runs every test that [#write] runs for this target, without recording a write.
  ///
  /// @param cell the cell to write
  /// @param target the block state to write there
  /// @return the guard that the write would carry
  /// @throws Refusal if the cell may not be written
  /// @throws IllegalStateException after [#finish()]
  public SourceGuard requireGuard(Position cell, BlockState target) {
    requireOpen();
    rules.verifyPermission(cell);
    rules.verifyTarget(cell, target);
    var at = cellAt(cell);
    return located(() ->
        new SourceGuard(
            cell, history.checkWrite(rules, at, history.completeTargetFor(target, at))));
  }

  /// Claims a cell for this solve. A later write at the same cell replaces the target.
  ///
  /// The store records the target with every property it leaves out set to the registry's default.
  /// Keep the authored state in the payload. Connections to neighbors need no value: a later solve
  /// accepts whatever the plan or the game gave them. A target that can hold data is refused,
  /// because no later solve could replace it.
  ///
  /// @param cell the cell to write
  /// @param target the block state to write there
  /// @throws Refusal if the cell may not be written, leaving the history as it was
  /// @throws IllegalStateException after [#finish()]
  public void write(Position cell, BlockState target) {
    requireGuard(cell, target);
    var at = cellAt(cell);
    writes.put(at, located(() -> history.completeTargetFor(target, at)));
  }

  /// Tells the history that your plan removes the block at a cell without it, as it does for a
  /// clear of [VegetationClearing]. A log there holds up no leaf that this solve puts back. This
  /// records no write and restores nothing, and a write or a restoration at the cell counts over
  /// it.
  ///
  /// @param cell a cell that the plan empties
  /// @throws IllegalStateException after [#finish()]
  public void noteRemoval(Position cell) {
    requireOpen();
    removals.add(cellAt(cell));
  }

  /// Records the writes and plans a restoration for every tracked cell that none of them claimed. A
  /// cell that already shows its original is released instead.
  ///
  /// A leaf that would decay is not put back yet, since the Engine refuses a plan that writes one.
  /// That is a leaf that is not persistent, with no log, wood or stem within six steps through
  /// leaves in what the plan leaves standing, as where its tree was felled while the structure
  /// covered it. Snow or a plant on such a cell waits with it, as does a vine or lichen that holds
  /// on to nothing else. Each cell is left empty and keeps its saved original, and the first solve
  /// that finds something to hold the block puts it back.
  ///
  /// Such a block goes back all the same where air in its place would strand something that stands
  /// now: a leaf that a log there holds, a vine or lichen on the block, or a plant or snow on it or
  /// hanging from it. The Engine refuses a plan that strands one. It refuses the leaf that decays
  /// too, unless another element gives a log back in the same plan, which this history cannot see.
  ///
  /// A plant, snow or vine that was left empty comes back only onto the blocks it stood on. Where
  /// another block has taken the cell of the leaf under it, it stays owed until the leaf is back.
  ///
  /// The same holds where the ground under it is gone again after it was given back, as where an
  /// earthwork cut both away in the same plan. Its cell is then left empty until that ground is
  /// there, and air never counts as leave to put the ground back.
  ///
  /// One half of a two-block plant cannot stand while the structure still covers the other. Its
  /// cell becomes air and stays tracked, and both halves come back once neither is covered. A
  /// plant's cell is owed: natural ground that later fills it is left alone, and a write there
  /// still has the plant as its original. Any other block there stops the solve.
  ///
  /// @return the restorations and source guards for the solved payload
  /// @throws Refusal if a vacated cell may not be restored, or changed since the saved solution was
  ///   accepted, if a write places one half of a two-block block, or if one would leave half of a
  ///   standing one. Also if a leaf would replace a block of this structure, no captured log holds
  ///   it up and the capture misses a cell where one could be, with that cell as the box
  /// @throws IllegalStateException if called twice
  public Changes finish() {
    requireOpen();
    closed = true;
    var changes = located(this::recordWrites);
    finished = true;
    return changes;
  }

  /// Declares this structure's cells in a formation that the earthwork under it fits, so that the
  /// earthwork can be solved again once they are built. Each cell written in this solve is held,
  /// and each vacated cell that the history still tracks is given back. Either carries the block
  /// saved from before the structure first wrote there.
  ///
  /// A vacated cell is not claimed once it has left the history or shows its original, while its
  /// record waits, or once natural ground fills an owed plant there. A cell that [#finish()] left
  /// empty is claimed as owed ([Formation.Holding#OWED]): the earthwork plans it as air, and saves
  /// air as its own original if it starts to track the cell. Half of a two-block plant is the
  /// exception, which the earthwork surveys and saves as the plant.
  ///
  /// A written cell whose block is air is claimed as cleared ([Formation.Builder#clear]), so the
  /// earthwork keeps no ground as surveyed on its account.
  ///
  /// The structure's blocks win held cells only as `STRUCTURE` or `ENVELOPE` parts that are not air
  /// ([Formation.Holding#HELD]). A cell that the structure keeps clear needs
  /// [Formation.Builder#keepOpen], an opening or clearance in the formation, since a claim alone
  /// does not keep earth out of it. This method keeps no cell open, so call `keepOpen` for those.
  ///
  /// @param formation the formation that the structure publishes
  /// @throws IllegalArgumentException if the formation already claims a cell with another original
  /// @throws IllegalStateException unless [#finish()] returned
  public void addClaimsTo(Formation.Builder formation) {
    if (!finished) {
      throw new IllegalStateException("Finish the ground history before claiming its cells.");
    }
    for (var cell : history.trackedCells()) {
      var original = history.originalState(rules, cell);
      var write = writes.get(cell);
      if (write != null && Ground.air(write.block())) {
        formation.clear(cell.x(), cell.z(), cell.y(), cell.y(), original);
      } else if (write != null) {
        formation.hold(cell.x(), cell.z(), cell.y(), cell.y(), original);
      } else if (history.isFilled(cell)) {
        continue;
      } else if (history.isOwed(cell)) {
        formation.owe(cell.x(), cell.z(), cell.y(), cell.y(), original);
      } else {
        formation.giveBack(cell.x(), cell.z(), cell.y(), cell.y(), original);
      }
    }
  }

  /// Encodes the proposed history, bound to the solved payload. The accepted store is unchanged
  /// until the solution is accepted.
  ///
  /// @param solved the payload that the same solution proposes, read from its position without
  ///   moving it
  /// @return the store file to return with the solution
  /// @throws IllegalStateException unless [#finish()] returned
  public StoreFile encode(ByteBuffer solved) {
    if (!finished) {
      throw new IllegalStateException("Finish the ground history before encoding it.");
    }
    try {
      return new StoreFile(store, history.encodeProposal(solved));
    } catch (IOException impossible) {
      throw new UncheckedIOException(
          "Unable to encode the ground history of " + rules.subject.element().text(), impossible);
    }
  }

  /// Every write claims its cell before the unclaimed ones are retired.
  private Changes recordWrites() {
    var guards = new ArrayList<SourceGuard>(writes.size());
    for (var write : writes.entrySet()) {
      var at = write.getKey();
      var captured = history.record(rules, at, write.getValue());
      guards.add(new SourceGuard(position(at), captured));
    }
    var retired = history.finishFootprint(rules);
    var planned = new HashMap<Cell, BlockState>(writes);
    for (var cell : retired) {
      planned.put(cell.cell(), cell.original());
    }
    for (var guard : guards) {
      verifyWholeBlocks(guard, planned);
    }
    return new Changes(restorations(retired, planned), guards);
  }

  /// A plan refuses a write of one half without the other, and a write that takes one half and
  /// leaves the other standing.
  private void verifyWholeBlocks(SourceGuard guard, Map<Cell, BlockState> planned) {
    var at = cellAt(guard.cell());
    // recordWrites planned a state for every guard, which it made from a write.
    var target = Objects.requireNonNull(planned.get(at));
    if (isLoneHalf(at, target, planned)) {
      throw new Refusal(
              "The structure would place half of "
                  + target.block()
                  + " here. Place both of its blocks.",
              new Box(guard.cell(), guard.cell()))
          .at(rules.subject);
    }
    var covered = guard.predecessor();
    var other = otherHalf(at, covered);
    if (other.isEmpty() || planned.containsKey(other.get())) {
      return;
    }
    var stays = history.capturedState(other.get());
    if (completes(at, covered, stays) && !completes(at, target, stays)) {
      throw new Refusal(
              "The structure would leave half of "
                  + covered.block()
                  + ". Cover both of its blocks or neither.",
              new Box(guard.cell(), guard.cell()))
          .at(rules.subject);
    }
  }

  /// Turns the restoration of what would not stand, or of a lone half, into a removal. Either cell
  /// stays in the history, so that the saved block is still there to put back later.
  private List<Restoration> restorations(
      List<SolvedWriter.Restoration> retired, Map<Cell, BlockState> planned) {
    var unheld = unheld(retired, planned);
    var restorations = new ArrayList<Restoration>();
    for (var cell : retired) {
      var original = cell.original();
      boolean isUnheld = unheld.contains(cell.cell());
      if (isUnheld || isLoneHalf(cell.cell(), original, planned)) {
        // A plant's lone half is owed like a block that nothing would hold, so that ground put
        // there is no change to stop at. A door's stays a write of air.
        if (isUnheld || GroundCover.halfOfPlant(original)) {
          history.owe(cell.cell());
        } else {
          history.record(rules, cell.cell(), AIR);
        }
        original = AIR;
        if (Ground.air(cell.predecessor().block())) {
          continue;
        }
      }
      restorations.add(new Restoration(position(cell.cell()), cell.predecessor(), original));
    }
    return restorations;
  }

  /// Whether a block that a structure gives back can come to be owed instead: a leaf that decays
  /// without a log, or what rests on another block.
  static boolean mayBeOwed(BlockState original) {
    return needsALog(original) || standsOnAnother(original.block());
  }

  private static boolean standsOnAnother(String block) {
    return CLINGING.contains(block) || GroundCover.stands(block);
  }

  /// Whether a state is a leaf that decays without a log.
  private static boolean needsALog(BlockState state) {
    return Forest.vanillaLeaf(state.block())
        && !"true".equals(state.properties().get("persistent"));
  }

  /// The given-back cells that stay empty for now, for which `planned` takes air: leaves that would
  /// decay, then what only those held, and owed plants, snow and vines that would come back to
  /// something else than they stood on. Each only where its air strands nothing that stands now. A
  /// cell that is empty already and may no longer be written stays so too, since a plan owes it
  /// nothing that has to stop the solve.
  private Set<Cell> unheld(List<SolvedWriter.Restoration> retired, Map<Cell, BlockState> planned) {
    var unheld = new HashSet<Cell>();
    // These first, so that no leaf counts on one of them to hold it.
    for (var cell : retired) {
      if (Ground.air(cell.predecessor().block()) && !rules.permits(position(cell.cell()))) {
        unheld.add(cell.cell());
        planned.put(cell.cell(), AIR);
      }
    }
    for (var cell : retired) {
      if (!unheld.contains(cell.cell())
          && wouldDecay(cell.cell(), cell.original(), planned)
          && !airWouldStrand(cell, planned)) {
        unheld.add(cell.cell());
        planned.put(cell.cell(), AIR);
      }
    }
    // A vine hangs from the vine above it, so one that goes can take more with it.
    for (boolean grew = true; grew; ) {
      grew = false;
      for (var cell : retired) {
        if (!unheld.contains(cell.cell())
            && hasNoHold(cell, unheld, planned)
            && !airWouldStrand(cell, planned)) {
          unheld.add(cell.cell());
          planned.put(cell.cell(), AIR);
          grew = true;
        }
      }
    }
    return unheld;
  }

  /// Whether a block to put back has nothing to hold it, for any of three reasons: what held it
  /// stays empty, it is owed and still waits for its ground, or that ground is gone.
  private boolean hasNoHold(
      SolvedWriter.Restoration cell, Set<Cell> unheld, Map<Cell, BlockState> planned) {
    // With nothing unheld, nothing lost its hold, and no cell has to be read to see it.
    return !unheld.isEmpty() && losesItsHold(cell.cell(), cell.original(), unheld, planned)
        || isOwedPastItsSupport(cell, planned)
        || hasLostItsGround(cell, planned);
  }

  /// Whether what held a block up is among the cells that stay empty: the cell below snow or a
  /// plant, or every face that a vine or lichen holds on to.
  private boolean losesItsHold(
      Cell at, BlockState original, Set<Cell> unheld, Map<Cell, BlockState> planned) {
    if (!CLINGING.contains(original.block())) {
      return GroundCover.stands(original.block())
          && unheld.contains(new Cell(at.x(), at.z(), at.y() - 1));
    }

    boolean isVine = VINE.equals(original.block());
    var from = new ForestCell(at.x(), at.y(), at.z());
    boolean lost = false;
    for (int direction = 0; direction < Forest.FACE_NEIGHBOURS; direction++) {
      boolean isFace = "true".equals(original.properties().get(FACES.get(direction)));
      // A vine also hangs from a vine above it, whatever its faces.
      if (!isFace && !(isVine && direction == Forest.UP)) {
        continue;
      }
      var next = from.step(direction);
      if (unheld.contains(new Cell(next.x(), next.z(), next.y()))) {
        lost = true;
        continue;
      }
      var there = standing(next, planned);
      if (there == null || (isFace ? !Ground.air(there) : VINE.equals(there))) {
        return false;
      }
    }
    return lost;
  }

  /// Whether a leaf to put back would decay in what the plan leaves standing.
  private boolean wouldDecay(Cell at, BlockState original, Map<Cell, BlockState> planned) {
    if (!needsALog(original)) {
      return false;
    }
    var support =
        Forest.support(new ForestCell(at.x(), at.y(), at.z()), next -> standing(next, planned));
    // The Engine counts an unknown cell as no log, so the plan that takes the structure's block
    // away cannot write the leaf, and a log there would hold it once captured. An empty cell
    // changes nothing by staying so, and stops nothing.
    if (support.missed().isPresent() && !Ground.air(history.capturedState(at).block())) {
      var missed = support.missed().get();
      throw new Refusal(
          "The leaves to put back at X "
              + at.x()
              + ", Y "
              + at.y()
              + ", Z "
              + at.z()
              + " may have no log to hold them up, and the ground capture is missing a block near"
              + " them. Details: leaf support past the capture.",
          Ground.cell(missed.x(), missed.y(), missed.z()));
    }
    return !support.isHeld();
  }

  /// Whether a plant, snow or vine that the accepted history owes would come back to something else
  /// than it stood on: nothing that could hold it will show the block that history saved there,
  /// such as where another structure has built over the leaf under the snow. It then stays owed. A
  /// solve that plans it back drops the mark, so once that solve is accepted this no longer holds
  /// it, whether or not its plan runs.
  private boolean isOwedPastItsSupport(
      SolvedWriter.Restoration cell, Map<Cell, BlockState> planned) {
    var original = cell.original();
    if (!history.wasOwed(cell.cell()) || !standsOnAnother(original.block())) {
      return false;
    }
    var at = new ForestCell(cell.cell().x(), cell.cell().y(), cell.cell().z());
    return holdDirections(original)
        .mapToObj(at::step)
        .noneMatch(next -> showsItsOriginal(next, planned));
  }

  /// Whether a plant, snow or vine would be put back on air, and history knows that nothing is to
  /// be expected under it. Either the accepted solution only put it back, so its ground came back
  /// in the same plan or has been taken since, as where an earthwork cut both away. Or this plan
  /// empties what held it, as where that ground was already gone when the structure wrote its cell
  /// again. It then stays owed. A plant over ground that no history of this structure tracks goes
  /// back as planned, since a fill in the same plan can put that ground there.
  private boolean hasLostItsGround(SolvedWriter.Restoration cell, Map<Cell, BlockState> planned) {
    var original = cell.original();
    if (!standsOnAnother(original.block())) {
      return false;
    }
    var at = new ForestCell(cell.cell().x(), cell.cell().y(), cell.cell().z());
    boolean isExpected =
        !history.wasPendingRestoration(rules, cell.cell())
            && holdDirections(original)
                .mapToObj(at::step)
                .noneMatch(next -> changes(next, planned));
    if (isExpected) {
      return false;
    }
    if (CLINGING.contains(original.block())) {
      return !isHeldOn(at, original, planned);
    }
    var under = standing(at.step(Forest.DOWN), planned);
    return under != null && Ground.air(under);
  }

  /// Whether this plan writes, puts back or removes a cell.
  private boolean changes(ForestCell at, Map<Cell, BlockState> planned) {
    var cell = new Cell(at.x(), at.z(), at.y());
    return planned.containsKey(cell) || removals.contains(cell);
  }

  /// The faces that can hold a block up: the one below snow or a plant, and for a vine or lichen
  /// each face that it holds on to, with the top one of a vine, which hangs from a vine above.
  private static IntStream holdDirections(BlockState state) {
    if (!CLINGING.contains(state.block())) {
      return IntStream.of(Forest.DOWN);
    }
    boolean isVine = VINE.equals(state.block());
    return IntStream.range(0, Forest.FACE_NEIGHBOURS)
        .filter(direction ->
            "true".equals(state.properties().get(FACES.get(direction)))
                || isVine && direction == Forest.UP);
  }

  /// Whether the cell will show the ground that history saved there, or is past the capture. A
  /// column saves a cell that the structure never wrote as it was once, and grass may have spread
  /// over its dirt since.
  private boolean showsItsOriginal(ForestCell at, Map<Cell, BlockState> planned) {
    var there = standing(at, planned);
    if (there == null) {
      return true;
    }
    var cell = new Cell(at.x(), at.z(), at.y());
    return !Ground.air(there)
        && GroundCover.sameGround(history.rememberedState(rules, cell).block(), there);
  }

  /// Whether air at a given-back cell would leave something that stands now with nothing to hold
  /// it: a leaf with no log, a vine or lichen with no face left, a plant or snow with nothing under
  /// it, or a plant that hangs from the cell. What the plan itself writes is judged as such.
  private boolean airWouldStrand(SolvedWriter.Restoration cell, Map<Cell, BlockState> planned) {
    if (Ground.air(cell.predecessor().block())) {
      return false;
    }

    var emptied = new HashMap<>(planned);
    emptied.put(cell.cell(), AIR);
    var at = new ForestCell(cell.cell().x(), cell.cell().y(), cell.cell().z());
    return Forest.supportsLeaves(cell.predecessor().block()) && strandsLeaves(at, planned, emptied)
        || strandsVines(at, planned, emptied)
        || isUntouched(at.step(Forest.UP), planned, GroundCover::stands)
        || isUntouched(at.step(Forest.DOWN), planned, GroundCover::hangs);
  }

  /// Whether a log at a cell holds a leaf now that air there would leave with none.
  private boolean strandsLeaves(
      ForestCell at, Map<Cell, BlockState> planned, Map<Cell, BlockState> emptied) {
    Function<ForestCell, @Nullable String> after = next -> standing(next, emptied);
    return Forest.leavesAround(at, after).stream()
        .filter(leaf -> !planned.containsKey(new Cell(leaf.x(), leaf.z(), leaf.y())))
        .anyMatch(leaf -> isHeldNow(leaf) && !Forest.support(leaf, after).isHeld());
  }

  /// Whether a vine or lichen beside the cell has a face on a block now, and none with air there.
  private boolean strandsVines(
      ForestCell at, Map<Cell, BlockState> planned, Map<Cell, BlockState> emptied) {
    return IntStream.range(0, Forest.FACE_NEIGHBOURS)
        .mapToObj(at::step)
        .filter(next -> isUntouched(next, planned, CLINGING::contains))
        .anyMatch(next -> {
          var state = problem.world().blockState(next.x(), next.y(), next.z());
          return isHeldOn(next, state, Map.of()) && !isHeldOn(next, state, emptied);
        });
  }

  /// Whether one of the faces of a vine or lichen is on a block, or a vine hangs from the one
  /// above.
  private boolean isHeldOn(ForestCell at, BlockState state, Map<Cell, BlockState> planned) {
    return holdDirections(state)
        .anyMatch(direction -> {
          var there = standing(at.step(direction), planned);
          if (there == null) {
            return true;
          }
          return "true".equals(state.properties().get(FACES.get(direction)))
              ? !Ground.air(there)
              : VINE.equals(there);
        });
  }

  /// Whether the captured block of a cell is one of a kind, and the plan neither writes nor clears
  /// it.
  private boolean isUntouched(
      ForestCell at, Map<Cell, BlockState> planned, Predicate<String> kind) {
    var cell = new Cell(at.x(), at.z(), at.y());
    if (planned.containsKey(cell)) {
      return false;
    }
    var block = standing(at, planned);
    return block != null && kind.test(block);
  }

  /// Whether a captured leaf needs a log and has one, apart from one that the plan clears.
  private boolean isHeldNow(ForestCell leaf) {
    return needsALog(problem.world().blockState(leaf.x(), leaf.y(), leaf.z()))
        && Forest.support(leaf, next -> standing(next, Map.of())).isHeld();
  }

  /// The block at a cell once the plan is written, or null where the capture misses it. A read of
  /// the capture is an input of the solve, so the solution goes stale when a log there goes.
  private @Nullable String standing(ForestCell at, Map<Cell, BlockState> planned) {
    var cell = new Cell(at.x(), at.z(), at.y());
    var target = planned.get(cell);
    if (target != null) {
      return target.block();
    }
    if (removals.contains(cell)) {
      return Ground.AIR;
    }
    try {
      return problem.world().blockState(at.x(), at.y(), at.z()).block();
    } catch (IllegalStateException unknown) {
      return null;
    }
  }

  /// Whether a planned state is half of a block whose other cell will not hold the other half.
  private boolean isLoneHalf(Cell at, BlockState state, Map<Cell, BlockState> planned) {
    return otherHalf(at, state)
        .filter(other -> {
          var there = planned.get(other);
          return !completes(at, state, there != null ? there : history.capturedState(other));
        })
        .isPresent();
  }

  /// Whether the state at the other cell of a half is its other half.
  static boolean completes(Cell at, BlockState half, BlockState there) {
    return there.block().equals(half.block())
        && otherHalf(at, half).flatMap(other -> otherHalf(other, there)).equals(Optional.of(at));
  }

  /// The cell that holds the other half of a door or a two-block plant. Stairs and trapdoors have a
  /// half too, but theirs is top or bottom and stands by itself.
  static Optional<Cell> otherHalf(Cell at, BlockState state) {
    return switch (state.properties().getOrDefault("half", "")) {
      case "lower" -> Optional.of(new Cell(at.x(), at.z(), at.y() + 1));
      case "upper" -> Optional.of(new Cell(at.x(), at.z(), at.y() - 1));
      default -> Optional.empty();
    };
  }

  private void requireOpen() {
    if (closed) {
      throw new IllegalStateException("The ground history is already finished.");
    }
  }

  /// Names the dependent's member on a refusal that the shared history code raised without one.
  private <T> T located(Supplier<T> action) {
    try {
      return action.get();
    } catch (Refusal refused) {
      throw refused.at(rules.subject);
    }
  }

  private static Cell cellAt(Position at) {
    return Cell.fromWorldCoordinates(
        Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
  }

  private static Position position(Cell cell) {
    return new Position(cell.x(), cell.y(), cell.z());
  }

  /// A dependent's answers to the shared history code: the site bounds and protections limit its
  /// writes, and any verified earlier write of its own may be replaced.
  private static final class Rules implements HistoryRules {
    private final Box bounds;
    private final List<Box> protectedBoxes;
    private final Set<String> natural;
    private final StopSubject subject;

    Rules(Problem problem, Set<String> natural, StopSubject subject) {
      bounds = problem.bounds();
      protectedBoxes = problem.protections();
      this.natural = natural;
      this.subject = subject;
    }

    @Override
    public int minY() {
      return Math.toIntExact(bounds.min().y());
    }

    @Override
    public int maxY() {
      return Math.toIntExact(bounds.max().y());
    }

    @Override
    public void verifyPermission(int x, int y, int z) {
      verifyPermission(new Position(x, y, z));
    }

    @Override
    public boolean permits(int x, int y, int z) {
      return permits(new Position(x, y, z));
    }

    boolean permits(Position at) {
      return Ground.contains(bounds, at.x(), at.y(), at.z())
          && protectedBoxes.stream().noneMatch(box -> Ground.contains(box, at.x(), at.y(), at.z()));
    }

    void verifyPermission(Position at) {
      var cell = new Box(at, at);
      if (!Ground.contains(bounds, at.x(), at.y(), at.z())) {
        throw new Refusal(
                "The change at X "
                    + at.x()
                    + ", Y "
                    + at.y()
                    + ", Z "
                    + at.z()
                    + " is outside Site bounds.",
                cell)
            .at(subject);
      }
      for (Box box : protectedBoxes) {
        if (Ground.contains(box, at.x(), at.y(), at.z())) {
          throw new Refusal("Site protection prevents the change here.", cell).at(subject);
        }
      }
    }

    void verifyTarget(Position at, BlockState target) {
      if (VanillaTraits.BLOCK_ENTITY.contains(Ground.shortId(target.block()))) {
        throw new Refusal(
                "A structure cannot place "
                    + target.block()
                    + " here, because a block that can hold data cannot be replaced later.",
                new Box(at, at))
            .at(subject);
      }
    }

    @Override
    public boolean isNatural(String block) {
      return natural.contains(block);
    }

    @Override
    public boolean guardsPredecessor(BlockState captured) {
      return true;
    }

    @Override
    public boolean isSettledForm(BlockState recorded, BlockState captured) {
      return recorded.block().equals(captured.block())
          && ownProperties(recorded).equals(ownProperties(captured));
    }

    private static Map<String, String> ownProperties(BlockState state) {
      var own = new HashMap<>(state.properties());
      own.keySet().removeAll(SETTLED_PROPERTIES);
      if (own.containsKey("half")) {
        own.remove("shape");
      }
      return own;
    }

    @Override
    public String acceptedWork() {
      return "solution";
    }

    @Override
    public StopSubject solvedSubject() {
      return subject;
    }
  }
}
