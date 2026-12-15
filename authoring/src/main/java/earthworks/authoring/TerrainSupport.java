package earthworks.authoring;

import static earthworks.authoring.Ground.air;

import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.IntactGround.Write;
import earthworks.authoring.SolvedWriter.Restoration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Checks the effect of the final terrain writes on support in the Engine's captured world.
final class TerrainSupport {
  private final List<Position> removed = new ArrayList<>();
  private final Map<Position, BlockState> replacements = new LinkedHashMap<>();
  private final Map<BlockState, BlockState> authoredStates = new HashMap<>();
  private Position firstDisturbed;

  /// History contains one final write per cell in column order, including verified restorations. In
  /// particular, a placement that consumes a cut contributes only its final replacement.
  static void check(Problem problem, IntactGround history, List<Restoration> restorations) {
    var exact = new HashSet<Position>();
    for (var restoration : restorations) {
      var cell = restoration.cell();
      exact.add(new Position(cell.x(), cell.y(), cell.z()));
    }
    var overlay = new TerrainSupport();
    for (var column : history.columns.entrySet()) {
      long key = column.getKey();
      int x = (int) (key >> 32);
      int z = (int) key ^ Integer.MIN_VALUE;
      overlay.addColumn(x, z, column.getValue(), exact);
    }
    overlay.check(problem);
  }

  private void addColumn(int x, int z, IntactGround.Column column, Set<Position> exact) {
    for (var entry : column.writes().entrySet()) {
      var at = new Position(x, entry.getKey(), z);
      add(at, entry.getValue(), exact.contains(at));
    }
  }

  /// Uses only exact states as support. An unresolved default can still be checked conservatively
  /// as the loss of the captured block. Complete equality is evidence that the capture can stand in
  /// for an unchanged write in this query.
  private void add(Position at, Write write, boolean restoration) {
    var captured = write.witnessed();
    var target = write.target();
    var replacement =
        restoration ? target : authoredStates.computeIfAbsent(target, TerrainSupport::exact);
    if (captured.equals(replacement)) {
      return;
    }

    boolean removesCapturedBlock = !air(captured.block());
    if (removesCapturedBlock && firstDisturbed == null) {
      firstDisturbed = at;
    }
    if (replacement != null && !air(replacement.block())) {
      replacements.put(at, replacement);
    } else if (removesCapturedBlock) {
      removed.add(at);
    }
  }

  private static BlockState exact(BlockState authored) {
    if (!authored.properties().isEmpty()) {
      return authored;
    }
    var defaults = VanillaTraits.authoredDefaults(authored.block());
    return defaults == null ? null : new BlockState(authored.block(), defaults);
  }

  /// Checks support lost or changed by this intervention. The planner checks new construction even
  /// when all of its writes start in air.
  private void check(Problem problem) {
    if (firstDisturbed == null) {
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
          "This Engine cannot check support for the planned replacements.",
          new Box(firstDisturbed, firstDisturbed));
    } catch (IllegalArgumentException | IllegalStateException failed) {
      throw new Refusal(
          "The Engine could not check support for the planned terrain. Details: "
              + failed.getMessage(),
          new Box(firstDisturbed, firstDisturbed));
    }
    if (!stranded.isEmpty()) {
      throw stranded(problem, stranded.getFirst());
    }
  }

  /// Reports the block evaluated by Engine, including a replacement that is itself unsupported.
  private Refusal stranded(Problem problem, Position at) {
    var replacement = replacements.get(at);
    var location = new Box(at, at);
    String block;
    try {
      block = replacement != null ? replacement.block() : capturedBlock(problem, at);
    } catch (ArithmeticException | IllegalStateException unavailable) {
      return new Refusal("The work would leave a block without support.", location);
    }
    return new Refusal(
        "The work would leave "
            + block
            + " without support. Details: SUPPORT: Engine stranded "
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
