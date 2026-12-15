package earthworks.studio;

/// Bounds repeated column passes in one preparation or pick. Charge before starting a scan so a
/// large draft can fall back to Solve without waiting through a partial search.
final class GradeWork {
  private static final long COLUMN_VISITS = 10_000_000;
  private long remaining = COLUMN_VISITS;

  /// Division keeps the check exact even when the trial count comes from a wide height range.
  void reserve(int columns, long passes) throws InterruptedException {
    GradeSurvey.checkpoint(0);
    if (columns == 0) return;
    if (passes > remaining / columns) throw new LimitReached();
    remaining -= columns * passes;
  }

  static final class LimitReached extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }
}
