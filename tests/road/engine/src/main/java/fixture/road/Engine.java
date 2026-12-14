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

/// Registers a fixture road that constrains grading through data rather than emitted forms.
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
  }

  /// Leaves the world unchanged: only the road's formation participates in fixture solves.
  @Override
  public List<Form> lower(Element road) {
    return List.of();
  }
}
