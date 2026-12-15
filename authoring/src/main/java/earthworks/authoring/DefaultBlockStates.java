package earthworks.authoring;

import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.SolvedWriter.Cell;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;

/// Resolves the defaults of bare writes against the registry selected for this solve.
///
/// Only the current write set uses this registry. Older writes are checked against their saved
/// states or the fixed legacy rules. Captured cell properties never serve as default evidence.
final class DefaultBlockStates {
  private final Problem problem;
  private final Map<String, Optional<BlockState>> defaults = new HashMap<>();
  private boolean unsupported;

  DefaultBlockStates(Problem problem) {
    this.problem = problem;
  }

  /// Keeps exact writes unchanged. An older host can leave a write bare for legacy replay.
  BlockState forWrite(BlockState authored, Cell at) {
    if (!authored.properties().isEmpty() || Ground.air(authored.block())) {
      return authored;
    }
    Optional<BlockState> resolved;
    try {
      resolved = defaults.computeIfAbsent(authored.block(), this::lookup);
    } catch (IllegalStateException unavailable) {
      throw new Refusal(
          "The block registry is unavailable. " + unavailable.getMessage(),
          Ground.cell(at.x(), at.y(), at.z()));
    }
    if (resolved.isEmpty() && !unsupported) {
      throw new Refusal(
          "The block registry does not contain " + authored.block() + ".",
          Ground.cell(at.x(), at.y(), at.z()));
    }
    if (resolved.filter(DefaultBlockStates::ambiguousInHistory).isPresent()) {
      throw new Refusal(
          "Saved ground cannot track a placement of " + authored.block() + " without properties.",
          Ground.cell(at.x(), at.y(), at.z()));
    }
    return resolved.orElse(authored);
  }

  /// Requires positive evidence for a propertyless placement to count as an exact write.
  boolean isExact(BlockState target) {
    return !target.properties().isEmpty()
        || Ground.air(target.block())
        || target.equals(defaults.getOrDefault(target.block(), Optional.empty()).orElse(null));
  }

  /// The existing store cannot distinguish an empty exact target from an old bare target. Only
  /// blocks whose legacy replay adds properties can turn that ambiguity into a broader match.
  private static boolean ambiguousInHistory(BlockState resolved) {
    String block = resolved.block();
    return resolved.properties().isEmpty()
        && (VanillaTraits.TERRAIN_DEFAULTS.containsKey(block) || Forest.vanillaTreeBlock(block));
  }

  /// Older hosts can still check losses. Their bare writes cannot supply replacement support.
  private Optional<BlockState> lookup(String block) {
    if (unsupported) {
      return Optional.empty();
    }
    try {
      return problem.defaultBlockState(block);
    } catch (UnsupportedOperationException | NoSuchMethodError unavailable) {
      unsupported = true;
      return Optional.empty();
    }
  }
}
