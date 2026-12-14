package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import earthworks.authoring.Ground.Refusal;
import java.util.BitSet;
import java.util.List;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;

/// Rasterizes lake outlines and covers channel lines using integer column coordinates.
final class BasinFootprint {
  private static final int MIN_LAKE_VERTICES = 3;
  private static final int MIN_CHANNEL_VERTICES = 2;
  private static final int MIN_CHANNEL_WIDTH = 1;

  private BasinFootprint() {}

  /// Includes all surveyed columns inside or on the boundary of the lake outline.
  static BitSet lake(Ground ground, String body, List<Position> points) {
    requireVertexCount(ground, body, points.size(), MIN_LAKE_VERTICES, "Lake or pond");
    requireVerticesInAreas(ground, body, points);
    try {
      var outline = validateOutline(ground, body, points);
      var footprint = new BitSet(ground.columnCount);
      for (int column = 0; column < ground.columnCount; column++) {
        if (contains(outline, ground.worldX[column], ground.worldZ[column])) {
          footprint.set(column);
        }
      }
      return footprint;
    } catch (ArithmeticException overflow) {
      throw new Refusal(
              "Water body points for " + body + " span too far for a lake outline.", ground.bounds)
          .at(pointsSubject(body));
    }
  }

  /// Covers the cells of the channel's [Line] through its points, each rounded by its radius, at
  /// its width, refusing a cell outside Areas.
  static BitSet channel(
      Ground ground, String body, List<Position> points, List<Long> radii, long width) {
    requireVertexCount(ground, body, points.size(), MIN_CHANNEL_VERTICES, "Channel");
    if (width < MIN_CHANNEL_WIDTH || width > ground.columnCount) {
      throw new Refusal(
              "Channel width "
                  + width
                  + " for "
                  + body
                  + " is outside the supported range. Choose "
                  + MIN_CHANNEL_WIDTH
                  + " to "
                  + ground.columnCount
                  + " columns.",
              ground.bounds)
          .at(new StopSubject(name(body), name("width")));
    }
    requireVerticesInAreas(ground, body, points);
    requireDistinctCorners(ground, body, points);

    List<BandCell> strip;
    try {
      strip = new Line(points, radii).cells(width);
    } catch (IllegalArgumentException unfit) {
      boolean rounded = CornerRadii.rounds(radii);
      throw new Refusal(
              "The channel line through Water body points for "
                  + body
                  + (rounded ? " with its Corner radii" : "")
                  + " cannot be laid "
                  + width
                  + " columns wide.",
              ground.bounds)
          .at(
              new StopSubject(
                  name(body), CornerRadii.unfitMember(points, radii, line -> line.cells(width))));
    }

    var footprint = new BitSet(ground.columnCount);
    for (var cell : strip) {
      footprint.set(requireChannelColumn(ground, body, width, cell.at()));
    }
    return footprint;
  }

  /// Refuses declared routes or outlines too short to enclose or connect anything.
  private static void requireVertexCount(
      Ground ground, String body, int vertices, int minimumVertices, String shape) {
    if (vertices < minimumVertices) {
      throw new Refusal(
              "Water body points for "
                  + body
                  + " contain "
                  + vertices
                  + " points. The Water body shape "
                  + shape
                  + " needs at least "
                  + minimumVertices
                  + ".",
              ground.bounds)
          .at(pointsSubject(body));
    }
  }

  /// Basin vertices declare x/z only; locate each rejected vertex at the survey's bottom Y.
  private static void requireVerticesInAreas(Ground ground, String body, List<Position> points) {
    int pointNumber = 0;
    for (var point : points) {
      pointNumber++;
      if (ground.at(point.x(), point.z()) < 0) {
        var column = new Position(point.x(), ground.minY, point.z());
        throw new Refusal(
                "In Water body points for "
                    + body
                    + ", Point "
                    + pointNumber
                    + " at ("
                    + point.x()
                    + ", "
                    + point.z()
                    + ") is outside Areas.",
                new Box(column, column))
            .at(new StopSubject(name(body), name("points"), pointNumber - 1));
      }
    }
  }

  /// Normalizes an explicit closing vertex and rejects degenerate or self-crossing lakes.
  private static List<Position> validateOutline(Ground ground, String body, List<Position> points) {
    if (points.size() > MIN_LAKE_VERTICES && sameColumn(points.getFirst(), points.getLast())) {
      points = points.subList(0, points.size() - 1);
    }

    long twiceArea = 0;
    var origin = points.getFirst();
    for (int i = 0; i < points.size(); i++) {
      var start = points.get(i);
      var end = points.get((i + 1) % points.size());
      if (sameColumn(start, end)) {
        throw new Refusal(
                "In Water body points for "
                    + body
                    + ", Point "
                    + (i + 1)
                    + " and Point "
                    + ((i + 1) % points.size() + 1)
                    + " share the lake outline position ("
                    + start.x()
                    + ", "
                    + start.z()
                    + ").",
                ground.bounds)
            .at(pointsSubject(body));
      }
      long triangleArea =
          cross(
              end.x() - origin.x(),
              end.z() - origin.z(),
              start.x() - origin.x(),
              start.z() - origin.z());
      twiceArea = Math.addExact(twiceArea, triangleArea);

      for (int j = i + 2; j < points.size(); j++) {
        // The first and last edges share the closing vertex.
        if (i == 0 && j == points.size() - 1) {
          continue;
        }
        var otherStart = points.get(j);
        var otherEnd = points.get((j + 1) % points.size());
        if (intersects(start, end, otherStart, otherEnd)) {
          throw new Refusal(
                  "In Water body points for "
                      + body
                      + ", the lake outline edges starting at Point "
                      + (i + 1)
                      + " and Point "
                      + (j + 1)
                      + " cross or touch.",
                  ground.bounds)
              .at(pointsSubject(body));
        }
      }
    }
    if (twiceArea == 0) {
      throw new Refusal(
              "Water body points for " + body + " do not enclose a lake area.", ground.bounds)
          .at(pointsSubject(body));
    }
    return points;
  }

  private static StopSubject pointsSubject(String body) {
    return new StopSubject(name(body), name("points"));
  }

  private static boolean sameColumn(Position first, Position second) {
    return first.x() == second.x() && first.z() == second.z();
  }

  private static long cross(long firstX, long firstZ, long secondX, long secondZ) {
    return Math.subtractExact(
        Math.multiplyExact(firstX, secondZ), Math.multiplyExact(firstZ, secondX));
  }

  private static boolean between(long start, long coordinate, long end) {
    return Math.min(start, end) <= coordinate && coordinate <= Math.max(start, end);
  }

  /// Compares the point with the directed horizontal edge; zero includes both endpoints.
  private static int side(Position start, Position end, Position point) {
    return Long.signum(
        cross(
            end.x() - start.x(),
            end.z() - start.z(),
            point.x() - start.x(),
            point.z() - start.z()));
  }

  /// Tests closed segments, including collinear overlaps and endpoint contact.
  private static boolean intersects(
      Position start, Position end, Position otherStart, Position otherEnd) {
    if (Math.max(start.x(), end.x()) < Math.min(otherStart.x(), otherEnd.x())
        || Math.max(otherStart.x(), otherEnd.x()) < Math.min(start.x(), end.x())
        || Math.max(start.z(), end.z()) < Math.min(otherStart.z(), otherEnd.z())
        || Math.max(otherStart.z(), otherEnd.z()) < Math.min(start.z(), end.z())) {
      return false;
    }
    return side(start, end, otherStart) * side(start, end, otherEnd) <= 0
        && side(otherStart, otherEnd, start) * side(otherStart, otherEnd, end) <= 0;
  }

  /// Counts ray crossings with one endpoint excluded so vertices are not counted twice.
  private static boolean contains(List<Position> points, long x, long z) {
    boolean inside = false;
    var start = points.getLast();
    for (var end : points) {
      long side = cross(end.x() - start.x(), end.z() - start.z(), x - start.x(), z - start.z());
      if (side == 0 && between(start.x(), x, end.x()) && between(start.z(), z, end.z())) {
        return true;
      }
      if ((start.z() > z) != (end.z() > z) && (side > 0) == (end.z() > start.z())) {
        inside = !inside;
      }
      start = end;
    }
    return inside;
  }

  /// Refuses two consecutive points at one column, which leave a channel leg with no direction.
  private static void requireDistinctCorners(Ground ground, String body, List<Position> points) {
    for (int i = 1; i < points.size(); i++) {
      var start = points.get(i - 1);
      if (sameColumn(start, points.get(i))) {
        throw new Refusal(
                "In Water body points for "
                    + body
                    + ", Point "
                    + i
                    + " and Point "
                    + (i + 1)
                    + " share the channel position ("
                    + start.x()
                    + ", "
                    + start.z()
                    + ").",
                ground.bounds)
            .at(pointsSubject(body));
      }
    }
  }

  /// Locates a cell of the channel's strip in the survey, refusing one outside Areas.
  private static int requireChannelColumn(Ground ground, String body, long width, Position cell) {
    int column = ground.at(cell.x(), cell.z());
    if (column >= 0) {
      return column;
    }

    var columnCell = new Position(cell.x(), ground.minY, cell.z());
    var refusal =
        new Refusal(
            "Channel width "
                + width
                + " columns for "
                + body
                + " extends outside Areas at ("
                + cell.x()
                + ", "
                + cell.z()
                + ") in Water body points.",
            new Box(columnCell, columnCell));
    // A wider strip can leave Areas because of either the width or the route.
    throw width == MIN_CHANNEL_WIDTH ? refusal.at(pointsSubject(body)) : refusal;
  }
}
