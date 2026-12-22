package earthworks.authoring;

import earthworks.authoring.SolvedWriter.Cell;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;

/// Resolves the defaults of bare writes against the registry selected for this solve.
///
/// Only the current write set and the originals that fitted structures claim use this registry.
/// Older writes are checked against their saved states or the fixed legacy rules. Captured cell
/// properties never serve as default evidence.
final class DefaultBlockStates {
  private final Problem problem;
  private final Map<String, Optional<BlockState>> defaults = new HashMap<>();
  private boolean unsupported;

  DefaultBlockStates(Problem problem) {
    this.problem = problem;
  }

  /// Produces a history target and, when exact, a candidate for the support overlay. The writer
  /// still receives the authored material. A legacy host can leave the history target bare.
  BlockState forWrite(BlockState authored, Cell at) {
    if (!authored.properties().isEmpty() || Ground.air(authored.block())) {
      return authored;
    }
    var resolved = registered(authored.block(), at);
    if (resolved.filter(DefaultBlockStates::ambiguousInHistory).isPresent()) {
      throw new Refusal(
          "Saved ground cannot track a placement of " + authored.block() + " without properties.",
          Ground.cell(at.x(), at.y(), at.z()));
    }
    return resolved.orElse(authored);
  }

  /// The state a plan writes for an authored one: its own properties over the registry's defaults.
  /// The same as [#forWrite] for a bare block.
  BlockState complete(BlockState authored, Cell at) {
    if (authored.properties().isEmpty() || Ground.air(authored.block())) {
      return forWrite(authored, at);
    }
    var resolved = registered(authored.block(), at);
    if (resolved.isEmpty()) {
      return authored;
    }
    var properties = new TreeMap<>(resolved.get().properties());
    for (var property : authored.properties().entrySet()) {
      if (properties.replace(property.getKey(), property.getValue()) == null) {
        throw new Refusal(
            "The block " + authored.block() + " has no property " + property.getKey() + ".",
            Ground.cell(at.x(), at.y(), at.z()));
      }
    }
    return new BlockState(authored.block(), properties);
  }

  /// The state that a structure's claim names, completed as [#complete] would. A block that the
  /// registry does not have stays as claimed, since a claim asks for no write of it.
  BlockState completeClaimed(BlockState claimed, Cell at) {
    if (!Ground.air(claimed.block()) && find(claimed.block(), at).isEmpty()) {
      return claimed;
    }
    return complete(claimed, at);
  }

  /// Empty only on a host that has no registry lookup.
  private Optional<BlockState> registered(String block, Cell at) {
    var resolved = find(block, at);
    if (resolved.isEmpty() && !unsupported) {
      throw new Refusal(
          "The block registry does not contain " + block + ".",
          Ground.cell(at.x(), at.y(), at.z()));
    }
    return resolved;
  }

  /// Empty if the registry does not have the block or the host has no lookup.
  private Optional<BlockState> find(String block, Cell at) {
    try {
      return defaults.computeIfAbsent(block, this::lookup);
    } catch (IllegalStateException unavailable) {
      throw new Refusal(
          "The block registry is unavailable. " + unavailable.getMessage(),
          Ground.cell(at.x(), at.y(), at.z()));
    }
  }

  /// Treats a propertyless non-air target as exact only when the current lookup confirmed it.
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

  /// Caches successful lookups because the registry is fixed for the solve. Only an unsupported
  /// lookup enables legacy behavior. A missing block in a supported lookup remains a refusal.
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
