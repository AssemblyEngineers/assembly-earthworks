package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/// Verifies the default-state evidence that can enter an exact support query.
final class VanillaTraitsTest {
  @Test
  void authoredDefaultsMatchThePinnedVanillaRegistry() throws NoSuchAlgorithmException {
    var ids =
        Stream.of(
                Ground.ROCK,
                Ground.SOIL,
                VanillaTraits.LOG,
                VanillaTraits.LEAVES,
                VanillaTraits.SIMPLE_PLANTS,
                Set.of("vine"))
            .flatMap(Set::stream)
            .distinct()
            .sorted()
            .toList();

    var actual = new StringBuilder();
    for (String id : ids) {
      String block = "minecraft:" + id;
      var defaults = VanillaTraits.authoredDefaults(block);
      assertNotNull(defaults, block);
      assertNull(VanillaTraits.authoredDefaults("example:" + id), id);
      assertNull(VanillaTraits.authoredDefaults(id), id);
      actual.append(block).append('=').append(properties(defaults)).append('\n');
    }

    // From states.default in the registry identified in VanillaTraits. Sort IDs and property
    // names, write a line per block as id=key=value,key=value, then hash the UTF-8 bytes.
    byte[] bytes = actual.toString().getBytes(StandardCharsets.UTF_8);
    assertEquals(
        "88ff63a4071a86ae4ab28f69bb8a4aa84350f23adf74b9d76f92c0913be84e10",
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
        actual.toString());
  }

  /// Propertyless blocks have an empty suffix so they remain part of the reference set.
  private static String properties(Map<String, String> state) {
    return state.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .map(entry -> entry.getKey() + "=" + entry.getValue())
        .collect(Collectors.joining(","));
  }
}
