package earthworks.authoring;

import static earthworks.authoring.SolvedWriter.isAsciiTokenCharacter;
import static earthworks.authoring.SolvedWriter.writeAsciiToken;

import java.io.ByteArrayOutputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;

/// Job-local original ground and former writes; encoding never changes accepted history. The store
/// also records the ground this solve surveyed, so Studio can follow the solver's slopes from it.
final class IntactGround {
  private static final int MAGIC = 0x41454753;
  // V6 extends each v5 write with an applied palette index, or -1 for absent evidence.
  private static final int APPLIED_WRITES_VERSION = 6;
  private static final int EXACT_WRITES_VERSION = 5;
  private static final int COMPLETE_SURVEY_VERSION = 4;
  private static final int TOPS_ONLY_VERSION = 3;
  private static final int SURVEYLESS_VERSION = 2;
  private static final int TOP_ONLY_BYTES = 3 * Integer.BYTES;
  private static final int SURVEY_COLUMN_BYTES = 4 * Integer.BYTES + 1;
  private static final int DIGEST_BYTES = 32;
  private static final int MIN_STATE_BYTES = 6;
  private static final int MIN_PROPERTY_BYTES = 4;
  private static final int MIN_COLUMN_BYTES = 30;
  private static final int RUN_BYTES = 8;
  private static final int MIN_LEGACY_WRITE_BYTES = 6;
  private static final int EXACT_WRITE_BYTES = 3 * Integer.BYTES;
  private static final int APPLIED_WRITE_BYTES = 4 * Integer.BYTES;
  private static final int NO_APPLIED_STATE = -1;

  /// A run of identical original states through the given inclusive elevation.
  record Run(int through, BlockState state) {}

  /// An authored target, its captured predecessor and any separately predicted plan state.
  ///
  /// A restored leaf can have its original state as the target and still be applied at a different
  /// distance. Only the exact prediction is evidence of that applied state.
  record Write(BlockState target, BlockState witnessed, Optional<BlockState> applied) {
    Write(BlockState target, BlockState witnessed) {
      this(target, witnessed, Optional.empty());
    }

    Write {
      if (applied.isPresent() && !target.block().equals(applied.orElseThrow().block())) {
        throw invalid("applied state changes the target block ID");
      }
    }

    Write withApplied(BlockState state) {
      return new Write(target, witnessed, Optional.of(state));
    }

    /// Legacy stores know only the target ID. The writer used defaults except for water sources.
    static BlockState legacyTarget(String id) {
      return WaterBodies.SOURCE.block().equals(id)
          ? WaterBodies.SOURCE
          : new BlockState(id, Map.of());
    }

    /// A legacy entry already implies the intact state, so it needs no separate reference to it.
    boolean needsExactEncoding(BlockState original) {
      if (!witnessed.equals(original)) return true;
      if (WaterBodies.SOURCE.block().equals(target.block())) {
        return !WaterBodies.SOURCE.equals(target);
      }
      return !target.properties().isEmpty();
    }
  }

  /// Pairs original runs with reviewed writes ordered by increasing world Y.
  ///
  /// Runs start implicitly at `minY`; their inclusive ends strictly increase through `maxY`.
  /// Adjacent runs never repeat a state. Only elevations in the write footprint have a saved
  /// original for replay. Other elevations are context from the capture that created the column. A
  /// retired cell's target is its original state; its witness records whether restoration is
  /// pending, while its applied state accounts for plan derivation.
  record Column(List<Run> runs, NavigableMap<Integer, Write> writes) {
    Column {
      runs = List.copyOf(runs);
    }

    /// Finds the first run whose inclusive end is at or above the requested elevation.
    BlockState original(int y) {
      return runs.get(runAt(y)).state();
    }

    private int runAt(int y) {
      int lower = 0;
      int upper = runs.size() - 1;
      while (lower < upper) {
        int middle = (lower + upper) >>> 1;
        if (runs.get(middle).through() < y) {
          lower = middle + 1;
        } else {
          upper = middle;
        }
      }
      return lower;
    }

    /// Saves the exact state at a newly written elevation and keeps adjacent runs canonical.
    Column withOriginal(int minY, int y, BlockState state) {
      int index = runAt(y);
      var run = runs.get(index);
      if (run.state().equals(state)) {
        return this;
      }

      var updated = new ArrayList<>(runs.subList(0, index));
      int startY = index == 0 ? minY : runs.get(index - 1).through() + 1;
      if (startY < y) {
        appendRun(updated, new Run(y - 1, run.state()));
      }
      appendRun(updated, new Run(y, state));
      if (y < run.through()) {
        appendRun(updated, run);
      }
      for (var following : runs.subList(index + 1, runs.size())) {
        appendRun(updated, following);
      }
      return new Column(updated, writes);
    }

    /// A new original can join either neighbouring run or both.
    private static void appendRun(List<Run> runs, Run run) {
      if (!runs.isEmpty() && runs.getLast().state().equals(run.state())) {
        runs.set(runs.size() - 1, run);
      } else {
        runs.add(run);
      }
    }
  }

  final int minY;
  final int maxY;
  // Ground.key packs signed (x, z) order into the natural order of a long.
  final NavigableMap<Long, Column> columns = new TreeMap<>();

  /// Pre-grade surface and shore inputs, separate from original cell states and former writes.
  record SurveyColumn(int intact, int candidate, boolean wet, boolean terracePin) {}

  final NavigableMap<Long, SurveyColumn> survey = new TreeMap<>();

  /// A store covers a nonempty vertical interval whose complete height fits one signed count.
  IntactGround(int minY, int maxY) {
    if (maxY < minY || (long) maxY - minY >= Integer.MAX_VALUE) {
      throw invalid("height range");
    }
    this.minY = minY;
    this.maxY = maxY;
  }

  static IllegalArgumentException invalid(String reason) {
    return new IllegalArgumentException("intact-ground store: " + reason);
  }

  /// A store that passes its checksum and still cannot be loaded here. Every other failure to
  /// decode one is damage. Each cause asks something different of the builder.
  static final class Unusable extends IllegalArgumentException {
    enum Cause {
      LATER_VERSION,
      OTHER_PAYLOAD,
      OTHER_HEIGHTS
    }

    private static final long serialVersionUID = 1L;
    final Cause cause;

    private Unusable(Cause cause, String reason) {
      super(invalid(reason).getMessage());
      this.cause = cause;
    }
  }

  /// Hashes the remaining solved payload bytes without changing the buffer position.
  static byte[] digest(ByteBuffer payload) {
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      hash.update(payload.duplicate());
      return hash.digest();
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /// Replays only previously authored elevations; other cells must come from the current capture.
  String block(int x, int y, int z, WorldView current) {
    return saved(x, y, z).map(BlockState::block).orElseGet(() -> current.block(x, y, z));
  }

  /// The saved original of a tracked cell.
  Optional<BlockState> saved(int x, int y, int z) {
    var column = columns.get(Ground.key(x, z));
    return column != null && column.writes().containsKey(y)
        ? Optional.of(column.original(y))
        : Optional.empty();
  }

  /// Replaces the stored survey with the complete column inputs to this solve's final grading.
  void surveyed(Ground ground, int[] candidate, BitSet terracePins) {
    survey.clear();
    for (int column = 0; column < ground.columnCount; column++) {
      survey.put(
          Ground.key(ground.worldX[column], ground.worldZ[column]),
          new SurveyColumn(
              ground.intactTopY[column],
              candidate[column],
              ground.wet[column],
              terracePins.get(column)));
    }
  }

  /// Binds canonical history to the new payload rather than to mutable site state.
  ByteBuffer encode(ByteBuffer solved) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var crc = new CRC32();
    var output = new DataOutputStream(new CheckedOutputStream(bytes, crc));
    int version = writeVersion();
    output.writeInt(MAGIC);
    output.writeByte(version);
    output.write(digest(solved));
    output.writeInt(minY);
    output.writeInt(maxY);
    writeSurvey(output);

    var palette = palette(version);
    writePalette(output, palette);
    writeColumns(output, palette, version);

    // The stored checksum does not include its own bytes.
    new DataOutputStream(bytes).writeInt((int) crc.getValue());
    return ByteBuffer.wrap(bytes.toByteArray()).asReadOnlyBuffer();
  }

  /// Preserves earlier layouts whenever they can represent all the evidence.
  private int writeVersion() {
    int version = COMPLETE_SURVEY_VERSION;
    for (var column : columns.values()) {
      for (var entry : column.writes().entrySet()) {
        var write = entry.getValue();
        if (write.applied().isPresent()) {
          return APPLIED_WRITES_VERSION;
        }
        if (version == COMPLETE_SURVEY_VERSION
            && write.needsExactEncoding(column.original(entry.getKey()))) {
          version = EXACT_WRITES_VERSION;
        }
      }
    }
    return version;
  }

  /// First use follows each column's original runs, then its exact writes in elevation order.
  private Map<BlockState, Integer> palette(int version) {
    var palette = new LinkedHashMap<BlockState, Integer>();
    for (var column : columns.values()) {
      for (var run : column.runs()) {
        palette.computeIfAbsent(run.state(), _ -> palette.size());
      }
      if (version >= EXACT_WRITES_VERSION) {
        for (var write : column.writes().values()) {
          palette.computeIfAbsent(write.target(), _ -> palette.size());
          palette.computeIfAbsent(write.witnessed(), _ -> palette.size());
          write.applied().ifPresent(state -> palette.computeIfAbsent(state, _ -> palette.size()));
        }
      }
    }
    return palette;
  }

  /// Writes the column inputs in signed (x, z) order.
  private void writeSurvey(DataOutput output) throws IOException {
    output.writeInt(survey.size());
    for (var entry : survey.entrySet()) {
      long key = entry.getKey();
      output.writeInt((int) (key >> 32));
      output.writeInt((int) key ^ Integer.MIN_VALUE);
      var column = entry.getValue();
      output.writeInt(column.intact());
      output.writeInt(column.candidate());
      output.writeByte((column.wet() ? 1 : 0) | (column.terracePin() ? 2 : 0));
    }
  }

  /// Writes states in first-use order, using the block state's canonical property order.
  private static void writePalette(DataOutput output, Map<BlockState, Integer> palette)
      throws IOException {
    output.writeInt(palette.size());
    for (var state : palette.keySet()) {
      writeAsciiToken(output, state.block(), "intact-ground store palette block ID");
      output.writeInt(state.properties().size());
      for (var property : state.properties().entrySet()) {
        writeAsciiToken(output, property.getKey(), "intact-ground store palette property key");
        writeAsciiToken(output, property.getValue(), "intact-ground store palette property value");
      }
    }
  }

  /// Writes sorted columns and reviewed writes, encoding the complete original runs as lengths.
  private void writeColumns(DataOutput output, Map<BlockState, Integer> palette, int version)
      throws IOException {
    output.writeInt(columns.size());
    for (var entry : columns.entrySet()) {
      long key = entry.getKey();
      output.writeInt((int) (key >> 32));
      output.writeInt((int) key ^ Integer.MIN_VALUE);
      var column = entry.getValue();
      output.writeInt(column.runs().size());

      long start = minY;
      for (var run : column.runs()) {
        output.writeInt((int) (run.through() - start + 1));
        output.writeInt(SolvedWriter.paletteIndex(palette, run.state()));
        start = (long) run.through() + 1;
      }
      output.writeInt(column.writes().size());
      for (var cell : column.writes().entrySet()) {
        output.writeInt(cell.getKey());
        var write = cell.getValue();
        writeStates(output, palette, version, write);
      }
    }
  }

  /// Exact writes refer to states in the same order in which they add them to the palette.
  private static void writeStates(
      DataOutput output, Map<BlockState, Integer> palette, int version, Write write)
      throws IOException {
    if (version < EXACT_WRITES_VERSION) {
      writeAsciiToken(output, write.target().block(), "intact-ground store former target ID");
      return;
    }
    output.writeInt(SolvedWriter.paletteIndex(palette, write.target()));
    output.writeInt(SolvedWriter.paletteIndex(palette, write.witnessed()));
    if (version >= APPLIED_WRITES_VERSION) {
      output.writeInt(write.applied().map(palette::get).orElse(NO_APPLIED_STATE));
    }
  }

  /// Reads history only after checking its checksum, payload digest and height interval.
  static IntactGround decode(ByteBuffer input, ByteBuffer solved, int minY, int maxY) {
    return decode(input, Optional.of(solved), minY, maxY);
  }

  /// Reads history beside a payload that cannot be read, so the digest that binds the two is not
  /// compared. The checksum, the version and the height interval still are.
  static IntactGround decodeWithoutDigest(ByteBuffer input, int minY, int maxY) {
    return decode(input, Optional.empty(), minY, maxY);
  }

  private static IntactGround decode(
      ByteBuffer input, Optional<ByteBuffer> solved, int minY, int maxY) {
    var data = verifiedPayload(input);
    try {
      int version = readHeader(data, solved, minY, maxY);
      var result = new IntactGround(minY, maxY);
      if (version >= TOPS_ONLY_VERSION) {
        result.readSurvey(data, version);
      }
      var palette = new PaletteReader(readPalette(data));
      result.readColumns(data, palette, version);
      if (palette.hasUnusedStates()) {
        throw invalid("unused states in the state palette");
      }
      if (data.hasRemaining()) {
        throw invalid(data.remaining() + " trailing bytes after the column section");
      }
      return result;
    } catch (BufferUnderflowException truncated) {
      throw invalid("truncated payload at byte " + data.position());
    }
  }

  /// Checks the checksum before trusting any decoded lengths and leaves the input untouched.
  private static ByteBuffer verifiedPayload(ByteBuffer input) {
    var data = input.slice().order(ByteOrder.BIG_ENDIAN);
    if (data.remaining() < Integer.BYTES) {
      throw invalid("truncated");
    }
    int checksumOffset = data.limit() - Integer.BYTES;
    int checksum = data.getInt(checksumOffset);
    data.limit(checksumOffset);

    var crc = new CRC32();
    crc.update(data.duplicate());
    if ((int) crc.getValue() != checksum) {
      throw invalid("checksum");
    }
    return data;
  }

  /// The directory owns the file. Its contents bind only to the accepted payload and height range.
  private static int readHeader(ByteBuffer data, Optional<ByteBuffer> solved, int minY, int maxY) {
    if (data.getInt() != MAGIC) {
      throw invalid("unsupported header");
    }
    int version = Byte.toUnsignedInt(data.get());
    if (version > APPLIED_WRITES_VERSION) {
      throw new Unusable(Unusable.Cause.LATER_VERSION, "version " + version);
    }
    if (version < SURVEYLESS_VERSION) {
      throw invalid("unsupported header");
    }

    var hash = new byte[DIGEST_BYTES];
    data.get(hash);
    if (solved.isPresent() && !Arrays.equals(hash, digest(solved.get()))) {
      throw new Unusable(Unusable.Cause.OTHER_PAYLOAD, "does not match solved file");
    }
    if (data.getInt() != minY || data.getInt() != maxY) {
      throw new Unusable(Unusable.Cause.OTHER_HEIGHTS, "height interval changed");
    }
    return version;
  }

  /// Rejects repeated states and properties that are not strictly ordered by ASCII key.
  private static List<BlockState> readPalette(ByteBuffer data) {
    var states = new ArrayList<BlockState>();
    var seen = new HashSet<BlockState>();
    for (int remaining = readCount(data, MIN_STATE_BYTES, "palette state");
        remaining > 0;
        remaining--) {
      String block = readToken(data, "palette block ID");
      var properties = new TreeMap<String, String>();
      String previous = "";
      for (int count = readCount(data, MIN_PROPERTY_BYTES, "palette property");
          count > 0;
          count--) {
        String key = readToken(data, "palette property key");
        // The validated alphabet is ASCII: byte, code-point and Java string order agree.
        if (previous.compareTo(key) >= 0) {
          throw invalid(
              "palette properties for "
                  + block
                  + " must strictly increase: "
                  + previous
                  + " followed by "
                  + key);
        }
        properties.put(key, readToken(data, "palette property value"));
        previous = key;
      }

      var state = new BlockState(block, properties);
      if (!seen.add(state)) {
        throw invalid("duplicate palette entry");
      }
      states.add(state);
    }
    return states;
  }

  /// Checks first-use order across columns without walking the palette again.
  private static final class PaletteReader {
    private final List<BlockState> states;
    private int firstUnused;

    PaletteReader(List<BlockState> states) {
      this.states = states;
    }

    /// A reference may reuse a state or introduce exactly the next palette entry, never skip one.
    BlockState use(int index) {
      if (index < 0 || index >= states.size()) {
        throw invalid(
            "palette index " + index + " outside palette of " + states.size() + " states");
      }
      if (index > firstUnused) {
        throw invalid("palette index " + index + " skips first-use index " + firstUnused);
      }
      if (index == firstUnused) {
        firstUnused++;
      }
      return states.get(index);
    }

    boolean hasUnusedStates() {
      return firstUnused != states.size();
    }
  }

  /// Reads strictly increasing column keys followed by their full original states and footprint.
  private void readColumns(ByteBuffer data, PaletteReader palette, int version) {
    long previous = 0;
    int count = readCount(data, MIN_COLUMN_BYTES, "column");
    for (int i = 0; i < count; i++) {
      int x = data.getInt();
      int z = data.getInt();
      long key = Ground.key(x, z);
      if (i > 0 && key <= previous) {
        throw invalid(
            "column keys must strictly increase in (x, z) order; got (" + x + ", " + z + ")");
      }
      previous = key;
      try {
        var column = new Column(readRuns(data, palette), new TreeMap<>());
        readWrites(data, palette, column, version);
        columns.put(key, column);
      } catch (BufferUnderflowException truncated) {
        throw invalid(
            "truncated data at byte " + data.position() + " in column (" + x + ", " + z + ")");
      } catch (IllegalArgumentException malformed) {
        throw new IllegalArgumentException(
            malformed.getMessage() + " in column (" + x + ", " + z + ")", malformed);
      }
    }
  }

  /// Requires positive, distinct adjacent runs that cover exactly the entire height interval.
  private List<Run> readRuns(ByteBuffer data, PaletteReader palette) {
    var runs = new ArrayList<Run>();
    long nextY = minY;
    long endY = (long) maxY + 1;
    int previous = -1;
    for (int remaining = readCount(data, RUN_BYTES, "original run"); remaining > 0; remaining--) {
      int length = data.getInt();
      int index = data.getInt();
      if (length <= 0 || length > endY - nextY) {
        throw invalid(
            "original run length "
                + length
                + " at Y "
                + nextY
                + " must be in [1, "
                + (endY - nextY)
                + "]");
      }

      BlockState state = palette.use(index);
      if (index == previous) {
        throw invalid("adjacent original runs repeat palette index " + index + " at Y " + nextY);
      }
      nextY += length;
      runs.add(new Run((int) (nextY - 1), state));
      previous = index;
    }
    if (nextY != endY) {
      throw invalid("original runs stop at Y " + (nextY - 1) + ", expected through Y " + maxY);
    }
    return runs;
  }

  /// Requires a nonempty footprint with one reviewed write per elevation.
  private void readWrites(ByteBuffer data, PaletteReader palette, Column column, int version) {
    var writes = column.writes();
    int entryBytes =
        switch (version) {
          case APPLIED_WRITES_VERSION -> APPLIED_WRITE_BYTES;
          case EXACT_WRITES_VERSION -> EXACT_WRITE_BYTES;
          default -> MIN_LEGACY_WRITE_BYTES;
        };
    int count = readCount(data, entryBytes, "former target");
    if (count == 0) {
      throw invalid("empty former-target footprint");
    }
    for (int remaining = count; remaining > 0; remaining--) {
      int y = data.getInt();
      if (y < minY || y > maxY) {
        throw invalid("former target Y " + y + " outside [" + minY + ", " + maxY + "]");
      }
      if (!writes.isEmpty() && y <= writes.lastKey()) {
        throw invalid("former target elevations must strictly increase; got Y " + y);
      }
      // A legacy entry without an exact witness only supplies the intact state.
      var write =
          version < EXACT_WRITES_VERSION
              ? new Write(
                  Write.legacyTarget(readToken(data, "former target ID")), column.original(y))
              : readExactWrite(data, palette, version);
      writes.put(y, write);
    }
  }

  /// Exact writes before v6 carry no separate evidence of the applied state.
  private static Write readExactWrite(ByteBuffer data, PaletteReader palette, int version) {
    var target = palette.use(data.getInt());
    var witnessed = palette.use(data.getInt());
    int applied = version >= APPLIED_WRITES_VERSION ? data.getInt() : NO_APPLIED_STATE;
    return applied == NO_APPLIED_STATE
        ? new Write(target, witnessed)
        : new Write(target, witnessed, Optional.of(palette.use(applied)));
  }

  /// Reads strictly increasing surveyed columns whose intact heights lie inside the height range.
  private void readSurvey(ByteBuffer data, int version) {
    long previous = 0;
    boolean complete = version >= COMPLETE_SURVEY_VERSION;
    int count = readCount(data, complete ? SURVEY_COLUMN_BYTES : TOP_ONLY_BYTES, "surveyed column");
    for (int i = 0; i < count; i++) {
      int x = data.getInt();
      int z = data.getInt();
      int intactTopY = data.getInt();
      long key = Ground.key(x, z);
      if (i > 0 && key <= previous) {
        throw invalid(
            "surveyed columns must strictly increase in (x, z) order; got (" + x + ", " + z + ")");
      }
      if (intactTopY < minY || intactTopY > maxY) {
        throw invalid(
            "surveyed column ("
                + x
                + ", "
                + z
                + ") has intact Y "
                + intactTopY
                + " outside the height range");
      }
      previous = key;
      int candidate = complete ? data.getInt() : intactTopY;
      int flags = complete ? data.get() : 0;
      if ((flags & ~3) != 0) throw invalid("invalid surveyed column flags");
      survey.put(key, new SurveyColumn(intactTopY, candidate, (flags & 1) != 0, (flags & 2) != 0));
    }
  }

  /// Checks that at least the minimum encoded size of every entry fits before decoding.
  private static int readCount(ByteBuffer data, int minimumEntryBytes, String section) {
    int count = data.getInt();
    int maximum = data.remaining() / minimumEntryBytes;
    if (count < 0 || count > maximum) {
      throw invalid(
          section
              + " count "
              + count
              + " outside [0, "
              + maximum
              + "] at byte "
              + (data.position() - Integer.BYTES));
    }
    return count;
  }

  /// Reads a resource token without accepting characters outside the on-disk alphabet.
  private static String readToken(ByteBuffer data, String section) {
    int offset = data.position();
    int length = Byte.toUnsignedInt(data.get());
    if (length == 0 || length > data.remaining()) {
      throw invalid(section + " token length " + length + " is invalid at byte " + offset);
    }
    var characters = new byte[length];
    data.get(characters);
    for (byte character : characters) {
      if (!isAsciiTokenCharacter(character)) {
        throw invalid(section + " contains a non-resource token at byte " + offset);
      }
    }
    return new String(characters, StandardCharsets.US_ASCII);
  }
}
