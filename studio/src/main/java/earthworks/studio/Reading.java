package earthworks.studio;

/// What reading the selected design file gave: the earthwork, or the reason there is none to show.
sealed interface Reading permits SelectedEarthwork, Reading.Unseen {
  /// An outcome that is not a failure of this module. The engine already reports a design it cannot
  /// read, so the module only has nothing to draw.
  enum Unseen implements Reading {
    /// The file has no earthwork of the selected name.
    ABSENT,
    /// The text is not a design this module can interpret, for instance while it has a syntax
    /// error.
    UNREADABLE
  }
}
