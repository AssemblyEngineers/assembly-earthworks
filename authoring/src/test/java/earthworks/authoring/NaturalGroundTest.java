package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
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

  @Test
  void tablesAnswerForOneBlockId() {
    assertEquals("1.20.1", VanillaTraits.GAME_VERSION);
    assertTrue(VanillaTraits.isLog("minecraft:cherry_log"));
    assertFalse(VanillaTraits.isLog("minecraft:oak_wood"));
    assertTrue(VanillaTraits.isLeaves("minecraft:azalea_leaves"));
    assertTrue(VanillaTraits.isFoliage("minecraft:snow"));
    assertFalse(VanillaTraits.isFoliage("minecraft:vine"));
    assertTrue(VanillaTraits.isWaterloggable("minecraft:oak_stairs"));
    assertFalse(VanillaTraits.isWaterloggable("minecraft:stone"));
    assertTrue(VanillaTraits.hasBlockEntity("minecraft:bee_nest"));
    assertFalse(VanillaTraits.hasBlockEntity("example:bee_nest"));
    assertEquals(Map.of("snowy", "false"), VanillaTraits.terrainDefaults("minecraft:grass_block"));
    assertEquals(Map.of(), VanillaTraits.terrainDefaults("minecraft:stone"));
  }
}
