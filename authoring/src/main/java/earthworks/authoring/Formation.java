package earthworks.authoring;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/// A frozen request for pinned terrain and severed grade adjacencies.
public final class Formation {
  private static final int MAGIC = 0x4145464d;
  private static final int ROWS_ONLY_VERSION = 1;
  private static final int OPENINGS_VERSION = 2;
  private static final int HEADER_BYTES = 9;
  private static final int ROW_BYTES = 20;
  private static final int COUNT_BYTES = 4;
  private static final int OPENING_BYTES = 16;
  private static final int WEST_FACE = 0x01;
  private static final int EAST_FACE = 0x02;
  private static final int NORTH_FACE = 0x04;
  private static final int SOUTH_FACE = 0x08;
  private static final int ALL_FACES = WEST_FACE | EAST_FACE | NORTH_FACE | SOUTH_FACE;
  private static final int UNSPECIFIED_CLEARANCE = -1;

  /// Cardinal adjacencies carry fixed bits that do not depend on enum declaration order.
  public enum Side {
    WEST(WEST_FACE),
    EAST(EAST_FACE),
    NORTH(NORTH_FACE),
    SOUTH(SOUTH_FACE);

    private final int mask;

    Side(int mask) {
      this.mask = mask;
    }
  }

  /// A decoded pin and its nonnegative clearance in blocks above the top cell.
  ///
  /// The wire mask uses west `0x01`, east `0x02`, north `0x04` and south `0x08`.
  public record Row(int x, int z, int topY, int clearAbove, int faceMask) {}

  /// A band of clear cells in one column, from `fromY` through `toY`, both inclusive.
  ///
  /// The band lies below the top cell of the column's row, which stays solid.
  public record Opening(int x, int z, int fromY, int toY) {}

  /// The rows and openings of one decoded formation file.
  public record Decoded(List<Row> rows, List<Opening> openings) {}

  /// The clear band requested for one column, before the column's top is known to be final.
  private record Band(int fromY, int toY) {}

  /// Sorts columns by signed x and then signed z for canonical encoding.
  private record Key(int x, int z) implements Comparable<Key> {
    @Override
    public int compareTo(Key other) {
      int byX = Integer.compare(x, other.x);
      return byX == 0 ? Integer.compare(z, other.z) : byX;
    }

    @Override
    public String toString() {
      return "(" + x + ", " + z + ")";
    }
  }

  private Formation() {}

  /// Starts an empty formation request.
  public static Builder builder() {
    return new Builder();
  }

  /// Holds the assembled request until encoding; a face-only pin has no explicit clearance.
  private static final class PendingColumn {
    final int topY;
    int clearance = UNSPECIFIED_CLEARANCE;
    int faceMask;

    PendingColumn(int topY) {
      this.topY = topY;
    }
  }

  /// Merges column and face requests, rejecting conflicting heights or explicit clearances.
  public static final class Builder {
    private final NavigableMap<Key, PendingColumn> columns = new TreeMap<>();
    private final NavigableMap<Key, Band> openings = new TreeMap<>();

    private Builder() {}

    /// Keeps the cells `fromY` through `toY`, both inclusive, of a column clear below its top.
    ///
    /// The column also needs a top from `column` or `face`, which may come before or after this
    /// call. Declaring the same opening again changes nothing. Earthworks fills around the opening
    /// and never into it, and a channel can cross a road through it.
    ///
    /// @throws IllegalArgumentException if `fromY` is not below `toY`, if `toY` is not below the
    ///   column's top Y (checked here when the column exists, and always when the formation is
    ///   written), or if the column already has a different opening
    public Builder opening(int x, int z, int fromY, int toY) {
      var key = new Key(x, z);
      if (fromY >= toY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must have fromY below toY; got "
                + fromY
                + ", "
                + toY);
      }
      var column = columns.get(key);
      if (column != null) {
        requireBelowTop(key, new Band(fromY, toY), column.topY);
      }
      var band = new Band(fromY, toY);
      var existing = openings.putIfAbsent(key, band);
      if (existing != null && !existing.equals(band)) {
        throw new IllegalArgumentException(
            "formation openings disagree at "
                + key
                + ": existing "
                + existing.fromY
                + " to "
                + existing.toY
                + ", requested "
                + fromY
                + " to "
                + toY);
      }
      return this;
    }

    /// Requires the opening to leave the column's top cell solid.
    private static void requireBelowTop(Key key, Band band, int topY) {
      if (band.toY >= topY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must end below the column's top Y "
                + topY
                + "; got "
                + band.toY);
      }
    }

    /// Requires each opening to belong to a pinned column and to end below that column's top.
    private void validateOpenings() {
      for (var entry : openings.entrySet()) {
        var column = columns.get(entry.getKey());
        if (column == null) {
          throw new IllegalArgumentException(
              "formation opening at "
                  + entry.getKey()
                  + " has no column; declare the column or a face first");
        }
        requireBelowTop(entry.getKey(), entry.getValue(), column.topY);
      }
    }

    /// Pins a surface and sets its requested clearance without changing any adjoining faces.
    ///
    /// @throws IllegalArgumentException if clearance is negative or the column already has a
    ///   different top Y or explicit clearance
    public Builder column(int x, int z, int topY, int clearAbove) {
      var key = new Key(x, z);
      if (clearAbove < 0) {
        throw new IllegalArgumentException(
            "formation clearance at " + key + " must be nonnegative; got " + clearAbove);
      }
      var column = pin(key, topY);
      if (column.clearance != UNSPECIFIED_CLEARANCE && column.clearance != clearAbove) {
        throw new IllegalArgumentException(
            "formation clearances disagree at "
                + key
                + ": existing "
                + column.clearance
                + ", requested "
                + clearAbove);
      }
      column.clearance = clearAbove;
      return this;
    }

    /// Pins a surface and severs a cardinal adjacency; a face alone requires no clearance.
    ///
    /// @throws IllegalArgumentException if the column already has a different top Y
    public Builder face(int x, int z, int topY, Side side) {
      int faceMask = side.mask;
      var column = pin(new Key(x, z), topY);
      column.faceMask |= faceMask;
      return this;
    }

    /// Merges requests only when their top Y agrees, regardless of which was declared first.
    private PendingColumn pin(Key key, int topY) {
      var column = columns.get(key);
      if (column == null) {
        column = new PendingColumn(topY);
        columns.put(key, column);
      } else if (column.topY != topY) {
        throw new IllegalArgumentException(
            "formation heights disagree at "
                + key
                + ": existing Y "
                + column.topY
                + ", requested Y "
                + topY);
      }
      return column;
    }

    /// Writes the canonical formation to a file, replacing any existing contents.
    ///
    /// @throws IllegalArgumentException if an opening has no column or does not end below its top
    /// @throws IOException if opening or writing the formation file fails
    public void writeTo(Path file) throws IOException {
      validateOpenings();
      try (var stream = Files.newOutputStream(file)) {
        writeTo(stream);
      }
    }

    /// Writes sorted big-endian rows without closing the caller's stream. A formation with no
    /// opening is written in version 1, and one with an opening in version 2.
    ///
    /// @throws IllegalArgumentException if an opening has no column or does not end below its top
    /// @throws IOException if the stream fails to accept the formation bytes
    public void writeTo(OutputStream stream) throws IOException {
      validateOpenings();
      var output = new DataOutputStream(stream);
      output.writeInt(MAGIC);
      output.writeByte(openings.isEmpty() ? ROWS_ONLY_VERSION : OPENINGS_VERSION);
      output.writeInt(columns.size());

      for (var entry : columns.entrySet()) {
        Key key = entry.getKey();
        PendingColumn column = entry.getValue();
        output.writeInt(key.x);
        output.writeInt(key.z);
        output.writeInt(column.topY);
        output.writeInt(column.clearance == UNSPECIFIED_CLEARANCE ? 0 : column.clearance);
        output.writeInt(column.faceMask);
      }

      if (!openings.isEmpty()) {
        output.writeInt(openings.size());
        for (var entry : openings.entrySet()) {
          output.writeInt(entry.getKey().x);
          output.writeInt(entry.getKey().z);
          output.writeInt(entry.getValue().fromY);
          output.writeInt(entry.getValue().toY);
        }
      }
    }
  }

  /// Reads canonical formation rows without moving the caller's buffer position.
  ///
  /// Use [#decode(ByteBuffer)] for a file that may hold openings. This method accepts rows only.
  ///
  /// @throws IllegalArgumentException if the header, length, column order, clearance or face mask
  ///   is invalid, or if the file holds an opening
  public static List<Row> read(ByteBuffer source) {
    var decoded = decode(source);
    if (!decoded.openings().isEmpty()) {
      throw new IllegalArgumentException(
          "formation holds openings; read it with Formation.decode so none is dropped");
    }
    return decoded.rows();
  }

  /// Reads canonical formation rows and openings, in version 1 or 2, without moving the caller's
  /// buffer position. A version 1 file has no openings.
  ///
  /// @throws IllegalArgumentException if the header, length, column order, clearance, face mask or
  ///   any opening is invalid
  public static Decoded decode(ByteBuffer source) {
    var input = source.slice().order(ByteOrder.BIG_ENDIAN);
    if (input.remaining() < HEADER_BYTES || input.getInt() != MAGIC) {
      throw new IllegalArgumentException("invalid formation header");
    }
    int version = input.get();
    if (version != ROWS_ONLY_VERSION && version != OPENINGS_VERSION) {
      throw new IllegalArgumentException("invalid formation header");
    }
    int count = input.getInt();
    long rowsBytes = (long) count * ROW_BYTES;
    long trailerBytes = version == OPENINGS_VERSION ? COUNT_BYTES : 0;
    if (count < 0 || input.remaining() < rowsBytes + trailerBytes) {
      throw new IllegalArgumentException("invalid formation length");
    }
    var rows = readRows(input, count);
    if (version == ROWS_ONLY_VERSION) {
      if (input.hasRemaining()) {
        throw new IllegalArgumentException("invalid formation length");
      }
      return new Decoded(rows, List.of());
    }
    return new Decoded(rows, readOpenings(input, rows));
  }

  /// Reads the sorted rows shared by both versions.
  private static List<Row> readRows(ByteBuffer input, int count) {
    var result = new ArrayList<Row>(count);
    Key previous = null;
    for (int i = 0; i < count; i++) {
      var key = new Key(input.getInt(), input.getInt());
      if (previous != null && previous.compareTo(key) >= 0) {
        throw new IllegalArgumentException("formation column " + key + " must follow " + previous);
      }
      int topY = input.getInt();
      int clearAbove = input.getInt();
      int faceMask = input.getInt();
      if (clearAbove < 0) {
        throw new IllegalArgumentException(
            "formation clearance at " + key + " must be nonnegative; got " + clearAbove);
      }
      if ((faceMask & ~ALL_FACES) != 0) {
        throw new IllegalArgumentException(
            "formation face mask at " + key + " has unknown bits: " + faceMask);
      }

      result.add(new Row(key.x, key.z, topY, clearAbove, faceMask));
      previous = key;
    }

    return List.copyOf(result);
  }

  /// Reads the version 2 opening section and checks each opening against its row.
  private static List<Opening> readOpenings(ByteBuffer input, List<Row> rows) {
    int count = input.getInt();
    if (count < 0 || (long) count * OPENING_BYTES != input.remaining()) {
      throw new IllegalArgumentException("invalid formation length");
    }

    var topByColumn = new TreeMap<Key, Integer>();
    for (var row : rows) {
      topByColumn.put(new Key(row.x(), row.z()), row.topY());
    }
    var result = new ArrayList<Opening>(count);
    Key previous = null;
    for (int i = 0; i < count; i++) {
      var key = new Key(input.getInt(), input.getInt());
      int fromY = input.getInt();
      int toY = input.getInt();
      if (previous != null && previous.compareTo(key) >= 0) {
        throw new IllegalArgumentException(
            "formation opening " + key + " must follow " + previous + " and be unique");
      }
      Integer topY = topByColumn.get(key);
      if (topY == null) {
        throw new IllegalArgumentException("formation opening at " + key + " has no row");
      }
      if (fromY >= toY || toY >= topY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must satisfy fromY < toY < top Y "
                + topY
                + "; got "
                + fromY
                + ", "
                + toY);
      }

      result.add(new Opening(key.x, key.z, fromY, toY));
      previous = key;
    }

    return List.copyOf(result);
  }
}
