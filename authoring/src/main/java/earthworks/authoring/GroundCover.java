package earthworks.authoring;

import static earthworks.authoring.Ground.shortId;

import java.util.HashMap;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;

/// The blocks that the game puts on finished ground by itself, and the mark that it leaves on the
/// block under them.
final class GroundCover {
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
