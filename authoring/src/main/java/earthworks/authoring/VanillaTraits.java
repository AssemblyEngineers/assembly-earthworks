package earthworks.authoring;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Recognizes vanilla blocks of Minecraft [#gameVersion()]: logs, leaves, plants and the other
/// kinds that clearing and grading treat apart. The tables hold for that version alone. A block
/// that a later version adds is in none of them, and neither is a block of another namespace.
///
/// Every ID is a full one, such as `minecraft:oak_log`, and every set is in alphabetical order.
///
/// The reference input is the Engine's vanilla pack `registry-1.20.1.json`, captured with
/// `assembly_sync` 0.1.0 and Fabric Loader 0.16.10. Its SHA-256 is
/// `9e2701fb3b24547c798fd99029c1c7bfe9cc41bef8a224144c86b735acc06d1a`. To check a table, apply its
/// rule to the capture's `blocks` entries with the `minecraft:` prefix, strip the prefix and
/// compare sets. The vegetation rules classify IDs only; a matching block ID does not reveal the
/// captured state's properties.
public final class VanillaTraits {
  /// The Minecraft version that the tables were taken from. A method, so that a dependent reads the
  /// version of the Earthworks that it runs with, where a constant would be copied into its class.
  ///
  /// @return the version
  public static String gameVersion() {
    return "1.20.1";
  }

  private VanillaTraits() {}

  /// The trunk blocks that felling follows. Wood and stripped logs are built blocks, not these.
  ///
  /// @return their IDs
  public static Set<String> logs() {
    return LOG_IDS;
  }

  /// The blocks that make a crown and that a log can hold up.
  ///
  /// @return their IDs
  public static Set<String> leaves() {
    return LEAVES_IDS;
  }

  /// The plants that clearing takes: saplings, flowers, grass, mushrooms, cactus, snow layers and
  /// the like. Logs, leaves and `minecraft:vine` are not among them, though they are vegetation too
  /// ([NaturalGround#vegetation()]). `minecraft:short_grass` is the name that later versions give
  /// `minecraft:grass`, and no block of Minecraft 1.20.1.
  ///
  /// @return their IDs
  public static Set<String> foliage() {
    return FOLIAGE_IDS;
  }

  /// The blocks that have a `waterlogged` property.
  ///
  /// @return their IDs
  public static Set<String> waterloggable() {
    return WATERLOGGABLE_IDS;
  }

  /// The blocks with a block entity, which hold data that a block state cannot give back, so no
  /// plan may overwrite one. A solver also has the capture's own answer,
  /// `SnapshotWorld.hasBlockEntity`, which covers other namespaces.
  ///
  /// @return their IDs
  public static Set<String> blockEntities() {
    return BLOCK_ENTITY_IDS;
  }

  /// The default properties of the rock and soil that have any, such as `snowy` of a grass block.
  ///
  /// @param block a block ID
  /// @return the defaults, empty for every other block
  public static Map<String, String> terrainDefaults(String block) {
    return TERRAIN_DEFAULTS.getOrDefault(block, Map.of());
  }

  /// Nonempty defaults of vanilla terrain targets, used to replay legacy bare material runs.
  static final Map<String, Map<String, String>> TERRAIN_DEFAULTS =
      Map.of(
          "minecraft:deepslate", Map.of("axis", "y"),
          "minecraft:deepslate_redstone_ore", Map.of("lit", "false"),
          "minecraft:grass_block", Map.of("snowy", "false"),
          "minecraft:mycelium", Map.of("snowy", "false"),
          "minecraft:podzol", Map.of("snowy", "false"),
          "minecraft:redstone_ore", Map.of("lit", "false"));

  private static final Map<String, String> LOG_DEFAULTS = Map.of("axis", "y");
  private static final Map<String, String> LEAF_DEFAULTS =
      Map.of("distance", "7", "persistent", "false", "waterlogged", "false");
  private static final Map<String, String> VINE_DEFAULTS =
      Map.of("east", "false", "north", "false", "south", "false", "up", "false", "west", "false");

  /// Expands bare historical targets from the pinned registry. This table is evidence for legacy
  /// history only. A new write needs a default from the registry selected for its solve.
  static @Nullable Map<String, String> legacyDefaults(String block) {
    if (!block.startsWith("minecraft:")) {
      return null;
    }
    String id = Ground.shortId(block);
    if (LOG.contains(id)) {
      return LOG_DEFAULTS;
    }
    if (LEAVES.contains(id)) {
      return LEAF_DEFAULTS;
    }
    if (id.equals("vine")) {
      return VINE_DEFAULTS;
    }
    if (Ground.ROCK.contains(id) || Ground.SOIL.contains(id)) {
      return TERRAIN_DEFAULTS.getOrDefault(block, Map.of());
    }
    return SIMPLE_PLANTS.contains(id) ? Map.of() : null;
  }

  /// Data-bearing cells must not be overwritten or reconstructed from a block ID. Selects entries
  /// with `traits.block_entity` set to `true`.
  static final Set<String> BLOCK_ENTITY =
      ids(
          """
          acacia_hanging_sign acacia_sign acacia_wall_hanging_sign acacia_wall_sign
          bamboo_hanging_sign bamboo_sign bamboo_wall_hanging_sign bamboo_wall_sign barrel beacon
          bee_nest beehive bell birch_hanging_sign birch_sign birch_wall_hanging_sign
          birch_wall_sign black_banner black_bed black_shulker_box black_wall_banner blast_furnace
          blue_banner blue_bed blue_shulker_box blue_wall_banner brewing_stand brown_banner
          brown_bed brown_shulker_box brown_wall_banner calibrated_sculk_sensor campfire
          chain_command_block cherry_hanging_sign cherry_sign cherry_wall_hanging_sign
          cherry_wall_sign chest chiseled_bookshelf command_block comparator conduit creeper_head
          creeper_wall_head crimson_hanging_sign crimson_sign crimson_wall_hanging_sign
          crimson_wall_sign cyan_banner cyan_bed cyan_shulker_box cyan_wall_banner
          dark_oak_hanging_sign dark_oak_sign dark_oak_wall_hanging_sign dark_oak_wall_sign
          daylight_detector decorated_pot dispenser dragon_head dragon_wall_head dropper
          enchanting_table end_gateway end_portal ender_chest furnace gray_banner gray_bed
          gray_shulker_box gray_wall_banner green_banner green_bed green_shulker_box
          green_wall_banner hopper jigsaw jukebox jungle_hanging_sign jungle_sign
          jungle_wall_hanging_sign jungle_wall_sign lectern light_blue_banner light_blue_bed
          light_blue_shulker_box light_blue_wall_banner light_gray_banner light_gray_bed
          light_gray_shulker_box light_gray_wall_banner lime_banner lime_bed lime_shulker_box
          lime_wall_banner magenta_banner magenta_bed magenta_shulker_box magenta_wall_banner
          mangrove_hanging_sign mangrove_sign mangrove_wall_hanging_sign mangrove_wall_sign
          moving_piston oak_hanging_sign oak_sign oak_wall_hanging_sign oak_wall_sign orange_banner
          orange_bed orange_shulker_box orange_wall_banner piglin_head piglin_wall_head pink_banner
          pink_bed pink_shulker_box pink_wall_banner player_head player_wall_head purple_banner
          purple_bed purple_shulker_box purple_wall_banner red_banner red_bed red_shulker_box
          red_wall_banner repeating_command_block sculk_catalyst sculk_sensor sculk_shrieker
          shulker_box skeleton_skull skeleton_wall_skull smoker soul_campfire spawner
          spruce_hanging_sign spruce_sign spruce_wall_hanging_sign spruce_wall_sign structure_block
          suspicious_gravel suspicious_sand trapped_chest warped_hanging_sign warped_sign
          warped_wall_hanging_sign warped_wall_sign white_banner white_bed white_shulker_box
          white_wall_banner wither_skeleton_skull wither_skeleton_wall_skull yellow_banner
          yellow_bed yellow_shulker_box yellow_wall_banner zombie_head zombie_wall_head
          """);

  /// The ID-only capture conservatively treats capable blocks near water as wet. Selects entries
  /// declaring `waterlogged` in `states.properties`.
  static final Set<String> WATERLOGGABLE =
      ids(
          """
          acacia_fence acacia_hanging_sign acacia_leaves acacia_sign acacia_slab acacia_stairs
          acacia_trapdoor acacia_wall_hanging_sign acacia_wall_sign activator_rail amethyst_cluster
          andesite_slab andesite_stairs andesite_wall azalea_leaves bamboo_fence bamboo_hanging_sign
          bamboo_mosaic_slab bamboo_mosaic_stairs bamboo_sign bamboo_slab bamboo_stairs
          bamboo_trapdoor bamboo_wall_hanging_sign bamboo_wall_sign big_dripleaf big_dripleaf_stem
          birch_fence birch_hanging_sign birch_leaves birch_sign birch_slab birch_stairs
          birch_trapdoor birch_wall_hanging_sign birch_wall_sign black_candle
          black_stained_glass_pane blackstone_slab blackstone_stairs blackstone_wall blue_candle
          blue_stained_glass_pane brain_coral brain_coral_fan brain_coral_wall_fan brick_slab
          brick_stairs brick_wall brown_candle brown_stained_glass_pane bubble_coral
          bubble_coral_fan bubble_coral_wall_fan calibrated_sculk_sensor campfire candle chain
          cherry_fence cherry_hanging_sign cherry_leaves cherry_sign cherry_slab cherry_stairs
          cherry_trapdoor cherry_wall_hanging_sign cherry_wall_sign chest cobbled_deepslate_slab
          cobbled_deepslate_stairs cobbled_deepslate_wall cobblestone_slab cobblestone_stairs
          cobblestone_wall conduit crimson_fence crimson_hanging_sign crimson_sign crimson_slab
          crimson_stairs crimson_trapdoor crimson_wall_hanging_sign crimson_wall_sign
          cut_copper_slab cut_copper_stairs cut_red_sandstone_slab cut_sandstone_slab cyan_candle
          cyan_stained_glass_pane dark_oak_fence dark_oak_hanging_sign dark_oak_leaves dark_oak_sign
          dark_oak_slab dark_oak_stairs dark_oak_trapdoor dark_oak_wall_hanging_sign
          dark_oak_wall_sign dark_prismarine_slab dark_prismarine_stairs dead_brain_coral
          dead_brain_coral_fan dead_brain_coral_wall_fan dead_bubble_coral dead_bubble_coral_fan
          dead_bubble_coral_wall_fan dead_fire_coral dead_fire_coral_fan dead_fire_coral_wall_fan
          dead_horn_coral dead_horn_coral_fan dead_horn_coral_wall_fan dead_tube_coral
          dead_tube_coral_fan dead_tube_coral_wall_fan decorated_pot deepslate_brick_slab
          deepslate_brick_stairs deepslate_brick_wall deepslate_tile_slab deepslate_tile_stairs
          deepslate_tile_wall detector_rail diorite_slab diorite_stairs diorite_wall
          end_stone_brick_slab end_stone_brick_stairs end_stone_brick_wall ender_chest
          exposed_cut_copper_slab exposed_cut_copper_stairs fire_coral fire_coral_fan
          fire_coral_wall_fan flowering_azalea_leaves glass_pane glow_lichen granite_slab
          granite_stairs granite_wall gray_candle gray_stained_glass_pane green_candle
          green_stained_glass_pane hanging_roots horn_coral horn_coral_fan horn_coral_wall_fan
          iron_bars iron_trapdoor jungle_fence jungle_hanging_sign jungle_leaves jungle_sign
          jungle_slab jungle_stairs jungle_trapdoor jungle_wall_hanging_sign jungle_wall_sign ladder
          lantern large_amethyst_bud light light_blue_candle light_blue_stained_glass_pane
          light_gray_candle light_gray_stained_glass_pane lightning_rod lime_candle
          lime_stained_glass_pane magenta_candle magenta_stained_glass_pane mangrove_fence
          mangrove_hanging_sign mangrove_leaves mangrove_propagule mangrove_roots mangrove_sign
          mangrove_slab mangrove_stairs mangrove_trapdoor mangrove_wall_hanging_sign
          mangrove_wall_sign medium_amethyst_bud mossy_cobblestone_slab mossy_cobblestone_stairs
          mossy_cobblestone_wall mossy_stone_brick_slab mossy_stone_brick_stairs
          mossy_stone_brick_wall mud_brick_slab mud_brick_stairs mud_brick_wall nether_brick_fence
          nether_brick_slab nether_brick_stairs nether_brick_wall oak_fence oak_hanging_sign
          oak_leaves oak_sign oak_slab oak_stairs oak_trapdoor oak_wall_hanging_sign oak_wall_sign
          orange_candle orange_stained_glass_pane oxidized_cut_copper_slab
          oxidized_cut_copper_stairs petrified_oak_slab pink_candle pink_stained_glass_pane
          pointed_dripstone polished_andesite_slab polished_andesite_stairs
          polished_blackstone_brick_slab polished_blackstone_brick_stairs
          polished_blackstone_brick_wall polished_blackstone_slab polished_blackstone_stairs
          polished_blackstone_wall polished_deepslate_slab polished_deepslate_stairs
          polished_deepslate_wall polished_diorite_slab polished_diorite_stairs
          polished_granite_slab polished_granite_stairs powered_rail prismarine_brick_slab
          prismarine_brick_stairs prismarine_slab prismarine_stairs prismarine_wall purple_candle
          purple_stained_glass_pane purpur_slab purpur_stairs quartz_slab quartz_stairs rail
          red_candle red_nether_brick_slab red_nether_brick_stairs red_nether_brick_wall
          red_sandstone_slab red_sandstone_stairs red_sandstone_wall red_stained_glass_pane
          sandstone_slab sandstone_stairs sandstone_wall scaffolding sculk_sensor sculk_shrieker
          sculk_vein sea_pickle small_amethyst_bud small_dripleaf smooth_quartz_slab
          smooth_quartz_stairs smooth_red_sandstone_slab smooth_red_sandstone_stairs
          smooth_sandstone_slab smooth_sandstone_stairs smooth_stone_slab soul_campfire soul_lantern
          spruce_fence spruce_hanging_sign spruce_leaves spruce_sign spruce_slab spruce_stairs
          spruce_trapdoor spruce_wall_hanging_sign spruce_wall_sign stone_brick_slab
          stone_brick_stairs stone_brick_wall stone_slab stone_stairs trapped_chest tube_coral
          tube_coral_fan tube_coral_wall_fan warped_fence warped_hanging_sign warped_sign
          warped_slab warped_stairs warped_trapdoor warped_wall_hanging_sign warped_wall_sign
          waxed_cut_copper_slab waxed_cut_copper_stairs waxed_exposed_cut_copper_slab
          waxed_exposed_cut_copper_stairs waxed_oxidized_cut_copper_slab
          waxed_oxidized_cut_copper_stairs waxed_weathered_cut_copper_slab
          waxed_weathered_cut_copper_stairs weathered_cut_copper_slab weathered_cut_copper_stairs
          white_candle white_stained_glass_pane yellow_candle yellow_stained_glass_pane
          """);

  /// Finds connected trunks using unstripped IDs ending in `_log`.
  static final Set<String> LOG =
      ids(
          """
          acacia_log birch_log cherry_log dark_oak_log jungle_log mangrove_log oak_log spruce_log
          """);

  /// Finds crown support using IDs ending in `_leaves`.
  static final Set<String> LEAVES =
      ids(
          """
          acacia_leaves azalea_leaves birch_leaves cherry_leaves dark_oak_leaves
          flowering_azalea_leaves jungle_leaves mangrove_leaves oak_leaves spruce_leaves
          """);

  /// Recognizes vegetation eligible for clearance; Replant uses a narrower single-cell allowlist.
  ///
  /// This is a curated list: check its IDs against the capture, keeping `short_grass` as an alias
  /// for `grass` when a snapshot uses that spelling.
  static final Set<String> FOLIAGE =
      ids(
          """
          acacia_sapling allium azalea azure_bluet bamboo big_dripleaf big_dripleaf_stem
          birch_sapling blue_orchid brown_mushroom cactus cave_vines cave_vines_plant cherry_sapling
          cornflower dandelion dark_oak_sapling dead_bush fern flowering_azalea glow_lichen grass
          hanging_roots jungle_sapling large_fern lilac lily_of_the_valley lily_pad moss_carpet
          oak_sapling orange_tulip oxeye_daisy peony pink_petals pink_tulip pitcher_plant poppy
          red_mushroom red_tulip rose_bush short_grass small_dripleaf snow spore_blossom
          spruce_sapling sugar_cane sunflower sweet_berry_bush tall_grass torchflower white_tulip
          """);

  /// The [#FOLIAGE] IDs that stand or hang as a column of any height, where the game can break the
  /// rest once one cell goes. Each maps to the plant that its column grows. Two-block plants are
  /// not listed, since a state's `half` names their other cell. This is a curated list.
  static final Map<String, String> COLUMN_PLANTS =
      Map.of(
          "bamboo", "bamboo",
          "big_dripleaf", "big_dripleaf",
          "big_dripleaf_stem", "big_dripleaf",
          "cactus", "cactus",
          "cave_vines", "cave_vines",
          "cave_vines_plant", "cave_vines",
          "sugar_cane", "sugar_cane");

  /// The [#COLUMN_PLANTS] IDs that the game breaks without the cell of their column below them.
  static final Set<String> NEEDS_COLUMN_BELOW =
      Set.of("bamboo", "big_dripleaf", "big_dripleaf_stem", "cactus", "sugar_cane");

  /// Those that it breaks without the one above them. A big dripleaf's stem needs both.
  static final Set<String> NEEDS_COLUMN_ABOVE =
      Set.of("big_dripleaf_stem", "cave_vines", "cave_vines_plant");

  /// Single-cell planting donors with propertyless states in the pinned capture.
  static final Set<String> SIMPLE_PLANTS =
      ids(
          """
          grass fern dandelion poppy blue_orchid allium azure_bluet red_tulip orange_tulip
          white_tulip pink_tulip oxeye_daisy cornflower lily_of_the_valley dead_bush
          """);

  private static final Set<String> LOG_IDS = qualified(LOG);
  private static final Set<String> LEAVES_IDS = qualified(LEAVES);
  private static final Set<String> FOLIAGE_IDS = qualified(FOLIAGE);
  private static final Set<String> WATERLOGGABLE_IDS = qualified(WATERLOGGABLE);
  private static final Set<String> BLOCK_ENTITY_IDS = qualified(BLOCK_ENTITY);

  /// A table's IDs with the vanilla namespace, as an unmodifiable set in alphabetical order.
  static SortedSet<String> qualified(Set<String> table) {
    var ids = new TreeSet<String>();
    for (String id : table) {
      ids.add("minecraft:" + id);
    }
    return Collections.unmodifiableSortedSet(ids);
  }

  private static Set<String> ids(String table) {
    return Set.of(table.trim().split("\\s+"));
  }
}
