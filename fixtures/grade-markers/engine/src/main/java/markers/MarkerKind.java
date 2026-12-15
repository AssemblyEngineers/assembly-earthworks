package markers;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Declares a data-only marker whose accepted formation supplies heights to Earthworks.
public final class MarkerKind implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("grade_marker"),
            List.of(
                Member.required(new Name("stations"), Member.Type.POSITIONS),
                Member.solvedDataFile(new Name("formation")))));
  }
}
