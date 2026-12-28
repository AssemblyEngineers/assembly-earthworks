package earthworks.authoring;

import static earthworks.authoring.Formation.Holding.GIVING_BACK;
import static earthworks.authoring.Formation.Holding.HELD;
import static earthworks.authoring.Formation.Holding.OWED;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/// Pins versions 3 and 4 of the formation format. Version 3 adds claimed cells, and version 4 the
/// claims that keep cells open.
final class FormationClaimsTest {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState STAIRS =
      new BlockState("minecraft:oak_stairs", Map.of("half", "bottom", "facing", "north"));
  private static final BlockState LEAVES = new BlockState("minecraft:oak_leaves", Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());

  /// One row and opening at (2, 3), stairs held at (-1, 4), and above the row's column one cell of
  /// air given back below five that are held, of which the lower two seal, then owed leaves and a
  /// spill.
  private static final List<Formation.Claim> FIXTURE_CLAIMS =
      List.of(
          new Formation.Claim(-1, 4, -3, -1, STAIRS, HELD),
          new Formation.Claim(2, 3, 4, 4, AIR, GIVING_BACK),
          new Formation.Claim(2, 3, 5, 6, AIR, HELD, true),
          new Formation.Claim(2, 3, 7, 9, AIR, HELD),
          new Formation.Claim(2, 3, 10, 10, LEAVES, OWED),
          new Formation.Claim(2, 3, 11, 11, AIR, HELD, false, true));

  /// The claims of the version 4 file: those of version 3, two cells kept open and two cleared
  /// above them, and a column without a row that keeps two runs open and clears one.
  private static final List<Formation.Claim> KEPT_OPEN_CLAIMS =
      Stream.concat(
              FIXTURE_CLAIMS.stream(),
              Stream.of(
                  keptOpen(2, 3, 12, 13, AIR),
                  cleared(2, 3, 14, 15, AIR),
                  keptOpen(5, 0, 1, 2, STONE),
                  keptOpen(5, 0, 6, 7, STONE),
                  cleared(5, 0, 8, 9, STONE)))
          .toList();

  private static Formation.Claim cleared(int x, int z, int fromY, int toY, BlockState original) {
    return new Formation.Claim(x, z, fromY, toY, original, HELD, false, false, false, true);
  }

  private static Formation.Claim keptOpen(int x, int z, int fromY, int toY, BlockState original) {
    return new Formation.Claim(x, z, fromY, toY, original, HELD, false, false, true);
  }

  private static byte[] fixture() throws IOException {
    return fixture(3);
  }

  private static byte[] fixture(int version) throws IOException {
    var text = Files.readString(Path.of("tests/store/formation-v" + version + ".hex"));
    return HexFormat.of().parseHex(text.replace("\n", ""));
  }

  private static byte[] written(Formation.Builder builder) throws IOException {
    var bytes = new ByteArrayOutputStream();
    builder.writeTo(bytes);
    return bytes.toByteArray();
  }

  private static Formation.Decoded decode(byte[] bytes) {
    return Formation.decode(ByteBuffer.wrap(bytes));
  }

  private static String refused(Executable action) {
    return assertThrows(IllegalArgumentException.class, action).getMessage();
  }

  /// A palette state laid out by hand: its ID, then each property's name and value.
  private record State(String block, String... properties) {}

  private record Run(int x, int z, int fromY, int toY, int state, int holding) {}

  private static final List<State> ONE_AIR = List.of(new State("minecraft:air"));

  /// A version 3 file with no rows or openings.
  private static byte[] claimsOnly(List<State> palette, Run... runs) throws IOException {
    return claimsOnly(3, palette, runs);
  }

  private static byte[] claimsOnly(int version, List<State> palette, Run... runs)
      throws IOException {
    var bytes = new ByteArrayOutputStream();
    var data = new DataOutputStream(bytes);
    data.writeInt(0x4145464d);
    data.writeByte(version);
    data.writeInt(0);
    data.writeInt(0);
    data.writeInt(palette.size());
    for (var state : palette) {
      token(data, state.block());
      data.writeInt(state.properties().length / 2);
      for (String property : state.properties()) token(data, property);
    }
    data.writeInt(runs.length);
    for (var run : runs) {
      data.writeInt(run.x());
      data.writeInt(run.z());
      data.writeInt(run.fromY());
      data.writeInt(run.toY());
      data.writeInt(run.state());
      data.writeByte(run.holding());
    }
    return bytes.toByteArray();
  }

  private static void token(DataOutputStream data, String token) throws IOException {
    data.writeByte(token.length());
    data.writeBytes(token);
  }

  private static String refusedRead(List<State> palette, Run... runs) throws IOException {
    var bytes = claimsOnly(palette, runs);
    return refused(() -> decode(bytes));
  }

  @Nested
  class Layout {
    @Test
    void committedFileReadsItsRowsOpeningsAndClaims() throws IOException {
      var decoded = decode(fixture());

      assertEquals(List.of(new Formation.Row(2, 3, 9, 2, 1)), decoded.rows());
      assertEquals(List.of(new Formation.Opening(2, 3, 5, 7)), decoded.openings());
      assertEquals(FIXTURE_CLAIMS, decoded.claims());
    }

    @Test
    void anyOrderOfTheSameClaimsIsWrittenAsTheCommittedFile() throws IOException {
      var formation =
          Formation.builder()
              .column(2, 3, 9, 2)
              .face(2, 3, 9, Formation.Side.WEST)
              .opening(2, 3, 5, 7)
              .seal(2, 3, 5, 6)
              .spill(2, 3, 11, 11)
              .hold(2, 3, 11, 11, AIR)
              .hold(2, 3, 8, 9, AIR)
              .giveBack(2, 3, 4, 6, AIR)
              .hold(2, 3, 5, 7, AIR)
              .hold(-1, 4, -1, -1, STAIRS)
              .hold(-1, 4, -3, -2, STAIRS)
              .owe(2, 3, 10, 10, LEAVES);

      assertArrayEquals(fixture(), written(formation));
    }

    @Test
    void committedVersionFourFileReadsItsClaims() throws IOException {
      var decoded = decode(fixture(4));

      assertEquals(List.of(new Formation.Row(2, 3, 9, 2, 1)), decoded.rows());
      assertEquals(List.of(new Formation.Opening(2, 3, 5, 7)), decoded.openings());
      assertEquals(KEPT_OPEN_CLAIMS, decoded.claims());
    }

    @Test
    void anyOrderOfTheSameClaimsIsWrittenAsTheVersionFourFile() throws IOException {
      var formation =
          Formation.builder()
              .keepOpen(5, 0, 6, 7)
              .clear(5, 0, 8, 9, STONE)
              .clear(2, 3, 14, 15, AIR)
              .keepOpen(2, 3, 13, 13)
              .hold(5, 0, 6, 7, STONE)
              .hold(5, 0, 1, 2, STONE)
              .hold(2, 3, 11, 13, AIR)
              .column(2, 3, 9, 2)
              .face(2, 3, 9, Formation.Side.WEST)
              .opening(2, 3, 5, 7)
              .seal(2, 3, 5, 6)
              .spill(2, 3, 11, 11)
              .keepOpen(2, 3, 12, 12)
              .keepOpen(5, 0, 1, 2)
              .hold(2, 3, 8, 9, AIR)
              .giveBack(2, 3, 4, 6, AIR)
              .hold(2, 3, 5, 7, AIR)
              .hold(-1, 4, -3, -1, STAIRS)
              .owe(2, 3, 10, 10, LEAVES);

      assertArrayEquals(fixture(4), written(formation));
    }

    @Test
    void claimNeedsNoRow() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 4, AIR);

      var expected = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 0));

      assertArrayEquals(expected, written(formation));
      assertEquals(List.of(new Formation.Claim(2, 3, 4, 4, AIR, HELD)), decode(expected).claims());
    }

    @Test
    void decodedKeepsItsShapeForAFormationWithoutClaims() {
      var decoded = new Formation.Decoded(List.of(), List.of());

      assertEquals(List.of(), decoded.claims());
    }
  }

  @Nested
  class Builder {
    @Test
    void heldWinsWhereTwoClaimsOfOneOriginalOverlap() throws IOException {
      var formation = Formation.builder().giveBack(0, 0, 1, 9, AIR).hold(0, 0, 4, 5, AIR);
      formation.giveBack(0, 0, 3, 6, AIR);

      var claims = decode(written(formation)).claims();

      assertEquals(
          List.of(
              new Formation.Claim(0, 0, 1, 3, AIR, GIVING_BACK),
              new Formation.Claim(0, 0, 4, 5, AIR, HELD),
              new Formation.Claim(0, 0, 6, 9, AIR, GIVING_BACK)),
          claims);
    }

    @Test
    void anOwedCellYieldsToAHoldAndOutranksAGiveBack() throws IOException {
      var owedFirst =
          Formation.builder().owe(0, 0, 1, 9, AIR).hold(0, 0, 4, 5, AIR).giveBack(0, 0, 0, 9, AIR);
      var owedLast =
          Formation.builder().giveBack(0, 0, 0, 9, AIR).hold(0, 0, 4, 5, AIR).owe(0, 0, 1, 9, AIR);

      var claims = decode(written(owedFirst)).claims();

      assertEquals(
          List.of(
              new Formation.Claim(0, 0, 0, 0, AIR, GIVING_BACK),
              new Formation.Claim(0, 0, 1, 3, AIR, OWED),
              new Formation.Claim(0, 0, 4, 5, AIR, HELD),
              new Formation.Claim(0, 0, 6, 9, AIR, OWED)),
          claims);
      assertArrayEquals(written(owedFirst), written(owedLast));
    }

    @Test
    void anOwedCellWithAnotherOriginalIsRefusedInEitherOrder() {
      var owedFirst = Formation.builder().owe(2, 3, 4, 4, LEAVES);
      var owedLast = Formation.builder().hold(2, 3, 4, 4, AIR);

      assertTrue(
          refused(() -> owedFirst.hold(2, 3, 4, 4, AIR)).startsWith("formation claims disagree"));
      assertTrue(
          refused(() -> owedLast.owe(2, 3, 4, 4, LEAVES)).startsWith("formation claims disagree"));
      assertTrue(
          refused(() -> owedFirst.owe(2, 3, 4, 4, DIRT)).startsWith("formation claims disagree"));
    }

    @Test
    void runsReachingBothEndsOfTheHeightRangeMerge() throws IOException {
      var formation =
          Formation.builder()
              .hold(0, 0, 0, Integer.MAX_VALUE, AIR)
              .hold(0, 0, Integer.MIN_VALUE, 0, AIR);

      assertEquals(
          List.of(new Formation.Claim(0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE, AIR, HELD)),
          decode(written(formation)).claims());
    }

    @Test
    void aSecondOriginalIsRefusedAndLeavesTheFirst() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 6, AIR);

      var reason = refused(() -> formation.giveBack(2, 3, 1, 5, DIRT));

      assertTrue(reason.startsWith("formation claims disagree at (2, 3), Y 4:"), reason);
      assertEquals(
          List.of(new Formation.Claim(2, 3, 4, 6, AIR, HELD)), decode(written(formation)).claims());
    }

    @Test
    void reversedRunIsRefused() {
      var reason = refused(() -> Formation.builder().hold(2, 3, 5, 4, AIR));

      assertEquals("formation claim at (2, 3) must not have fromY above toY; got 5, 4", reason);
    }

    @Test
    void originalThatTheFileCannotHoldIsRefused() {
      var unnamed = new BlockState("Minecraft:Dirt", Map.of());
      var long_ = new BlockState("minecraft:dirt", Map.of("a", "b".repeat(256)));

      assertTrue(
          refused(() -> Formation.builder().hold(0, 0, 0, 0, unnamed)).contains("invalid token"));
      assertTrue(
          refused(() -> Formation.builder().hold(0, 0, 0, 0, long_)).contains("invalid token"));
    }
  }

  @Nested
  class Refusals {
    @Test
    void rowsOnlyReadRefusesAFileThatHoldsClaims() throws IOException {
      var bytes = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 0));

      var reason = refused(() -> Formation.read(ByteBuffer.wrap(bytes)));

      assertEquals(
          "formation holds claims; read it with Formation.decode so none is dropped", reason);
    }

    @Test
    void versionThreeWithoutAClaim() throws IOException {
      assertEquals("a version 3 formation must hold a claim", refusedRead(List.of()));
    }

    @Test
    void trailingAndMissingBytes() throws IOException {
      var bytes = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 0));
      var longer = Arrays.copyOf(bytes, bytes.length + 1);

      assertEquals("invalid formation length", refused(() -> decode(longer)));
      for (int length = 9; length < bytes.length; length++) {
        var shorter = Arrays.copyOf(bytes, length);
        assertEquals("invalid formation length", refused(() -> decode(shorter)));
      }
    }

    @Test
    void runsOutOfOrder() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 0), new Run(1, 9, 4, 4, 0, 0));

      assertTrue(reason.contains("must follow the claim before it"), reason);
    }

    @Test
    void runsThatOverlap() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 6, 0, 0), new Run(2, 3, 6, 7, 0, 1));

      assertTrue(reason.contains("without overlapping it"), reason);
    }

    @Test
    void equalRunsThatTouch() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 6, 0, 0), new Run(2, 3, 7, 7, 0, 0));

      assertEquals("formation claims that meet at (2, 3), Y 7 must be one claim", reason);
    }

    @Test
    void reversedRun() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 3, 0, 0));

      assertEquals("formation claim at (2, 3), Y 4 ends below its start, at Y 3", reason);
    }

    @Test
    void unknownHolding() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 5));

      assertEquals("formation claim at (2, 3), Y 4 has an unknown holding: 5", reason);
    }

    @Test
    void owedRunsReadBackAndEqualOnesThatTouchAreRefused() throws IOException {
      var bytes = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 3));
      var split = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 3), new Run(2, 3, 5, 5, 0, 3));

      assertEquals(List.of(new Formation.Claim(2, 3, 4, 4, AIR, OWED)), decode(bytes).claims());
      assertArrayEquals(bytes, written(Formation.builder().owe(2, 3, 4, 4, AIR)));
      assertTrue(split.contains("must be one claim"), split);
    }

    @Test
    void paletteOutOfFirstUseOrderOrOutOfRange() throws IOException {
      var two = List.of(new State("minecraft:air"), new State("minecraft:dirt"));

      assertTrue(refusedRead(two, new Run(2, 3, 4, 4, 1, 0)).contains("palette entry 1"));
      assertTrue(refusedRead(ONE_AIR, new Run(2, 3, 4, 4, -1, 0)).contains("palette entry -1"));
      assertTrue(refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 1, 0)).contains("palette entry 1"));
    }

    @Test
    void paletteWithAnUnusedOrRepeatedState() throws IOException {
      var run = new Run(2, 3, 4, 4, 0, 0);
      var unused = List.of(new State("minecraft:air"), new State("minecraft:dirt"));
      var repeated = List.of(new State("minecraft:air"), new State("minecraft:air"));

      assertEquals("formation palette holds an unused state", refusedRead(unused, run));
      assertEquals("formation palette repeats minecraft:air", refusedRead(repeated, run));
    }

    @Test
    void propertiesOutOfOrderAndInvalidTokens() throws IOException {
      var run = new Run(2, 3, 4, 4, 0, 0);
      var unsorted = List.of(new State("minecraft:air", "b", "1", "a", "1"));

      assertEquals(
          "formation palette properties of minecraft:air must strictly increase",
          refusedRead(unsorted, run));
      assertEquals(
          "formation palette holds an invalid token",
          refusedRead(List.of(new State("Stone")), run));
      assertEquals(
          "formation palette holds an empty token", refusedRead(List.of(new State("")), run));
    }
  }

  @Nested
  class Sealing {
    @Test
    void sealingACellAgainChangesNoByte() throws IOException {
      var builder = Formation.builder().hold(2, 3, 5, 9, AIR).seal(2, 3, 5, 6);
      var once = written(builder);

      assertArrayEquals(once, written(builder.seal(2, 3, 6, 6)));
    }

    @Test
    void aSealOverSeveralHoldsIsOneRun() throws IOException {
      var builder =
          Formation.builder()
              .hold(2, 3, 4, 5, AIR)
              .hold(2, 3, 6, 9, AIR)
              .seal(2, 3, 5, 6)
              .seal(2, 3, 4, 4)
              .seal(2, 3, 7, 9);

      var claims = decode(written(builder)).claims();

      assertEquals(List.of(new Formation.Claim(2, 3, 4, 9, AIR, HELD, true)), claims);
    }

    @Test
    void aSealKeepsTheOriginalOfEachCell() throws IOException {
      var builder = Formation.builder().hold(2, 3, 4, 4, DIRT).hold(2, 3, 5, 5, AIR);

      var claims = decode(written(builder.seal(2, 3, 4, 5))).claims();

      assertEquals(
          List.of(
              new Formation.Claim(2, 3, 4, 4, DIRT, HELD, true),
              new Formation.Claim(2, 3, 5, 5, AIR, HELD, true)),
          claims);
    }

    @Test
    void aSealedCellWithoutAHoldIsRefused() {
      var unheld = Formation.builder().hold(2, 3, 4, 5, AIR).seal(2, 3, 5, 6);
      var givenBack = Formation.builder().giveBack(2, 3, 4, 4, AIR).seal(2, 3, 4, 4);
      var alone = Formation.builder().seal(2, 3, 4, 4);

      assertEquals(
          "formation seal at (2, 3), Y 6 has no hold; hold each sealed cell",
          refused(() -> written(unheld)));
      assertTrue(refused(() -> written(givenBack)).contains("Y 4 has no hold"));
      assertTrue(refused(() -> written(alone)).contains("Y 4 has no hold"));
    }

    @Test
    void aRefusedSealLeavesTheFileAsItWas(@TempDir Path directory) throws IOException {
      var file = Files.write(directory.resolve("formation"), fixture());
      var unheld = Formation.builder().seal(2, 3, 4, 4);

      refused(() -> unheld.writeTo(file));

      assertArrayEquals(fixture(), Files.readAllBytes(file));
    }

    @Test
    void reversedSealIsRefused() {
      var builder = Formation.builder();

      var reason = refused(() -> builder.seal(2, 3, 5, 4));

      assertEquals("formation seal at (2, 3) must not have fromY above toY; got 5, 4", reason);
    }

    @Test
    void onlyAHeldClaimSeals() {
      var reason = refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, GIVING_BACK, true));

      assertEquals("only a held claim can seal; got GIVING_BACK", reason);
      assertEquals(
          "only a held claim can seal; got OWED",
          refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, OWED, true)));
      var owed = Formation.builder().owe(2, 3, 4, 4, AIR).seal(2, 3, 4, 4);
      assertTrue(refused(() -> written(owed)).contains("Y 4 has no hold"));
    }

    @Test
    void versionFiveIsRefused() throws IOException {
      var bytes = claimsOnly(5, ONE_AIR, new Run(2, 3, 4, 4, 0, 5));

      assertEquals("invalid formation header", refused(() -> decode(bytes)));
    }

    @Test
    void equalSealingRunsThatTouch() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 2), new Run(2, 3, 5, 5, 0, 2));

      assertTrue(reason.contains("must be one claim"), reason);
    }
  }

  @Nested
  class Spill {
    @Test
    void aSpillIsHoldingFour() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);
      var expected = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 4));

      assertArrayEquals(expected, written(formation));
      assertEquals(
          List.of(new Formation.Claim(2, 3, 4, 4, AIR, HELD, false, true)),
          decode(expected).claims());
    }

    @Test
    void aHoldingWithItsTopBitSetIsUnknown() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 255));

      assertEquals("formation claim at (2, 3), Y 4 has an unknown holding: -1", reason);
    }

    @Test
    void aHoldOutranksAnOwedClaimAndCanSpill() throws IOException {
      var owedFirst = Formation.builder().owe(2, 3, 4, 4, AIR).hold(2, 3, 4, 4, AIR);
      var owedLast = Formation.builder().hold(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);
      owedLast.owe(2, 3, 4, 4, AIR);
      owedFirst.spill(2, 3, 4, 4);

      var expected = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 4));

      assertArrayEquals(expected, written(owedFirst));
      assertArrayEquals(expected, written(owedLast));
    }

    @Test
    void anOwedCellCannotSpill() {
      var owed = Formation.builder().owe(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);

      assertTrue(refused(() -> written(owed)).contains("Y 4 has no hold"));
      assertEquals(
          "only a held claim can spill; got OWED",
          refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, OWED, false, true)));
    }

    @Test
    void spillingACellAgainChangesNoByte() throws IOException {
      var builder = Formation.builder().hold(2, 3, 5, 9, AIR).spill(2, 3, 5, 6);
      var once = written(builder);

      assertArrayEquals(once, written(builder.spill(2, 3, 6, 6)));
    }

    @Test
    void aSpillSplitsTheHoldAroundIt() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 9, AIR).spill(2, 3, 6, 7);
      formation.hold(2, 3, 5, 8, AIR);

      assertEquals(
          List.of(
              new Formation.Claim(2, 3, 4, 5, AIR, HELD),
              new Formation.Claim(2, 3, 6, 7, AIR, HELD, false, true),
              new Formation.Claim(2, 3, 8, 9, AIR, HELD)),
          decode(written(formation)).claims());
    }

    /// A hold declared after a first write adds to a column that already holds a spill.
    @Test
    void aLaterHoldKeepsTheSpill() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 9, AIR).spill(2, 3, 4, 9);
      written(formation);

      formation.hold(2, 3, 6, 7, AIR);

      assertEquals(
          List.of(new Formation.Claim(2, 3, 4, 9, AIR, HELD, false, true)),
          decode(written(formation)).claims());
    }

    @Test
    void aSpillWithoutAHoldIsRefused() {
      var unheld = Formation.builder().hold(2, 3, 4, 5, AIR).spill(2, 3, 5, 6);
      var givenBack = Formation.builder().giveBack(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);
      var alone = Formation.builder().spill(2, 3, 4, 4);

      assertEquals(
          "formation spill at (2, 3), Y 6 has no hold; hold each spill cell",
          refused(() -> written(unheld)));
      assertTrue(refused(() -> written(givenBack)).contains("Y 4 has no hold"));
      assertTrue(refused(() -> written(alone)).contains("Y 4 has no hold"));
    }

    @Test
    void aCellCannotSealAndSpill() {
      var sealFirst = Formation.builder().hold(2, 3, 4, 9, AIR).seal(2, 3, 4, 6).spill(2, 3, 6, 8);
      var spillFirst = Formation.builder().hold(2, 3, 4, 9, AIR).spill(2, 3, 8, 8).seal(2, 3, 7, 9);

      assertEquals(
          "formation spill at (2, 3), Y 6 is sealed; a cell cannot seal and spill",
          refused(() -> written(sealFirst)));
      assertEquals(
          "formation spill at (2, 3), Y 8 is sealed; a cell cannot seal and spill",
          refused(() -> written(spillFirst)));
    }

    @Test
    void aSealMayEndWhereASpillBegins() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 6, AIR).seal(2, 3, 4, 5).spill(2, 3, 6, 6);

      assertEquals(
          List.of(
              new Formation.Claim(2, 3, 4, 5, AIR, HELD, true),
              new Formation.Claim(2, 3, 6, 6, AIR, HELD, false, true)),
          decode(written(formation)).claims());
    }

    @Test
    void reversedSpillIsRefused() {
      var builder = Formation.builder();

      var reason = refused(() -> builder.spill(2, 3, 5, 4));

      assertEquals("formation spill at (2, 3) must not have fromY above toY; got 5, 4", reason);
    }

    @Test
    void onlyAHeldClaimSpillsAndItDoesNotSeal() {
      var givenBack = refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, GIVING_BACK, false, true));
      var both = refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, HELD, true, true));

      assertEquals("only a held claim can spill; got GIVING_BACK", givenBack);
      assertEquals("a claim cannot both seal and spill", both);
    }

    @Test
    void equalSpillRunsThatTouch() throws IOException {
      var reason = refusedRead(ONE_AIR, new Run(2, 3, 4, 4, 0, 4), new Run(2, 3, 5, 5, 0, 4));

      assertTrue(reason.contains("must be one claim"), reason);
    }
  }

  @Nested
  class Cleared {
    @Test
    void aClearedCellIsHoldingSixInAVersionFourFile() throws IOException {
      var formation = Formation.builder().clear(2, 3, 4, 4, DIRT);
      var expected = claimsOnly(4, List.of(new State("minecraft:dirt")), new Run(2, 3, 4, 4, 0, 6));

      assertArrayEquals(expected, written(formation));
      assertEquals(List.of(cleared(2, 3, 4, 4, DIRT)), decode(expected).claims());
    }

    @Test
    void aVersionThreeFileHasNoSuchHolding() throws IOException {
      var bytes = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 6));

      assertEquals(
          "formation claim at (2, 3), Y 4 has an unknown holding: 6", refused(() -> decode(bytes)));
    }

    /// One formation holds what its structure writes there, so another declaration that clears the
    /// cell takes nothing from that.
    @Test
    void aCellThatIsAlsoHeldIsNotClearedInEitherOrder() throws IOException {
      var held = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 0));
      var clearedFirst = Formation.builder().clear(2, 3, 4, 4, AIR).hold(2, 3, 4, 4, AIR);
      var heldFirst = Formation.builder().hold(2, 3, 4, 4, AIR).clear(2, 3, 4, 4, AIR);

      assertArrayEquals(held, written(clearedFirst));
      assertArrayEquals(held, written(heldFirst));
    }

    @Test
    void aClearedRunSplitsFromTheHoldBesideIt() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 5, AIR).clear(2, 3, 6, 7, AIR);

      assertEquals(
          List.of(new Formation.Claim(2, 3, 4, 5, AIR, HELD), cleared(2, 3, 6, 7, AIR)),
          decode(written(formation)).claims());
    }

    @Test
    void sealingSpillingAndKeepingOpenTakeTheMarkOff() throws IOException {
      var sealed = Formation.builder().clear(2, 3, 4, 4, AIR).seal(2, 3, 4, 4);
      var spilled = Formation.builder().clear(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);
      var open = Formation.builder().clear(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4);

      assertArrayEquals(claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 2)), written(sealed));
      assertArrayEquals(claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 4)), written(spilled));
      assertArrayEquals(claimsOnly(4, ONE_AIR, new Run(2, 3, 4, 4, 0, 5)), written(open));
    }

    @Test
    void aClaimThatSealsSpillsOrIsKeptOpenIsNotCleared() {
      var sealing = new Formation.Claim(2, 3, 4, 4, AIR, HELD, true, false, false, true);
      var spilling = new Formation.Claim(2, 3, 4, 4, AIR, HELD, false, true, false, true);
      var open = new Formation.Claim(2, 3, 4, 4, AIR, HELD, false, false, true, true);

      assertFalse(sealing.cleared());
      assertFalse(spilling.cleared());
      assertFalse(open.cleared());
    }

    @Test
    void onlyAHeldClaimIsCleared() {
      var reason =
          refused(
              () -> new Formation.Claim(2, 3, 4, 4, AIR, GIVING_BACK, false, false, false, true));

      assertEquals("only a held claim can be cleared; got GIVING_BACK", reason);
    }

    @Test
    void reversedRunIsRefused() {
      var builder = Formation.builder();

      var reason = refused(() -> builder.clear(2, 3, 5, 4, AIR));

      assertTrue(reason.contains("must not have fromY above toY; got 5, 4"), reason);
    }
  }

  @Nested
  class KeptOpen {
    @Test
    void aCellKeptOpenIsHoldingFiveInAVersionFourFile() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4);
      var expected = claimsOnly(4, ONE_AIR, new Run(2, 3, 4, 4, 0, 5));

      assertArrayEquals(expected, written(formation));
      assertEquals(List.of(keptOpen(2, 3, 4, 4, AIR)), decode(expected).claims());
    }

    @Test
    void aVersionFourFileKeepsACellOpen() throws IOException {
      var without = claimsOnly(4, ONE_AIR, new Run(2, 3, 4, 4, 0, 2));
      var empty = claimsOnly(4, List.of());

      assertEquals(
          "a version 4 formation must keep open or clear a cell", refused(() -> decode(without)));
      assertEquals("a version 4 formation must hold a claim", refused(() -> decode(empty)));
    }

    @Test
    void aVersionFourFileStillRefusesAnUnknownHolding() throws IOException {
      var bytes = claimsOnly(4, ONE_AIR, new Run(2, 3, 4, 4, 0, 7));

      assertEquals(
          "formation claim at (2, 3), Y 4 has an unknown holding: 7", refused(() -> decode(bytes)));
    }

    @Test
    void equalRunsKeptOpenThatTouchAreRefused() throws IOException {
      var bytes = claimsOnly(4, ONE_AIR, new Run(2, 3, 4, 4, 0, 5), new Run(2, 3, 5, 5, 0, 5));

      assertTrue(refused(() -> decode(bytes)).contains("must be one claim"));
    }

    @Test
    void rowsOnlyReadRefusesAVersionFourFile() throws IOException {
      var bytes = written(Formation.builder().hold(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4));

      assertEquals(
          "formation holds claims; read it with Formation.decode so none is dropped",
          refused(() -> Formation.read(ByteBuffer.wrap(bytes))));
    }

    @Test
    void aCellThatIsAlsoASpillIsASpillInEitherOrder() throws IOException {
      var openFirst = Formation.builder().hold(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4);
      openFirst.spill(2, 3, 4, 4);
      var spillFirst = Formation.builder().hold(2, 3, 4, 4, AIR).spill(2, 3, 4, 4);
      written(spillFirst);
      spillFirst.keepOpen(2, 3, 4, 4);
      var writtenOpen = Formation.builder().hold(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4);
      written(writtenOpen);
      writtenOpen.spill(2, 3, 4, 4);

      var expected = claimsOnly(ONE_AIR, new Run(2, 3, 4, 4, 0, 4));

      assertArrayEquals(expected, written(openFirst));
      assertArrayEquals(expected, written(spillFirst));
      assertArrayEquals(expected, written(writtenOpen));
    }

    @Test
    void aClaimThatIsBothIsASpill() {
      var both = new Formation.Claim(2, 3, 4, 4, AIR, HELD, false, true, true);

      assertEquals(new Formation.Claim(2, 3, 4, 4, AIR, HELD, false, true), both);
    }

    @Test
    void keepingACellOpenAgainOrLaterHoldingItChangesNoByte() throws IOException {
      var builder = Formation.builder().hold(2, 3, 5, 9, AIR).keepOpen(2, 3, 5, 9);
      var once = written(builder);

      builder.keepOpen(2, 3, 6, 6).hold(2, 3, 6, 7, AIR).owe(2, 3, 6, 7, AIR);

      assertArrayEquals(once, written(builder));
    }

    @Test
    void aRunKeptOpenSplitsTheHoldAroundIt() throws IOException {
      var formation = Formation.builder().hold(2, 3, 4, 9, AIR).keepOpen(2, 3, 6, 7);

      assertEquals(
          List.of(
              new Formation.Claim(2, 3, 4, 5, AIR, HELD),
              keptOpen(2, 3, 6, 7, AIR),
              new Formation.Claim(2, 3, 8, 9, AIR, HELD)),
          decode(written(formation)).claims());
    }

    @Test
    void aCellKeptOpenWithoutAHoldIsRefused() {
      var unheld = Formation.builder().hold(2, 3, 4, 5, AIR).keepOpen(2, 3, 5, 6);
      var givenBack = Formation.builder().giveBack(2, 3, 4, 4, AIR).keepOpen(2, 3, 4, 4);
      var alone = Formation.builder().keepOpen(2, 3, 4, 4);

      assertEquals(
          "formation keep open at (2, 3), Y 6 has no hold; hold each cell kept open",
          refused(() -> written(unheld)));
      assertTrue(refused(() -> written(givenBack)).contains("Y 4 has no hold"));
      assertTrue(refused(() -> written(alone)).contains("Y 4 has no hold"));
    }

    @Test
    void aCellCannotSealAndBeKeptOpen() throws IOException {
      var sealFirst = Formation.builder().hold(2, 3, 4, 9, AIR).seal(2, 3, 4, 6);
      sealFirst.keepOpen(2, 3, 6, 8);
      var openFirst = Formation.builder().hold(2, 3, 4, 9, AIR).keepOpen(2, 3, 8, 8);
      written(openFirst);
      openFirst.seal(2, 3, 7, 9);

      assertEquals(
          "formation keep open at (2, 3), Y 6 is sealed; a cell cannot seal and be kept open",
          refused(() -> written(sealFirst)));
      assertEquals(
          "formation keep open at (2, 3), Y 8 is sealed; a cell cannot seal and be kept open",
          refused(() -> written(openFirst)));
    }

    @Test
    void onlyAHeldClaimIsKeptOpenAndItDoesNotSeal() {
      var givenBack =
          refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, GIVING_BACK, false, false, true));
      var sealing = refused(() -> new Formation.Claim(2, 3, 4, 4, AIR, HELD, true, false, true));

      assertEquals("only a held claim can be kept open; got GIVING_BACK", givenBack);
      assertEquals("a claim cannot both seal and be kept open", sealing);
    }

    @Test
    void reversedRunIsRefused() {
      var builder = Formation.builder();

      var reason = refused(() -> builder.keepOpen(2, 3, 5, 4));

      assertEquals("formation keep open at (2, 3) must not have fromY above toY; got 5, 4", reason);
    }
  }
}
