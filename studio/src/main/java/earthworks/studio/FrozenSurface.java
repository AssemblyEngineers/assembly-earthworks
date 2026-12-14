package earthworks.studio;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.zip.CRC32;

/// Heights recorded in a frozen solution. Exact vegetation and material writes are not earth
/// volume. `content` fingerprints everything the solution writes (materials, faces and plants as
/// well as heights) but not the design inputs it was made from, so two solves of different designs
/// with the same result share it. It is empty for a surface not read from a file.
record FrozenSurface(List<Column> columns, long cut, long fill, String content, ExactEdits exact) {
  record ExactEdits(CellLocations cleared, CellLocations placed, CellLocations restored) {
    static final ExactEdits NONE =
        new ExactEdits(CellLocations.EMPTY, CellLocations.EMPTY, CellLocations.EMPTY);
  }

  /// A band of cells expressed as vertex heights, with an exclusive upper bound.
  record Band(long from, long to) {
    long size() {
      return to - from;
    }

    long overlap(Band other) {
      return Math.max(0, Math.min(to, other.to) - Math.max(from, other.from));
    }
  }

  /// Intact and target heights are inclusive top solid Y. An opening ends below the target cell.
  record Column(int x, int z, int intact, int target, Optional<Band> opening) {
    Column(int x, int z, int intact, int target) {
      this(x, z, intact, target, Optional.empty());
    }

    boolean cutting() {
      return intact > target;
    }

    /// The opening can clip the bottom of the fill or split it in two. Cuts lie above it.
    List<Band> displacement() {
      if (intact == target) return List.of();
      long from = (long) Math.min(intact, target) + 1;
      long to = (long) Math.max(intact, target) + 1;
      var gap = opening.orElse(null);
      if (gap == null || gap.to() <= from) return List.of(new Band(from, to));
      var above = new Band(gap.to(), to);
      return gap.from() <= from ? List.of(above) : List.of(new Band(from, gap.from()), above);
    }
  }

  FrozenSurface(List<Column> columns, long cut, long fill) {
    this(columns, cut, fill, "", ExactEdits.NONE);
  }

  private static final byte[] ENVELOPE = "AEJOBDAT".getBytes(StandardCharsets.US_ASCII);
  private static final int AEWS = 0x41455753;
  private static final int DIGEST_BYTES = 32;
  private static final int MATERIAL_INTERVAL_BYTES = 3 * Integer.BYTES;

  /// Exact cell edits follow the height columns. An opening changes the column header even when its
  /// opening count is zero.
  private enum Layout {
    UNIFORM(5),
    LAYERED(6),
    LAYERED_WITH_VEGETATION(6),
    LAYERED_WITH_OPENINGS(7),
    LAYERED_WITH_RESTORATIONS(7),
    LAYERED_WITH_SOURCE_GUARDS(7);
    final int columnBytes;

    Layout(int columnWords) {
      columnBytes = columnWords * Integer.BYTES;
    }

    boolean hasOpenings() {
      return this == LAYERED_WITH_OPENINGS || hasRestorations();
    }

    private boolean hasRestorations() {
      return this == LAYERED_WITH_RESTORATIONS || this == LAYERED_WITH_SOURCE_GUARDS;
    }

    /// Guard refinements leave the authored footprint unchanged.
    void readSourceGuards(ByteBuffer input, int paletteSize) throws IOException {
      if (this == LAYERED_WITH_SOURCE_GUARDS) CellLocations.read(input, 1, paletteSize);
    }

    ExactEdits exactEdits(ByteBuffer input, int paletteSize) throws IOException {
      if (this == LAYERED) return ExactEdits.NONE;
      var cleared = CellLocations.read(input, this == UNIFORM ? 0 : 1, paletteSize);
      var placed = CellLocations.read(input, 1, paletteSize);
      var restored =
          hasRestorations() ? CellLocations.read(input, 2, paletteSize) : CellLocations.EMPTY;
      return new ExactEdits(cleared, placed, restored);
    }

    static Layout read(ByteBuffer input) throws IOException {
      int version = Byte.toUnsignedInt(input.get());
      return switch (version) {
        case 1 -> UNIFORM;
        case 2 -> LAYERED;
        case 3 -> LAYERED_WITH_VEGETATION;
        case 4 -> LAYERED_WITH_OPENINGS;
        case 5 -> LAYERED_WITH_RESTORATIONS;
        case 6 -> LAYERED_WITH_SOURCE_GUARDS;
        default ->
            throw new IOException("Unsupported Earthworks solution version " + version + ".");
      };
    }
  }

  /// Verifies the envelope framing and payload checksum before publishing any elevations.
  static FrozenSurface read(byte[] bytes) throws IOException {
    var input = payload(bytes);
    try {
      input.limit(input.limit() - Integer.BYTES);
      return heights(input);
    } catch (BufferUnderflowException truncated) {
      throw new IOException("The solved file ends inside a terrain record.", truncated);
    }
  }

  /// The Earthworks payload inside a solved file's envelope, through its checksum, once the
  /// checksum matches. A saved ground binds to exactly these bytes.
  static ByteBuffer payload(byte[] bytes) throws IOException {
    var input = ByteBuffer.wrap(bytes);
    try {
      for (byte expected : ENVELOPE) {
        if (input.get() != expected)
          throw new IOException("The file is not an Engine solved file.");
      }
      if (input.get() != 1) throw new IOException("Unsupported solved file envelope.");
      skip(input, input.getInt(), 1);
      int payload = input.position();
      int end = input.limit() - Integer.BYTES;
      if (payload >= end) throw new IOException("Missing Earthworks solution.");

      var checksum = new CRC32();
      final int chunk = 64 * 1024;
      for (int offset = payload; offset < end; ) {
        checkActive();
        int length = Math.min(chunk, end - offset);
        checksum.update(bytes, offset, length);
        offset += length;
      }
      if ((int) checksum.getValue() != input.getInt(end))
        throw new IOException("The solved file checksum does not match.");
      return input.slice(payload, input.limit() - payload);
    } catch (BufferUnderflowException truncated) {
      throw new IOException("The solved file ends inside a terrain record.", truncated);
    }
  }

  /// Reads heights and openings for Studio. Engine validation owns material and planning safety.
  private static FrozenSurface heights(ByteBuffer input) throws IOException {
    if (input.getInt() != AEWS) throw new IOException("The solution is not an Earthworks surface.");
    Layout layout = Layout.read(input);
    skip(input, 1, DIGEST_BYTES);
    skip(input, input.getInt(), DIGEST_BYTES);
    skip(input, input.getInt(), DIGEST_BYTES);
    // The input fingerprints above change with any design edit; what follows is what is written.
    String content = digest(input.duplicate());
    int paletteSize = skipPalette(input);
    layout.readSourceGuards(input, paletteSize);

    int count = count(input, layout.columnBytes);
    checkActive();
    var columns = new ArrayList<Column>(count);
    long cut = 0;
    long fill = 0;
    for (int index = 0; index < count; index++) {
      checkActive();
      var column = readColumn(input, layout);
      if (!columns.isEmpty()) requireSuccessor(columns.getLast(), column);
      columns.add(column);
      for (var band : column.displacement()) {
        if (column.cutting()) cut += band.size();
        else fill += band.size();
      }
    }

    var exact = layout.exactEdits(input, paletteSize);
    if (input.hasRemaining()) throw new IOException("Unexpected bytes after the solved terrain.");
    return new FrozenSurface(Collections.unmodifiableList(columns), cut, fill, content, exact);
  }

  /// The v4 opening count and bounds sit between the face mask and material runs.
  private static Column readColumn(ByteBuffer input, Layout layout) throws IOException {
    int x = input.getInt();
    int z = input.getInt();
    int intact = input.getInt();
    int target = input.getInt();
    input.getInt(); // Palette index in v1, face mask in layered layouts.
    Optional<Band> opening = layout.hasOpenings() ? readOpening(input, target) : Optional.empty();
    if (layout != Layout.UNIFORM) skip(input, input.getInt(), MATERIAL_INTERVAL_BYTES);
    return new Column(x, z, intact, target, opening);
  }

  /// An opening spans at least two cells and leaves the target cell solid.
  private static Optional<Band> readOpening(ByteBuffer input, int target) throws IOException {
    int count = input.getInt();
    if (count == 0) return Optional.empty();
    if (count != 1) throw new IOException("Invalid opening count in the solved file.");
    int from = input.getInt();
    int through = input.getInt();
    if (from >= through || through >= target) {
      throw new IOException("Invalid opening bounds in the solved file.");
    }
    return Optional.of(new Band(from, (long) through + 1));
  }

  private static String digest(ByteBuffer written) {
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      hash.update(written);
      return HexFormat.of().formatHex(hash.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /// The cut and fill cells `after` changes that `before` did not, each counted once for the kind
  /// of change. When the two cut the same number of cells and fill the same number, as many cells
  /// left the earlier result as joined this one, so this is how many moved.
  static long cellsMoved(FrozenSurface before, FrozenSurface after) {
    var earlier = new HashMap<Long, Column>();
    for (var column : before.columns()) earlier.put(key(column), column);
    long moved = 0;
    for (var column : after.columns()) {
      checkActive();
      var old = earlier.get(key(column));
      var prior =
          old != null && old.cutting() == column.cutting() ? old.displacement() : List.<Band>of();
      for (var band : column.displacement()) {
        moved += band.size();
        for (var previous : prior) moved -= band.overlap(previous);
      }
    }
    return moved;
  }

  private static long key(Column column) {
    return (long) column.x() << 32 | (column.z() & 0xffffffffL);
  }

  private static void requireSuccessor(Column before, Column after) throws IOException {
    if (after.x() < before.x() || after.x() == before.x() && after.z() <= before.z())
      throw new IOException("Solved columns repeat or are out of order.");
  }

  /// Skips length-prefixed block ids and property pairs without allocating material strings.
  private static int skipPalette(ByteBuffer input) throws IOException {
    int entries = count(input, 2 + Integer.BYTES);
    for (int i = 0; i < entries; i++) {
      checkActive();
      skipToken(input);
      int properties = count(input, 4);
      for (int j = 0; j < properties; j++) {
        checkActive();
        skipToken(input);
        skipToken(input);
      }
    }
    return entries;
  }

  static void checkActive() {
    if (Thread.currentThread().isInterrupted())
      throw new CancellationException("Terrain read cancelled.");
  }

  private static void skipToken(ByteBuffer input) throws IOException {
    int length = Byte.toUnsignedInt(input.get());
    if (length == 0) throw new IOException("Empty material name in the solved file.");
    skip(input, length, 1);
  }

  private static int count(ByteBuffer input, int width) throws IOException {
    int count = input.getInt();
    checkCount(input, count, width);
    return count;
  }

  private static void skip(ByteBuffer input, int count, int width) throws IOException {
    checkCount(input, count, width);
    input.position(input.position() + count * width);
  }

  private static void checkCount(ByteBuffer input, int count, int width) throws IOException {
    if (count < 0 || count > input.remaining() / width)
      throw new IOException("Invalid record length in the solved file.");
  }
}
