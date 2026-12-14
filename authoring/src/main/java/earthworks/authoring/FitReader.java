package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import earthworks.authoring.Ground.Refusal;
import java.nio.ByteBuffer;
import java.util.Optional;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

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

  /// Addresses the reference in the earthwork even when the fitted element owns the bad data.
  StopSubject subject(Ground ground) {
    return ground.subject("fits", row);
  }

  /// A declared data-file member takes precedence over the built-in geometry schemas.
  Optional<Formation.Decoded> formation(Ground ground) {
    ByteBuffer file;
    try {
      file = element.dataFile(FORMATION);
    } catch (IllegalArgumentException undeclared) {
      return Optional.empty();
    } catch (IllegalStateException unsaved) {
      throw refuse(
          ground,
          "The element "
              + element.name().text()
              + " in Landforms to fit has no saved formation. Solve it and accept the proposal.");
    }

    try {
      return Optional.of(Formation.decode(file));
    } catch (IllegalArgumentException unreadable) {
      throw refuse(
          ground,
          "The saved formation for "
              + element.name().text()
              + " in Landforms to fit cannot be read ("
              + unreadable.getMessage()
              + ").");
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
      throw refuse(
          ground,
          "The element "
              + element.name().text()
              + " in Landforms to fit must be a landform, a water body or an element with a saved formation.");
    }
  }

  private Refusal refuse(Ground ground, String reason) {
    return new Refusal(reason, ground.bounds).at(subject(ground));
  }
}
