package earthworks.authoring;

import static earthworks.authoring.Ground.air;

import earthworks.authoring.SolvedWriter.Restoration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Checks support with a simultaneous edit of the captured world, using [Problem#stranded(List,
/// Map)] for exact replacements and [Problem#stranded(List)] for clears.
final class TerrainSupport {
  private final List<Position> removed = new ArrayList<>();
  private final Map<Position, BlockState> replacements = new LinkedHashMap<>();
  private @Nullable Position firstDisturbed;
  private @Nullable Position firstRestoration;

  /// A structure's block in a cell that the history does not track, and the original that the plan
  /// gives back there.
  record GivenBack(BlockState captured, BlockState original) {}

  /// Checks a footprint that no structure claims.
  static void check(
      Problem problem,
      IntactGround history,
      List<Restoration> restorations,
      DefaultBlockStates defaults) {
    var claims = new SurveyClaims(List.of(), Map.of());
    check(problem, history, claims, restorations, Map.of(), defaults);
  }

  /// History contains one final write per cell in column order, including verified restorations. In
  /// particular, a placement that consumes a cut contributes only its final replacement.
  ///
  /// A held cell is left as captured, since the structure's block wins it whatever this element
  /// writes there. A cell being given back ends as what this element writes, or as its original.
  /// What the Engine strands in a held cell, or directly on one, rests on a block that only the
  /// plan knows. A spill is held but left empty, so nothing rests on it.
  static void check(
      Problem problem,
      IntactGround history,
      SurveyClaims claims,
      List<Restoration> restorations,
      Map<Position, GivenBack> untracked,
      DefaultBlockStates defaults) {
    var restored = new HashSet<Position>();
    for (var restoration : restorations) {
      var cell = restoration.cell();
      restored.add(new Position(cell.x(), cell.y(), cell.z()));
    }
    var overlay = new TerrainSupport();
    for (var column : history.columns.entrySet()) {
      long key = column.getKey();
      int x = (int) (key >> 32);
      int z = (int) key ^ Integer.MIN_VALUE;
      overlay.addColumn(x, z, column.getValue(), claims, restored, defaults);
    }
    // A claim's original is an exact state, as a saved original is.
    untracked.forEach((at, cell) -> overlay.add(at, cell.captured(), cell.original(), true));
    overlay.check(problem, claims);
  }

  private void addColumn(
      int x,
      int z,
      IntactGround.Column column,
      SurveyClaims claims,
      Set<Position> restored,
      DefaultBlockStates defaults) {
    for (var entry : column.writes().entrySet()) {
      if (claims.holds(x, entry.getKey(), z)) {
        continue;
      }
      var at = new Position(x, entry.getKey(), z);
      var write = entry.getValue();
      boolean restoring = restored.contains(at);
      var replacement = restoring || defaults.isExact(write.target()) ? write.target() : null;
      add(at, write.witnessed(), replacement, restoring);
    }
  }

  /// Uses only exact states as support. An unresolved default can still be checked conservatively
  /// as the loss of the captured block. Complete equality is evidence that the capture can stand in
  /// for an unchanged write in this query.
  private void add(
      Position at, BlockState captured, @Nullable BlockState replacement, boolean restoring) {
    if (captured.equals(replacement)) {
      return;
    }

    boolean removesCapturedBlock = !air(captured.block());
    if (removesCapturedBlock && firstDisturbed == null) {
      firstDisturbed = at;
    }
    if (replacement != null && !air(replacement.block())) {
      replacements.put(at, replacement);
      if (restoring && firstRestoration == null) {
        firstRestoration = at;
      }
    } else if (removesCapturedBlock) {
      removed.add(at);
    }
  }

  /// The planner checks ordinary additions. Restorations into air also need the exact overlay
  /// query, because the planner can supply defaults missing from a saved state. Keep the first
  /// disturbed cell as the diagnostic location for edits that already required a support check.
  private void check(Problem problem, SurveyClaims claims) {
    var at = firstDisturbed != null ? firstDisturbed : firstRestoration;
    if (at == null) {
      return;
    }

    List<Position> stranded;
    try {
      var clears = List.copyOf(removed);
      stranded =
          replacements.isEmpty()
              ? problem.stranded(clears)
              : problem.stranded(clears, Collections.unmodifiableMap(replacements));
    } catch (UnsupportedOperationException unsupported) {
      throw new Refusal(
          "This Engine cannot check support for the planned replacements.", new Box(at, at));
    } catch (IllegalArgumentException | IllegalStateException failed) {
      throw new Refusal(
          "The Engine could not check support for the planned terrain. Details: "
              + failed.getMessage(),
          new Box(at, at));
    }
    for (var cell : stranded) {
      if (!atOrOnHeldCell(claims, cell)) {
        throw stranded(problem, claims, cell);
      }
    }
  }

  /// Whether a structure writes this cell or the one under it. Its block is not there to be asked
  /// about yet, and the plan checks support again with it. A cell under it that the structure keeps
  /// open holds nothing.
  private static boolean atOrOnHeldCell(SurveyClaims claims, Position at) {
    int x = Math.toIntExact(at.x());
    int y = Math.toIntExact(at.y());
    int z = Math.toIntExact(at.z());
    return claims.holds(x, y, z)
        || claims.holds(x, y - 1, z)
            && !claims.spills(x, y - 1, z)
            && !claims.keptOpen(x, y - 1, z);
  }

  /// Reports the block evaluated by Engine, including a replacement that is itself unsupported, and
  /// the spill or cell kept open that it would stand on.
  private Refusal stranded(Problem problem, SurveyClaims claims, Position at) {
    var replacement = replacements.get(at);
    var location = new Box(at, at);
    String block;
    try {
      block = replacement != null ? replacement.block() : capturedBlock(problem, at);
    } catch (ArithmeticException | IllegalStateException unavailable) {
      return new Refusal("The work would leave a block without support.", location);
    }
    int x = Math.toIntExact(at.x());
    int below = Math.toIntExact(at.y()) - 1;
    int z = Math.toIntExact(at.z());
    String where =
        claims.spills(x, below, z) || claims.keptOpen(x, below, z)
            ? " on " + claims.opening(x, below, z) + ", which holds nothing up"
            : " without support";
    return new Refusal(
        "The work would leave "
            + block
            + where
            + ". Details: SUPPORT: Engine stranded "
            + block
            + ".",
        location);
  }

  private static String capturedBlock(Problem problem, Position at) {
    return problem
        .world()
        .block(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
  }
}
