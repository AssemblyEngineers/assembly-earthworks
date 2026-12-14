package earthworks.studio;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.zip.CRC32;

/// Work columns from the accepted solve, before anything was graded.
record SurveyedGround(int minY, int maxY, boolean complete, List<Column> columns) {
  record Column(int x, int z, int intact, int candidate, boolean wet, boolean terracePin) {}

  private static final int MAGIC = 0x41454753;
  private static final int TOPS_ONLY_VERSION = 3;
  private static final int SURVEY_VERSION = 4;
  // Version 5 changes write history after the survey. Its survey prefix is unchanged.
  private static final int WITNESSED_VERSION = 5;
  private static final int DIGEST_BYTES = 32;
  private static final int TOP_ONLY_BYTES = 3 * Integer.BYTES;
  private static final int COLUMN_BYTES = 4 * Integer.BYTES + 1;

  /// The survey in a saved ground paired with `solved`, the solved file's AEWS payload. Empty when
  /// the store predates surveys, belongs to another solution or cannot be read: the solve reports a
  /// broken pair itself, and without a survey the levels simply cannot be checked.
  static Optional<SurveyedGround> read(byte[] store, ByteBuffer solved) {
    if (store.length < Integer.BYTES) return Optional.empty();
    var data = ByteBuffer.wrap(store, 0, store.length - Integer.BYTES).slice();
    var checksum = new CRC32();
    checksum.update(data.duplicate());
    if ((int) checksum.getValue() != ByteBuffer.wrap(store).getInt(store.length - Integer.BYTES))
      return Optional.empty();
    try {
      if (data.getInt() != MAGIC) return Optional.empty();
      int version = data.get();
      if (version < TOPS_ONLY_VERSION || version > WITNESSED_VERSION) return Optional.empty();
      var digest = new byte[DIGEST_BYTES];
      data.get(digest);
      if (!Arrays.equals(digest, sha256(solved))) return Optional.empty();
      int minY = data.getInt();
      int maxY = data.getInt();
      if (minY > maxY) return Optional.empty();
      return columns(data, minY, maxY, version >= SURVEY_VERSION);
    } catch (BufferUnderflowException truncated) {
      return Optional.empty();
    }
  }

  /// Reads the strictly increasing columns; any other order means the store is not one to trust.
  private static Optional<SurveyedGround> columns(
      ByteBuffer data, int minY, int maxY, boolean complete) {
    int count = data.getInt();
    if (count < 0 || count > data.remaining() / (complete ? COLUMN_BYTES : TOP_ONLY_BYTES))
      return Optional.empty();
    var columns = new ArrayList<Column>(count);
    for (int i = 0; i < count; i++) {
      FrozenSurface.checkActive();
      int x = data.getInt();
      int z = data.getInt();
      int intact = data.getInt();
      int candidate = complete ? data.getInt() : intact;
      int flags = complete ? data.get() : 0;
      if (intact < minY || intact > maxY || (flags & ~3) != 0) return Optional.empty();
      var column = new Column(x, z, intact, candidate, (flags & 1) != 0, (flags & 2) != 0);
      if (!columns.isEmpty() && !follows(columns.getLast(), column)) return Optional.empty();
      columns.add(column);
    }
    return Optional.of(
        new SurveyedGround(minY, maxY, complete, Collections.unmodifiableList(columns)));
  }

  private static boolean follows(Column before, Column after) {
    return after.x() > before.x() || after.x() == before.x() && after.z() > before.z();
  }

  private static byte[] sha256(ByteBuffer payload) {
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      hash.update(payload.duplicate());
      return hash.digest();
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}
