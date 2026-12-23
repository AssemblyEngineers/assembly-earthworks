package earthworks.authoring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Woods made from a seed on the control plain, with rooms to clear in them.
final class MadeUpWoods {
  private static final String[] SPECIES = {"minecraft:oak", "minecraft:birch", "minecraft:spruce"};

  /// The blocks of one wood, what stands around them, and a room in it.
  record Wood(
      Map<Position, BlockState> blocks,
      List<Position> room,
      List<Position> own,
      List<Box> protections) {
    CapturedWorld capture() {
      var captured = new CapturedWorld();
      captured.setSiteBounds(new Box(new Position(0, 0, 0), new Position(15, 24, 15)));
      blocks.forEach(captured::captureState);
      protections.forEach(captured::protect);
      return captured;
    }
  }

  /// What the two `plan` methods without a crown choice remove from scattered woods, or the box of
  /// their stop, as one SHA-256 digest. The text of a stop is left out.
  static String digestOfClearing(int woods) throws NoSuchAlgorithmException {
    var digest = MessageDigest.getInstance("SHA-256");
    for (long seed = 0; seed < woods; seed++) {
      var wood = scattered(seed, true);
      var problem = wood.capture().problem();
      for (boolean withOwn : new boolean[] {false, true}) {
        String result;
        try {
          result =
              withOwn
                  ? VegetationClearing.plan(problem, wood.room(), wood.own()::contains).toString()
                  : VegetationClearing.plan(problem, wood.room()).toString();
        } catch (Refusal refused) {
          result = "stop " + refused.stopped().stops().getFirst().box();
        }
        digest.update((seed + " " + withOwn + " " + result).getBytes(StandardCharsets.UTF_8));
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /// Woods with a tree every `spacing` blocks both ways. Three trees in four have a crown that
  /// reaches three blocks from the trunk, and the others two.
  static CapturedWorld dense(long seed, int spacing) {
    var random = new Random(seed);
    var captured = new CapturedWorld();
    captured.setSiteBounds(new Box(new Position(0, 0, 0), new Position(35, 24, 35)));
    var blocks = new LinkedHashMap<Position, String>();
    for (int x = 4; x < 32; x += spacing) {
      for (int z = 4; z < 32; z += spacing) {
        String species = SPECIES[random.nextInt(SPECIES.length)];
        int top = 9 + random.nextInt(3);
        for (int y = 6; y <= top; y++) {
          blocks.put(new Position(x, y, z), species + "_log");
        }
        boolean wide = random.nextInt(4) != 0;
        for (int layer = -2; layer <= 1; layer++) {
          for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
              if (inCrown(wide, layer, Math.abs(dx), Math.abs(dz))) {
                blocks.putIfAbsent(new Position(x + dx, top + layer, z + dz), species + "_leaves");
              }
            }
          }
        }
      }
    }
    blocks.forEach(captured::captureBlock);
    return captured;
  }

  private static boolean inCrown(boolean wide, int layer, int dx, int dz) {
    int square = Math.max(dx, dz);
    int diamond = dx + dz;
    if (layer > 0) {
      return diamond <= 1;
    }
    if (layer == 0) {
      return wide ? diamond <= 2 : square <= 1;
    }
    return square <= 2 || wide && diamond <= 3;
  }

  /// A room of 3 to 5 columns each way and 3 or 4 blocks high, on the ground among [#dense] woods.
  static List<Position> smallRoom(Random random) {
    int width = 3 + random.nextInt(3);
    int depth = 3 + random.nextInt(3);
    int height = 3 + random.nextInt(2);
    int fromX = 10 + random.nextInt(12);
    int fromZ = 10 + random.nextInt(12);
    return box(fromX, 6, fromZ, width, height, depth);
  }

  private static List<Position> box(int x, int y, int z, int width, int height, int depth) {
    var cells = new ArrayList<Position>();
    for (int atX = x; atX < x + width; atX++) {
      for (int atZ = z; atZ < z + depth; atZ++) {
        for (int atY = y; atY < y + height; atY++) {
          cells.add(new Position(atX, atY, atZ));
        }
      }
    }
    return cells;
  }

  /// A few trees with trunks, clumps and straggling branches, among poppies and vines. With
  /// `others` there is also what a clearing has to reckon with: wood, a leaf that a player placed,
  /// water, a protection and a structure's own blocks.
  static Wood scattered(long seed, boolean others) {
    var random = new Random(seed);
    var blocks = new LinkedHashMap<Position, BlockState>();
    for (int tree = random.nextInt(2, 6); tree > 0; tree--) {
      plantTree(random, blocks);
    }
    for (int vine = random.nextInt(3); vine > 0; vine--) {
      blocks.putIfAbsent(anywhere(random), state("minecraft:vine"));
    }
    for (int poppy = random.nextInt(4); poppy > 0; poppy--) {
      var at = new Position(random.nextInt(16), 6, random.nextInt(16));
      blocks.putIfAbsent(at, state("minecraft:poppy"));
    }

    var own = new ArrayList<Position>();
    var protections = new ArrayList<Box>();
    if (others) {
      addOthers(random, blocks, own, protections);
    }

    var room =
        box(
            random.nextInt(1, 11),
            random.nextInt(6, 11),
            random.nextInt(1, 11),
            random.nextInt(1, 6),
            random.nextInt(1, 5),
            random.nextInt(1, 6));
    return new Wood(blocks, room, own, protections);
  }

  private static void plantTree(Random random, Map<Position, BlockState> blocks) {
    String species = SPECIES[random.nextInt(SPECIES.length)];
    int x = random.nextInt(2, 14);
    int z = random.nextInt(2, 14);
    int top = 7 + random.nextInt(5);
    for (int y = 6; y <= top; y++) {
      blocks.put(new Position(x, y, z), state(species + "_log"));
    }
    int radius = random.nextInt(1, 4);
    for (int dx = -radius; dx <= radius; dx++) {
      for (int dy = -2; dy <= 1; dy++) {
        for (int dz = -radius; dz <= radius; dz++) {
          if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= radius + 1 && random.nextInt(5) != 0) {
            var at = clamped(x + dx, top + dy, z + dz);
            blocks.putIfAbsent(at, state(species + "_leaves"));
          }
        }
      }
    }
    for (int branch = random.nextInt(4); branch > 0; branch--) {
      var at = new Position(x, top, z);
      for (int step = random.nextInt(2, 11); step > 0; step--) {
        at = beside(at, random.nextInt(6));
        blocks.putIfAbsent(at, state(species + "_leaves"));
      }
    }
  }

  private static void addOthers(
      Random random, Map<Position, BlockState> blocks, List<Position> own, List<Box> protections) {
    var leaves =
        blocks.entrySet().stream()
            .filter(entry -> Forest.leaf(entry.getValue().block()))
            .map(Map.Entry::getKey)
            .toList();
    if (!leaves.isEmpty() && random.nextInt(4) == 0) {
      var at = leaves.get(random.nextInt(leaves.size()));
      var placed = new BlockState(blocks.get(at).block(), Map.of("persistent", "true"));
      blocks.put(at, placed);
    }
    for (int wood = random.nextInt(3); wood > 0; wood--) {
      blocks.putIfAbsent(anywhere(random), state("minecraft:stripped_oak_wood"));
    }
    if (random.nextInt(8) == 0) {
      blocks.putIfAbsent(anywhere(random), state("minecraft:water"));
    }
    if (random.nextInt(8) == 0) {
      var at = anywhere(random);
      protections.add(new Box(at, new Position(at.x() + 1, at.y() + 1, at.z() + 1)));
    }
    if (!leaves.isEmpty() && random.nextInt(4) == 0) {
      own.add(leaves.get(random.nextInt(leaves.size())));
    }
  }

  private static BlockState state(String block) {
    return CapturedWorld.originalState(block);
  }

  private static Position anywhere(Random random) {
    return new Position(random.nextInt(16), random.nextInt(6, 14), random.nextInt(16));
  }

  private static Position beside(Position at, int direction) {
    return clamped(
        at.x() + (direction == 0 ? -1 : direction == 1 ? 1 : 0),
        at.y() + (direction == 2 ? -1 : direction == 3 ? 1 : 0),
        at.z() + (direction == 4 ? -1 : direction == 5 ? 1 : 0));
  }

  /// Keeps a crown on the site and above the ground.
  private static Position clamped(long x, long y, long z) {
    return new Position(Math.clamp(x, 0, 15), Math.clamp(y, 6, 20), Math.clamp(z, 0, 15));
  }
}
