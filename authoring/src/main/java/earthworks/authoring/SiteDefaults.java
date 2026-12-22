package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Setting;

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
  private static final Name EARTHWORKS = new Name("earthworks");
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
  ///
  /// An element resolves a setting against the component that owns its kind, so this takes an
  /// element of an Earthworks kind. A dependent's solver uses [#read(Problem)].
  public static SiteDefaults read(Element captured) {
    return from(captured::setting);
  }

  /// Reads the same defaults from the Earthworks settings group, whichever component the problem's
  /// element belongs to.
  ///
  /// @param problem the solve whose captured settings to read
  /// @return the values in effect for the site
  public static SiteDefaults read(Problem problem) {
    return from(setting -> problem.setting(EARTHWORKS, setting));
  }

  private static SiteDefaults from(Function<Name, Setting> settings) {
    return new SiteDefaults(
        settings.apply(new Name("cut_slope")).numberOrDefault(),
        settings.apply(new Name("fill_slope")).numberOrDefault(),
        settings.apply(new Name("bench_every")).integerOrDefault(),
        settings.apply(new Name("bench_width")).integerOrDefault(),
        settings.apply(SHORE_HOLD).integerOrDefault(),
        settings.apply(SHORE_BLEND).integerOrDefault(),
        settings.apply(EDGE_SMOOTH).integerOrDefault(),
        ClearPolicy.fromSchemaChoice(settings.apply(new Name("clear")).choiceOrDefault()),
        ReplantPolicy.fromSchemaChoice(settings.apply(new Name("replant")).choiceOrDefault()),
        extraNatural(settings.apply(EXTRA_NATURAL)));
  }

  /// The natural block IDs the site adds to the built-in ones, for an element of any component.
  static List<String> extraNatural(Problem problem) {
    return extraNatural(problem.setting(EARTHWORKS, EXTRA_NATURAL));
  }

  /// The natural block IDs an Earthworks element's site adds to the built-in ones.
  static List<String> extraNatural(Element captured) {
    return extraNatural(captured.setting(EXTRA_NATURAL));
  }

  /// An omitted list adds no natural block IDs.
  private static List<String> extraNatural(Setting extraNatural) {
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
