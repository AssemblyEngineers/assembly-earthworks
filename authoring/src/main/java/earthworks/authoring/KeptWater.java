package earthworks.authoring;

import static earthworks.authoring.Ground.AIR;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Stops a solve that takes water away beside a block that keeps water in a cell that a structure
/// holds, which would flow out. It compares the capture with what the plan leaves, so it holds for
/// whatever changed: a water body that is lowered, made smaller or removed.
///
/// Only a block that stands there counts. What a structure will put into plain water is not known,
/// and a spill keeps no water.
final class KeptWater {
  private final Ground surveyedGround;
  private final SolveHistory history;
  private final @Nullable WaterBodies water; // null where this earthwork has no water body
  private final RefilledSpills.Written written;
  private final Map<Cell, BlockState> restored = new HashMap<>();

  KeptWater(
      Ground ground,
      SolveHistory history,
      @Nullable WaterBodies water,
      RefilledSpills.Written written,
      SolveHistory.HistoryEdits edits) {
    this.surveyedGround = ground;
    this.history = history;
    this.water = water;
    this.written = written;
    var air = new BlockState(AIR, Map.of());
    for (var restoration : edits.restorations()) {
      var cell = restoration.cell();
      restored.put(cell, edits.heldBack().contains(cell) ? air : restoration.original());
    }
  }

  /// Refuses at the first held cell, by X, Z and Y, with a waterlogged block beside or over water
  /// that the plan takes away. Water flows nowhere from a cell that the structure seals.
  void require() {
    var claims = surveyedGround.claims;
    for (var held : claims.held()) {
      int x = (int) held.x();
      int y = (int) held.y();
      int z = (int) held.z();
      if (surveyedGround.at(x, z) < 0 || claims.seals(x, y, z) || claims.spills(x, y, z)) {
        continue;
      }
      var cell = Cell.fromWorldCoordinates(x, y, z);
      for (var beside : besideAndBelow(held)) {
        // The plan is asked first: a cell that it writes is one that the capture holds.
        if (isDrained(beside) && history.showsSource(beside) && isWaterlogged(cell)) {
          throw refusal(cell, beside);
        }
      }
    }
  }

  private boolean isWaterlogged(Cell cell) {
    return history.showsSource(cell)
        && "true".equals(history.capturedState(cell).properties().get("waterlogged"));
  }

  private static List<Cell> besideAndBelow(Position at) {
    int x = (int) at.x();
    int y = (int) at.y();
    int z = (int) at.z();
    return List.of(
        Cell.fromWorldCoordinates(x - 1, y, z),
        Cell.fromWorldCoordinates(x + 1, y, z),
        Cell.fromWorldCoordinates(x, y, z - 1),
        Cell.fromWorldCoordinates(x, y, z + 1),
        Cell.fromWorldCoordinates(x, y - 1, z));
  }

  /// Whether the plan takes the water out of a cell and leaves it open to more.
  private boolean isDrained(Cell cell) {
    var left = leftAt(cell);
    return left.isPresent()
        && !RefilledSpills.holdsSource(left.get())
        && !RefilledSpills.solid(left.get().block());
  }

  /// What the plan puts in a cell, or empty where it leaves the cell alone. A structure's block
  /// wins a held cell over anything but a restoration.
  private Optional<BlockState> leftAt(Cell cell) {
    var original = restored.get(cell);
    if (original != null) {
      return Optional.of(original);
    }
    return surveyedGround.claims.holds(cell.x(), cell.y(), cell.z())
        ? Optional.empty()
        : written.at(cell);
  }

  private Refusal refusal(Cell held, Cell drained) {
    var change = change(drained);
    String reason =
        change.doing()
            + " takes away the water beside the block at X "
            + held.x()
            + ", Y "
            + held.y()
            + ", Z "
            + held.z()
            + ", which a structure holds. The block would keep its water and let it flow out. To do"
            + " this, take the structure away first (move it off the water, or roll back the plans"
            + " that built it), change the water body, and then place the structure again.";
    return surveyedGround
        .stop(reason, surveyedGround.at(held.x(), held.z()), held.y())
        .at(change.subject());
  }

  private record Change(String doing, StopSubject subject) {}

  /// Names the change as far as the water bodies and the capture tell it.
  private Change change(Cell drained) {
    int column = surveyedGround.at(drained.x(), drained.z());
    if (water != null && column >= 0) {
      var over = water.bodyOver(column);
      if (over.isPresent() && drained.y() > over.get().sourceTopY()) {
        var body = over.get();
        return new Change("Lowering " + body.name().text(), body.subject("level"));
      }
      var joined = over.isPresent() ? Optional.<WaterBodies.Body>empty() : bodyJoinedTo(drained);
      if (joined.isPresent()) {
        var body = joined.get();
        return new Change("Making " + body.name().text() + " smaller", body.subject("level"));
      }
    }
    boolean isRemoved =
        history.placedSource(drained)
            && (water == null || column < 0 || water.bodyOver(column).isEmpty());
    return new Change(
        isRemoved ? "Removing the water body" : "This change", surveyedGround.subject("fits"));
  }

  /// The body whose water the captured sources at one height lead to from a cell. A cell that such
  /// a path starts from was part of that body's water.
  private Optional<WaterBodies.Body> bodyJoinedTo(Cell start) {
    var seen = new HashSet<Cell>();
    var pending = new ArrayDeque<Cell>();
    pending.add(start);
    while (!pending.isEmpty()) {
      var cell = pending.removeFirst();
      int column = surveyedGround.at(cell.x(), cell.z());
      if (column < 0 || !seen.add(cell) || !history.showsSource(cell)) {
        continue;
      }
      // change() asks only when the plan declares water.
      var body = Objects.requireNonNull(water).bodyOver(column);
      if (body.isPresent()) {
        return body;
      }
      for (int i = 0; i < Ground.DX.length; i++) {
        pending.add(new Cell(cell.x() + Ground.DX[i], cell.z() + Ground.DZ[i], cell.y()));
      }
    }
    return Optional.empty();
  }
}
