package earthworks.studio;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.List;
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
    Optional<PadDesign> reach) {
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
    DesignFile design;
    Optional<DesignFile.Block> located;
    try {
      design = DesignFile.read(text);
      located = design.earthwork(element.id());
      if (located.isEmpty()) return new Reading.Absent(unlisted(design, element.id()));
    } catch (IllegalArgumentException unreadable) {
      return Reading.Unseen.UNREADABLE;
    }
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
      var earthwork = from(design.blocks(), block, state, ground, legacyReceipt);
      var drawing =
          new FittedDrawing(path, block.name(), text, design.fitInsertion(block, earthwork.fits()));
      return new Reading.Loaded(earthwork, drawing);
    } catch (IllegalArgumentException unreadable) {
      return Reading.Unseen.UNREADABLE;
    }
  }

  private static boolean unlisted(DesignFile design, String name) {
    return design.blocks().stream().anyMatch(block -> block.name().equals(name))
        && design.blocks().stream()
            .filter(block -> block.kind().equals("earthwork"))
            .noneMatch(block -> fits(block).contains(name));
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

  /// The names the block lists in `fits`, in design order.
  static List<String> fits(DesignFile.Block block) {
    return items(block, "fits").stream().map(DesignFile.Value::word).toList();
  }

  /// Reads the fits in design order. A fit may be a formation, water body or landform.
  static SelectedEarthwork from(
      DesignFile.Block block, Optional<Workspace.SolveState> state, GroundRead ground) {
    return from(List.of(block), block, state, ground, Optional.empty());
  }

  private static SelectedEarthwork from(
      List<DesignFile.Block> fileBlocks,
      DesignFile.Block block,
      Optional<Workspace.SolveState> state,
      GroundRead ground,
      Optional<SiteFiles.AppliedReceipt> legacyReceipt) {
    var fits = fits(block);
    var limits = items(block, "areas").stream().map(SurveyBox::from).toList();
    var keeps = items(block, "keep").stream().map(SurveyBox::from).toList();
    var reach = PadDesign.read(fileBlocks, block, limits, keeps, fits);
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
