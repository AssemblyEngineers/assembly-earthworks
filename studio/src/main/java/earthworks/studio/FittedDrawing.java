package earthworks.studio;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Viewport;
import org.jspecify.annotations.Nullable;

/// A fit insertion prepared against one selected earthwork's effective design text.
record FittedDrawing(String file, String earthwork, String original, DesignFile.FitInsertion fit) {
  /// What a finished drawing means for `fits`: the edit that lists it, or the name of a drawing
  /// that could not be listed. Both are empty when `fits` needs no change and no notice.
  record Listing(Optional<ProposedEdits.Proposal> edit, Optional<String> unlisted) {}

  private static final Listing UNCHANGED = new Listing(Optional.empty(), Optional.empty());

  /// The host delivers the selection at activation and the snapshot after applying the worker edit.
  /// Only a same-file scratch append may be listed. Studio still checks expected text when it
  /// applies the joined edit, since the buffer can change again after this callback.
  ///
  /// @param prepared what the last delivered read prepared, which may be for another earthwork
  static Listing listing(
      TerrainCommand command, Viewport.Finished finished, @Nullable FittedDrawing prepared) {
    var before = finished.before().elements();
    var after = finished.after().elements();
    if (before.size() != 1 || after.size() != 1 || finished.design().isEmpty()) return UNCHANGED;

    var source = before.getFirst();
    var drawn = after.getFirst();
    var design = finished.design().orElseThrow();
    var path = Optional.of(design.file());
    if (drawn.id().equals(source.id()) || !source.file().equals(path) || !drawn.file().equals(path))
      return UNCHANGED;

    return listing(command, design, source.id(), drawn.id(), prepared);
  }

  private static Listing listing(
      TerrainCommand command,
      Viewport.DesignText design,
      String earthwork,
      String name,
      @Nullable FittedDrawing prepared) {
    String text = design.text();
    var unlisted = new Listing(Optional.empty(), Optional.of(name));
    try {
      var spans = prepared;
      if (spans == null
          || !spans.file.equals(design.file())
          || !spans.earthwork.equals(earthwork)) {
        // The drawing ended before the earthwork was read. Waiting for that read would lose the
        // drawing's undo step, which Studio only offers during this callback, so parse here.
        String header = "\n\n" + command.fittedKind() + " " + name + " {\n";
        int appended = text.lastIndexOf(header);
        String original = appended < 0 ? text : text.substring(0, appended + 1);
        if (original.length() > SelectedEarthwork.MAX_DESIGN_CHARS) return unlisted;
        var parsed = DesignFile.read(original);
        var block = parsed.earthwork(earthwork).orElse(null);
        if (block == null) {
          // Another kind of element has no `fits`. A missing one may have been an earthwork.
          boolean otherKind =
              parsed.blocks().stream().anyMatch(other -> other.name().equals(earthwork));
          return otherKind ? UNCHANGED : unlisted;
        }
        var fit = parsed.fitInsertion(block, SelectedEarthwork.fits(block));
        spans = new FittedDrawing(design.file(), earthwork, original, fit);
      }
      if (!spans.hasScratchAppend(text, command.fittedKind(), name)) return unlisted;
      return spans
          .fit
          .insert(text, name)
          .map(edited ->
              new ProposedEdits.Proposal(
                  command.resultLabel(),
                  List.of(new ProposedEdits.Replace(design.file(), text, edited))))
          .map(proposal -> new Listing(Optional.of(proposal), Optional.empty()))
          .orElse(UNCHANGED);
    } catch (IllegalArgumentException unreadable) {
      return unlisted;
    }
  }

  /// The Engine appends an LF-delimited canonical block. Only its final brace is at column one.
  /// Bound the suffix independently of the captured text, including when a drawing crosses the read
  /// limit. Even the maximum 4096 points fit within that budget.
  private boolean hasScratchAppend(String text, String kind, String name) {
    int offset = original.length();
    int appended = text.length() - offset;
    if (appended <= 0 || appended > SelectedEarthwork.MAX_DESIGN_CHARS || name.length() >= appended)
      return false;
    String gap = original.endsWith("\n") ? "\n" : "\n\n";
    String header = gap + kind + " " + name + " {\n";
    return text.startsWith(header, offset)
        && text.endsWith("\n}\n")
        && text.indexOf("\n}", offset + header.length() - 1) == text.length() - 3
        && text.startsWith(original);
  }
}
