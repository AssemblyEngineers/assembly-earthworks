package earthworks.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;

/// A line drawn through corners in plan, each corner rounded by an arc of its own radius, and the
/// cells it covers.
///
/// A line is the Engine's walked [Path] through its corners, and its cells are the ones the path
/// lays: every channel, terrace edge and landform line in Earthworks is one, so each agrees cell
/// for cell with a sweep laid on the same corners. A corner is passed through exactly when its
/// radius is 0. Only the x and z of a corner count. The line ends at its end cells, with no cap.
public final class Line {
  private final Path path;

  /// Lays a line through corners with a radius for each.
  ///
  /// @param corners the corners, at least two; only their x and z count
  /// @param radii the radius in cells of the arc that rounds each corner, 0 for a sharp corner and
  ///   for each end
  /// @throws NullPointerException when a list, or something in one, is null
  /// @throws IllegalArgumentException when the Engine cannot lay a walked path on these corners
  public Line(List<Position> corners, List<Long> radii) {
    path = new Path(inPlan(corners), radii, Path.Laying.WALKED);
  }

  /// Lays a line through corners that are all sharp.
  ///
  /// @param corners the corners, at least two; only their x and z count
  /// @return the line
  /// @throws NullPointerException when the list, or a corner in it, is null
  /// @throws IllegalArgumentException when the Engine cannot lay a walked path on these corners
  public static Line sharp(List<Position> corners) {
    Objects.requireNonNull(corners, "a line needs corners");
    return new Line(corners, CornerRadii.sharp(corners.size()));
  }

  /// The walked path the line lays its cells with, at y 0.
  ///
  /// @return the path
  public Path path() {
    return path;
  }

  /// The line's stations in whole blocks along the finished line, curves included: station `i` is
  /// cell `i` of the Engine's walk along the path, numbered from 0 at the first corner.
  ///
  /// @return the cells of the walk in order, so a cell's index is its station, at y 0
  public List<Path.Cell> stations() {
    return path.cells(0);
  }

  /// The cells of a strip a whole number of cells wide, square to the line.
  ///
  /// The strip is the path's band from `-floor((width - 1) / 2)` to `ceil((width - 1) / 2)`, so an
  /// even width has its extra line on the right of the walk from the first corner to the last.
  /// Reversing the corners therefore moves that line to the other side.
  ///
  /// @param width the number of lines across the strip, at least 1
  /// @return each cell of the strip once with the offset of its line, at y 0
  /// @throws IllegalArgumentException when the width is below 1 or the path cannot be laid at one
  ///   of the offsets
  public List<BandCell> cells(long width) {
    if (width < 1) {
      throw new IllegalArgumentException("a line is at least 1 cell wide, not " + width);
    }

    long left = -((width - 1) / 2);
    long right = width / 2;
    return path.band(left, right);
  }

  /// The cells within a whole number of cells of the line on either side: the path's band from
  /// `-reach` to `reach`.
  ///
  /// @param reach how far the band reaches on each side, at least 0
  /// @return each cell of the band once with the offset of its line, at y 0
  /// @throws IllegalArgumentException when the reach is below 0 or the path cannot be laid at one
  ///   of the offsets
  public List<BandCell> reach(long reach) {
    if (reach < 0) {
      throw new IllegalArgumentException("a reach is not below 0, not " + reach);
    }

    return path.band(-reach, reach);
  }

  /// The first cell the walk along the line comes back to after leaving it, other than a last cell
  /// that closes the line on its first.
  ///
  /// @return the cell where the line crosses itself, or empty when it does not
  public Optional<Position> crossing() {
    var walk = path.cells(0).stream().map(Path.Cell::at).toList();
    var visited = new HashSet<Position>();
    for (int i = 0; i < walk.size(); i++) {
      var at = walk.get(i);
      boolean closes = i == walk.size() - 1 && at.equals(walk.getFirst());
      if (!visited.add(at) && !closes) {
        return Optional.of(at);
      }
    }
    return Optional.empty();
  }

  /// Gives the zero-based index of the first corner that shares its predecessor's X/Z column. Such
  /// a leg has no direction in plan, even if its two elevations differ. A later return to the same
  /// column does not by itself collapse a leg.
  static OptionalInt firstRepeatedColumn(List<Position> corners) {
    var ordered = corners.iterator();
    if (!ordered.hasNext()) return OptionalInt.empty();

    var previous = ordered.next();
    for (int index = 1; ordered.hasNext(); index++) {
      var corner = ordered.next();
      if (previous.x() == corner.x() && previous.z() == corner.z()) {
        return OptionalInt.of(index);
      }
      previous = corner;
    }
    return OptionalInt.empty();
  }

  /// Puts every corner at y 0, since a walked path lies in the plane of one y.
  private static List<Position> inPlan(List<Position> corners) {
    Objects.requireNonNull(corners, "a line needs corners");
    var plan = new ArrayList<Position>(corners.size());
    for (var corner : corners) {
      Objects.requireNonNull(corner, "a line needs each corner");
      plan.add(new Position(corner.x(), 0, corner.z()));
    }
    return List.copyOf(plan);
  }
}
