package fixture.road.authoring;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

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
        new SolverDeclaration(new Name("pier"), List.of(new Name("fixture_pier")), new Pier()));
  }

  /// Pins walking clearance at stations and severs the listed westward grade adjacencies.
  private static Solution solveFormation(Element road) {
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

    var payload = new ByteArrayOutputStream();
    try {
      builder.writeTo(payload);
    } catch (IOException failure) {
      throw new UncheckedIOException(
          "Could not encode formation for road " + road.name().text(), failure);
    }
    return new Solution(
        new Name("formation"),
        ByteBuffer.wrap(payload.toByteArray()),
        "Frozen road stations",
        List.of());
  }
}
