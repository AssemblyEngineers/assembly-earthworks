package fixture.road;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Lowers a solved pier. Version 1 of its payload is a version byte and a count, then for each
/// changed cell, new or vacated, the cell, the state to put there and the ID of the one block it
/// may replace. A state is a block ID, a property count and each property's name and value.
/// Integers are big-endian and a token is a length byte with that many ASCII characters.
///
/// Version 2 is an abutment's. Each cell starts with a byte that is 1 for a vacated one. Its blocks
/// are structure parts, which win the cells that an earthwork shares. A vacated cell is yielding
/// earth, so that the earthwork's ground replaces the block there.
final class PierLowerer implements Lowerer {
  private static final Name SOLVED = new Name("solved");
  private static final int EARTH_VERSION = 1;
  private static final int BODY_VERSION = 2;

  private final Role body;
  private final Role earth;

  /// A pier, whose blocks are firm earth.
  PierLowerer(Role earth) {
    this(null, earth);
  }

  /// An abutment, whose blocks are parts of `body`.
  PierLowerer(Role body, Role earth) {
    this.body = body;
    this.earth = earth;
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    var forms = new ArrayList<Form>();
    if (!element.has(SOLVED)) return forms;
    var payload = new Payload(element.dataFile(SOLVED));
    if (payload.octet() != (body == null ? EARTH_VERSION : BODY_VERSION)) {
      throw new LoweringRefusal("The pier's saved solution has an unsupported version.");
    }
    for (int remaining = payload.integer(); remaining > 0; remaining--) {
      boolean vacated = body != null && payload.octet() == 1;
      var at = new Position(payload.integer(), payload.integer(), payload.integer());
      var cell = new Box(at, at);
      var state = payload.state();
      var over = List.of(payload.token());
      if ("minecraft:air".equals(state.block())) {
        forms.add(new Form.Removal(cell, over));
      } else {
        forms.add(new Form.GuardedSolid(cell, part(state, vacated), over));
      }
    }
    return forms;
  }

  private Part part(BlockState state, boolean vacated) {
    if (body == null) return Part.earth(earth, "ground", state, Firmness.FIRM);
    if (vacated) return Part.earth(earth, "ground", state, Firmness.YIELDING);
    return Part.of(body, "abutment", state);
  }

  /// A cursor over the solved bytes. The fixture trusts its own solver, so it checks no lengths.
  private static final class Payload {
    private final ByteBuffer bytes;
    private int cursor;

    Payload(ByteBuffer bytes) {
      this.bytes = bytes;
    }

    int octet() {
      return bytes.get(cursor++) & 255;
    }

    int integer() {
      int value = 0;
      for (int i = 0; i < 4; i++) value = value << 8 | octet();
      return value;
    }

    String token() {
      String value = "";
      for (int remaining = octet(); remaining > 0; remaining--) value = value + (char) octet();
      return value;
    }

    BlockState state() {
      String block = token();
      var properties = new TreeMap<String, String>();
      for (int remaining = integer(); remaining > 0; remaining--) {
        String name = token();
        properties.put(name, token());
      }
      return new BlockState(block, properties);
    }
  }
}
