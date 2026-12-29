package earthworks.studio;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;

/// Heights recorded in a frozen solution. Exact vegetation and material writes are not earth
/// volume. `content` fingerprints everything the solution writes (materials, faces and plants as
/// well as heights) but not the design inputs it was made from, so two solves of different designs
/// with the same result share it. It is empty for a surface not read from a file. Columns are in
/// strictly increasing signed (x, z) order.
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
  /// The kept open bands are cells that the solve leaves to a structure, from the bottom up.
  record Column(int x, int z, int intact, int target, Optional<Band> opening, List<Band> keptOpen) {
    Column(int x, int z, int intact, int target) {
      this(x, z, intact, target, Optional.empty());
    }

    Column(int x, int z, int intact, int target, Optional<Band> opening) {
      this(x, z, intact, target, opening, List.of());
    }

    boolean cutting() {
      return intact > target;
    }

    /// The opening can clip the bottom of the fill or split it in two, and cuts lie above it. A
    /// kept open band splits either.
    List<Band> displacement() {
      if (intact == target) return List.of();
      long from = (long) Math.min(intact, target) + 1;
      long to = (long) Math.max(intact, target) + 1;
      var bands = List.of(new Band(from, to));
      if (opening.isPresent()) bands = without(bands, opening.get());
      for (var gap : keptOpen) bands = without(bands, gap);
      return bands;
    }

    private static List<Band> without(List<Band> bands, Band gap) {
      var rest = new ArrayList<Band>(bands.size() + 1);
      for (var band : bands) {
        if (gap.to() <= band.from() || gap.from() >= band.to()) {
          rest.add(band);
          continue;
        }
        if (gap.from() > band.from()) rest.add(new Band(band.from(), gap.from()));
        if (gap.to() < band.to()) rest.add(new Band(gap.to(), band.to()));
      }
      return rest;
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
    LAYERED_WITH_SOURCE_GUARDS(7),
    LAYERED_WITH_KEPT_OPEN(8);
    final int columnBytes;

    Layout(int columnWords) {
      columnBytes = columnWords * Integer.BYTES;
    }

    boolean hasOpenings() {
      return this == LAYERED_WITH_OPENINGS || hasRestorations();
    }

    private boolean hasRestorations() {
      return this == LAYERED_WITH_RESTORATIONS || hasSourceGuards();
    }

    private boolean hasSourceGuards() {
      return this == LAYERED_WITH_SOURCE_GUARDS || this == LAYERED_WITH_KEPT_OPEN;
    }

    /// Guard refinements leave the authored footprint unchanged.
    void readSourceGuards(ByteBuffer input, int paletteSize) throws IOException {
      if (hasSourceGuards()) CellLocations.read(input, 1, paletteSize);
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
        case 6, 7, 8 -> LAYERED_WITH_SOURCE_GUARDS;
        case 9 -> LAYERED_WITH_KEPT_OPEN;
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
    List<Band> keptOpen = layout == Layout.LAYERED_WITH_KEPT_OPEN ? readKeptOpen(input) : List.of();
    if (layout != Layout.UNIFORM) skip(input, input.getInt(), MATERIAL_INTERVAL_BYTES);
    return new Column(x, z, intact, target, opening, keptOpen);
  }

  private static List<Band> readKeptOpen(ByteBuffer input) throws IOException {
    int count = count(input, 2 * Integer.BYTES);
    var bands = new ArrayList<Band>(count);
    for (int i = 0; i < count; i++) {
      int from = input.getInt();
      int through = input.getInt();
      if (from > through || !bands.isEmpty() && from <= bands.getLast().to()) {
        throw new IOException("Invalid kept open bounds in the solved file.");
      }
      bands.add(new Band(from, (long) through + 1));
    }
    return Collections.unmodifiableList(bands);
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
    checkActive();
    var earlier = before.columns().iterator();
    var later = after.columns().iterator();
    Column current = nextColumn(later);
    if (current == null) return 0;

    Column previous = nextColumn(earlier);
    long moved = 0;
    while (current != null) {
      // A saved-only column contributes no new displacement. Leave any saved-only tail unread.
      while (previous != null && comparePosition(previous, current) < 0)
        previous = nextColumn(earlier);
      var matching = previous != null && comparePosition(previous, current) == 0 ? previous : null;
      moved += addedCells(matching, current);
      current = nextColumn(later);
    }
    return moved;
  }

  /// Checks cancellation before consuming either reader, including any proposed-only tail.
  private static @Nullable Column nextColumn(Iterator<Column> columns) {
    checkActive();
    return columns.hasNext() ? columns.next() : null;
  }

  /// A proposed-only column, or a change from cut to fill (or vice versa), has no prior overlap.
  private static long addedCells(@Nullable Column previous, Column current) {
    var prior =
        previous != null && previous.cutting() == current.cutting()
            ? previous.displacement()
            : List.<Band>of();
    long added = 0;
    for (var band : current.displacement()) {
      added += band.size();
      for (var old : prior) added -= band.overlap(old);
    }
    return added;
  }

  private static int comparePosition(Column first, Column second) {
    int x = Integer.compare(first.x(), second.x());
    return x != 0 ? x : Integer.compare(first.z(), second.z());
  }

  private static void requireSuccessor(Column before, Column after) throws IOException {
    if (comparePosition(before, after) >= 0)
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
