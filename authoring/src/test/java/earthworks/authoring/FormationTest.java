package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// Pins the formation file format, written by hand so the writer cannot vouch for itself.
final class FormationTest {
  private static final int MAGIC = 0x4145464d;
  private static final int WEST_FACE = 1;

  /// Lays out a formation header followed by signed ints.
  private static byte[] formation(int version, int... words) {
    var buffer = ByteBuffer.allocate(5 + words.length * 4);
    buffer.putInt(MAGIC);
    buffer.put((byte) version);
    for (int word : words) {
      buffer.putInt(word);
    }
    return buffer.array();
  }

  /// One road column at (2, 3) with top Y 9, clearance 2 and a west face, plus an opening below it
  /// from Y 5 to Y 7.
  private static byte[] versionTwoWithOpening() {
    return formation(2, 1, 2, 3, 9, 2, WEST_FACE, 1, 2, 3, 5, 7);
  }

  private static byte[] written(Formation.Builder builder) throws IOException {
    var bytes = new ByteArrayOutputStream();
    builder.writeTo(bytes);
    return bytes.toByteArray();
  }

  private static IllegalArgumentException refused(Executable action) {
    return assertThrows(IllegalArgumentException.class, action);
  }

  private static IllegalArgumentException refusedRead(byte[] bytes) {
    return refused(() -> Formation.decode(ByteBuffer.wrap(bytes)));
  }

  @Test
  void versionOneFileStillReadsWithoutOpenings() {
    var bytes = formation(1, 1, 2, 3, 9, 2, WEST_FACE);

    var decoded = Formation.decode(ByteBuffer.wrap(bytes));

    assertEquals(List.of(new Formation.Row(2, 3, 9, 2, WEST_FACE)), decoded.rows());
    assertEquals(List.of(), decoded.openings());
    assertEquals(decoded.rows(), Formation.read(ByteBuffer.wrap(bytes)));
  }

  @Test
  void formationWithoutOpeningIsWrittenInVersionOneUnchanged() throws IOException {
    var builder = Formation.builder().column(2, 3, 9, 2).face(2, 3, 9, Formation.Side.WEST);

    assertArrayEquals(formation(1, 1, 2, 3, 9, 2, WEST_FACE), written(builder));
  }

  @Test
  void openingIsWrittenInVersionTwoAfterTheRows() throws IOException {
    var builder =
        Formation.builder()
            .opening(2, 3, 5, 7)
            .face(2, 3, 9, Formation.Side.WEST)
            .column(2, 3, 9, 2);

    assertArrayEquals(versionTwoWithOpening(), written(builder));
  }

  @Test
  void versionTwoFileReadsItsRowsAndOpenings() {
    var decoded = Formation.decode(ByteBuffer.wrap(versionTwoWithOpening()));

    assertEquals(List.of(new Formation.Row(2, 3, 9, 2, WEST_FACE)), decoded.rows());
    assertEquals(List.of(new Formation.Opening(2, 3, 5, 7)), decoded.openings());
  }

  @Test
  void rowsOnlyReadRefusesAFileThatHoldsOpenings() {
    var refusal = refused(() -> Formation.read(ByteBuffer.wrap(versionTwoWithOpening())));

    assertTrue(refusal.getMessage().contains("openings"), refusal::getMessage);
  }

  @Test
  void unknownVersionIsRefusedAtTheHeaderAsAnOlderReaderWouldRefuseVersionTwo() {
    var refusal = refusedRead(formation(5, 0, 0));

    assertEquals("invalid formation header", refusal.getMessage());
  }

  @Test
  void builderRefusesAnOpeningThatDoesNotRiseUpward() {
    var builder = Formation.builder().column(2, 3, 9, 0);

    var refusal = refused(() -> builder.opening(2, 3, 7, 7));

    assertTrue(refusal.getMessage().contains("fromY below toY"), refusal::getMessage);
  }

  @Test
  void builderRefusesAnOpeningThatReachesTheColumnsTop() {
    var builder = Formation.builder().column(2, 3, 9, 0);

    var refusal = refused(() -> builder.opening(2, 3, 5, 9));

    assertTrue(refusal.getMessage().contains("below the column's top Y 9"), refusal::getMessage);
  }

  @Test
  void builderChecksTheTopWhenTheColumnComesAfterTheOpening() {
    var builder = Formation.builder().opening(2, 3, 5, 9).column(2, 3, 9, 0);

    var refusal = refused(() -> builder.writeTo(new ByteArrayOutputStream()));

    assertTrue(refusal.getMessage().contains("below the column's top Y 9"), refusal::getMessage);
  }

  @Test
  void builderRefusesAnOpeningWithoutAColumnWhenWriting() {
    var builder = Formation.builder().opening(2, 3, 5, 7);

    var refusal = refused(() -> builder.writeTo(new ByteArrayOutputStream()));

    assertTrue(refusal.getMessage().contains("has no column"), refusal::getMessage);
  }

  @Test
  void builderRefusesADifferentSecondOpeningButAcceptsARepeat() throws IOException {
    var builder = Formation.builder().column(2, 3, 9, 0).opening(2, 3, 5, 7);

    builder.opening(2, 3, 5, 7);
    var refusal = refused(() -> builder.opening(2, 3, 4, 7));

    assertTrue(refusal.getMessage().contains("openings disagree"), refusal::getMessage);
    assertEquals(1, Formation.decode(ByteBuffer.wrap(written(builder))).openings().size());
  }

  @Test
  void readerRefusesAnOpeningWithoutARow() {
    var bytes = formation(2, 1, 2, 3, 9, 0, 0, 1, 4, 3, 5, 7);

    assertTrue(refusedRead(bytes).getMessage().contains("has no row"));
  }

  @Test
  void readerRefusesAnOpeningThatReachesTheTop() {
    var bytes = formation(2, 1, 2, 3, 9, 0, 0, 1, 2, 3, 5, 9);

    assertTrue(refusedRead(bytes).getMessage().contains("fromY < toY < top Y 9"));
  }

  @Test
  void readerRefusesAnEmptyOrReversedOpening() {
    var bytes = formation(2, 1, 2, 3, 9, 0, 0, 1, 2, 3, 7, 5);

    assertTrue(refusedRead(bytes).getMessage().contains("fromY < toY < top Y 9"));
  }

  @Test
  void readerRefusesRepeatedAndUnorderedOpenings() {
    var repeated = formation(2, 2, 2, 3, 9, 0, 0, 2, 4, 9, 0, 0, 2, 2, 3, 5, 7, 2, 3, 5, 7);
    var unordered = formation(2, 2, 2, 3, 9, 0, 0, 2, 4, 9, 0, 0, 2, 2, 4, 5, 7, 2, 3, 5, 7);

    assertTrue(refusedRead(repeated).getMessage().contains("be unique"));
    assertTrue(refusedRead(unordered).getMessage().contains("must follow"));
  }

  @Test
  void readerRefusesTrailingBytesAndShortOpeningSections() {
    var trailing = formation(2, 1, 2, 3, 9, 0, 0, 0, 99);
    var truncated = formation(2, 1, 2, 3, 9, 0, 0, 1, 2, 3, 5);
    var missingCount = formation(2, 1, 2, 3, 9, 0, 0);

    assertEquals("invalid formation length", refusedRead(trailing).getMessage());
    assertEquals("invalid formation length", refusedRead(truncated).getMessage());
    assertEquals("invalid formation length", refusedRead(missingCount).getMessage());
  }

  @Test
  void versionOneFileWithTrailingBytesIsStillRefused() {
    var bytes = formation(1, 1, 2, 3, 9, 0, 0, 0);

    assertEquals("invalid formation length", refusedRead(bytes).getMessage());
  }
}
