package earthworks.authoring;

import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Encodes frozen Earthworks payloads. The public writer emits the legacy uniform format. The
/// Engine supplies the envelope in every version.
public final class SolvedWriter {
  static final int AEWS_MAGIC = 0x41455753;
  static final int UNIFORM_VERSION = 1;
  static final int LAYERED_EXACT_VERSION = 3;
  static final int LAYERED_OPENINGS_VERSION = 4;
  static final int LAYERED_RESTORATIONS_VERSION = 5;
  static final int LAYERED_SOURCE_GUARDS_VERSION = 6;
  static final int LAYERED_PLANTING_GUARDS_VERSION = 7;
  static final int LAYERED_CLAIM_GUARDS_VERSION = 8;
  static final int LAYERED_KEPT_OPEN_VERSION = 9;
  static final int DIGEST_BYTES = 32;
  static final int MAX_TOKEN_BYTES = 255;

  private SolvedWriter() {}

  /// Describes the uniform material and inclusive top elevations of a version 1 column.
  public record Column(int x, int z, int intactY, int targetY, BlockState material) {}

  /// Identifies an exact operation cell in wire order `(x, z, y)`, not world order `(x, y, z)`.
  public record Cell(int x, int z, int y) {
    static Cell fromWorldCoordinates(int x, int y, int z) {
      return new Cell(x, z, y);
    }
  }

  /// Associates an exact cell with its replacement state or its expected state for removal.
  public record Placement(Cell cell, BlockState material) {}

  /// Pairs a retired write's exact original with the captured predecessor verified during solve.
  /// The lowerer uses the predecessor's ID as the guard at this cell.
  record Restoration(Cell cell, BlockState predecessor, BlockState original) {}

  /// Refines one authored cell using the exact state it replaces: a former water source or
  /// planting, or the block of a structure that is giving the cell back.
  record SourceGuard(Cell cell, BlockState predecessor, boolean givenBack) {
    /// A former water or planting state.
    SourceGuard(Cell cell, BlockState predecessor) {
      this(cell, predecessor, false);
    }
  }

  static final Comparator<Cell> CELL_ORDER =
      Comparator.comparingInt(Cell::x).thenComparingInt(Cell::z).thenComparingInt(Cell::y);
  private static final Comparator<Column> COLUMN_ORDER =
      Comparator.comparingInt(Column::x).thenComparingInt(Column::z);

  /// Writes sorted uniform columns and exact cells in version 1 without closing the output stream.
  ///
  /// @throws IllegalArgumentException if a section contains duplicate coordinates, a captured
  ///   digest has the wrong width, or a palette token violates the wire alphabet or length
  /// @throws IOException if the supplied stream cannot be written
  public static void write(
      OutputStream output,
      Element captured,
      Collection<Column> columns,
      Collection<Cell> clears,
      Collection<Placement> placements)
      throws IOException {
    var orderedColumns = sorted(columns, COLUMN_ORDER);
    var removals = sorted(clears, CELL_ORDER);
    var additions = sorted(placements, Comparator.comparing(Placement::cell, CELL_ORDER));

    // Removals have no palette references in version 1. The first use is in canonical
    // column order, followed by exact placements in coordinate order.
    var palette = new LinkedHashMap<BlockState, Integer>();
    for (Column column : orderedColumns) {
      palette.computeIfAbsent(column.material, _ -> palette.size());
    }
    for (Placement placement : additions) {
      palette.computeIfAbsent(placement.material, _ -> palette.size());
    }

    var checksum = new CRC32();
    var data = new DataOutputStream(new CheckedOutputStream(output, checksum));
    header(data, captured, palette, UNIFORM_VERSION);
    data.writeInt(orderedColumns.size());
    for (Column column : orderedColumns) {
      data.writeInt(column.x);
      data.writeInt(column.z);
      data.writeInt(column.intactY);
      data.writeInt(column.targetY);
      data.writeInt(paletteIndex(palette, column.material));
    }

    data.writeInt(removals.size());
    for (Cell removal : removals) {
      cell(data, removal);
    }
    writePlacements(data, additions, palette);
    writeChecksum(output, checksum);
  }

  /// Describes one inclusive, uniform material interval.
  record Run(int low, int high, BlockState material) {}

  /// One inclusive interval of a column's cut or fill that is left empty, since a structure keeps
  /// it open.
  record Gap(int low, int high) {}

  /// Captures the intact and target top Y and the face breaks of a layer-aware column.
  ///
  /// Runs are strictly ordered by increasing lower Y and do not overlap. An opening is the
  /// inclusive band `openingFromY` through `openingToY` that no run touches and that fill need not
  /// cover; a band whose lower end is above its upper end is empty. The kept open gaps are ordered
  /// the same way and apart from one another, and lie in the cut or the fill, clear of the target.
  /// No run enters one and the cut passes over it.
  record Layered(
      int x,
      int z,
      int intactY,
      int targetY,
      int faceMask,
      int openingFromY,
      int openingToY,
      List<Run> runs,
      List<Gap> keptOpen) {
    private static final int EMPTY_FROM = 1;
    private static final int EMPTY_TO = 0;

    Layered {
      runs = List.copyOf(runs);
      keptOpen = List.copyOf(keptOpen);
    }

    /// Describes a column that keeps no cell open.
    Layered(
        int x,
        int z,
        int intactY,
        int targetY,
        int faceMask,
        int openingFromY,
        int openingToY,
        List<Run> runs) {
      this(x, z, intactY, targetY, faceMask, openingFromY, openingToY, runs, List.of());
    }

    /// Describes a column without an opening.
    Layered(int x, int z, int intactY, int targetY, int faceMask, List<Run> runs) {
      this(x, z, intactY, targetY, faceMask, EMPTY_FROM, EMPTY_TO, runs);
    }

    boolean hasOpening() {
      return openingFromY <= openingToY;
    }

    /// Whether this column leaves the cell at `y` empty for a structure.
    boolean keepsOpen(long y) {
      return keptOpen.stream().anyMatch(gap -> gap.low() <= y && y <= gap.high());
    }

    /// The same column with these gaps kept open.
    Layered keeping(List<Gap> gaps) {
      return new Layered(x, z, intactY, targetY, faceMask, openingFromY, openingToY, runs, gaps);
    }
  }

  /// Writes layered cells with their ordinary guards and any exact restorations.
  static void layered(
      OutputStream output,
      Element captured,
      List<Layered> rows,
      List<Placement> clears,
      List<Placement> placements,
      List<Restoration> restorations)
      throws IOException {
    layered(output, captured, rows, clears, placements, restorations, List.of());
  }

  /// V6 inserts sorted source guards after the palette. V7 keeps that layout and admits a verified
  /// planting state only as the predecessor of a cut. V8 keeps it too and admits any state as the
  /// predecessor of any write, for the cells a structure gives back. V9 is V8 with the gaps that
  /// each column keeps open.
  static void layered(
      OutputStream output,
      Element captured,
      List<Layered> rows,
      List<Placement> clears,
      List<Placement> placements,
      List<Restoration> restorations,
      List<SourceGuard> sourceGuards)
      throws IOException {
    var removals = sorted(clears, Comparator.comparing(Placement::cell, CELL_ORDER));
    var additions = sorted(placements, Comparator.comparing(Placement::cell, CELL_ORDER));
    var retired = sorted(restorations, Comparator.comparing(Restoration::cell, CELL_ORDER));
    var guarded = sorted(sourceGuards, Comparator.comparing(SourceGuard::cell, CELL_ORDER));

    // Palette order follows the first reference in the wire layout.
    var palette = new LinkedHashMap<BlockState, Integer>();
    for (var guard : guarded) {
      palette.computeIfAbsent(guard.predecessor, _ -> palette.size());
    }
    for (var column : rows) {
      for (var run : column.runs) {
        palette.computeIfAbsent(run.material, _ -> palette.size());
      }
    }
    for (var removal : removals) {
      palette.computeIfAbsent(removal.material, _ -> palette.size());
    }
    for (var addition : additions) {
      palette.computeIfAbsent(addition.material, _ -> palette.size());
    }
    for (var restoration : retired) {
      palette.computeIfAbsent(restoration.predecessor, _ -> palette.size());
      palette.computeIfAbsent(restoration.original, _ -> palette.size());
    }

    var checksum = new CRC32();
    var data = new DataOutputStream(new CheckedOutputStream(output, checksum));
    int version = layeredVersion(rows, retired, guarded);
    header(data, captured, palette, version);
    if (version >= LAYERED_SOURCE_GUARDS_VERSION) {
      writeSourceGuards(data, guarded, palette);
    }
    writeLayeredColumns(data, rows, palette, version);
    writePlacements(data, removals, palette);
    writePlacements(data, additions, palette);
    if (version >= LAYERED_RESTORATIONS_VERSION) {
      writeRestorations(data, retired, palette);
    }
    writeChecksum(output, checksum);
  }

  /// Retains earlier layouts whenever they can represent every operation.
  private static int layeredVersion(
      List<Layered> rows, List<Restoration> restorations, List<SourceGuard> guards) {
    if (rows.stream().anyMatch(row -> !row.keptOpen().isEmpty())) {
      return LAYERED_KEPT_OPEN_VERSION;
    }
    if (guards.stream().anyMatch(SolvedWriter::needsAnyPredecessor)) {
      return LAYERED_CLAIM_GUARDS_VERSION;
    }
    if (guards.stream().anyMatch(guard -> Forest.vanillaTreeBlock(guard.predecessor.block()))) {
      return LAYERED_PLANTING_GUARDS_VERSION;
    }
    if (!guards.isEmpty()) return LAYERED_SOURCE_GUARDS_VERSION;
    if (!restorations.isEmpty()) return LAYERED_RESTORATIONS_VERSION;
    return rows.stream().anyMatch(Layered::hasOpening)
        ? LAYERED_OPENINGS_VERSION
        : LAYERED_EXACT_VERSION;
  }

  /// V8 alone admits any predecessor: the block of a structure that gives its cell back, or a
  /// replanted plant other than a log or leaf, whose state may have no properties. A water source
  /// is a water guard that V6 already admits.
  private static boolean needsAnyPredecessor(SourceGuard guard) {
    return !WaterBodies.SOURCE.equals(guard.predecessor)
        && (guard.givenBack || !Forest.vanillaTreeBlock(guard.predecessor.block()));
  }

  /// The source state is evidence for one existing operation, whose target stays in its section.
  private static void writeSourceGuards(
      DataOutput data, List<SourceGuard> guards, Map<BlockState, Integer> palette)
      throws IOException {
    data.writeInt(guards.size());
    for (var guard : guards) {
      cell(data, guard.cell);
      data.writeInt(paletteIndex(palette, guard.predecessor));
    }
  }

  /// Emits material runs in their column order, after the column bounds, grade faces and, from
  /// version 4, the opening, followed from version 9 by the gaps kept open.
  private static void writeLayeredColumns(
      DataOutput data, List<Layered> rows, Map<BlockState, Integer> palette, int version)
      throws IOException {
    data.writeInt(rows.size());
    for (var column : rows) {
      data.writeInt(column.x);
      data.writeInt(column.z);
      data.writeInt(column.intactY);
      data.writeInt(column.targetY);
      data.writeInt(column.faceMask);
      if (version >= LAYERED_OPENINGS_VERSION) {
        data.writeInt(column.hasOpening() ? 1 : 0);
        if (column.hasOpening()) {
          data.writeInt(column.openingFromY);
          data.writeInt(column.openingToY);
        }
      }
      if (version >= LAYERED_KEPT_OPEN_VERSION) {
        data.writeInt(column.keptOpen.size());
        for (var gap : column.keptOpen) {
          data.writeInt(gap.low);
          data.writeInt(gap.high);
        }
      }
      data.writeInt(column.runs.size());

      for (var run : column.runs) {
        data.writeInt(run.low);
        data.writeInt(run.high);
        data.writeInt(paletteIndex(palette, run.material));
      }
    }
  }

  /// Emits one group of exact-cell operations with a palette reference at each cell.
  private static void writePlacements(
      DataOutput data, List<Placement> placements, Map<BlockState, Integer> palette)
      throws IOException {
    data.writeInt(placements.size());
    for (var placement : placements) {
      cell(data, placement.cell);
      data.writeInt(paletteIndex(palette, placement.material));
    }
  }

  /// Stores the exact predecessor before the state it authorizes the cell to restore.
  private static void writeRestorations(
      DataOutput data, List<Restoration> restorations, Map<BlockState, Integer> palette)
      throws IOException {
    data.writeInt(restorations.size());
    for (var restoration : restorations) {
      cell(data, restoration.cell);
      data.writeInt(paletteIndex(palette, restoration.predecessor));
      data.writeInt(paletteIndex(palette, restoration.original));
    }
  }

  /// Appends the CRC of the preceding payload bytes, excluding the checksum itself.
  private static void writeChecksum(OutputStream output, CRC32 checksum) throws IOException {
    new DataOutputStream(output).writeInt((int) checksum.getValue());
  }

  /// The index of a state that was added to the palette before anything was written.
  static int paletteIndex(Map<BlockState, Integer> palette, BlockState state) {
    return Objects.requireNonNull(palette.get(state));
  }

  /// Binds digests in site declaration order, including repeats, and writes the first-use palette.
  private static void header(
      DataOutputStream data, Element captured, Map<BlockState, Integer> palette, int version)
      throws IOException {
    data.writeInt(AEWS_MAGIC);
    data.writeByte(version);
    digest(data, captured.digest());
    for (String list : List.of("fits", "edges")) {
      Name member = new Name(list);
      int count = captured.has(member) ? captured.count(member) : 0;
      data.writeInt(count);
      for (int i = 0; i < count; i++) {
        digest(data, captured.digestOf(member, i));
      }
    }

    data.writeInt(palette.size());
    for (BlockState state : palette.keySet()) {
      writeAsciiToken(data, state.block(), "solved palette block ID");
      data.writeInt(state.properties().size());
      // The extension API canonicalizes property keys to code-point order.
      for (var property : state.properties().entrySet()) {
        writeAsciiToken(data, property.getKey(), "solved palette property key");
        writeAsciiToken(data, property.getValue(), "solved palette property value");
      }
    }
  }

  /// Establishes strict coordinate order without mutating or silently deduplicating input.
  private static <T> List<T> sorted(Collection<T> input, Comparator<T> order) {
    var rows = new ArrayList<>(input);
    rows.sort(order);
    for (int i = 1; i < rows.size(); i++) {
      if (order.compare(rows.get(i - 1), rows.get(i)) == 0) {
        throw new IllegalArgumentException("duplicate solved coordinate: " + rows.get(i));
      }
    }
    return rows;
  }

  private static void cell(DataOutput data, Cell cell) throws IOException {
    data.writeInt(cell.x);
    data.writeInt(cell.z);
    data.writeInt(cell.y);
  }

  /// Writes the position-zero capture fingerprint without moving its cursor.
  private static void digest(DataOutput data, ByteBuffer hash) throws IOException {
    if (hash.remaining() != DIGEST_BYTES) {
      throw new IllegalArgumentException(
          "expected " + DIGEST_BYTES + " digest bytes, got " + hash.remaining());
    }
    for (int i = 0; i < DIGEST_BYTES; i++) {
      data.writeByte(hash.get(i));
    }
  }

  /// Writes an ASCII resource token with a one-byte nonzero length shared by both wire formats.
  static void writeAsciiToken(DataOutput data, String token, String section) throws IOException {
    int length = token.length();
    if (length == 0 || length > MAX_TOKEN_BYTES) {
      throw new IllegalArgumentException(
          section + " token length must be in [1, " + MAX_TOKEN_BYTES + "]; got " + length);
    }
    data.writeByte(length);
    for (int i = 0; i < length; i++) {
      char character = token.charAt(i);
      if (!isAsciiTokenCharacter(character)) {
        throw new IllegalArgumentException(section + " contains an invalid token: " + token);
      }
      data.writeByte(character);
    }
  }

  static boolean isAsciiTokenCharacter(int character) {
    return character >= 'a' && character <= 'z'
        || character >= '0' && character <= '9'
        || "_./:-".indexOf(character) >= 0;
  }
}
