package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Reads a fit using the pinned host's typed accessors because it exposes no element kind.
record FitReader(Element element, int row) {
  private static final Name FORMATION = name("formation");
  private static final Name LEVEL = name("level");
  private static final Name POINTS = name("points");
  private static final Name WIDTH = name("width");
  private static final Name RADIUS = name("radius");
  private static final Name SHORE = name("shore");
  private static final Member WATER_SHAPE = Member.choice(name("shape"), "lake", "channel");
  private static final Member LANDFORM_SHAPE =
      Member.choice(name("shape"), "hill", "ridge", "bowl", "valley");

  /// Retains the authored row while the solver prepares terrain for the basin.
  record Water(FitReader fit, long level) {}

  /// What a fit's formation file holds, or why it cannot be used. The claims of a formation decide
  /// what the survey sees, so it is read before the survey. Its refusal waits for the fit's turn
  /// after the survey, which keeps the order in which a design's faults are reported.
  record Saved(FitReader fit, Optional<Formation.Decoded> formation, @Nullable Refusal unusable) {
    /// The formation, or empty when the fitted element has none.
    ///
    /// @throws Refusal if the element declares a formation that cannot be used
    Optional<Formation.Decoded> require() {
      if (unusable != null) {
        throw unusable;
      }
      return formation;
    }

    List<Formation.Claim> claims() {
      return formation.map(Formation.Decoded::claims).orElse(List.of());
    }
  }

  /// Reads every fit of an earthwork in order, keeping each refusal for later.
  static List<Saved> readAll(Problem problem) {
    Element earthwork = problem.element();
    var fits = name("fits");
    var saved = new ArrayList<Saved>();
    int count = earthwork.has(fits) ? earthwork.count(fits) : 0;
    for (int row = 0; row < count; row++) {
      var fit = new FitReader(problem.named(earthwork.element(fits, row)), row);
      try {
        var formation = fit.formation(problem.bounds(), earthwork.name());
        saved.add(new Saved(fit, formation, null));
      } catch (Refusal refused) {
        saved.add(new Saved(fit, Optional.empty(), refused));
      }
    }
    return saved;
  }

  /// Addresses the reference in the earthwork even when the fitted element owns the bad data.
  StopSubject subject(Ground ground) {
    return ground.subject("fits", row);
  }

  /// A declared data-file member takes precedence over the built-in geometry schemas.
  private Optional<Formation.Decoded> formation(Box bounds, Name earthwork) {
    var subject = new StopSubject(earthwork, name("fits"), row);
    ByteBuffer file;
    try {
      file = element.dataFile(FORMATION);
    } catch (IllegalArgumentException undeclared) {
      return Optional.empty();
    } catch (IllegalStateException unsaved) {
      throw new Refusal(
              "The element "
                  + element.name().text()
                  + " in Landforms to fit has no saved formation. Solve it and accept the proposal.",
              bounds)
          .at(subject);
    }

    try {
      return Optional.of(Formation.decode(file));
    } catch (IllegalArgumentException unreadable) {
      throw new Refusal(
              "The saved formation for "
                  + element.name().text()
                  + " in Landforms to fit cannot be read ("
                  + unreadable.getMessage()
                  + ").",
              bounds)
          .at(subject);
    }
  }

  /// The exact choice declaration distinguishes shapes whose numeric indexes overlap.
  Optional<Water> water() {
    try {
      element.choiceOrDefault(WATER_SHAPE);
      long level = element.integer(LEVEL);
      element.integer(name("depth"));
      element.positions(POINTS);
      readOptionalWaterMembers();
      return Optional.of(new Water(this, level));
    } catch (IllegalArgumentException | IllegalStateException incompatibleSchema) {
      return Optional.empty();
    }
  }

  /// Water preparation assumes these optional declarations exist even when they hold no value.
  private void readOptionalWaterMembers() {
    if (element.has(WIDTH)) {
      element.integer(WIDTH);
    }
    if (element.has(RADIUS)) {
      element.integers(RADIUS);
    }
    if (element.has(SHORE)) {
      element.resourceId(SHORE);
    }
  }

  /// A geometry fit must match a built-in schema before its domain checks can run.
  void requireLandform(Ground ground) {
    try {
      element.choiceOrDefault(LANDFORM_SHAPE);
      element.integer(name("height"));
      element.positions(POINTS);
    } catch (IllegalArgumentException | IllegalStateException incompatibleSchema) {
      throw new Refusal(
              "The element "
                  + element.name().text()
                  + " in Landforms to fit must be a landform, a water body or an element with a saved formation.",
              ground.bounds)
          .at(subject(ground));
    }
  }
}
