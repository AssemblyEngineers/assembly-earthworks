package earthworks.authoring;

import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;

/// What a site counts as natural ground and as vegetation, the one definition that Earthworks
/// shares with a dependent. A dependent adds its own rules on top, such as which ground bears a
/// footing, without copying the tables.
///
/// Natural ground is the rock and soil of Minecraft [VanillaTraits#GAME_VERSION] that Earthworks
/// knows, with the blocks that the site lists in `extra_natural`. The tables are those of that
/// version alone: a block that a later version adds is not in them unless the site lists it.
public final class NaturalGround {
  /// What Earthworks takes a block to be.
  public enum Kind {
    /// Built-in rock and ore, and a block that only `extra_natural` lists, since Earthworks treats
    /// all natural ground beside its soils as the rock under them.
    ROCK,
    /// Built-in soil: the loose ground that a footing digs through.
    SOIL,
    /// A vanilla log, leaf, vine or plant, which clearing takes and filling may replace.
    VEGETATION,
    /// Anything else, such as air, water or a built block.
    NONE
  }

  private final Set<String> natural;

  private NaturalGround(Set<String> natural) {
    this.natural = natural;
  }

  /// Reads the natural ground of the solve's site, for an element of any component.
  ///
  /// @param problem the solve whose captured settings to read
  /// @return the definition with the site's `extra_natural` applied
  public static NaturalGround read(Problem problem) {
    return new NaturalGround(Ground.naturalGround(SiteDefaults.extraNatural(problem)));
  }

  /// Classifies one block by its ID. Its properties change nothing.
  ///
  /// A block that the site lists counts as ground even where it is a plant or a log.
  ///
  /// @param state the block
  /// @return its kind
  public Kind kindOf(BlockState state) {
    String block = state.block();
    if (natural.contains(block)) {
      return Ground.SOIL.contains(Ground.shortId(block)) ? Kind.SOIL : Kind.ROCK;
    }
    boolean vanilla = block.startsWith("minecraft:");
    return vanilla && Forest.organism(block) ? Kind.VEGETATION : Kind.NONE;
  }
}
