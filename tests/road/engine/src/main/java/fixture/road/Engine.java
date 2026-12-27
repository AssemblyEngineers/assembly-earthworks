package fixture.road;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers a fixture road and structure that act through solved data rather than emitted forms, a
/// pier that builds the blocks its solver chose, an abutment that builds them as a structure an
/// earthwork fits, a tunnel that digs a passage and keeps it open, and a clearance that removes the
/// plants its solver chose.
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
    var pierGround =
        registry.role(
            new RoleDeclaration(new Name("pier_ground"), SpatialClass.EARTH, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_pier"),
            List.of(
                new Member(new Name("cells"), Member.Type.POSITIONS),
                Member.solvedDataFile(new Name("solved"))),
            List.of(),
            List.of(),
            new PierLowerer(pierGround)));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_clearance"),
            List.of(
                new Member(new Name("box"), Member.Type.BOX),
                Member.solvedDataFile(new Name("solved"))),
            List.of(),
            List.of(),
            new PierLowerer(pierGround)));
    var abutmentBody =
        registry.role(
            new RoleDeclaration(new Name("abutment_body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_abutment"),
            List.of(
                new Member(new Name("cells"), Member.Type.POSITIONS),
                Member.optional(new Name("open"), Member.Type.POSITIONS),
                Member.optional(new Name("clears"), Member.Type.POSITIONS),
                // A road's members, so that one method pins both formations.
                new Member(new Name("stations"), Member.Type.POSITIONS),
                Member.optional(new Name("west_faces"), Member.Type.POSITIONS),
                Member.optional(new Name("openings"), Member.Type.POSITIONS),
                Member.optional(new Name("opening_to"), Member.Type.INTEGER),
                Member.optional(new Name("seals"), Member.Type.POSITIONS),
                Member.optional(new Name("spills"), Member.Type.POSITIONS),
                Member.solvedDataFile(new Name("formation")),
                Member.solvedDataFile(new Name("solved"))),
            List.of(),
            List.of(),
            new PierLowerer(abutmentBody, pierGround)));
    registerTunnel(registry, pierGround);
  }

  private void registerTunnel(Registry registry, Role pierGround) {
    var tunnelBody =
        registry.role(
            new RoleDeclaration(new Name("tunnel_body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_tunnel"),
            List.of(
                new Member(new Name("cells"), Member.Type.POSITIONS),
                Member.optional(new Name("lining"), Member.Type.POSITIONS),
                Member.optional(new Name("rows"), Member.Type.POSITIONS),
                Member.solvedDataFile(new Name("formation")),
                Member.solvedDataFile(new Name("solved"))),
            List.of(),
            List.of(),
            new PierLowerer(tunnelBody, pierGround)));
  }

  /// Leaves the world unchanged: only the solved formations participate in fixture solves.
  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
