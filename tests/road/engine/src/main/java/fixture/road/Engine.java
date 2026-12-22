package fixture.road;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers a fixture road and structure that act through solved data rather than emitted forms.
public final class Engine implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("fixture_road"),
            List.of(
                new Member(new Name("stations"), Member.Type.POSITIONS),
                Member.optional(new Name("west_faces"), Member.Type.POSITIONS),
                Member.optional(new Name("openings"), Member.Type.POSITIONS),
                Member.optional(new Name("opening_to"), Member.Type.INTEGER),
                Member.solvedDataFile(new Name("formation"))),
            List.of(),
            List.of(),
            this));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_structure"),
            List.of(
                new Member(new Name("points"), Member.Type.POSITIONS),
                Member.optional(new Name("radius"), Member.Type.INTEGERS),
                Member.solvedDataFile(new Name("formation"))),
            List.of(),
            List.of(),
            this));
  }

  /// Leaves the world unchanged: only the solved formations participate in fixture solves.
  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
