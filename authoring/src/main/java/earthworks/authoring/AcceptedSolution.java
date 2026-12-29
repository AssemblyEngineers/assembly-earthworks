package earthworks.authoring;

import static earthworks.authoring.SolvedWriter.AEWS_MAGIC;
import static earthworks.authoring.SolvedWriter.DIGEST_BYTES;
import static earthworks.authoring.SolvedWriter.LAYERED_CLAIM_GUARDS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_EXACT_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_KEPT_OPEN_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_OPENINGS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_PLANTING_GUARDS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_RESTORATIONS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_SOURCE_GUARDS_VERSION;
import static earthworks.authoring.SolvedWriter.UNIFORM_VERSION;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.SolvedWriter.Cell;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Reads the authored footprint, planting and removals from the payload paired with accepted
/// ground. The ground stores the payload digest, so replay can use this evidence after the design
/// changes.
final class AcceptedSolution {
  private static final int WORD = Integer.BYTES;

  private final ByteBuffer payload;
  private @Nullable Evidence evidence;

  AcceptedSolution(ByteBuffer payload) {
    this.payload = payload.asReadOnlyBuffer();
  }

  /// Whether the payload is all there: long enough for its type and version, with a checksum that
  /// passes. Whatever wrote it, the saved ground beside it holds the digest of these bytes.
  static boolean intact(ByteBuffer solved) {
    try {
      return verifiedBody(solved).remaining() > WORD;
    } catch (IllegalArgumentException damaged) {
      return false;
    }
  }

  /// Whether the payload is intact and of a type and version that this reader knows. It makes the
  /// same checks in the same order as the lowerer, which refuses any other payload as stale so that
  /// a solve can replace it.
  static boolean readable(ByteBuffer solved) {
    if (!intact(solved)) return false;
    var data = verifiedBody(solved);
    if (data.getInt() != AEWS_MAGIC) return false;

    int version = Byte.toUnsignedInt(data.get());
    return version >= UNIFORM_VERSION && version <= LAYERED_KEPT_OPEN_VERSION;
  }

  /// Releases legacy no-ops before the survey can substitute any of their saved originals. A cell
  /// that a fitted structure claims keeps its entry, because a restoration may still have to
  /// outrank the structure's there.
  void releaseCompletedRetirements(IntactGround ground, List<Formation.Claim> claims) {
    var footprint = AcceptedFootprint.retirementCandidates(ground);
    if (!footprint.isEmpty()) {
      evidence = read(footprint);
      for (var claim : claims) {
        footprint.claim(Ground.key(claim.x(), claim.z()), claim.fromY(), claim.toY());
      }
      footprint.releaseUnclaimed(ground);
    }
  }

  /// Placement evidence is optional. A failure here leaves ordinary exact history checks in force.
  Map<ForestCell, String> plantingPlacements() {
    return Map.copyOf(evidence().plantings);
  }

  /// Confirms the paired bare planting agrees with the saved intended block at this cell.
  boolean placesPlanting(Cell cell, String block) {
    return block.equals(evidence().plantings.get(new ForestCell(cell.x(), cell.y(), cell.z())));
  }

  /// Identifies a cut interval in the paired payload, including cells consumed by its placements.
  boolean containsCut(Cell cell) {
    return evidence().containsCut(new ForestCell(cell.x(), cell.y(), cell.z()));
  }

  /// A cut that still ends at its accepted surface can leave an ambiguous floor alone.
  boolean keepsCutLevel(Cell cell, int target) {
    var cut = evidence().cuts.get(Ground.key(cell.x(), cell.z()));
    return cut != null && cut.low() == (long) target + 1 && cell.y() <= cut.high();
  }

  /// Carries the exact predecessor while an accepted planting removal is still pending.
  @Nullable BlockState plantingCutPredecessor(Cell cell) {
    return evidence().plantingGuards.get(new ForestCell(cell.x(), cell.y(), cell.z()));
  }

  /// Whether the payload removes this plant from this cell, by name or by the guard of a cut. A
  /// guard outside a cut is no evidence of planting: a structure's block that its cell gives back
  /// has one, beside a removal that names what the survey saw.
  boolean removesPlanting(Cell cell, BlockState plant) {
    var at = new ForestCell(cell.x(), cell.y(), cell.z());
    return plant.block().equals(evidence().removals.get(at))
        || containsCut(cell) && plant.equals(plantingCutPredecessor(cell));
  }

  private Evidence evidence() {
    if (evidence == null) {
      try {
        evidence = read(AcceptedFootprint.NONE);
      } catch (IllegalArgumentException unreadable) {
        evidence = new Evidence(UNIFORM_VERSION);
      }
    }
    return evidence;
  }

  /// All sections must be readable before either caller can use any of the evidence.
  private Evidence read(AcceptedFootprint footprint) {
    var data = verifiedBody(payload);
    try {
      if (data.getInt() != AEWS_MAGIC) throw invalid("unknown header");
      int version = Byte.toUnsignedInt(data.get());
      if (version < UNIFORM_VERSION || version > LAYERED_KEPT_OPEN_VERSION) {
        throw invalid("unknown version " + version);
      }
      skip(data, 1, DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      var palette = readPalette(data, version);
      var parsed = new Evidence(version);

      if (version >= LAYERED_SOURCE_GUARDS_VERSION) {
        var guards =
            version == LAYERED_SOURCE_GUARDS_VERSION
                ? ExactSection.WATER_GUARDS
                : ExactSection.SOURCE_GUARDS;
        readExactCells(data, palette, guards, footprint, parsed);
      }
      readColumns(data, version, palette, footprint, parsed);
      if (version == UNIFORM_VERSION || version >= LAYERED_EXACT_VERSION) {
        var clears = version == UNIFORM_VERSION ? ExactSection.UNIFORM_CLEARS : ExactSection.CLEARS;
        readExactCells(data, palette, clears, footprint, parsed);
        readExactCells(data, palette, ExactSection.PLACEMENTS, footprint, parsed);
      }
      if (version >= LAYERED_RESTORATIONS_VERSION) {
        readExactCells(data, palette, ExactSection.RESTORATIONS, footprint, parsed);
      }
      if (data.hasRemaining()) throw invalid("trailing data");
      if (version == LAYERED_PLANTING_GUARDS_VERSION) parsed.checkPlantingGuards();
      return parsed;
    } catch (BufferUnderflowException truncated) {
      throw invalid("truncated data");
    }
  }

  private record Cut(int low, int high) {}

  /// Guard coordinates are separate from writes, so they cannot keep a retired cell in history.
  private static final class Evidence {
    private final int version;
    private final Map<ForestCell, String> plantings = new HashMap<>();
    private final Map<ForestCell, String> removals = new HashMap<>();
    private final Map<Long, Cut> cuts = new HashMap<>();
    private final Map<ForestCell, BlockState> plantingGuards = new HashMap<>();

    private Evidence(int version) {
      this.version = version;
    }

    private boolean containsCut(ForestCell cell) {
      var cut = cuts.get(Ground.key(cell.x(), cell.z()));
      return cut != null && cut.low <= cell.y() && cell.y() <= cut.high;
    }

    private void checkPlantingGuards() {
      for (var cell : plantingGuards.keySet()) {
        if (!containsCut(cell)) throw invalid("a planting guard has no ground cut");
      }
    }

    /// Keeps what one palette reference of an exact cell says about planting.
    private void note(ExactSection section, Palette palette, int index, ForestCell cell) {
      switch (section) {
        case WATER_GUARDS -> readSourceGuard(palette, index, cell, false);
        case SOURCE_GUARDS -> readSourceGuard(palette, index, cell, true);
        case PLACEMENTS -> keepPlant(plantings, palette, index, cell);
        case CLEARS, UNIFORM_CLEARS -> keepPlant(removals, palette, index, cell);
        case RESTORATIONS -> {}
      }
    }

    private static void keepPlant(
        Map<ForestCell, String> plants, Palette palette, int index, ForestCell cell) {
      String block = palette.barePlants.get(index);
      if (block != null) plants.put(cell, block);
    }

    /// V7 admits exact planting predecessors. Its other guard entries are still water. A v8 guard
    /// may also name a structure's block, which is no evidence of planting, though a tree state
    /// among them can still be the former planting of a pending cut.
    private void readSourceGuard(
        Palette palette, int index, ForestCell cell, boolean allowsPlanting) {
      var predecessor = palette.sourceStates.get(index);
      if (WaterBodies.SOURCE.equals(predecessor)) return;
      if (!allowsPlanting) throw invalid("a source guard predecessor is not a water source");
      if (predecessor == null) {
        if (version >= LAYERED_CLAIM_GUARDS_VERSION) return;
        throw invalid("invalid source guard predecessor");
      }
      plantingGuards.put(cell, predecessor);
    }
  }

  /// The checksum ends the payload, and record counts address only bytes before it.
  private static ByteBuffer verifiedBody(ByteBuffer solved) {
    var data = solved.slice().order(ByteOrder.BIG_ENDIAN);
    if (data.remaining() < WORD) throw invalid("missing checksum");
    int end = data.limit() - WORD;
    int expected = data.getInt(end);
    data.limit(end);
    var crc = new CRC32();
    crc.update(data.duplicate());
    if (expected != (int) crc.getValue()) throw invalid("checksum mismatch");
    return data;
  }

  /// Uniform rows write between their tops. Layered rows claim the cut and each material run.
  private static void readColumns(
      ByteBuffer data, int version, Palette palette, AcceptedFootprint footprint, Evidence parsed) {
    boolean uniform = version == UNIFORM_VERSION;
    boolean hasOpenings = version >= LAYERED_OPENINGS_VERSION;
    int words = uniform ? 5 : hasOpenings ? 7 : 6;
    int columns = count(data, words * WORD);
    long previous = 0;
    for (int row = 0; row < columns; row++) {
      long key = Ground.key(data.getInt(), data.getInt());
      if (row != 0 && key <= previous) throw invalid("columns are out of order or repeated");
      previous = key;
      int intact = data.getInt();
      int target = data.getInt();
      if (uniform) {
        palette.index(data);
        if (intact != target)
          footprint.claim(key, Math.min(intact, target) + 1, Math.max(intact, target));
      } else {
        data.getInt(); // Face mask
        if (target < intact) {
          if (version >= LAYERED_EXACT_VERSION) parsed.cuts.put(key, new Cut(target + 1, intact));
        }
        if (hasOpenings) readOpening(data);
        claimCut(data, version, footprint, key, new Cut(target + 1, intact));
        readRuns(data, palette, footprint, key);
      }
    }
  }

  private static void readOpening(ByteBuffer data) {
    int openings = data.getInt();
    if (openings < 0 || openings > 1) throw invalid("invalid opening count");
    if (openings == 1) {
      int low = data.getInt();
      int high = data.getInt();
      if (low > high) throw invalid("reversed opening");
    }
  }

  /// Claims a column's cut, where it has one, apart from the gaps that a version 9 column keeps
  /// open. The cut writes nothing there. A gap in the fill lies above the cut's range.
  private static void claimCut(
      ByteBuffer data, int version, AcceptedFootprint footprint, long key, Cut cut) {
    long next = cut.low;
    int gaps = version >= LAYERED_KEPT_OPEN_VERSION ? count(data, 2 * WORD) : 0;
    long previousHigh = (long) Integer.MIN_VALUE - 1;
    for (; gaps > 0; gaps--) {
      int low = data.getInt();
      int high = data.getInt();
      if (low > high || low <= previousHigh) throw invalid("kept open gaps are out of order");
      previousHigh = high;
      if (next <= cut.high && low > next) {
        footprint.claim(key, (int) next, Math.min(low - 1, cut.high));
      }
      next = Math.max(next, (long) high + 1);
    }
    if (next <= cut.high) footprint.claim(key, (int) next, cut.high);
  }

  private static void readRuns(
      ByteBuffer data, Palette palette, AcceptedFootprint footprint, long key) {
    long previousHigh = (long) Integer.MIN_VALUE - 1;
    for (int rows = count(data, 3 * WORD); rows > 0; rows--) {
      int low = data.getInt();
      int high = data.getInt();
      palette.index(data);
      if (low > high) throw invalid("reversed material run");
      if (low <= previousHigh) throw invalid("material runs are out of order or overlap");
      footprint.claim(key, low, high);
      previousHigh = high;
    }
  }

  /// Restorations and source guards confer no authorship. Planting provenance requires exact
  /// placements from v3 onward because the legacy uniform writer accepts arbitrary edits.
  private enum ExactSection {
    WATER_GUARDS(1, false),
    SOURCE_GUARDS(1, false),
    UNIFORM_CLEARS(0, true),
    CLEARS(1, true),
    PLACEMENTS(1, true),
    RESTORATIONS(2, false);

    private final int paletteReferences;
    private final boolean authored;

    ExactSection(int paletteReferences, boolean authored) {
      this.paletteReferences = paletteReferences;
      this.authored = authored;
    }
  }

  private static void readExactCells(
      ByteBuffer data,
      Palette palette,
      ExactSection section,
      AcceptedFootprint footprint,
      Evidence parsed) {
    ForestCell previous = null;
    for (int cells = count(data, (3 + section.paletteReferences) * WORD); cells > 0; cells--) {
      int x = data.getInt();
      int z = data.getInt();
      int y = data.getInt();
      var cell = new ForestCell(x, y, z);
      if (previous != null && previous.compareTo(cell) >= 0) {
        throw invalid("cells in " + section + " are out of order or repeated");
      }
      previous = cell;
      if (parsed.version == LAYERED_PLANTING_GUARDS_VERSION
          && section != ExactSection.SOURCE_GUARDS
          && parsed.plantingGuards.containsKey(cell)) {
        throw invalid("a planting guard overlaps an exact edit");
      }
      if (section.authored) footprint.claim(Ground.key(x, z), y, y);
      for (int reference = 0; reference < section.paletteReferences; reference++) {
        parsed.note(section, palette, palette.index(data), cell);
      }
    }
  }

  private record Palette(
      int size, Map<Integer, String> barePlants, Map<Integer, BlockState> sourceStates) {
    int index(ByteBuffer data) {
      int index = data.getInt();
      if (index < 0 || index >= size) throw invalid("material index out of range");
      return index;
    }
  }

  /// Preserve indexes and validate the wire tokens without materializing unrelated block states.
  private static Palette readPalette(ByteBuffer data, int version) {
    int states = count(data, 6);
    var barePlants = new HashMap<Integer, String>();
    var sourceStates = new HashMap<Integer, BlockState>();
    for (int i = 0; i < states; i++) {
      String block = token(data);
      int propertyCount = count(data, 4);
      if (version >= LAYERED_EXACT_VERSION && propertyCount == 0 && Forest.organism(block)) {
        barePlants.put(i, block);
      }
      var guardable = guardable(version, block);
      var properties = readProperties(data, propertyCount, guardable != Guardable.NO);
      if (guardable != Guardable.NO) {
        var state = new BlockState(block, properties);
        if (guardable.admits(state)) sourceStates.put(i, state);
      }
    }
    return new Palette(states, barePlants, sourceStates);
  }

  /// Which states of a block a source guard can name as evidence.
  private enum Guardable {
    NO,
    WATER_SOURCE,
    TREE,
    PLANT;

    private boolean admits(BlockState state) {
      return switch (this) {
        case NO -> false;
        case WATER_SOURCE -> WaterBodies.SOURCE.equals(state);
        case TREE -> !state.properties().isEmpty();
        // A guard of a replanted grass or flower names a state without properties.
        case PLANT -> true;
      };
    }
  }

  private static Guardable guardable(int version, String block) {
    if (WaterBodies.SOURCE.block().equals(block)) {
      return version >= LAYERED_SOURCE_GUARDS_VERSION ? Guardable.WATER_SOURCE : Guardable.NO;
    }
    if (Forest.vanillaTreeBlock(block)) {
      return version >= LAYERED_PLANTING_GUARDS_VERSION ? Guardable.TREE : Guardable.NO;
    }
    return version >= LAYERED_CLAIM_GUARDS_VERSION && Forest.organism(block)
        ? Guardable.PLANT
        : Guardable.NO;
  }

  private static Map<String, String> readProperties(ByteBuffer data, int count, boolean keep) {
    Map<String, String> properties = keep ? new HashMap<>() : Map.of();
    String previous = "";
    for (int property = 0; property < count; property++) {
      String key = token(data);
      if (previous.compareTo(key) >= 0) {
        throw invalid("palette properties are out of order or repeated");
      }
      String value = token(data);
      if (keep) properties.put(key, value);
      previous = key;
    }
    return properties;
  }

  private static String token(ByteBuffer data) {
    int length = Byte.toUnsignedInt(data.get());
    if (length == 0) throw invalid("empty palette token");
    var token = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      int character = Byte.toUnsignedInt(data.get());
      if (!SolvedWriter.isAsciiTokenCharacter(character)) throw invalid("invalid palette token");
      token.append((char) character);
    }
    return token.toString();
  }

  private static int count(ByteBuffer data, int width) {
    int count = data.getInt();
    checkCount(data, count, width);
    return count;
  }

  private static void skip(ByteBuffer data, int count, int width) {
    checkCount(data, count, width);
    data.position(data.position() + count * width);
  }

  private static void checkCount(ByteBuffer data, int count, int width) {
    if (count < 0 || count > data.remaining() / width) throw invalid("invalid record count");
  }

  private static IllegalArgumentException invalid(String reason) {
    return IntactGround.invalid("paired solved footprint: " + reason);
  }
}
