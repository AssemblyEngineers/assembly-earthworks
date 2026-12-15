package earthworks.studio;

import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Viewport;

/// Names the worker tools and their keyboard-accessible palette and toolbar actions.
enum TerrainCommand {
  GRADE(
      "grade-area",
      "grade_area",
      "Area",
      "area",
      "Mark the ground an earthwork may reshape. Click two corners, then set the height."),
  TERRACE(
      "terrace",
      "terrace",
      "Terrace",
      "terrace",
      "Mark ground to shape into level steps. Click two corners, then set the height."),
  LANDFORM(
      "landform",
      "landform",
      "Landform",
      "landform",
      "Draw the outline of a landform. Click at least three points, then press Enter."),
  WATER(
      "water",
      "water",
      "Water body",
      "water",
      "Draw the outline of a water body. Click at least three points, then press Enter."),
  SMOOTH(
      "smooth",
      "smooth",
      "Smoothing area",
      "smooth",
      "Mark ground to smooth. Click two corners, then set the height."),
  KEEP(
      "keep",
      "keep",
      "Keep area",
      "keep",
      "Mark ground the earthwork must leave unchanged. Click two corners, then set the height."),
  SECTION(
      "section",
      "section",
      "Section",
      "section",
      "Click two points to draw a section, then press Enter."
          + " Open Profile to compare ground and target heights."),
  LANDFORM_LINE(
      "landform-line",
      "landform_line",
      "Landform line",
      "landform",
      "Draw the centre line of a ridge or valley. Click at least two points, then press Enter."
          + TerrainCommand.ROUNDED_REDRAW),
  WATER_CHANNEL(
      "water-channel",
      "water_line",
      "Water body channel",
      "water",
      "Draw the centre line of a channel. Click at least two points, then press Enter."
          + TerrainCommand.ROUNDED_REDRAW);

  private static final String ROUNDED_REDRAW =
      " If Corner radii is set, draw one inner corner per entry or remove the list before redrawing.";

  final String id;
  final String worker;
  final String title;
  final String icon;
  final String description;

  TerrainCommand(String id, String worker, String title, String icon, String description) {
    this.id = id;
    this.worker = worker;
    this.title = title;
    this.icon = icon;
    this.description = description;
  }

  /// A section displays the profile without applying the worker's text.
  Viewport.Tool tool(Supplier<Optional<String>> unavailable) {
    return new Viewport.Tool(
        id, title, description, icon, worker, id, unavailable, this != SECTION, resultLabel());
  }

  String resultLabel() {
    return switch (this) {
      case GRADE -> "Add area";
      case TERRACE -> "Add terrace";
      case LANDFORM, LANDFORM_LINE -> "Add landform";
      case WATER, WATER_CHANNEL -> "Add water body";
      case SMOOTH -> "Add smoothing area";
      case KEEP -> "Add keep area";
      case SECTION -> "Show section";
    };
  }

  boolean fitted() {
    return this == LANDFORM || this == LANDFORM_LINE || this == WATER || this == WATER_CHANNEL;
  }

  /// The only kind that this fitted command can append as a new drawing.
  String fittedKind() {
    return switch (this) {
      case LANDFORM, LANDFORM_LINE -> "landform";
      case WATER, WATER_CHANNEL -> "water_body";
      default -> throw new IllegalStateException("Expected a fitted drawing.");
    };
  }

  boolean paletteOnly() {
    return this == LANDFORM_LINE || this == WATER_CHANNEL;
  }
}
