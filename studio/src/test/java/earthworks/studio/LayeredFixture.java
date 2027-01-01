package earthworks.studio;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;

/// Hand-specifies a three-cell fill and independent vegetation edits for the layered wire formats.
final class LayeredFixture {
  private static final int CONTEXT_LENGTH_OFFSET = 9;
  private static final int CONTEXT_OFFSET = CONTEXT_LENGTH_OFFSET + Integer.BYTES;
  private static final int DIGEST_BYTES = 32;
  private static final int WITH_VEGETATION = 3;
  private static final int WITH_OPENINGS = 4;
  private static final int WITH_KEPT_OPEN = 9;

  private LayeredFixture() {}

  /// Reuses the fixture's genuine Engine envelope, not the uniform payload inside it.
  static byte[] solution(int version) throws IOException {
    return solution(version, new FrozenSurface.Column(5, 5, -61, -58));
  }

  /// Builds independent column groups, including a perfectly valid empty solution.
  static byte[] solution(int version, FrozenSurface.Column... columns) throws IOException {
    var rows = new int[columns.length][];
    for (int index = 0; index < columns.length; index++) {
      var column = columns[index];
      rows[index] =
          column.target() > column.intact()
              ? new int[] {
                column.x(),
                column.z(),
                column.intact(),
                column.target(),
                0,
                1,
                column.intact() + 1,
                column.target(),
                0
              }
              : new int[] {column.x(), column.z(), column.intact(), column.target(), 0, 0};
    }
    return encode(version, rows);
  }

  /// A v4 fill has two material runs around an opening, followed by a column without one.
  static byte[] opened() throws IOException {
    return opened(1, -59, -58);
  }

  /// Keeps the envelope and CRC valid when exercising bad opening counts or bounds.
  static byte[] opened(int count, int from, int to) throws IOException {
    return encode(
        WITH_OPENINGS,
        new int[] {5, 5, -61, -56, 0, count, from, to, 2, -60, -60, 0, -57, -56, 0},
        new int[] {6, 5, -58, -60, 0, 0, 0});
  }

  /// A v9 fill with an opening and a gap that a structure keeps open, and a cut with a gap.
  static byte[] keptOpen(int gapFrom, int gapThrough) throws IOException {
    // No source guards and no restorations.
    return payload(
        WITH_KEPT_OPEN,
        new int[] {0},
        new int[] {0},
        new int[] {
          5, 5, -61, -56, 0, 1, -59, -58, 1, gapFrom, gapThrough, 2, -60, -60, 0, -56, -56, 0
        },
        new int[] {6, 5, -56, -61, 0, 0, 1, -59, -59, 0});
  }

  static byte[] restored(int... records) throws IOException {
    return payload(
        5,
        new int[0],
        records,
        new int[] {5, 5, -61, -56, 0, 1, -59, -58, 2, -60, -60, 0, -57, -56, 0});
  }

  /// Both guard layouts refine a cut at an existing cell and leave its geometric footprint intact.
  static byte[] guarded(int version, int... sourceGuards) throws IOException {
    return payload(version, sourceGuards, new int[] {0}, new int[] {5, 5, -59, -61, 0, 0, 0});
  }

  /// One cell in the two-cell opening is already air. Clearing the other leaves the top intact.
  static byte[] exactOnly(boolean opening, boolean placement, boolean restoration)
      throws IOException {
    int[][] rows = opening ? new int[][] {{5, 5, -57, -57, 0, 1, -60, -59, 0}} : new int[0][];
    var writes =
        new ExactWrites(
            opening ? new int[] {1, 5, 5, -60, 0} : new int[] {0},
            placement ? new int[] {1, 6, 6, -60, 0} : new int[] {0},
            restoration ? new int[] {1, 7, 7, -60, 0, 1} : new int[] {0});
    // Studio uses the envelope framing and leaves the context to the Engine.
    byte[] envelope = {'A', 'E', 'J', 'O', 'B', 'D', 'A', 'T', 1, 0, 0, 0, 2, '{', '}'};
    return payload(envelope, 5, new int[0], writes, rows);
  }

  /// The count precedes each independently sorted set of exact cell records.
  private record ExactWrites(int[] clears, int[] placements, int[] restorations) {}

  private static byte[] encode(int version, int[]... rows) throws IOException {
    return payload(version, new int[0], new int[0], rows);
  }

  private static byte[] payload(int version, int[] guards, int[] restorations, int[]... rows)
      throws IOException {
    byte[] uniform = Files.readAllBytes(Path.of("fixture/bay/data/solved/grade.solved"));
    int contextBytes = ByteBuffer.wrap(uniform).getInt(CONTEXT_LENGTH_OFFSET);
    byte[] envelope = Arrays.copyOf(uniform, CONTEXT_OFFSET + contextBytes);
    var writes =
        new ExactWrites(new int[] {1, 4, 4, -59, 0}, new int[] {1, 6, 6, -60, 0}, restorations);
    return payload(envelope, version, guards, writes, rows);
  }

  private static byte[] payload(
      byte[] envelope, int version, int[] guards, ExactWrites exact, int[]... rows)
      throws IOException {
    var bytes = new ByteArrayOutputStream();
    bytes.write(envelope);
    int payload = bytes.size();
    var data = new DataOutputStream(bytes);
    data.writeBytes("AEWS");
    data.writeByte(version);
    // Own digest followed by the two named digest lists, empty in this example.
    data.write(new byte[DIGEST_BYTES]);
    words(data, 0, 0, version >= 5 ? 2 : 1);
    byte[] dirt = "minecraft:dirt".getBytes(StandardCharsets.US_ASCII);
    data.writeByte(dirt.length);
    data.write(dirt);
    words(data, 0);
    if (version == 5) {
      data.writeByte("minecraft:stone".length());
      data.writeBytes("minecraft:stone");
      words(data, 0);
    }
    if (version >= 6) {
      if (version == 6) writeGuardState(data, "minecraft:water", "level", "0");
      else writeGuardState(data, "minecraft:oak_log", "axis", "y");
      words(data, guards);
    }
    words(data, rows.length);
    for (int[] row : rows) words(data, row);
    if (version >= WITH_VEGETATION) {
      words(data, exact.clears());
      words(data, exact.placements());
    }
    if (version >= 5) words(data, exact.restorations());
    var checksum = new CRC32();
    checksum.update(bytes.toByteArray(), payload, bytes.size() - payload);
    data.writeInt((int) checksum.getValue());
    return bytes.toByteArray();
  }

  private static void writeGuardState(
      DataOutputStream data, String block, String property, String value) throws IOException {
    data.writeByte(block.length());
    data.writeBytes(block);
    words(data, 1);
    data.writeByte(property.length());
    data.writeBytes(property);
    data.writeByte(value.length());
    data.writeBytes(value);
  }

  private static void words(DataOutputStream output, int... values) throws IOException {
    for (int value : values) output.writeInt(value);
  }
}
