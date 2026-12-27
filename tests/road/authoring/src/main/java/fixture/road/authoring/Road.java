package fixture.road.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.Refusal;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Supplies frozen road constraints for the Earthworks formation fixture, and registers the
/// stand-in structures that use the rest of Earthworks' authoring exports.
public final class Road implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("stations"),
            List.of(new Name("fixture_road")),
            (problem, _) -> solveFormation(problem.element())));
    registry.solver(
        new SolverDeclaration(
            new Name("structure"), List.of(new Name("fixture_structure")), new Structure()));
    registry.solver(
        new SolverDeclaration(new Name("pier"), List.of(new Name("fixture_pier")), Pier.pier()));
    registry.solver(
        new SolverDeclaration(
            new Name("clearance"), List.of(new Name("fixture_clearance")), new Clearance()));
    // An abutment saves its blocks and publishes its formation in two proposals, one member each.
    var abutment = List.of(new Name("fixture_abutment"));
    registry.solver(new SolverDeclaration(new Name("abutment"), abutment, Pier.abutment()));
    registry.solver(
        new SolverDeclaration(
            new Name("abutment_formation"), abutment, (problem, _) -> publishAbutment(problem)));
    // A tunnel keeps its passage open, so it states no height there.
    var tunnel = List.of(new Name("fixture_tunnel"));
    registry.solver(new SolverDeclaration(new Name("tunnel"), tunnel, Pier.tunnel()));
    registry.solver(
        new SolverDeclaration(
            new Name("tunnel_formation"), tunnel, (problem, _) -> publishTunnel(problem)));
  }

  /// The claims of the tunnel's cells, its passage kept open, and the fitted height of each column
  /// that it lists as `rows`, as a lined tunnel states one.
  private static Outcome publishTunnel(Problem problem) {
    try {
      var history = Pier.tunnel().plan(problem);
      history.finish();
      var builder = Formation.builder();
      history.addClaimsTo(builder);
      for (var cell : problem.element().positions(new Name("cells"))) {
        int y = Math.toIntExact(cell.y());
        builder.keepOpen(Math.toIntExact(cell.x()), Math.toIntExact(cell.z()), y, y);
      }
      var rows = new Name("rows");
      if (problem.element().has(rows)) {
        for (var row : problem.element().positions(rows)) {
          builder.column(
              Math.toIntExact(row.x()), Math.toIntExact(row.z()), Math.toIntExact(row.y()), 0);
        }
      }
      return formation(problem.element(), builder, "Tunnel passage");
    } catch (Refusal refused) {
      return refused.stopped();
    }
  }

  /// The abutment's platform and openings, with the claims of the blocks its solver would write.
  /// The cells it lists as `seals` are sealing cells, which a quay or a dam has.
  private static Outcome publishAbutment(Problem problem) {
    try {
      var history = Pier.abutment().plan(problem);
      history.finish();
      var builder = pins(problem.element());
      history.addClaimsTo(builder);
      var seals = new Name("seals");
      if (problem.element().has(seals)) {
        for (var cell : problem.element().positions(seals)) {
          int y = Math.toIntExact(cell.y());
          builder.seal(Math.toIntExact(cell.x()), Math.toIntExact(cell.z()), y, y);
        }
      }
      var spills = new Name("spills");
      if (problem.element().has(spills)) {
        // A spill is left open, so the history writes nothing there and the claim names it. The
        // abutment marks only cells that were air before it was built.
        var air = new BlockState("minecraft:air", Map.of());
        for (var cell : problem.element().positions(spills)) {
          int x = Math.toIntExact(cell.x());
          int y = Math.toIntExact(cell.y());
          int z = Math.toIntExact(cell.z());
          builder.hold(x, z, y, y, air).spill(x, z, y, y);
        }
      }
      return formation(problem.element(), builder, "Abutment platform and claimed cells");
    } catch (Refusal refused) {
      return refused.stopped();
    }
  }

  private static Solution solveFormation(Element road) {
    return formation(road, pins(road), "Frozen road stations");
  }

  /// Pins walking clearance at stations and severs the listed westward grade adjacencies.
  private static Formation.Builder pins(Element road) {
    var builder = Formation.builder();
    // The road profile reserves three walkable cells above each station's finished grade.
    int stationClearance = 3;
    for (var station : road.positions(new Name("stations"))) {
      builder.column(
          Math.toIntExact(station.x()),
          Math.toIntExact(station.z()),
          Math.toIntExact(station.y()),
          stationClearance);
    }

    // Only the marked west boundaries represent walls; all other neighbours share grade.
    var westFaces = new Name("west_faces");
    if (road.has(westFaces)) {
      for (var position : road.positions(westFaces)) {
        builder.face(
            Math.toIntExact(position.x()),
            Math.toIntExact(position.z()),
            Math.toIntExact(position.y()),
            Formation.Side.WEST);
      }
    }

    // Each opening position names its column and its lowest cleared Y; every opening reaches the
    // same hand-written top, opening_to, inclusive.
    var openings = new Name("openings");
    if (road.has(openings)) {
      int openingTop = Math.toIntExact(road.integer(new Name("opening_to")));
      for (var position : road.positions(openings)) {
        builder.opening(
            Math.toIntExact(position.x()),
            Math.toIntExact(position.z()),
            Math.toIntExact(position.y()),
            openingTop);
      }
    }

    return builder;
  }

  private static Solution formation(Element element, Formation.Builder builder, String summary) {
    var payload = new ByteArrayOutputStream();
    try {
      builder.writeTo(payload);
    } catch (IOException failure) {
      throw new UncheckedIOException(
          "Could not encode the formation of " + element.name().text(), failure);
    }
    return new Solution(
        new Name("formation"), ByteBuffer.wrap(payload.toByteArray()), summary, List.of());
  }
}
