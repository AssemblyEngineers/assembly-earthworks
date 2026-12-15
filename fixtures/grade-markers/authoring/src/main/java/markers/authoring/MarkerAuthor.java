package markers.authoring;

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
import org.assemblyengine.extension.api.space.Position;

/// Proposes fixed top-solid heights for Earthworks from the marker's stations.
public final class MarkerAuthor implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("publish"),
            List.of(new Name("grade_marker")),
            (problem, _) -> publish(problem.element())));
  }

  /// Each station's Y is the highest solid block in its column, with no reserved air above it.
  private static Solution publish(Element marker) {
    Formation.Builder formation = Formation.builder();
    int clearAbove = 0;
    for (Position station : marker.positions(new Name("stations"))) {
      formation.column(
          Math.toIntExact(station.x()),
          Math.toIntExact(station.z()),
          Math.toIntExact(station.y()),
          clearAbove);
    }

    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try {
      formation.writeTo(bytes);
    } catch (IOException failure) {
      throw new UncheckedIOException("Could not encode marker heights", failure);
    }
    return new Solution(
        new Name("formation"),
        ByteBuffer.wrap(bytes.toByteArray()),
        "Frozen marker heights",
        List.of());
  }
}
