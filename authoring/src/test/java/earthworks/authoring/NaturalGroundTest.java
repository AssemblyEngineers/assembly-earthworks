package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The one definition of natural ground and vegetation that Earthworks shares with a dependent.
final class NaturalGroundTest {
  private final CapturedWorld world = new CapturedWorld();

  private NaturalGround.Kind kind(String block) {
    return NaturalGround.read(world.problem()).kindOf(new BlockState(block, Map.of()));
  }

  @ParameterizedTest
  @CsvSource({
    "minecraft:stone, ROCK",
    "minecraft:deepslate_iron_ore, ROCK",
    "minecraft:dirt, SOIL",
    "minecraft:gravel, SOIL",
    "minecraft:oak_log, VEGETATION",
    "minecraft:oak_leaves, VEGETATION",
    "minecraft:vine, VEGETATION",
    "minecraft:poppy, VEGETATION",
    "minecraft:air, NONE",
    "minecraft:water, NONE",
    "minecraft:stone_bricks, NONE",
    "minecraft:stripped_oak_log, NONE",
    "minecraft:basalt, NONE",
    "example:stone, NONE",
    "example:oak_log, NONE"
  })
  void classifiesAVanillaSite(String block, NaturalGround.Kind expected) {
    assertEquals(expected, kind(block));
  }

  /// The built-in lists are what an earthwork's survey takes as ground.
  @Test
  void rockAndSoilAreTheGroundThatAnEarthworkSurveys() {
    for (String id : Ground.ROCK) {
      assertEquals(NaturalGround.Kind.ROCK, kind("minecraft:" + id), id);
    }
    for (String id : Ground.SOIL) {
      assertEquals(NaturalGround.Kind.SOIL, kind("minecraft:" + id), id);
    }
  }

  /// A dependent reads the tables in one order on every run, and cannot change them.
  @Test
  void tablesAreSortedAndUnmodifiable() {
    for (var table :
        List.of(
            NaturalGround.rock(),
            NaturalGround.soil(),
            NaturalGround.vegetation(),
            VanillaTraits.logs(),
            VanillaTraits.leaves(),
            VanillaTraits.foliage(),
            VanillaTraits.waterloggable(),
            VanillaTraits.blockEntities())) {
      assertEquals(table.stream().sorted().toList(), List.copyOf(table));
      assertThrows(UnsupportedOperationException.class, () -> table.add("example:block"));
    }
  }

  /// The lowerer's guards are the engine part's own tables, which cannot load the authoring ones. A
  /// dependent that reads these reads what a plan lets earthwork replace.
  @Test
  void tablesAreThoseOfTheLowerer() throws ReflectiveOperationException {
    var lowerer = Class.forName("earthworks.Terrain");
    var ground =
        new HashSet<>(List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air"));
    ground.addAll(NaturalGround.rock());
    ground.addAll(NaturalGround.soil());

    var natural = lowerer.getDeclaredField("NATURAL");
    natural.setAccessible(true);
    var vegetation = lowerer.getDeclaredMethod("withVegetation", List.class);
    vegetation.setAccessible(true);

    assertEquals(ground, new HashSet<>((List<?>) natural.get(null)));
    assertEquals(
        NaturalGround.vegetation(), new HashSet<>((List<?>) vegetation.invoke(null, List.of())));

    var plants = lowerer.getDeclaredField("VEGETATION");
    plants.setAccessible(true);
    var planted = lowerer.getDeclaredField("PLANTED_TREE_BLOCKS");
    planted.setAccessible(true);
    var trees = new HashSet<>(VanillaTraits.logs());
    trees.addAll(VanillaTraits.leaves());

    assertEquals(VanillaTraits.foliage(), new HashSet<>((List<?>) plants.get(null)));
    assertEquals(trees, new HashSet<>((List<?>) planted.get(null)));
  }

  @ParameterizedTest
  @CsvSource({"minecraft:basalt", "minecraft:moss_carpet", "example:limestone"})
  void blockThatTheSiteListsIsRock(String block) {
    world.addNaturalBlock(block);

    assertEquals(NaturalGround.Kind.ROCK, kind(block));
  }

  @Test
  void soilStaysSoilWhenTheSiteListsIt() {
    world.addNaturalBlock("minecraft:dirt");

    assertEquals(NaturalGround.Kind.SOIL, kind("minecraft:dirt"));
  }

  /// The split between rock and soil is what a footing rule turns on, so it is pinned by name.
  @Test
  void soilIsTheseBlocksAndNoOther() {
    var soil =
        List.of(
                "clay",
                "coarse_dirt",
                "dirt",
                "grass_block",
                "gravel",
                "mud",
                "mycelium",
                "podzol",
                "red_sand",
                "rooted_dirt",
                "sand")
            .stream()
            .map("minecraft:"::concat)
            .toList();

    assertEquals(soil, List.copyOf(NaturalGround.soil()));
  }

  /// Both tables were compared with the Engine's `registry-1.20.1.json` capture, which this
  /// repository does not hold: its blocks with a `waterlogged` property and with
  /// `traits.block_entity`. Their sizes and digests are pinned in its place.
  @Test
  void longTablesAreThoseOfTheRegistryCapture() throws NoSuchAlgorithmException {
    assertEquals(310, VanillaTraits.waterloggable().size());
    assertEquals(
        "79c1d5f90f568a5d982b3f633aa20edb302080eecea19a90b853ff01c1d0fe20",
        digest(VanillaTraits.waterloggable()));
    assertEquals(163, VanillaTraits.blockEntities().size());
    assertEquals(
        "bb346d0b04dea9dbc171439f9f2c15ee32d980cec2522d45ede69c4d5f61347f",
        digest(VanillaTraits.blockEntities()));
  }

  private static String digest(Set<String> ids) throws NoSuchAlgorithmException {
    var bytes = String.join("\n", ids).getBytes(StandardCharsets.UTF_8);
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Test
  void tablesHoldFullIds() {
    assertEquals("1.20.1", VanillaTraits.gameVersion());
    assertTrue(VanillaTraits.logs().contains("minecraft:cherry_log"));
    assertFalse(VanillaTraits.logs().contains("minecraft:oak_wood"));
    assertTrue(VanillaTraits.leaves().contains("minecraft:azalea_leaves"));
    assertTrue(VanillaTraits.foliage().contains("minecraft:snow"));
    assertFalse(VanillaTraits.foliage().contains("minecraft:vine"));
    assertTrue(VanillaTraits.waterloggable().contains("minecraft:oak_stairs"));
    assertFalse(VanillaTraits.waterloggable().contains("minecraft:stone"));
    assertTrue(VanillaTraits.blockEntities().contains("minecraft:bee_nest"));
    assertEquals(Map.of("snowy", "false"), VanillaTraits.terrainDefaults("minecraft:grass_block"));
    assertEquals(Map.of(), VanillaTraits.terrainDefaults("minecraft:stone"));
  }
}
