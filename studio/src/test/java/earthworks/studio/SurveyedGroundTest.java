package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;

/// A survey is available only when it belongs to the same solved payload.
class SurveyedGroundTest {
  private static final ByteBuffer SOLVED =
      ByteBuffer.wrap("solved".getBytes(StandardCharsets.US_ASCII));

  /// A store with no history, as a solve that writes nothing proposes, and the given survey.
  private static byte[] store(int version, ByteBuffer solved, int[]... survey) throws Exception {
    var bytes = new ByteArrayOutputStream();
    var output = new DataOutputStream(bytes);
    output.writeInt(0x41454753);
    output.writeByte(version);
    output.write(MessageDigest.getInstance("SHA-256").digest(solved.duplicate().array()));
    output.writeInt(-64);
    output.writeInt(8);
    if (version >= 3) {
      output.writeInt(survey.length);
      for (int[] column : survey) {
        for (int i = 0; i < (version == 3 ? 3 : 4); i++) output.writeInt(column[i]);
        if (version >= 4) output.writeByte(column[4]);
      }
    }
    output.writeInt(0);
    output.writeInt(0);
    var checksum = new CRC32();
    checksum.update(bytes.toByteArray());
    output.writeInt((int) checksum.getValue());
    return bytes.toByteArray();
  }

  @Test
  void readsEverySurveyedColumnOfAVersionThreeStore() throws Exception {
    byte[] saved = store(3, SOLVED, new int[] {11, 11, -61}, new int[] {11, 12, -60});

    var survey = SurveyedGround.read(saved, SOLVED);

    assertEquals(
        Optional.of(
            new SurveyedGround(
                -64,
                8,
                false,
                List.of(
                    new SurveyedGround.Column(11, 11, -61, -61, false, false),
                    new SurveyedGround.Column(11, 12, -60, -60, false, false)))),
        survey);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {4, 5, 6})
  void readsShapedHeightsShoreSeedsAndTerracePins(int version) throws Exception {
    byte[] saved = store(version, SOLVED, new int[] {11, 11, -61, -60, 3});

    var survey = SurveyedGround.read(saved, SOLVED).orElseThrow();

    assertEquals(
        new SurveyedGround(
            -64, 8, true, List.of(new SurveyedGround.Column(11, 11, -61, -60, true, true))),
        survey);
    assertEquals(
        Optional.empty(),
        SurveyedGround.read(store(version, SOLVED, new int[] {11, 11, -61, -60, 4}), SOLVED));
  }

  @Test
  void aVersionTwoStoreHasNoSurvey() throws Exception {
    assertEquals(Optional.empty(), SurveyedGround.read(store(2, SOLVED), SOLVED));
  }

  @Test
  void aStoreOfAnotherSolutionHasNoSurvey() throws Exception {
    byte[] saved = store(3, SOLVED, new int[] {0, 0, -61});

    var other = ByteBuffer.wrap("other".getBytes(StandardCharsets.US_ASCII));

    assertEquals(Optional.empty(), SurveyedGround.read(saved, other));
  }

  @Test
  void aDamagedOrUnorderedStoreHasNoSurvey() throws Exception {
    byte[] damaged = store(3, SOLVED, new int[] {0, 0, -61});
    damaged[damaged.length - 6] ^= 1;
    byte[] unordered = store(3, SOLVED, new int[] {0, 1, -61}, new int[] {0, 0, -61});

    assertEquals(Optional.empty(), SurveyedGround.read(damaged, SOLVED));
    assertEquals(Optional.empty(), SurveyedGround.read(unordered, SOLVED));
    assertEquals(Optional.empty(), SurveyedGround.read(new byte[] {1}, SOLVED));
  }
}
