package earthworks.studio;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Viewport;

/// A fit insertion prepared against one selected earthwork's effective design text.
record FittedDrawing(String file, String earthwork, String original, DesignFile.FitInsertion fit) {
  /// The host delivers the selection at activation and the snapshot after applying the worker edit.
  /// Only a same-file scratch append may use the retained offsets. Studio still checks expected
  /// text when it applies the joined edit, since the buffer can change again after this callback.
  Optional<ProposedEdits.Proposal> joinedEdit(TerrainCommand command, Viewport.Finished finished) {
    var before = finished.before().elements();
    var after = finished.after().elements();
    if (before.size() != 1 || after.size() != 1 || finished.design().isEmpty())
      return Optional.empty();

    var source = before.getFirst();
    var drawn = after.getFirst();
    var design = finished.design().orElseThrow();
    var path = Optional.of(file);
    if (!source.id().equals(earthwork)
        || drawn.id().equals(earthwork)
        || !source.file().equals(path)
        || !drawn.file().equals(path)
        || !design.file().equals(file)) return Optional.empty();

    String text = design.text();
    String name = drawn.id();
    if (!hasScratchAppend(text, command.fittedKind(), name)) return Optional.empty();
    return fit.insert(text, name)
        .map(edited ->
            new ProposedEdits.Proposal(
                command.resultLabel(), List.of(new ProposedEdits.Replace(file, text, edited))));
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
