package earthworks.authoring;

import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Run;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;

/// The blocks that the game puts on finished ground by itself, and what it does to the block under
/// them or under anything else.
final class GroundCover {
  /// What the game makes of covered grass.
  static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());

  private static final Set<String> TURNS_TO_DIRT =
      Set.of("minecraft:grass_block", "minecraft:mycelium");
  private static final String SNOW = "minecraft:snow";
  private static final String SNOWY = "snowy";

  // The foliage that does not stand on a block below it: it hangs, clings to a face or floats.
  private static final Set<String> NOT_STANDING =
      Set.of(
          "cave_vines",
          "cave_vines_plant",
          "glow_lichen",
          "hanging_roots",
          "lily_pad",
          "spore_blossom");

  private static final Set<String> HANGING =
      Set.of("cave_vines", "cave_vines_plant", "hanging_roots", "spore_blossom");

  // Grass spreads over dirt and dies back to it, and any of these holds what another held.
  private static final Set<String> SOILS =
      Set.of("coarse_dirt", "dirt", "grass_block", "mycelium", "podzol", "rooted_dirt");

  private GroundCover() {}

  /// Whether a plant or snow that stood on one block has its ground on the other: the same block,
  /// or another of the soils that turn into one another.
  static boolean sameGround(String stoodOn, String block) {
    return block.equals(stoodOn) || soil(stoodOn) && soil(block);
  }

  private static boolean soil(String block) {
    return block.startsWith("minecraft:") && SOILS.contains(shortId(block));
  }

  /// Whether the block is a plant or snow that the game breaks without the block below it.
  static boolean stands(String block) {
    return block.startsWith("minecraft:")
        && Forest.foliage(block)
        && !NOT_STANDING.contains(shortId(block));
  }

  /// Whether the block is a plant that hangs from the block above it.
  static boolean hangs(String block) {
    return block.startsWith("minecraft:") && HANGING.contains(shortId(block));
  }

  /// Whether the state is one half of a plant of two blocks, such as tall grass or a peony. A door
  /// has halves too and is no plant.
  static boolean halfOfPlant(BlockState state) {
    var half = state.properties().getOrDefault("half", "");
    return stands(state.block()) && ("lower".equals(half) || "upper".equals(half));
  }

  /// Whether the block is a layer of snow, which marks the grass under it.
  static boolean snow(String block) {
    return SNOW.equals(block);
  }

  /// Whether the game turns the block to dirt by itself once something covers it.
  static boolean turnsToDirt(String block) {
    return TURNS_TO_DIRT.contains(block);
  }

  /// Whether a cell under this block is open, so that grass laid there is not covered: air, a plant
  /// or snow.
  static boolean leavesOpen(String block) {
    return Ground.air(block) || block.startsWith("minecraft:") && Forest.foliage(block);
  }

  /// A structure wins a soil cell where it writes a block. Where it clears the cell, gives it back
  /// or owes it, the earthwork can still fill it under the block that remains above. A building
  /// without a formation counts once the Engine knows from a receipt that the design built it.
  static boolean underStructure(Ground ground, Cell cell) {
    return cell.y() < ground.maxY
        && ground.claims.at(cell.x(), cell.y(), cell.z()).filter(ClaimColumn.Span::fills).isEmpty()
        && (ground.claims.bears(cell.x(), cell.y() + 1, cell.z())
            || ground.builtOver(cell.x(), cell.y() + 1, cell.z()));
  }

  /// The row with one cell of its runs written as another state.
  static Layered withMaterial(Layered row, int y, BlockState material) {
    var runs = new ArrayList<Run>();
    for (var run : row.runs()) {
      if (y < run.low() || y > run.high()) {
        runs.add(run);
        continue;
      }
      if (run.low() < y) {
        runs.add(new Run(run.low(), y - 1, run.material()));
      }
      runs.add(new Run(y, y, material));
      if (y < run.high()) {
        runs.add(new Run(y + 1, run.high(), run.material()));
      }
    }
    return new Layered(
        row.x(),
        row.z(),
        row.intactY(),
        row.targetY(),
        row.faceMask(),
        row.openingFromY(),
        row.openingToY(),
        runs,
        row.keptOpen());
  }

  /// The state without the mark of snow lying on it, or the state itself where it has none.
  static BlockState withoutSnowMark(BlockState state) {
    if (!"true".equals(state.properties().get(SNOWY))) {
      return state;
    }
    var properties = new HashMap<>(state.properties());
    properties.put(SNOWY, "false");
    return new BlockState(state.block(), properties);
  }
}
