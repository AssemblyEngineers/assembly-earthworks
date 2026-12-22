package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The `radius` member of a line: one radius for each corner between the first and the last point,
/// read as the Engine's [org.assemblyengine.extension.api.space.Path] takes it. Channels, terrace
/// edges, ridges and valleys hold it, and a dependent's kind with a line can declare a member of
/// the same name.
///
/// Every entry reaches the path as it was written. A list of the wrong length, a negative entry or
/// one past the path's bound stops the solve at the member instead of being trimmed, padded or
/// clamped.
public final class CornerRadii {
  /// The member's name. A kind declares the member as a list of integers in its component's engine
  /// part, which cannot load this class and has to spell the name itself.
  public static final Name MEMBER = new Name("radius");

  /// The largest radius the Engine's walked path takes, 2 to the 25.
  public static final long MAX_RADIUS = 33_554_432;

  private CornerRadii() {}

  /// The radius of every point of a line, 0 at both ends and the element's entries between them, or
  /// 0 at every point when the element leaves `radius` out.
  ///
  /// A line of fewer than two points has no corners between its ends and is given 0 at each point,
  /// so that the kind's own stop names its points.
  ///
  /// The radii are not checked against the line's legs. [Line#Line(List, List)] throws
  /// [IllegalArgumentException] when an arc does not fit them.
  ///
  /// @param element the line's element, whose kind declares a member named as [#MEMBER]
  /// @param points how many points the line has
  /// @param pointsLabel the Inspector label of the element's points, which the stop names
  /// @param where the box a stop concerns
  /// @return one radius for each point, for [Line#Line(List, List)]
  /// @throws Refusal when the entries do not match the inner corners, or one is below 0 or above
  ///   the path's bound
  public static List<Long> read(Element element, int points, String pointsLabel, Box where) {
    String elementName = element.name().text();
    int innerCorners = points - 2;
    if (innerCorners < 0 || !element.has(MEMBER)) {
      return sharp(points);
    }

    List<Long> entries = element.integers(MEMBER);
    if (!hasOnePerInnerCorner(points, entries.size())) {
      throw new Refusal(
              "Corner radii for "
                  + elementName
                  + " hold "
                  + entries.size()
                  + " "
                  + (entries.size() == 1 ? "entry" : "entries")
                  + ", but its "
                  + points
                  + " "
                  + pointsLabel
                  + " have "
                  + innerCorners
                  + " "
                  + (innerCorners == 1 ? "corner" : "corners")
                  + " between the first and the last. Give one radius for each, or leave Corner radii blank.",
              where)
          .at(new StopSubject(element.name(), MEMBER));
    }

    var radii = new ArrayList<Long>(points);
    radii.add(0L);
    for (int entry = 0; entry < entries.size(); entry++) {
      radii.add(requireInPathRange(element, entry, entries.get(entry), where));
    }
    radii.add(0L);
    return List.copyOf(radii);
  }

  /// A written list has one radius for each point between the two unrounded ends.
  static boolean hasOnePerInnerCorner(int points, int entries) {
    return entries == points - 2;
  }

  /// Refuses a `radius` on an element whose shape is an outline, which has no line to round.
  ///
  /// @param element the element
  /// @param shapeLabel the Inspector words for the member and the shape, as in `Water body shape
  ///   Lake or pond`
  /// @param where the box a stop concerns
  /// @throws Refusal when the element holds `radius`
  static void requireNone(Element element, String shapeLabel, Box where) {
    if (element.has(MEMBER)) {
      throw new Refusal(
              "Corner radii for "
                  + element.name().text()
                  + " must be left blank for "
                  + shapeLabel
                  + ", whose outline has no corners to round.",
              where)
          .at(new StopSubject(element.name(), MEMBER));
    }
  }

  /// A radius of 0 at each of a number of points.
  static List<Long> sharp(int points) {
    var radii = new ArrayList<Long>(points);
    for (int point = 0; point < points; point++) {
      radii.add(0L);
    }
    return List.copyOf(radii);
  }

  /// Whether a line with these radii rounds some corner.
  static boolean rounds(List<Long> radii) {
    for (long radius : radii) {
      if (radius > 0) {
        return true;
      }
    }
    return false;
  }

  /// The member a stop names when the Engine cannot lay a line's cells: `radius` when the line
  /// rounds a corner and the same cells of the same points with every corner sharp can be laid,
  /// which puts the fault on the radii, and `points` otherwise.
  ///
  /// @param points the line's points
  /// @param radii the radius of each point
  /// @param cells lays the cells the caller could not lay, on the sharp line
  /// @return the member to name
  static Name unfitMember(List<Position> points, List<Long> radii, Consumer<Line> cells) {
    var pointsMember = new Name("points");
    if (!rounds(radii)) {
      return pointsMember;
    }

    try {
      cells.accept(Line.sharp(points));
      return MEMBER;
    } catch (IllegalArgumentException alsoUnfitWhenSharp) {
      return pointsMember;
    }
  }

  /// Keeps an entry the Engine's walked path can take, stopping at a negative one or one past the
  /// path's bound.
  private static long requireInPathRange(Element element, int entry, long radius, Box where) {
    var subject = new StopSubject(element.name(), MEMBER, entry);
    if (radius < 0) {
      throw new Refusal(
              "Corner radius "
                  + (entry + 1)
                  + " for "
                  + element.name().text()
                  + " is "
                  + radius
                  + " blocks. Use 0 for a sharp corner or a positive radius.",
              where)
          .at(subject);
    }
    if (radius > MAX_RADIUS) {
      throw new Refusal(
              "Corner radius "
                  + (entry + 1)
                  + " for "
                  + element.name().text()
                  + " is "
                  + radius
                  + " blocks, above the "
                  + MAX_RADIUS
                  + " blocks a line can be rounded by.",
              where)
          .at(subject);
    }
    return radius;
  }
}
