package earthworks.authoring;

import static earthworks.authoring.SolvedWriter.AEWS_MAGIC;
import static earthworks.authoring.SolvedWriter.DIGEST_BYTES;
import static earthworks.authoring.SolvedWriter.LAYERED_EXACT_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_OPENINGS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_RESTORATIONS_VERSION;
import static earthworks.authoring.SolvedWriter.LAYERED_SOURCE_GUARDS_VERSION;
import static earthworks.authoring.SolvedWriter.UNIFORM_VERSION;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;

/// Removes entries from older stores that represented a completed restoration as a no-op write. An
/// authored no-op has the same stored states, so only the paired solution can disambiguate it.
final class AcceptedFootprint {
  private final Map<Long, NavigableSet<Integer>> candidates = new TreeMap<>();

  private AcceptedFootprint(IntactGround ground) {
    for (var entry : ground.columns.entrySet()) {
      var column = entry.getValue();
      for (var cell : column.writes().entrySet()) {
        int y = cell.getKey();
        var original = column.original(y);
        var write = cell.getValue();
        if (original.equals(write.target()) && original.equals(write.witnessed())) {
          candidates.computeIfAbsent(entry.getKey(), _ -> new TreeSet<>()).add(y);
        }
      }
    }
  }

  /// Releases legacy retirements before any survey can substitute their former originals.
  static void discardCompletedRetirements(IntactGround ground, ByteBuffer solved) {
    var footprint = new AcceptedFootprint(ground);
    if (footprint.candidates.isEmpty()) {
      return;
    }
    footprint.excludeAuthoredCells(solved);
    for (var entry : footprint.candidates.entrySet()) {
      var writes = ground.columns.get(entry.getKey()).writes();
      writes.keySet().removeAll(entry.getValue());
      if (writes.isEmpty()) {
        ground.columns.remove(entry.getKey());
      }
    }
  }

  /// Reads write ownership from the paired payload without reinterpreting material states or
  /// testing current design inputs. Restorations and source guards confer no authored ownership.
  private void excludeAuthoredCells(ByteBuffer solved) {
    var data = verifiedBody(solved);
    try {
      if (data.getInt() != AEWS_MAGIC) throw invalid("unknown header");
      int version = Byte.toUnsignedInt(data.get());
      if (version < UNIFORM_VERSION || version > LAYERED_SOURCE_GUARDS_VERSION) {
        throw invalid("unknown version " + version);
      }
      skip(data, 1, DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      skip(data, data.getInt(), DIGEST_BYTES);
      skipPalette(data);
      if (version == LAYERED_SOURCE_GUARDS_VERSION) skip(data, data.getInt(), 4 * Integer.BYTES);

      readColumns(data, version);
      if (version == UNIFORM_VERSION || version >= LAYERED_EXACT_VERSION) {
        readExactCells(data, version == UNIFORM_VERSION ? 3 : 4);
        readExactCells(data, 4);
      }
      if (version >= LAYERED_RESTORATIONS_VERSION) skip(data, data.getInt(), 5 * Integer.BYTES);
      if (data.hasRemaining()) throw invalid("trailing data");
    } catch (BufferUnderflowException truncated) {
      throw invalid("truncated data");
    }
  }

  /// The checksum ends the payload, and counts must only address bytes before it.
  private static ByteBuffer verifiedBody(ByteBuffer solved) {
    var data = solved.slice().order(ByteOrder.BIG_ENDIAN);
    if (data.remaining() < Integer.BYTES) throw invalid("missing checksum");
    int end = data.limit() - Integer.BYTES;
    int expected = data.getInt(end);
    data.limit(end);
    var crc = new CRC32();
    crc.update(data.duplicate());
    if (expected != (int) crc.getValue()) throw invalid("checksum mismatch");
    return data;
  }

  /// Uniform rows write between their two tops. Layered rows write their cut and material runs.
  private void readColumns(ByteBuffer data, int version) {
    boolean uniform = version == UNIFORM_VERSION;
    int words = uniform ? 5 : version >= LAYERED_OPENINGS_VERSION ? 7 : 6;
    for (int count = count(data, words * Integer.BYTES); count > 0; count--) {
      long key = readKey(data);
      int intact = data.getInt();
      int target = data.getInt();
      data.getInt(); // The uniform material index or layered face mask.
      if (uniform) {
        if (intact != target) claim(key, Math.min(intact, target) + 1, Math.max(intact, target));
        continue;
      }

      if (target < intact) claim(key, target + 1, intact);
      if (version >= LAYERED_OPENINGS_VERSION) {
        int openings = data.getInt();
        if (openings < 0 || openings > 1) throw invalid("invalid opening count");
        skip(data, openings, 2 * Integer.BYTES);
      }
      for (int runs = count(data, 3 * Integer.BYTES); runs > 0; runs--) {
        int low = data.getInt();
        int high = data.getInt();
        data.getInt(); // Run material.
        if (low > high) throw invalid("reversed material run");
        claim(key, low, high);
      }
    }
  }

  /// Clear and placement sections independently claim their cells.
  private void readExactCells(ByteBuffer data, int words) {
    for (int count = count(data, words * Integer.BYTES); count > 0; count--) {
      long key = readKey(data);
      int y = data.getInt();
      if (words == 4) data.getInt();
      claim(key, y, y);
    }
  }

  private static long readKey(ByteBuffer data) {
    return Ground.key(data.getInt(), data.getInt());
  }

  private void claim(long key, int low, int high) {
    var column = candidates.get(key);
    if (column != null) {
      column.subSet(low, true, high, true).clear();
      if (column.isEmpty()) candidates.remove(key);
    }
  }

  /// Palette values cannot affect ownership. Skip their bounded, length-prefixed fields.
  private static void skipPalette(ByteBuffer data) {
    for (int states = count(data, 6); states > 0; states--) {
      skip(data, Byte.toUnsignedInt(data.get()), 1);
      for (int properties = count(data, 4); properties > 0; properties--) {
        skip(data, Byte.toUnsignedInt(data.get()), 1);
        skip(data, Byte.toUnsignedInt(data.get()), 1);
      }
    }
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
