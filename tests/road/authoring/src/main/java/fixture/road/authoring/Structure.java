package fixture.road.authoring;

import earthworks.authoring.CornerRadii;
import earthworks.authoring.Formation;
import earthworks.authoring.Line;
import earthworks.authoring.Refusal;
import earthworks.authoring.SiteDefaults;
import earthworks.authoring.SiteDefaults.ClearPolicy;
import earthworks.authoring.SiteDefaults.ReplantPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Stands in for a dependent's structure: a line with rounded corners, laid as level ground. It
/// checks its radii, stops its solve and reads the site's vegetation policy as Earthworks does.
final class Structure implements Solver {
  private static final Name POINTS = new Name("points");

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return lay(problem);
    } catch (Refusal refused) {
      return refused.stopped();
    }
  }

  /// Pins every cell of the line at the first point's Y.
  private static Solution lay(Problem problem) {
    Element structure = problem.element();
    List<Position> points = structure.positions(POINTS);
    var pointsSubject = new StopSubject(structure.name(), POINTS);
    if (points.size() < 2) {
      throw new Refusal("A structure needs at least two points.", problem.bounds())
          .at(pointsSubject);
    }
    var radii = CornerRadii.read(structure, points.size(), "Structure points", problem.bounds());
    var line = new Line(points, radii);
    int level = Math.toIntExact(points.getFirst().y());
    var crossing = line.crossing();
    if (crossing.isPresent()) {
      var at = new Position(crossing.get().x(), level, crossing.get().z());
      throw new Refusal("The structure's line crosses itself.", new Box(at, at)).at(pointsSubject);
    }

    var formation = Formation.builder();
    for (var station : line.stations()) {
      Position at = station.at();
      formation.column(Math.toIntExact(at.x()), Math.toIntExact(at.z()), level, 0);
    }
    var payload = new ByteArrayOutputStream();
    try {
      formation.writeTo(payload);
    } catch (IOException failure) {
      throw new UncheckedIOException(
          "Could not encode formation for structure " + structure.name().text(), failure);
    }
    return new Solution(
        new Name("formation"),
        ByteBuffer.wrap(payload.toByteArray()),
        summary(SiteDefaults.read(problem)),
        List.of());
  }

  /// Names the vegetation policy the structure was laid under, in the words of the site settings.
  private static String summary(SiteDefaults site) {
    String clear = site.clearPolicy() == ClearPolicy.ALL ? "all" : "changed";
    String replant = site.replantPolicy() == ReplantPolicy.NONE ? "none" : "match";
    return "Structure laid with clear = " + clear + " and replant = " + replant + ".";
  }
}
