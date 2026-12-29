package earthworks;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Lowers frozen terrain operations only after validating the whole solution, without a live
/// survey.
final class Terrain implements Lowerer {
  private static final List<String> VEGETATION =
      List.of(
          // Earthwork fills can replace the vegetation cleared by their own material run.
          "minecraft:acacia_sapling",
          "minecraft:allium",
          "minecraft:azalea",
          "minecraft:azure_bluet",
          "minecraft:bamboo",
          "minecraft:big_dripleaf",
          "minecraft:big_dripleaf_stem",
          "minecraft:birch_sapling",
          "minecraft:blue_orchid",
          "minecraft:brown_mushroom",
          "minecraft:cactus",
          "minecraft:cave_vines",
          "minecraft:cave_vines_plant",
          "minecraft:cherry_sapling",
          "minecraft:cornflower",
          "minecraft:dandelion",
          "minecraft:dark_oak_sapling",
          "minecraft:dead_bush",
          "minecraft:fern",
          "minecraft:flowering_azalea",
          "minecraft:glow_lichen",
          "minecraft:grass",
          "minecraft:hanging_roots",
          "minecraft:jungle_sapling",
          "minecraft:large_fern",
          "minecraft:lilac",
          "minecraft:lily_of_the_valley",
          "minecraft:lily_pad",
          "minecraft:moss_carpet",
          "minecraft:oak_sapling",
          "minecraft:orange_tulip",
          "minecraft:oxeye_daisy",
          "minecraft:peony",
          "minecraft:pink_petals",
          "minecraft:pink_tulip",
          "minecraft:pitcher_plant",
          "minecraft:poppy",
          "minecraft:red_mushroom",
          "minecraft:red_tulip",
          "minecraft:rose_bush",
          "minecraft:short_grass",
          "minecraft:small_dripleaf",
          "minecraft:snow",
          "minecraft:spore_blossom",
          "minecraft:spruce_sapling",
          "minecraft:sugar_cane",
          "minecraft:sunflower",
          "minecraft:sweet_berry_bush",
          "minecraft:tall_grass",
          "minecraft:torchflower",
          "minecraft:white_tulip");
  private static final List<String> PLANTED_TREE_BLOCKS =
      List.of(
          "minecraft:acacia_log",
          "minecraft:birch_log",
          "minecraft:cherry_log",
          "minecraft:dark_oak_log",
          "minecraft:jungle_log",
          "minecraft:mangrove_log",
          "minecraft:oak_log",
          "minecraft:spruce_log",
          "minecraft:acacia_leaves",
          "minecraft:azalea_leaves",
          "minecraft:birch_leaves",
          "minecraft:cherry_leaves",
          "minecraft:dark_oak_leaves",
          "minecraft:flowering_azalea_leaves",
          "minecraft:jungle_leaves",
          "minecraft:mangrove_leaves",
          "minecraft:oak_leaves",
          "minecraft:spruce_leaves");

  /// Only the vanilla logs and leaves supported by the vegetation allowlist can guard a cut.
  static boolean plantingBlock(String block) {
    for (String planted : PLANTED_TREE_BLOCKS) {
      if (planted.equals(block)) return true;
    }
    return false;
  }

  static final List<String> NATURAL =
      List.of(
          "minecraft:air",
          "minecraft:cave_air",
          "minecraft:void_air",
          "minecraft:grass_block",
          "minecraft:dirt",
          "minecraft:coarse_dirt",
          "minecraft:rooted_dirt",
          "minecraft:podzol",
          "minecraft:mycelium",
          "minecraft:stone",
          "minecraft:deepslate",
          "minecraft:andesite",
          "minecraft:diorite",
          "minecraft:granite",
          "minecraft:tuff",
          "minecraft:calcite",
          "minecraft:gravel",
          "minecraft:sand",
          "minecraft:red_sand",
          "minecraft:sandstone",
          "minecraft:red_sandstone",
          "minecraft:clay",
          "minecraft:mud",
          "minecraft:coal_ore",
          "minecraft:copper_ore",
          "minecraft:iron_ore",
          "minecraft:gold_ore",
          "minecraft:diamond_ore",
          "minecraft:emerald_ore",
          "minecraft:redstone_ore",
          "minecraft:lapis_ore",
          "minecraft:deepslate_coal_ore",
          "minecraft:deepslate_copper_ore",
          "minecraft:deepslate_iron_ore",
          "minecraft:deepslate_gold_ore",
          "minecraft:deepslate_diamond_ore",
          "minecraft:deepslate_emerald_ore",
          "minecraft:deepslate_redstone_ore",
          "minecraft:deepslate_lapis_ore");
  static final List<String> FILLABLE = withVegetation(NATURAL);
  private static final int UNIFORM_VERSION = 1;
  private static final int MIN_PALETTE_ENTRY_BYTES = 6;
  private static final int UNIFORM_COLUMN_BYTES = 20;
  private static final int CLEAR_BYTES = 12;
  private static final int PLACEMENT_BYTES = 16;
  private static final int CLEAR_SECTION = 0;
  private static final int PLACEMENT_SECTION = 1;
  private final Role earth;

  Terrain(Role earth) {
    this.earth = earth;
  }

  /// An unsolved design is refused as `missing_solution`: the Engine takes mere absence for nothing
  /// to do, and a solve of every pending element would pass the earthwork by. A solved one must
  /// consume exactly one valid payload.
  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(Engine.SOLVED)) throw new LoweringRefusal("missing_solution");
    var file = new Payload(element.dataFile(Engine.SOLVED));
    file.fingerprint(element);

    Part[] palette = readPalette(file);
    var area = new WorkArea(element);
    Rational cutGrade = element.numberOrSetting(Engine.CUT);
    Rational fillGrade = element.numberOrSetting(Engine.FILL);
    List<String> natural = natural(element);
    List<String> fillOver = natural == NATURAL ? FILLABLE : withVegetation(natural);

    List<Form> forms;
    if (file.version == UNIFORM_VERSION) {
      var columns = new Columns(file.count("version 1 columns", UNIFORM_COLUMN_BYTES));
      forms = columns.read(file, palette, area, cutGrade, fillGrade, natural, fillOver);
    } else {
      var layered = new LayeredSolution(file, palette, area, natural, fillOver);
      forms = layered.read(cutGrade, fillGrade, element);
    }

    file.finish();
    return forms;
  }

  /// Every palette state belongs to the same firm earth role, including finished plants.
  private Part[] readPalette(Payload file) throws LoweringRefusal {
    var palette = new Part[file.count("palette", MIN_PALETTE_ENTRY_BYTES)];
    for (int i = 0; i < palette.length; i++) {
      palette[i] = Part.earth(earth, "ground", file.state(), Firmness.FIRM);
    }
    return palette;
  }

  /// Cuts match natural terrain and block IDs explicitly allowed by site settings, not all blocks.
  private static List<String> natural(Element element) {
    Setting extra = element.setting(Engine.EXTRA);
    if (!extra.has() || extra.count() == 0) return NATURAL;

    var allowedBlocks = new ArrayList<String>();
    for (String block : NATURAL) allowedBlocks.add(block);
    for (int i = 0; i < extra.count(); i++) {
      allowedBlocks.add(extra.record(i).resourceId(Engine.BLOCK));
    }
    return allowedBlocks;
  }

  /// A fill can replace surveyed vegetation coalesced into a material run. A ground cut cannot.
  private static List<String> withVegetation(List<String> soil) {
    var blocks = new String[soil.size() + VEGETATION.size() + PLANTED_TREE_BLOCKS.size() + 1];
    int next = 0;
    for (String block : soil) blocks[next++] = block;
    for (String plant : VEGETATION) blocks[next++] = plant;
    for (String plant : PLANTED_TREE_BLOCKS) blocks[next++] = plant;
    blocks[next] = "minecraft:vine";
    return List.of(blocks);
  }

  /// Signed long order must match signed `(x,z)` order, including columns west or north of zero.
  static long key(int x, int z) {
    return ((long) x << 32) | (0xffffffffL & (z ^ 0x80000000));
  }

  /// Resolves the next section's material index, refusing indexes outside the solved palette.
  static Part readPart(Payload file, Part[] palette, String section) throws LoweringRefusal {
    int index = file.readSignedInt(section);
    if (index < 0 || index >= palette.length) {
      throw Payload.corrupt("material index " + index + " is out of range (" + section + ")");
    }
    return palette[index];
  }

  /// Tracks witnesses on both axes in signed `(x,z)` wire order. A designated face ends the run on
  /// its own side of the column without separating the opposite side.
  static final class Profiles {
    private static final int WEST = 1;
    private static final int EAST = 2;
    private static final int NORTH = 4;
    private static final int SOUTH = 8;
    private final TreeMap<Long, Profile> xProfilesByZ = new TreeMap<>();
    private final Profile zProfileForCurrentX = new Profile();
    private int previousX;

    /// The base grade is the column's cut or fill grade. Each terrace grade is the override
    /// covering the column and its west or north neighbour, or null.
    void sample(
        int x,
        int z,
        int height,
        int faces,
        boolean kept,
        Rational baseGrade,
        String baseSlopeLabel,
        @Nullable Rational westTerraceGrade,
        @Nullable Rational northTerraceGrade)
        throws LoweringRefusal {
      var xProfile = xProfilesByZ.get((long) z);
      if (xProfile == null) {
        xProfile = new Profile();
        xProfilesByZ.put((long) z, xProfile);
      }
      if ((faces & WEST) != 0) xProfile.endRun();
      if (previousX != x || (faces & NORTH) != 0) zProfileForCurrentX.endRun();

      xProfile.sample(x, height, kept, baseGrade, baseSlopeLabel, westTerraceGrade, "x", z);
      zProfileForCurrentX.sample(
          z, height, kept, baseGrade, baseSlopeLabel, northTerraceGrade, "z", x);

      if ((faces & EAST) != 0) xProfile.endRun();
      if ((faces & SOUTH) != 0) zProfileForCurrentX.endRun();
      previousX = x;
    }
  }

  /// First-generation columns have a single material and a single edited height interval.
  private static final class Columns {
    // All arrays use the same wire-row index, not a survey index. The keys are sorted by signed
    // (x,z); a row edits (low, high], which is empty for a witness-only row.
    private final long[] keys;
    private final int[] low;
    private final int[] high;

    Columns(int count) {
      keys = new long[count];
      low = new int[count];
      high = new int[count];
    }

    /// Checks uniform intervals before reading exact cells so no cell can be edited twice.
    List<Form> read(
        Payload file,
        Part[] palette,
        WorkArea area,
        Rational cut,
        Rational fill,
        List<String> natural,
        List<String> fillOver)
        throws LoweringRefusal {
      var forms = new ArrayList<Form>();
      var profiles = new Profiles();
      for (int i = 0; i < keys.length; i++) {
        int x = file.readSignedInt("version 1 columns");
        int z = file.readSignedInt("version 1 columns");
        int before = file.readSignedInt("version 1 columns");
        int after = file.readSignedInt("version 1 columns");
        Part material = readPart(file, palette, "version 1 column");

        keys[i] = key(x, z);
        if (i > 0 && keys[i] <= keys[i - 1]) {
          throw Payload.corrupt(
              "a version 1 column at x=" + x + ", z=" + z + " is out of order or repeated");
        }

        boolean cutting = after < before;
        Rational grade = cutting ? cut : fill;
        String slopeLabel = cutting ? "Cut slope" : "Fill slope";
        profiles.sample(
            x, z, after, 0, area.keepsIntactTop(x, z, before), grade, slopeLabel, null, null);
        low[i] = StrictMath.min(before, after);
        high[i] = StrictMath.max(before, after);
        if (before == after) continue;

        var box = area.checkedBox(x, z, low[i] + 1, high[i]);
        // Separate branches keep the common record superclass out of the compiled lowerer.
        if (after > before) forms.add(new Form.GuardedSolid(box, material, fillOver));
        else forms.add(new Form.Removal(box, natural));
      }

      cells(file, palette, area, forms, this, fillOver);
      return forms;
    }

    /// Binary search finds the column interval without walking all terrain writes for every cell.
    boolean writes(long key, int y) {
      int start = 0;
      int end = keys.length;
      while (start < end) {
        int middle = (start + end) >>> 1;
        if (keys[middle] < key) start = middle + 1;
        else end = middle;
      }
      return start < keys.length && keys[start] == key && low[start] < y && y <= high[start];
    }
  }

  /// Sorted clears and placements permit a single forward overlap check even for sparse columns.
  private static void cells(
      Payload file,
      Part[] palette,
      WorkArea area,
      List<Form> forms,
      Columns columns,
      List<String> fillOver)
      throws LoweringRefusal {
    int clears = file.count("version 1 block removals", CLEAR_BYTES);
    long[] clearKeys = new long[clears];
    int[] clearHeights = new int[clears];
    int firstPossibleClear = 0;

    for (int section = CLEAR_SECTION; section <= PLACEMENT_SECTION; section++) {
      String label =
          section == CLEAR_SECTION ? "version 1 block removals" : "version 1 block placements";
      int count = section == CLEAR_SECTION ? clears : file.count(label, PLACEMENT_BYTES);
      long previousKey = 0;
      int previousY = 0;
      for (int i = 0; i < count; i++) {
        int x = file.readSignedInt(label);
        int z = file.readSignedInt(label);
        int y = file.readSignedInt(label);
        long columnKey = key(x, z);

        if (i > 0 && !precedes(previousKey, previousY, columnKey, y)) {
          throw cellRefusal(label, x, z, y, "are out of order or repeated");
        }
        previousKey = columnKey;
        previousY = y;
        if (columns.writes(columnKey, y)) {
          throw cellRefusal(label, x, z, y, "overlap a terrain column");
        }

        Box box = area.checkedBox(x, z, y, y);
        if (section == CLEAR_SECTION) {
          clearKeys[i] = columnKey;
          clearHeights[i] = y;
          forms.add(new Form.Clear(box));
          continue;
        }

        while (firstPossibleClear < clears
            && precedes(
                clearKeys[firstPossibleClear], clearHeights[firstPossibleClear], columnKey, y)) {
          firstPossibleClear++;
        }
        if (firstPossibleClear < clears
            && clearKeys[firstPossibleClear] == columnKey
            && clearHeights[firstPossibleClear] == y) {
          throw cellRefusal(label, x, z, y, "overlap a block removal");
        }
        forms.add(new Form.GuardedSolid(box, readPart(file, palette, label), fillOver));
      }
    }
  }

  private static LoweringRefusal cellRefusal(String section, int x, int z, int y, String reason) {
    return Payload.corrupt(section + " " + reason + " at x=" + x + ", z=" + z + ", y=" + y);
  }

  static boolean precedes(long leftKey, int leftY, long rightKey, int rightY) {
    return leftKey < rightKey || leftKey == rightKey && leftY < rightY;
  }
}
