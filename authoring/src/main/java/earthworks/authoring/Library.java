package earthworks.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Registers the terrain solver with the isolated authoring worker.
public final class Library implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    var kind = new Name("earthwork");
    registry.solver(new SolverDeclaration(kind, List.of(kind), new EarthworkSolver()));
    TerrainGesture.register(registry);
  }
}
