package earthworks.authoring;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Restoration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;

/// Stops a solve that would change the ground where a building of the design stands, or right under
/// it. A building is never dug out or buried: what history reads in its cells has to be what the
/// solve leaves there, and the block under each has to stay.
final class KeptBuildings {
  private final Problem problem;
  private final Ground surveyedGround;
  private final SolveHistory history;
  private final Map<Cell, BlockState> restored = new HashMap<>();

  KeptBuildings(
      Problem problem, Ground ground, SolveHistory history, List<Restoration> restorations) {
    this.problem = problem;
    this.surveyedGround = ground;
    this.history = history;
    for (var restoration : restorations) {
      restored.put(restoration.cell(), restoration.original());
    }
  }

  /// Refuses at the first building cell, by X, Z and Y, that the solve changes or leaves without
  /// the block under it.
  void require() {
    for (var building : history.built().entrySet()) {
      var cell = building.getKey();
      if (changes(cell, building.getValue())) {
        throw refusal(true, cell, cell);
      }
      requireFooting(cell);
    }
  }

  private void requireFooting(Cell cell) {
    var under = new Cell(cell.x(), cell.z(), cell.y() - 1);
    if (under.y() < surveyedGround.minY
        || history.built().containsKey(under)
        || surveyedGround.claims.holds(under.x(), under.y(), under.z())) {
      return;
    }
    if (changes(under, history.capturedOrAir(under))) {
      throw refusal(false, under, cell);
    }
  }

  /// Whether the solve leaves something else in a cell than what stands there. A cell that it does
  /// not write stays as it is.
  private boolean changes(Cell cell, BlockState stands) {
    var original = restored.get(cell);
    var left = original != null ? Optional.of(original) : history.currentTarget(cell);
    return left.isPresent() && !isSameGround(left.get().block(), stands.block());
  }

  /// Block states of one block are the same ground, as are any two that leave a cell open, and
  /// covered grass or mycelium and the dirt that the game makes of it.
  private static boolean isSameGround(String left, String stands) {
    return left.equals(stands)
        || isOpen(left) && isOpen(stands)
        || GroundCover.turnsToDirt(left) && stands.equals(GroundCover.DIRT.block())
        || GroundCover.turnsToDirt(stands) && left.equals(GroundCover.DIRT.block());
  }

  private static boolean isOpen(String block) {
    return GroundCover.leavesOpen(block) || GroundCover.snow(block);
  }

  private Refusal refusal(boolean inside, Cell changed, Cell building) {
    var position = SolveHistory.position(building);
    var builder = problem.builders(List.of(position)).get(position);
    String who = builder != null ? builder.element().text() : "another element of this design";
    String where = inside ? "where " + who + " stands" : "under " + who;
    String reason =
        "The work would change the ground "
            + where
            + ", at X "
            + changed.x()
            + ", Y "
            + changed.y()
            + ", Z "
            + changed.z()
            + ". Take the building away before you change the ground. Roll back the plans that built"
            + " it, or break its blocks in the world, put back the ground that they replaced and"
            + " capture the site again. Removing it from the design alone leaves its blocks"
            + " standing.";
    int column = surveyedGround.at(changed.x(), changed.z());
    return new Refusal(reason, Ground.cell(changed.x(), changed.y(), changed.z()))
        .at(surveyedGround.areaSubject(column))
        .at(surveyedGround.solvedSubject());
  }
}
