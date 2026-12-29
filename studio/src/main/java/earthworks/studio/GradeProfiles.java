package earthworks.studio;

import static earthworks.studio.GradeSurvey.DIRECTIONS;
import static earthworks.studio.GradeSurvey.EAST;
import static earthworks.studio.GradeSurvey.SOUTH;
import static earthworks.studio.GradeSurvey.checkpoint;

import org.jspecify.annotations.Nullable;

/// Checks the final rounded heights against the solver's cardinal runs and local shape rule. Only
/// callers with the full graph and uniform rules for this component can replay the check.
final class GradeProfiles {
  enum Failure {
    CUT("meet the Cut slope"),
    FILL("meet the Fill slope"),
    DIP("avoid a dip"),
    SPIKE("avoid a spike");

    final String requirement;

    Failure(String requirement) {
      this.requirement = requirement;
    }
  }

  private final GradeSurvey survey;
  private final PadDesign.Slope cut;
  private final PadDesign.Slope fill;

  GradeProfiles(GradeSurvey survey, PadDesign.Settings settings) {
    this.survey = survey;
    cut = settings.cut();
    fill = settings.fill();
  }

  /// Each eastward and southward line starts once per work-area fragment or keep boundary.
  @Nullable Failure firstFailure(int[] heights, int[] columns) throws InterruptedException {
    for (int index = 0; index < columns.length; index++) {
      checkpoint(index);
      int i = columns[index];
      var shape = shapeFailure(heights, i);
      if (shape != null) return shape;
      var east = profileFromStart(heights, i, EAST);
      if (east != null) return east;
      var south = profileFromStart(heights, i, SOUTH);
      if (south != null) return south;
    }
    return null;
  }

  private @Nullable Failure shapeFailure(int[] heights, int column) {
    int low = Integer.MAX_VALUE;
    int high = Integer.MIN_VALUE;
    for (int direction = 0; direction < DIRECTIONS; direction++) {
      int adjacent = survey.neighbour(column, direction);
      if (adjacent < 0) return null;
      low = Math.min(low, heights[adjacent]);
      high = Math.max(high, heights[adjacent]);
    }
    long height = heights[column];
    if (height - low <= -2) return Failure.DIP;
    if (height - high >= 2) return Failure.SPIKE;
    return null;
  }

  /// The destination selects the rule. A changed ratio starts a new run at the preceding cell,
  /// which is the first origin whose solver check uses the new ratio.
  private @Nullable Failure profileFromStart(int[] heights, int start, int direction)
      throws InterruptedException {
    if (survey.profileNeighbour(start, direction ^ 1) >= 0) return null;
    int previous = start;
    int station = 1;
    PadDesign.Slope rule = null;
    var extremes = new ProfileExtremes();
    for (int column = survey.profileNeighbour(start, direction);
        column >= 0;
        column = survey.profileNeighbour(column, direction), station++) {
      checkpoint(station);
      int height = heights[column];
      boolean cutting = height < survey.intact(column);
      var next = cutting ? cut : fill;
      if (!next.equals(rule)) {
        extremes.reset(heights[previous], station - 1);
        rule = next;
      }
      if (!extremes.include(height, station, next)) return cutting ? Failure.CUT : Failure.FILL;
      previous = column;
    }
    return null;
  }

  /// For a ratio p/q, only the minimum of q*y - p*x and maximum of q*y + p*x can witness the
  /// steepest rise or fall at the next station. Keep their origins so comparisons use differences
  /// and the solver's exact ceiling rule without checking every prefix from every origin.
  private static final class ProfileExtremes {
    private int riseOriginY;
    private int riseOriginAt;
    private int fallOriginY;
    private int fallOriginAt;

    void reset(int height, int station) {
      riseOriginY = fallOriginY = height;
      riseOriginAt = fallOriginAt = station;
    }

    boolean include(int height, int station, PadDesign.Slope rule) {
      long rise = (long) height - riseOriginY;
      long fall = (long) fallOriginY - height;
      int riseRun = station - riseOriginAt;
      int fallRun = station - fallOriginAt;
      if (rule.compareRise(rise - 1, riseRun) >= 0 || rule.compareRise(fall - 1, fallRun) >= 0)
        return false;

      if (rule.compareRise(rise, riseRun) < 0) {
        riseOriginY = height;
        riseOriginAt = station;
      }
      if (rule.compareRise(fall, fallRun) < 0) {
        fallOriginY = height;
        fallOriginAt = station;
      }
      return true;
    }
  }
}
