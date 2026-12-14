package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// Holds the values in effect for a site's Earthworks settings, without element overrides.
///
/// Earthworks may override the cut and fill slopes, bench dimensions and vegetation policies. A
/// zero bench interval disables benches; zero shore distances leave no hold or blend reach beyond
/// the wet columns. A terrace inherits the site smoothing width only when no local width is given.
public record SiteDefaults(
    Rational cutSlope,
    Rational fillSlope,
    long benchEvery,
    long benchWidth,
    long shoreHold,
    long shoreBlend,
    long edgeSmooth,
    ClearPolicy clearPolicy,
    ReplantPolicy replantPolicy,
    List<String> extraNatural) {
  static final Name SHORE_HOLD = new Name("shore_hold");
  static final Name SHORE_BLEND = new Name("shore_blend");
  static final Name EDGE_SMOOTH = new Name("edge_smooth");
  private static final Name EXTRA_NATURAL = new Name("extra_natural");
  private static final Name BLOCK = new Name("block");
  private static final int SECOND_SCHEMA_CHOICE = 1;

  /// Specifies whether to clear vegetation only where changed or throughout the work areas.
  public enum ClearPolicy {
    CHANGED,
    ALL;

    static ClearPolicy fromSchemaChoice(int choice) {
      return choice == SECOND_SCHEMA_CHOICE ? ALL : CHANGED;
    }
  }

  /// Specifies whether replanting matches captured vegetation or leaves the ground bare.
  public enum ReplantPolicy {
    MATCH,
    NONE;

    static ReplantPolicy fromSchemaChoice(int choice) {
      return choice == SECOND_SCHEMA_CHOICE ? NONE : MATCH;
    }
  }

  /// Freezes the extra natural block IDs with the rest of the site policy.
  public SiteDefaults {
    extraNatural = List.copyOf(extraNatural);
  }

  /// Reads site-wide grading, shore and vegetation defaults from the captured settings.
  public static SiteDefaults read(Element captured) {
    return new SiteDefaults(
        captured.setting(new Name("cut_slope")).numberOrDefault(),
        captured.setting(new Name("fill_slope")).numberOrDefault(),
        captured.setting(new Name("bench_every")).integerOrDefault(),
        captured.setting(new Name("bench_width")).integerOrDefault(),
        captured.setting(SHORE_HOLD).integerOrDefault(),
        captured.setting(SHORE_BLEND).integerOrDefault(),
        captured.setting(EDGE_SMOOTH).integerOrDefault(),
        ClearPolicy.fromSchemaChoice(captured.setting(new Name("clear")).choiceOrDefault()),
        ReplantPolicy.fromSchemaChoice(captured.setting(new Name("replant")).choiceOrDefault()),
        extraNatural(captured));
  }

  /// An omitted list adds no natural block IDs.
  static List<String> extraNatural(Element captured) {
    var extraNatural = captured.setting(EXTRA_NATURAL);
    if (!extraNatural.has()) {
      return List.of();
    }

    int count = extraNatural.count();
    var blocks = new ArrayList<String>(count);
    for (int i = 0; i < count; i++) {
      blocks.add(extraNatural.record(i).resourceId(BLOCK));
    }
    return blocks;
  }
}
