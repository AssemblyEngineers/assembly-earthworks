package earthworks.studio;

import earthworks.studio.EarthworkOverlay.Terrain;
import earthworks.studio.FrozenSurface.Column;
import earthworks.studio.SurveyBox.Cell;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;

/// A section clips the chosen line to saved columns. Missing witnesses are gaps, not flat ground.
final class TerrainSection implements ProfileSource {
  private final List<Subscription> listeners = new ArrayList<>();

  /// Each registration owns exactly one delivery, even for repeated callback objects.
  private final class Subscription implements Registration {
    final Runnable changed;
    boolean closed;

    Subscription(Runnable changed) {
      this.changed = changed;
    }

    @Override
    public void close() {
      if (!closed) {
        closed = true;
        listeners.remove(this);
      }
    }
  }

  private List<Line> lines = List.of();

  /// The portion inside one column, as fractions of the directed segment's horizontal length.
  private record Span(double from, double to, Column column) {}

  /// Distinguishes a continuous measured profile from one with one or more missing intervals.
  record Trace(List<Line> lines, boolean complete) {
    String guidance() {
      if (lines.isEmpty()) return "The solution records no ground heights on this line.";
      return complete ? "" : "Gaps mark columns with no recorded height.";
    }
  }

  @Override
  public List<Line> lines() {
    return lines;
  }

  @Override
  public Registration listen(Runnable changed) {
    var subscription = new Subscription(changed);
    listeners.add(subscription);
    return subscription;
  }

  /// Listeners may unsubscribe during delivery without receiving a late notification.
  void publish(List<Line> next) {
    lines = next;
    for (var subscription : List.copyOf(listeners))
      if (!subscription.closed) subscription.changed.run();
  }

  /// Uses cell centres for the two endpoints. Work is bounded by saved columns, not line length.
  static Trace along(FrozenSurface surface, Cell first, Cell last, Terrain terrain) {
    double dx = (double) last.x() - first.x();
    double dz = (double) last.z() - first.z();
    double length = StrictMath.hypot(dx, dz);
    if (length == 0)
      throw new IllegalArgumentException(
          "Choose two different horizontal positions for the section.");

    var spans = new ArrayList<Span>();
    for (Column column : surface.columns()) {
      FrozenSurface.checkActive();
      // A cell touched only at a corner has zero length in this section.
      double x = (double) column.x() - first.x() - 0.5;
      double z = (double) column.z() - first.z() - 0.5;
      if (dx == 0 && column.x() != first.x() || dz == 0 && column.z() != first.z()) continue;
      double from = Math.max(0, Math.max(entry(x, dx), entry(z, dz)));
      double to = Math.min(1, Math.min(exit(x, dx), exit(z, dz)));
      if (from < to) spans.add(new Span(from, to, column));
    }

    FrozenSurface.checkActive();
    spans.sort(
        Comparator.comparingDouble(span -> {
          FrozenSurface.checkActive();
          return span.from();
        }));

    List<Line> lines = lines(spans, length, terrain);
    boolean complete =
        lines.size() == 2 && spans.getFirst().from() == 0 && spans.getLast().to() == 1;
    return new Trace(lines, complete);
  }

  private static double entry(double low, double direction) {
    return direction == 0 ? Double.NEGATIVE_INFINITY : (direction > 0 ? low : low + 1) / direction;
  }

  private static double exit(double low, double direction) {
    return direction == 0 ? Double.POSITIVE_INFINITY : (direction > 0 ? low + 1 : low) / direction;
  }

  /// Emits stepped heights in traversal order; starts new lines at every unsurveyed interval.
  private static List<Line> lines(List<Span> spans, double length, Terrain terrain) {
    var result = new ArrayList<Line>();
    String groundToken = terrain == Terrain.LAST_SOLVE ? "text-muted" : "";
    String targetToken = terrain == Terrain.LAST_SOLVE ? terrain.fill : "";
    String targetLabel = terrain.caption.isEmpty() ? "Target" : "Target: " + terrain.caption;
    int index = 0;
    while (index < spans.size()) {
      var intact = new ArrayList<Point>();
      var target = new ArrayList<Point>();
      double end;
      do {
        FrozenSurface.checkActive();
        Span span = spans.get(index++);
        end = span.to();
        double startDistance = span.from() * length;
        double endDistance = end * length;
        intact.add(new Point(startDistance, span.column().intact()));
        intact.add(new Point(endDistance, span.column().intact()));
        target.add(new Point(startDistance, span.column().target()));
        target.add(new Point(endDistance, span.column().target()));
      } while (index < spans.size() && spans.get(index).from() == end);
      result.add(new Line("Intact ground", intact, groundToken));
      result.add(new Line(targetLabel, target, targetToken));
    }
    return List.copyOf(result);
  }
}
