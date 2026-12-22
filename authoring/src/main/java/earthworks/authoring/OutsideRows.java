package earthworks.authoring;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The rows of one fitted formation that are in columns no Area covers. They have no effect on the
/// earthwork that fits them, which pins nothing there and checks nothing against the ground, so
/// that the earthworks at the two ends of a long structure can each fit all of it. `count` is at
/// least one and at most `total`, the number of rows in the formation, and `box` holds the top
/// cells of the rows that are outside.
record OutsideRows(int count, int total, Box box) {
  /// Sums up the `outside` rows of a formation of `total` rows, or nothing when every row is
  /// inside.
  static Optional<OutsideRows> of(List<Formation.Row> outside, int total) {
    if (outside.isEmpty()) {
      return Optional.empty();
    }
    int minX = Integer.MAX_VALUE;
    int minY = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxY = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    for (var row : outside) {
      minX = Math.min(minX, row.x());
      minY = Math.min(minY, row.topY());
      minZ = Math.min(minZ, row.z());
      maxX = Math.max(maxX, row.x());
      maxY = Math.max(maxY, row.topY());
      maxZ = Math.max(maxZ, row.z());
    }
    var box = new Box(new Position(minX, minY, minZ), new Position(maxX, maxY, maxZ));
    return Optional.of(new OutsideRows(outside.size(), total, box));
  }

  /// Whether the earthwork has no row of this formation to fit.
  boolean isWholeFormation() {
    return count == total;
  }

  /// What the solve report says of the fit at `row` in Landforms to fit, counted from zero.
  String report(int row, Name element) {
    return "Fit "
        + (row + 1)
        + ", "
        + element.text()
        + ": "
        + count
        + " of "
        + total
        + (count == 1 ? " rows is" : " rows are")
        + " outside the Areas, "
        + span()
        + ".";
  }

  /// The stop for a formation with no row inside the Areas and no claim that takes effect. Fitting
  /// it would change nothing, which is more likely a misplaced Area or a wrong name in Landforms to
  /// fit than a design.
  Refusal refusal(Name element, StopSubject subject) {
    String name = element.text();
    return new Refusal(
            "Extend Areas to take in part of the formation of "
                + name
                + ", or remove "
                + name
                + " from Landforms to fit. All of its rows are outside the Areas ("
                + count
                + " of "
                + total
                + "), "
                + span()
                + ".",
            box)
        .at(subject);
  }

  private String span() {
    return "from " + coordinates(box.min()) + " to " + coordinates(box.max());
  }

  private static String coordinates(Position position) {
    return position.x() + " " + position.y() + " " + position.z();
  }
}
