package earthworks.studio;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace;

/// A single read of the selected design and its saved solution, never a guess from file timestamps.
record SelectedEarthwork(
    String name,
    List<String> fits,
    List<SurveyBox> limits,
    List<SurveyBox> keeps,
    Optional<Workspace.SolveState> solveState,
    GroundRead ground,
    Optional<SiteFiles.AppliedReceipt> legacyReceipt,
    Optional<LevelReach.Design> reach)
    implements Reading {
  /// Bounded by the Studio process, not by a fabricated set of sampled or truncated columns.
  static final int MAX_SOLVED_BYTES = 64 * 1024 * 1024;

  static final int MAX_DESIGN_CHARS = 1024 * 1024;

  /// The accepted ground and the solution are a pair; neither can substitute for the other.
  static final String GROUND_DIRECTORY = "data/stores/earthworks";

  /// Saved ground can be missing or inaccessible independently of the engine's solve state.
  enum GroundRead {
    MISSING,
    SAVED,
    UNREADABLE
  }

  /// Reads the effective editor buffer before disk, refusing oversize documents before parsing.
  /// Text this module cannot interpret is an outcome, not a failure: the host reports every failure
  /// of background work, and the syntax finding is the engine's to raise.
  static Reading read(SiteFiles files, String path, Workspace.Element element) throws Exception {
    String text = files.readDesignText(path, MAX_DESIGN_CHARS);
    Optional<DesignFile.Block> located;
    try {
      located = DesignFile.read(text).earthwork(element.id());
    } catch (IllegalArgumentException unreadable) {
      return Reading.Unseen.UNREADABLE;
    }
    if (located.isEmpty()) return Reading.Unseen.ABSENT;
    var block = located.orElseThrow();
    var state = Optional.ofNullable(element.solved().get("solved"));
    var ground =
        state.isPresent() && state.get() != Workspace.SolveState.ABSENT
            ? readGround(files, block.name())
            : GroundRead.MISSING;
    try {
      var legacyReceipt =
          files.legacyStorePresent()
              ? Optional.of(files.appliedReceipt(block.name()))
              : Optional.<SiteFiles.AppliedReceipt>empty();
      return from(
          block,
          state,
          ground,
          legacyReceipt,
          LevelReach.Design.of(DesignFile.read(text), block, siteSettings(files)));
    } catch (IllegalArgumentException unreadable) {
      return Reading.Unseen.UNREADABLE;
    }
  }

  /// The `settings earthworks` block of the site, for the values an earthwork inherits. Empty when
  /// the site keeps none or the root cannot be listed.
  private static Map<String, DesignFile.Value> siteSettings(SiteFiles files) {
    try {
      for (String path : files.list("")) {
        if (!path.endsWith(".ae")) continue;
        try {
          for (var block : DesignFile.read(files.readDesignText(path, MAX_DESIGN_CHARS)).blocks())
            if (block.kind().equals("settings") && block.name().equals("earthworks"))
              return block.body().values();
        } catch (IllegalArgumentException unreadable) {
          // A file this module cannot read has no settings it can use.
        }
      }
    } catch (Exception unlisted) {
      // The defaults apply.
    }
    return Map.of();
  }

  /// Distinguishes unreadable ground from ground the builder has not saved.
  private static GroundRead readGround(SiteFiles files, String element) throws Exception {
    try {
      return files.list(groundDirectory(element)).contains(groundPath(element))
          ? GroundRead.SAVED
          : GroundRead.MISSING;
    } catch (NoSuchFileException absent) {
      return GroundRead.MISSING;
    } catch (IOException | IllegalArgumentException unreadable) {
      return GroundRead.UNREADABLE;
    }
  }

  /// The element owns its ground directory even when the solver is shared by several elements.
  static String groundDirectory(String element) {
    return GROUND_DIRECTORY + "/" + element;
  }

  static String groundPath(String element) {
    return groundDirectory(element) + "/ground.aeground";
  }

  /// Reads the fits in design order. A fit may be a formation, water body or landform.
  static SelectedEarthwork from(
      DesignFile.Block block, Optional<Workspace.SolveState> state, GroundRead ground) {
    return from(block, state, ground, Optional.empty(), Optional.empty());
  }

  private static SelectedEarthwork from(
      DesignFile.Block block,
      Optional<Workspace.SolveState> state,
      GroundRead ground,
      Optional<SiteFiles.AppliedReceipt> legacyReceipt,
      Optional<LevelReach.Design> reach) {
    var fits = items(block, "fits").stream().map(DesignFile.Value::word).toList();
    var limits = items(block, "areas").stream().map(SurveyBox::from).toList();
    var keeps = items(block, "keep").stream().map(SurveyBox::from).toList();
    return new SelectedEarthwork(
        block.name(), fits, limits, keeps, state, ground, legacyReceipt, reach);
  }

  boolean legacyStore() {
    return legacyReceipt.isPresent();
  }

  SelectedEarthwork withLegacyReceipt(SiteFiles.AppliedReceipt receipt) {
    return new SelectedEarthwork(
        name, fits, limits, keeps, solveState, ground, Optional.of(receipt), reach);
  }

  private static List<DesignFile.Value> items(DesignFile.Block block, String name) {
    var value = block.body().values().get(name);
    return value == null ? List.of() : value.items();
  }

  /// Reads the conventional solved file of the local element found in the parsed design.
  byte[] solvedBytes(SiteFiles files) throws Exception {
    return files.readBytes("data/solved/" + name + ".solved", MAX_SOLVED_BYTES);
  }

  /// The ground surveyed by the solve that wrote `solved`, when its saved ground records it. A
  /// missing, unreadable or older saved ground has none; the solve reports a broken pair itself.
  Optional<SurveyedGround> survey(SiteFiles files, byte[] solved) throws Exception {
    if (ground != GroundRead.SAVED) return Optional.empty();
    byte[] store;
    try {
      store = files.readBytes(groundPath(name), MAX_SOLVED_BYTES);
    } catch (IOException | IllegalArgumentException unreadable) {
      return Optional.empty();
    }
    return SurveyedGround.read(store, FrozenSurface.payload(solved));
  }
}
