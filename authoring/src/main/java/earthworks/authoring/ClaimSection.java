package earthworks.authoring;

import static earthworks.authoring.SolvedWriter.isAsciiTokenCharacter;
import static earthworks.authoring.SolvedWriter.writeAsciiToken;

import java.io.DataOutput;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;

/// The claim section that ends a version 3 or 4 formation: a palette of block states, then the
/// claimed runs. One set of claims has exactly one encoding, so the reader refuses every other.
/// Version 4 is version 3 with two more codes, for a run that is kept open and one that is cleared.
final class ClaimSection {
  private static final int MIN_STATE_BYTES = 6;
  private static final int MIN_PROPERTY_BYTES = 4;
  private static final int CLAIM_BYTES = 21;
  private static final int HELD = 0;
  private static final int GIVING_BACK = 1;
  private static final int SEALING = 2;
  private static final int OWED = 3;
  private static final int SPILL = 4;
  private static final int KEPT_OPEN = 5;
  private static final int CLEARED = 6;
  private static final int EMPTY_CELLS_VERSION = 4;

  private ClaimSection() {}

  /// Writes claims that are already sorted by X, Z and Y, disjoint and joined.
  static void write(DataOutput output, List<Formation.Claim> claims) throws IOException {
    var palette = new LinkedHashMap<BlockState, Integer>();
    for (var claim : claims) {
      palette.putIfAbsent(claim.original(), palette.size());
    }

    output.writeInt(palette.size());
    for (var state : palette.keySet()) {
      writeAsciiToken(output, state.block(), "formation palette block ID");
      output.writeInt(state.properties().size());
      // The extension API canonicalizes property names to code-point order.
      for (var property : state.properties().entrySet()) {
        writeAsciiToken(output, property.getKey(), "formation palette property name");
        writeAsciiToken(output, property.getValue(), "formation palette property value");
      }
    }

    output.writeInt(claims.size());
    for (var claim : claims) {
      output.writeInt(claim.x());
      output.writeInt(claim.z());
      output.writeInt(claim.fromY());
      output.writeInt(claim.toY());
      output.writeInt(SolvedWriter.paletteIndex(palette, claim.original()));
      output.writeByte(code(claim));
    }
  }

  private static int code(Formation.Claim claim) {
    if (claim.sealing()) {
      return SEALING;
    }
    if (claim.spill()) {
      return SPILL;
    }
    if (claim.keptOpen()) {
      return KEPT_OPEN;
    }
    if (claim.cleared()) {
      return CLEARED;
    }
    return switch (claim.holding()) {
      case HELD -> HELD;
      case GIVING_BACK -> GIVING_BACK;
      case OWED -> OWED;
    };
  }

  private static Formation.Holding holding(int code) {
    return switch (code) {
      case HELD, SEALING, SPILL, KEPT_OPEN, CLEARED -> Formation.Holding.HELD;
      case GIVING_BACK -> Formation.Holding.GIVING_BACK;
      case OWED -> Formation.Holding.OWED;
      default -> throw new IllegalArgumentException("unknown holding: " + code);
    };
  }

  /// Reads the section of a version 3 or 4 formation, leaving the cursor after its last claim.
  static List<Formation.Claim> read(ByteBuffer input, int version) {
    try {
      var palette = readPalette(input);
      return readClaims(input, palette, version);
    } catch (BufferUnderflowException truncated) {
      throw new IllegalArgumentException("invalid formation length");
    }
  }

  private static List<BlockState> readPalette(ByteBuffer input) {
    var states = new ArrayList<BlockState>();
    var seen = new HashSet<BlockState>();
    for (int remaining = count(input, MIN_STATE_BYTES); remaining > 0; remaining--) {
      String block = token(input);
      var properties = new TreeMap<String, String>();
      String previous = "";
      for (int entries = count(input, MIN_PROPERTY_BYTES); entries > 0; entries--) {
        String name = token(input);
        if (previous.compareTo(name) >= 0) {
          throw new IllegalArgumentException(
              "formation palette properties of " + block + " must strictly increase");
        }
        properties.put(name, token(input));
        previous = name;
      }

      var state = new BlockState(block, properties);
      if (!seen.add(state)) {
        throw new IllegalArgumentException("formation palette repeats " + block);
      }
      states.add(state);
    }
    return states;
  }

  /// Claims follow one another by X, then Z, then Y. Palette entries appear in the order the claims
  /// first use them.
  private static List<Formation.Claim> readClaims(
      ByteBuffer input, List<BlockState> palette, int version) {
    int count = count(input, CLAIM_BYTES);
    if (count == 0) {
      throw new IllegalArgumentException("a version " + version + " formation must hold a claim");
    }
    int highestCode = version == EMPTY_CELLS_VERSION ? CLEARED : SPILL;

    var claims = new ArrayList<Formation.Claim>(count);
    var used = new LinkedHashMap<Integer, BlockState>();
    for (int i = 0; i < count; i++) {
      var claim = readClaim(input, palette, used, highestCode);
      if (!claims.isEmpty()) {
        requireAfter(claims.getLast(), claim);
      }
      claims.add(claim);
    }
    if (used.size() != palette.size()) {
      throw new IllegalArgumentException("formation palette holds an unused state");
    }
    if (version == EMPTY_CELLS_VERSION
        && claims.stream().noneMatch(claim -> claim.keptOpen() || claim.cleared())) {
      throw new IllegalArgumentException("a version 4 formation must keep open or clear a cell");
    }
    return List.copyOf(claims);
  }

  private static Formation.Claim readClaim(
      ByteBuffer input, List<BlockState> palette, Map<Integer, BlockState> used, int highestCode) {
    int x = input.getInt();
    int z = input.getInt();
    int fromY = input.getInt();
    int toY = input.getInt();
    int index = input.getInt();
    int code = input.get();
    if (fromY > toY) {
      throw new IllegalArgumentException(
          "formation claim at " + at(x, z, fromY) + " ends below its start, at Y " + toY);
    }
    if (index < 0 || index >= palette.size() || index > used.size()) {
      throw new IllegalArgumentException(
          "formation claim at " + at(x, z, fromY) + " uses palette entry " + index + " too early");
    }
    if (code < HELD || code > highestCode) {
      throw new IllegalArgumentException(
          "formation claim at " + at(x, z, fromY) + " has an unknown holding: " + code);
    }

    used.put(index, palette.get(index));
    return new Formation.Claim(
        x,
        z,
        fromY,
        toY,
        palette.get(index),
        holding(code),
        code == SEALING,
        code == SPILL,
        code == KEPT_OPEN,
        code == CLEARED);
  }

  private static void requireAfter(Formation.Claim before, Formation.Claim after) {
    int byX = Integer.compare(before.x(), after.x());
    int byColumn = byX != 0 ? byX : Integer.compare(before.z(), after.z());
    if (byColumn > 0 || byColumn == 0 && after.fromY() <= before.toY()) {
      throw new IllegalArgumentException(
          "formation claim at "
              + at(after.x(), after.z(), after.fromY())
              + " must follow the claim before it without overlapping it");
    }
    if (byColumn == 0 && ClaimColumn.continues(before, after)) {
      throw new IllegalArgumentException(
          "formation claims that meet at "
              + at(after.x(), after.z(), after.fromY())
              + " must be one claim");
    }
  }

  private static String at(int x, int z, int y) {
    return "(" + x + ", " + z + "), Y " + y;
  }

  private static int count(ByteBuffer input, int width) {
    int count = input.getInt();
    if (count < 0 || count > input.remaining() / width) {
      throw new IllegalArgumentException("invalid formation length");
    }
    return count;
  }

  private static String token(ByteBuffer input) {
    int length = Byte.toUnsignedInt(input.get());
    if (length == 0) {
      throw new IllegalArgumentException("formation palette holds an empty token");
    }
    var token = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      int character = Byte.toUnsignedInt(input.get());
      if (!isAsciiTokenCharacter(character)) {
        throw new IllegalArgumentException("formation palette holds an invalid token");
      }
      token.append((char) character);
    }
    return token.toString();
  }
}
