package earthworks.authoring;

import static earthworks.authoring.SolvedWriter.AEWS_MAGIC;
import static earthworks.authoring.SolvedWriter.DIGEST_BYTES;
import static earthworks.authoring.SolvedWriter.LAYERED_EXACT_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_OPENINGS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_RESTORATIONS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_SOURCE_GUARDS_VERSION;
import static earthworks.authoring.SolvedWriter.UNIFORM_VERSION;

import earthworks.authoring.Forest.ForestCell;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32;

/// Reads the authored footprint and bare tree placements from the payload paired with accepted
/// ground. The ground stores the payload digest, so replay can use this evidence after the design
/// changes.
final class AcceptedSolution {
  private static final int WORD = Integer.BYTES;

  private final ByteBuffer payload;
  private Map<ForestCell, String> plantings;

  AcceptedSolution(ByteBuffer payload) {
    this.payload = payload.asReadOnlyBuffer();
  }

  /// Releases legacy no-ops before the survey can substitute any of their saved originals.
  void releaseCompletedRetirements(IntactGround ground) {
    var footprint = AcceptedFootprint.retirementCandidates(ground);
    if (!footprint.isEmpty()) {
      plantings = read(footprint);
      footprint.releaseUnclaimed(ground);
    }
  }

  /// Placement evidence is optional. A failure here leaves ordinary exact history checks in force.
  Map<ForestCell, String> plantingPlacements() {
    if (plantings == null) {
      try {
        plantings = read(AcceptedFootprint.NONE);
      } catch (IllegalArgumentException unreadable) {
        plantings = Map.of();
      }
    }
    return plantings;
  }

  /// All sections must be readable before either caller can use any of the evidence.
  private Map<ForestCell, String> read(AcceptedFootprint footprint) {
    var data = verifiedBody(payload);
    try {
      if (data.getInt() != AEWS_MAGIC) throw invalid("unknown header");
      int version = Byte.toUnsignedInt(data.get());
      if (version < UNIFORM_VERSION || version > LAYERED_SOURCE_GUARDS_VERSION) {
        throw invalid("unknown version " + version);
      }
      skip(data, 1, DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      var palette = readPalette(data, version >= LAYERED_EXACT_VERSION);
      var placements = new HashMap<ForestCell, String>();

      if (version == LAYERED_SOURCE_GUARDS_VERSION) {
        readExactCells(data, palette, ExactSection.SOURCE_GUARDS, footprint, placements);
      }
      readColumns(data, version, palette, footprint);
      if (version == UNIFORM_VERSION || version >= LAYERED_EXACT_VERSION) {
        var clears = version == UNIFORM_VERSION ? ExactSection.UNIFORM_CLEARS : ExactSection.CLEARS;
        readExactCells(data, palette, clears, footprint, placements);
        readExactCells(data, palette, ExactSection.PLACEMENTS, footprint, placements);
      }
      if (version >= LAYERED_RESTORATIONS_VERSION) {
        readExactCells(data, palette, ExactSection.RESTORATIONS, footprint, placements);
      }
      if (data.hasRemaining()) throw invalid("trailing data");
      return Map.copyOf(placements);
    } catch (BufferUnderflowException truncated) {
      throw invalid("truncated data");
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
      ByteBuffer data, int version, Palette palette, AcceptedFootprint footprint) {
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
        if (target < intact) footprint.claim(key, target + 1, intact);
        if (hasOpenings) readOpening(data);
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
      Map<ForestCell, String> placements) {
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
      if (section.authored) footprint.claim(Ground.key(x, z), y, y);
      for (int reference = 0; reference < section.paletteReferences; reference++) {
        int index = palette.index(data);
        if (section == ExactSection.PLACEMENTS) {
          String block = palette.bareTrees.get(index);
          if (block != null) placements.put(cell, block);
        }
      }
    }
  }

  private record Palette(int size, Map<Integer, String> bareTrees) {
    int index(ByteBuffer data) {
      int index = data.getInt();
      if (index < 0 || index >= size) throw invalid("material index out of range");
      return index;
    }
  }

  /// Preserve indexes and validate the wire tokens without materializing unrelated block states.
  private static Palette readPalette(ByteBuffer data, boolean collectTrees) {
    int states = count(data, 6);
    var bareTrees = new HashMap<Integer, String>();
    for (int i = 0; i < states; i++) {
      String block = token(data);
      int properties = count(data, 4);
      if (collectTrees && properties == 0 && Forest.vanillaTreeBlock(block)) {
        bareTrees.put(i, block);
      }
      String previous = "";
      for (int property = 0; property < properties; property++) {
        String key = token(data);
        if (previous.compareTo(key) >= 0)
          throw invalid("palette properties are out of order or repeated");
        token(data);
        previous = key;
      }
    }
    return new Palette(states, bareTrees);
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
