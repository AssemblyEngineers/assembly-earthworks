package earthworks;

import java.nio.ByteBuffer;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;

/// Reads a frozen AEWS payload without opening files or trusting lengths from the wire.
final class Payload {
  static final int RESTORATIONS_VERSION = 5;
  static final int SOURCE_GUARDS_VERSION = 6;
  static final int PLANTING_GUARDS_VERSION = 7;
  static final int CLAIM_GUARDS_VERSION = 8;
  static final int KEPT_OPEN_VERSION = 9;
  private static final int MAGIC = 0x41455753;
  private static final int DIGEST_BYTES = 32;
  private static final int CRC_POLYNOMIAL = 0xedb88320;
  private static final int WIRE_WORD_BYTES = 4;
  private static final int CHECKSUM_BYTES = 4;
  private static final int MIN_HEADER_BYTES = 5;
  private static final int MIN_PROPERTY_BYTES = 4;
  // The most that the Engine's LoweringRefusal takes. Every refusal here is ASCII.
  private static final int MAX_REFUSAL_LENGTH = 200;

  // Borrow the Engine's position-zero read-only buffer. Both the cursor and the exclusive body
  // end (the checksum's first byte) are absolute offsets in that buffer.
  private final ByteBuffer bytes;
  private final int checksumOffset;
  final int version;
  private int cursor;

  /// Verifies the checksum over the entire body before decoding its magic and version.
  ///
  /// A file that fails here is refused as stale. The Engine runs no solver on any element of a site
  /// while a lowerer refuses in words of its own, and only a solve can replace a file that this
  /// version cannot read, such as one from a later version or one that a merge altered.
  Payload(ByteBuffer bytes) throws LoweringRefusal {
    this.bytes = bytes;
    checksumOffset = bytes.remaining() - CHECKSUM_BYTES;
    if (checksumOffset < MIN_HEADER_BYTES || !checksumMatches()) throw stale();

    int magic = readSignedInt("header magic");
    version = readUnsignedOctet("header version");
    if (magic != MAGIC || version < 1 || version > KEPT_OPEN_VERSION) throw stale();
  }

  /// CRC-32 is reflected and complemented; the registry does not expose a CRC library to lowerers.
  private boolean checksumMatches() {
    int checksum = -1;
    for (int i = 0; i < checksumOffset; i++) {
      checksum ^= bytes.get(i) & 255;
      for (int bit = 0; bit < 8; bit++) {
        checksum = (checksum >>> 1) ^ (CRC_POLYNOMIAL & -(checksum & 1));
      }
    }
    return ~checksum == bigEndianWordAt(checksumOffset);
  }

  /// Refuses a file whose checksum is right and whose content breaks the format. No damage in
  /// transit leaves one, so it keeps blocking and says how to clear it. A reason that leaves no
  /// room for the advice stands alone.
  static LoweringRefusal corrupt(String reason) {
    String sentence = "Saved solution is damaged: " + reason + ".";
    String advised =
        sentence + " Restore both files of the last applied plan, or delete both and solve again.";
    return new LoweringRefusal(advised.length() <= MAX_REFUSAL_LENGTH ? advised : sentence);
  }

  private int readUnsignedOctet(String section) throws LoweringRefusal {
    if (cursor >= checksumOffset) throw truncated(section);
    return bytes.get(cursor++) & 255;
  }

  /// Decodes a wire word at an absolute offset without advancing the body cursor.
  private int bigEndianWordAt(int offset) {
    return (bytes.get(offset) << 24)
        | ((bytes.get(offset + 1) & 255) << 16)
        | ((bytes.get(offset + 2) & 255) << 8)
        | (bytes.get(offset + 3) & 255);
  }

  /// Consumes a signed wire word without crossing into the checksum, locating any truncation.
  int readSignedInt(String section) throws LoweringRefusal {
    if (checksumOffset - cursor < WIRE_WORD_BYTES) throw truncated(section);
    int value = bigEndianWordAt(cursor);
    cursor += WIRE_WORD_BYTES;
    return value;
  }

  /// Bounds entry counts by what the remaining payload bytes could actually encode.
  int count(String section, int minimumEntryBytes) throws LoweringRefusal {
    int countOffset = cursor;
    int count = readSignedInt(section);
    int maximum = (checksumOffset - cursor) / minimumEntryBytes;
    if (count < 0 || count > maximum) {
      throw corrupt(
          "the "
              + section
              + " count at byte "
              + countOffset
              + " is "
              + count
              + "; it must be between 0 and "
              + maximum);
    }
    return count;
  }

  void finish() throws LoweringRefusal {
    if (cursor != checksumOffset) throw corrupt("there is extra data starting at byte " + cursor);
  }

  private LoweringRefusal truncated(String section) {
    return corrupt("the data ends while reading the " + section + " at byte " + cursor);
  }

  /// The own digest comes first, then fits and edges in declaration order, even for repeated
  /// references, so changing any input invalidates the frozen solution.
  void fingerprint(Element element) throws LoweringRefusal {
    digest(element.digest(), "earthwork fingerprint");
    digests(element, Engine.FITS, "Landforms to fit fingerprint");
    digests(element, Engine.EDGES, "Terrace edges fingerprint");
  }

  private void digests(Element element, Name member, String section) throws LoweringRefusal {
    int count = count(section, DIGEST_BYTES);
    if (count != (element.has(member) ? element.count(member) : 0)) throw stale();
    for (int i = 0; i < count; i++) {
      digest(element.digestOf(member, i), section);
    }
  }

  private void digest(ByteBuffer expected, String section) throws LoweringRefusal {
    for (int i = 0; i < DIGEST_BYTES; i++) {
      if (readUnsignedOctet(section) != (expected.get(i) & 255)) throw stale();
    }
  }

  private static LoweringRefusal stale() {
    return new LoweringRefusal("stale_solution");
  }

  /// Decodes nonempty palette tokens that use the restricted ASCII resource alphabet.
  private String token(String section) throws LoweringRefusal {
    int lengthOffset = cursor;
    int length = readUnsignedOctet(section);
    if (length == 0) throw corrupt("the " + section + " is empty at byte " + lengthOffset);
    if (length > checksumOffset - cursor) throw truncated(section);

    String value = "";
    for (int i = 0; i < length; i++) {
      int character = readUnsignedOctet(section);
      if (!isTokenCharacter(character)) {
        throw corrupt("the " + section + " has an invalid character at byte " + (cursor - 1));
      }
      value = value + (char) character;
    }
    return value;
  }

  /// Palette tokens admit only lowercase resource characters; whitespace is not data.
  private static boolean isTokenCharacter(int character) {
    return character >= 'a' && character <= 'z'
        || character >= '0' && character <= '9'
        || character == '_'
        || character == ':'
        || character == '-'
        || character == '.'
        || character == '/';
  }

  /// Validates wire property order before the map can hide duplicates or out-of-order names.
  BlockState state() throws LoweringRefusal {
    String block = token("palette block");
    int propertyCount = count("palette properties", MIN_PROPERTY_BYTES);
    var properties = new TreeMap<String, String>();

    int previousOffset = -1;
    for (int i = 0; i < propertyCount; i++) {
      int offset = cursor;
      String property = token("palette property name");
      if (previousOffset >= 0 && !less(previousOffset, offset)) {
        throw corrupt("a palette property name at byte " + offset + " is out of order or repeated");
      }
      previousOffset = offset;
      properties.put(property, token("palette property value"));
    }
    return new BlockState(block, properties);
  }

  /// Compare encoded ASCII keys in place: the lowerer API does not expose a string comparator.
  private boolean less(int leftOffset, int rightOffset) {
    int leftLength = bytes.get(leftOffset) & 255;
    int rightLength = bytes.get(rightOffset) & 255;
    for (int i = 1; i <= leftLength && i <= rightLength; i++) {
      byte left = bytes.get(leftOffset + i);
      byte right = bytes.get(rightOffset + i);
      if (left != right) return left < right;
    }
    return leftLength < rightLength;
  }
}
