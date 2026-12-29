package earthworks.studio;

/// What reading the selected design file gave: the earthwork, or the reason there is none to show.
sealed interface Reading permits Reading.Loaded, Reading.Absent, Reading.Unseen {
  /// The view facts and the fit insertion come from the same effective design text.
  record Loaded(SelectedEarthwork earthwork, FittedDrawing drawing) implements Reading {}

  /// The file has no earthwork of the selected name.
  ///
  /// @param unlisted whether the selected name is another element that no earthwork has in `fits`
  record Absent(boolean unlisted) implements Reading {}

  /// An outcome that is not a failure of this module. The engine already reports a design it cannot
  /// read, so the module only has nothing to draw.
  enum Unseen implements Reading {
    /// The text is not a design this module can interpret, for instance while it has a syntax
    /// error.
    UNREADABLE
  }
}
