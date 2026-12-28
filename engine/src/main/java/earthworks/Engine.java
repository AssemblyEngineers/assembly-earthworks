package earthworks;

import static org.assemblyengine.extension.api.Member.Type.BOX;
import static org.assemblyengine.extension.api.Member.Type.ELEMENT;
import static org.assemblyengine.extension.api.Member.Type.ELEMENTS;
import static org.assemblyengine.extension.api.Member.Type.INTEGER;
import static org.assemblyengine.extension.api.Member.Type.INTEGERS;
import static org.assemblyengine.extension.api.Member.Type.NUMBER;
import static org.assemblyengine.extension.api.Member.Type.POSITIONS;
import static org.assemblyengine.extension.api.Member.Type.RESOURCE_ID;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Builder;
import org.assemblyengine.extension.api.MemberPresentation.Coordinate;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.read.Read;

/// Declares the terrain design vocabulary. Only earthworks lower to forms; the other kinds are
/// data-only and supply geometry to the authoring solver.
public final class Engine implements Component {
  static final Name FITS = new Name("fits");
  static final Name EDGES = new Name("edges");
  static final Name SOLVED = new Name("solved");
  static final Name AREAS = new Name("areas");
  static final Name KEEP = new Name("keep");
  static final Name BOX_FIELD = new Name("box");
  static final Member CUT = optional("cut_slope", NUMBER);
  static final Member FILL = optional("fill_slope", NUMBER);
  static final Name EXTRA = new Name("extra_natural");
  static final Name BLOCK = new Name("block");
  private static final Member BENCH_EVERY = optional("bench_every", INTEGER);
  private static final Member BENCH_WIDTH = optional("bench_width", INTEGER);

  private static final Name WHERE = new Name("where");
  private static final Name SHAPE_LIMITS = new Name("shape_limits");
  private static final Name SLOPES_BENCHES = new Name("slopes_benches");
  private static final Name PLANTING = new Name("planting");
  private static final Name SHAPE = new Name("shape");
  private static final Name WATER = new Name("water");
  private static final Name CREST = new Name("crest");
  private static final Name TERRACES = new Name("terraces");
  private static final Name TERRAIN_MATERIALS = new Name("terrain_materials");
  private static final String BLOCKS = "blocks";
  private static final String RISE_OVER_RUN = "blocks per block";
  private static final int MAX_BLOCK_COUNT = 2_147_483_647;
  private static final int MIN_BLOCK_Y = -2_147_483_648;
  // The largest radius the Engine's walked path takes, 2 to the 25.
  private static final long MAX_CORNER_RADIUS = 33_554_432;
  private static final Rational ONE_BLOCK = new Rational(1, 1);
  private static final Rational DEFAULT_SLOPE = new Rational(1, 3);
  private static final Rational NO_SLOPE = new Rational(0, 1);
  private static final Rational MAX_BLOCK_NUMBER = new Rational(MAX_BLOCK_COUNT, 1);

  private static Member required(String name, Member.Type type) {
    return Member.required(new Name(name), type);
  }

  private static Member optional(String name, Member.Type type) {
    return Member.optional(new Name(name), type);
  }

  private static Member choice(String name, String... choices) {
    return Member.choice(new Name(name), choices);
  }

  private static Member records(String name, Member... fields) {
    return Member.optional(Member.records(new Name(name), fields));
  }

  private static Member clear() {
    return Member.optional(choice("clear", "changed", "all"));
  }

  private static Member replant() {
    return Member.optional(choice("replant", "match", "none"));
  }

  /// Registers the components in declaration order, with one unscoped role for firm ground.
  @Override
  public void register(Registry registry) {
    var groundRole = new RoleDeclaration(new Name("ground"), SpatialClass.EARTH, Scope.UNSCOPED);
    Role earth = registry.role(groundRole);
    registry.elementKind(earthwork(earth));
    registry.settings(settings());
    registerGeometry(registry);
  }

  /// Declares digest reads for fits and edges so a frozen solution can bind those inputs without
  /// reading another element's files during lowering.
  private static ElementKind earthwork(Role earth) {
    List<Declaration> declarations = earthworkMembers();
    var earthwork =
        new ElementKind(
            new Name("earthwork"),
            members(declarations),
            List.of(),
            List.of(new Read.OfDigest(FITS), new Read.OfDigest(EDGES)),
            new Terrain(earth));
    return earthwork.withPresentation(
        new MemberPresentation.Kind(
            declarations,
            List.of(
                new Group(WHERE, "Where"),
                new Group(SHAPE_LIMITS, "Shape limits"),
                new Group(SLOPES_BENCHES, "Slopes and benches"),
                new Group(PLANTING, "Planting"))));
  }

  /// Keeps the earthwork member declarations in their shared schema and presentation order.
  private static List<Declaration> earthworkMembers() {
    return List.of(
        areas(),
        present(
            Member.optional(FITS, ELEMENTS),
            in(
                    WHERE,
                    "Landforms to fit",
                    "Name landforms and water bodies to shape into the ground, or structures to"
                        + " grade up to.")
                .singular("Landform")),
        pads(),
        boxed(
            "keep",
            "Keep areas",
            "Keep area",
            "Mark buildings, gardens or terrain that the work must leave alone.",
            facts("Box", "Draw a box around the blocks to protect.")),
        boxed(
            "repair",
            "Repair areas",
            "Repair area",
            "Rebuild damaged ground from undamaged heights on opposite sides of each box.",
            footprint("Box a hole or damaged patch, leaving good ground just outside it.")),
        smoothing(),
        terraces(),
        present(
            Member.optional(EDGES, ELEMENTS),
            in(
                    WHERE,
                    "Terrace edges",
                    "Name drawn terrace edges to replace the automatically traced crests.")
                .singular("Terrace edge")),
        present(
            Member.solvedDataFile(SOLVED),
            facts(
                "Saved solution",
                "Run Solve after changing the design to propose a fresh terrain plan.")),
        present(
            optional("max_change", INTEGER),
            in(
                    SHAPE_LIMITS,
                    "Height change limit",
                    "Stop the solve if any ground column would rise or fall farther than this;"
                        + " leave blank for no limit.")
                .unit(BLOCKS)
                .minimum(0)),
        present(CUT, cutSlope().inherits(CUT.name())),
        present(FILL, fillSlope().inherits(FILL.name())),
        present(BENCH_EVERY, benchInterval().inherits(BENCH_EVERY.name())),
        present(BENCH_WIDTH, benchWidth().inherits(BENCH_WIDTH.name())),
        shoreline(),
        clearing(),
        replanting(),
        present(
            optional("replant_slope", NUMBER),
            slope(
                    PLANTING,
                    "Planting slope limit",
                    "Leave ground steeper than this unplanted when matching nearby vegetation.")
                .minimum(NO_SLOPE)
                .defaultValue(ONE_BLOCK)),
        present(
            optional("replant_from", BOX),
            in(
                PLANTING,
                "Planting sample area",
                "Choose captured ground to copy the mix and density of vegetation from; leave blank"
                    + " to sample nearby unchanged dry ground.")));
  }

  /// Work areas also reserve their boxes against overlapping work by other earthworks.
  private static Declaration areas() {
    var box = Member.peerArea(BOX_FIELD);
    var areas = Member.records(AREAS, box);
    return present(
            areas,
            in(
                    WHERE,
                    "Areas",
                    "Mark where ground may change, with room for slopes to meet the unchanged outer edges.")
                .singular("Area"))
        .withFields(
            present(
                box, facts("Box", "Draw a box covering the blocks this earthwork may change.")));
  }

  /// Each pad pins every column it covers to one surface elevation.
  private static Declaration pads() {
    var box = Member.required(BOX_FIELD, BOX);
    var level = required("level", INTEGER);
    return present(
            records("pads", box, level),
            in(WHERE, "Pads", "Make level ground for a building or other flat feature.")
                .singular("Pad"))
        .withFields(
            present(box, footprint("Draw a box around the ground to flatten.")),
            present(
                level,
                elevation(
                    "Pad level", "Set the Y coordinate of the top solid block across the pad.")));
  }

  /// Keeps and repairs each define a box without adding grade parameters.
  private static Declaration boxed(
      String name, String label, String singular, String description, Builder boxFacts) {
    var box = Member.required(BOX_FIELD, BOX);
    return present(records(name, box), in(WHERE, label, description).singular(singular))
        .withFields(present(box, boxFacts));
  }

  /// Smoothing samples the ground around each column in the box; the radius is not a write extent.
  private static Declaration smoothing() {
    var box = Member.required(BOX_FIELD, BOX);
    var radius = required("radius", INTEGER);
    return present(
            records("smooth", box, radius),
            in(
                    WHERE,
                    "Smoothing areas",
                    "Even out small bumps and dips using the middle height of nearby ground.")
                .singular("Smoothing area"))
        .withFields(
            present(box, footprint("Draw a box around the ground to smooth.")),
            present(
                radius,
                facts(
                        "Smoothing radius",
                        "Look farther in each horizontal direction to smooth larger bumps and dips.")
                    .unit(BLOCKS)
                    .minimum(1)
                    .maximum(MAX_BLOCK_COUNT)));
  }

  /// Terrace choices keep their schema order because the authoring solver reads their ordinals.
  private static Declaration terraces() {
    var box = Member.required(BOX_FIELD, BOX);
    var step = Member.number(new Name("step"));
    var width = Member.number(new Name("min_width"));
    var shape = Member.optional(choice("shape", "contour", "axis"));
    var axis = Member.optional(choice("axis", "x", "z"));
    var smooth = optional("edge_smooth", NUMBER);
    var slope = optional("edge_slope", NUMBER);

    return present(
            records("terraces", box, step, width, shape, axis, smooth, slope),
            in(
                    WHERE,
                    "Terraces",
                    "Turn a slope into stepped flats while keeping it near its existing heights.")
                .singular("Terrace"))
        .withFields(
            present(
                box,
                footprint(
                    "Draw a box around the hill to terrace, leaving room for the steps to meet the surrounding ground.")),
            present(
                step,
                positiveBlocks(
                    "Step height", "Set the vertical gap between terrace levels in whole blocks.")),
            present(
                width,
                positiveBlocks(
                    "Minimum flat width",
                    "Set the smallest square, in whole blocks per side, that each terrace flat must fit before it merges into a neighbor.")),
            present(
                shape,
                facts(
                        "Terrace shape",
                        "Follow the hill or lay out straight, parallel terrace edges.")
                    .defaultValue("contour")
                    .choice(
                        "contour",
                        "Follow contours",
                        "Let the existing hill guide where the terrace edges curve.")
                    .choice(
                        "axis",
                        "Straight edges",
                        "Run straight terrace edges parallel to the X or Z axis.")),
            present(
                axis,
                facts("Edge direction", "Choose a direction for straight terrace edges.")
                    .appliesWhen(shape.name(), "axis")
                    .choice("x", "East to west", "Run the edges parallel to the X axis.")
                    .choice("z", "North to south", "Run the edges parallel to the Z axis.")),
            present(
                smooth,
                facts(
                        "Edge smoothing",
                        "Set the width in whole blocks of the area to average before tracing edges; use 0 to turn it off or leave blank to use the site setting.")
                    .unit(BLOCKS)
                    .minimum(NO_SLOPE)),
            present(
                slope,
                facts(
                        "Terrace slope",
                        "Set a positive rise per block of run between flats; leave blank to use the gentler cut or fill slope when laying out the terraces.")
                    .unit(RISE_OVER_RUN)));
  }

  /// Existing water can anchor nearby ground without preventing work farther away.
  private static Declaration shoreline() {
    return present(
        Member.optional(choice("shoreline", "hold", "change")),
        in(
                SHAPE_LIMITS,
                "Existing shorelines",
                "Choose whether grading may move the edge of existing water.")
            .defaultValue("hold")
            .choice(
                "hold",
                "Keep the shore",
                "Keep existing water edges in place and blend changes back into the surrounding ground.")
            .choice(
                "change",
                "Allow shoreline changes",
                "Allow grading to move the water's edge, but still refuse cuts that touch existing water."));
  }

  /// Clearance applies independently of the decision to put vegetation back.
  private static Declaration clearing() {
    var member = clear();
    return present(member, clearingFacts().inherits(member.name()));
  }

  /// Uses the same clearing choices in earthworks and in site settings.
  private static Builder clearingFacts() {
    return in(PLANTING, "Vegetation to clear", "Choose how much vegetation to remove.")
        .choice("changed", "Changed", "Remove vegetation that would obstruct the work.")
        .choice(
            "all",
            "All",
            "Also clear vegetation from unchanged ground where it can be removed safely.");
  }

  /// Only an explicit choice to match overrides the suppression caused by clearing throughout.
  private static Declaration replanting() {
    return present(
        replant(),
        replantingFacts(
            "Replanting",
            "Choose how to plant changed ground here. Leave blank to follow Default replanting, except when clearing throughout the work areas, which turns matching off."));
  }

  /// Uses the same planting choices without implying that all earthworks inherit the site value.
  private static Builder replantingFacts(String label, String description) {
    return in(PLANTING, label, description)
        .choice(
            "match",
            "Match sampled vegetation",
            "Plant gentle changed ground to match the mix and density of sampled vegetation.")
        .choice("none", "Do not replant", "Do not add new vegetation after grading.");
  }

  private static Builder footprint(String description) {
    return facts("Box", description).footprint();
  }

  private static Builder elevation(String label, String description) {
    return facts(label, description)
        .unit(BLOCKS)
        .coordinate(Coordinate.Y)
        .minimum(MIN_BLOCK_Y)
        .maximum(MAX_BLOCK_COUNT);
  }

  private static Builder positiveBlocks(String label, String description) {
    return facts(label, description).unit(BLOCKS).minimum(ONE_BLOCK).maximum(MAX_BLOCK_NUMBER);
  }

  private static Builder cutSlope() {
    return slope(SLOPES_BENCHES, "Cut slope", "Limit how steep excavated ground can be.");
  }

  private static Builder fillSlope() {
    return slope(SLOPES_BENCHES, "Fill slope", "Limit how steep built-up ground can be.");
  }

  /// Zero interval leaves a continuous slope, regardless of the bench width.
  private static Builder benchInterval() {
    return blocks(
            SLOPES_BENCHES,
            "Bench interval",
            "Set the vertical distance between flat breaks in a slope; use 0 for no benches.")
        .minimum(0)
        .maximum(MAX_BLOCK_COUNT);
  }

  /// A zero width leaves no flat run at each break.
  private static Builder benchWidth() {
    return blocks(
            SLOPES_BENCHES,
            "Bench width",
            "Set how far each flat break extends along the slope's horizontal run.")
        .minimum(0)
        .maximum(MAX_BLOCK_COUNT);
  }

  private static Builder blocks(Name group, String label, String description) {
    return in(group, label, description).unit(BLOCKS);
  }

  private static Builder slope(Name group, String label, String description) {
    return in(group, label, description).unit(RISE_OVER_RUN);
  }

  private static Builder in(Name group, String label, String description) {
    return facts(label, description).group(group);
  }

  private static Builder facts(String label, String description) {
    return MemberPresentation.builder().label(label).description(description);
  }

  private static Declaration present(Member member, Builder facts) {
    return member.withPresentation(facts.build());
  }

  /// Keeps the editable facts and the registered members in the same declaration order.
  private static List<Member> members(List<Declaration> declarations) {
    var members = new ArrayList<Member>();
    for (Declaration declaration : declarations) {
      members.add(declaration.member());
    }
    return members;
  }

  /// Declares site-wide grading and vegetation policy without changing the settings schema.
  private static SettingsDeclaration settings() {
    var declarations =
        List.of(
            present(CUT, cutSlope().defaultValue(DEFAULT_SLOPE)),
            present(FILL, fillSlope().defaultValue(DEFAULT_SLOPE)),
            present(BENCH_EVERY, benchInterval().defaultValue(0)),
            present(BENCH_WIDTH, benchWidth().defaultValue(3)),
            present(
                optional("shore_hold", INTEGER),
                blocks(
                        WATER,
                        "Shore hold distance",
                        "Keep ground within this horizontal distance of existing water unchanged when holding the shore.")
                    .defaultValue(12)),
            present(
                optional("shore_blend", INTEGER),
                blocks(
                        WATER,
                        "Shore blend distance",
                        "Fade terrain changes back to the held shore over this many blocks beyond the hold distance.")
                    .defaultValue(20)),
            present(clear(), clearingFacts().defaultValue("changed")),
            present(
                replant(),
                replantingFacts(
                        "Default replanting",
                        "Choose how to plant changed ground when an earthwork does not specify replanting and is not clearing throughout its work areas.")
                    .defaultValue("match")),
            present(
                optional("edge_smooth", INTEGER),
                blocks(
                        TERRACES,
                        "Edge smoothing",
                        "Set the width of the area to average before tracing terrace edges; use 0 to turn it off.")
                    .defaultValue(8)),
            present(
                records("extra_natural", Member.required(BLOCK, RESOURCE_ID)),
                in(
                    TERRAIN_MATERIALS,
                    "Extra natural blocks",
                    "List additional blocks that Earthworks may treat as natural ground. Leave the list empty to use only the built-in blocks.")));
    return new SettingsDeclaration(new Name("earthworks"), members(declarations))
        .withPresentation(
            new MemberPresentation.Kind(
                declarations,
                List.of(
                    new Group(SLOPES_BENCHES, "Slopes and benches"),
                    new Group(WATER, "Water"),
                    new Group(PLANTING, "Planting"),
                    new Group(TERRACES, "Terraces"),
                    new Group(TERRAIN_MATERIALS, "Terrain materials"))));
  }

  /// Geometry elements can be fitted or named as edges without directly changing any cell.
  private static void registerGeometry(Registry registry) {
    registry.elementKind(landform());
    registry.elementKind(waterBody());
    registry.elementKind(terraceEdge());
  }

  /// An outline produces a hill or bowl, while a line produces a ridge or valley. Both use X/Z to
  /// locate the shape and preserve each written Y in the design.
  private static ElementKind landform() {
    var outline =
        in(
                SHAPE,
                "Landform shape",
                "Choose whether to raise or lower the ground along a line or inside an outline.")
            .choice(
                "hill",
                "Hill",
                "Raise ground inside an outline, with the most rise farthest from its edge.")
            .choice(
                "ridge",
                "Ridge",
                "Raise ground along a crest line and taper back to the surrounding ground.")
            .choice(
                "bowl",
                "Bowl",
                "Lower ground inside an outline, with the deepest cut farthest from its edge.")
            .choice(
                "valley",
                "Valley",
                "Lower ground along a center line and taper back to the surrounding ground.");
    var declarations =
        List.of(
            present(choice("shape", "hill", "ridge", "bowl", "valley"), outline),
            present(
                required("points", POSITIONS),
                in(
                        SHAPE,
                        "Landform points",
                        "Draw an outline with at least three points for a hill or bowl, or a line with at least two points for a ridge or valley. Only X and Z are used.")
                    .singular("Point")
                    .footprint()
                    .closedWhen(SHAPE, "hill", "bowl")),
            present(
                required("height", INTEGER),
                blocks(
                        SHAPE,
                        "Rise or depth",
                        "Set the greatest requested change in height above or below the prepared ground.")
                    .minimum(1)
                    .maximum(MAX_BLOCK_COUNT)),
            present(
                optional("width", INTEGER),
                blocks(
                        SHAPE,
                        "Taper distance",
                        "Set the distance from a ridge or valley center line to unchanged ground on each side.")
                    .appliesWhen(SHAPE, "ridge", "valley")
                    .minimum(1)
                    .maximum(MAX_BLOCK_COUNT)),
            present(
                cornerRadii(),
                radiusFacts(
                        SHAPE,
                        "Round each corner between the first and last Landform points, in order, with an arc of this radius; use 0 for a sharp corner or leave blank to keep every corner sharp.")
                    .appliesWhen(SHAPE, "ridge", "valley")),
            present(
                optional("floor", INTEGER),
                elevation(
                        "Bowl floor",
                        "Set the lowest Y to which a bowl may cut without raising existing low spots; leave blank to rely on the depth and terrain limits.")
                    .group(SHAPE)
                    .appliesWhen(SHAPE, "bowl")));
    return dataKind("landform", declarations, List.of(new Group(SHAPE, "Shape")));
  }

  /// A basin takes its footprint from either a closed outline or a channel of fixed width.
  private static ElementKind waterBody() {
    var shape =
        in(
                WHERE,
                "Water body shape",
                "Choose whether the water fills an outline or follows a line.")
            .choice(
                "lake", "Lake or pond", "Fill the inside and edges of a closed outline with water.")
            .choice("channel", "Channel", "Fill a strip of the chosen width along a center line.");
    var declarations =
        List.of(
            present(choice("shape", "lake", "channel"), shape),
            present(
                required("points", POSITIONS),
                in(
                        WHERE,
                        "Water body points",
                        "Draw a lake outline with at least three points or a channel line with at least two. Only X and Z are used.")
                    .singular("Point")
                    .closedWhen(SHAPE, "lake")),
            present(
                required("level", INTEGER),
                blocks(
                        WATER,
                        "Water level",
                        "Set the Y coordinate of the top water block, leaving room for the bed below and air above.")
                    .coordinate(Coordinate.Y)),
            present(
                required("depth", INTEGER),
                blocks(
                        WATER,
                        "Water depth",
                        "Set the number of water blocks above the solid bed; deeper water places the bed lower.")
                    .minimum(1)),
            present(
                optional("width", INTEGER),
                blocks(
                        WHERE,
                        "Channel width",
                        "Set the full width across a channel, not the distance to one bank.")
                    .appliesWhen(SHAPE, "channel")
                    .minimum(1)),
            present(
                cornerRadii(),
                radiusFacts(
                        WHERE,
                        "Round each corner between the first and last Water body points, in order, with an arc of this radius; use 0 for a sharp corner or leave blank to keep every corner sharp.")
                    .appliesWhen(SHAPE, "channel")),
            present(
                optional("shore", RESOURCE_ID),
                in(
                    WATER,
                    "Bed and bank material",
                    "Choose a solid natural block to line the bed and existing bank faces; leave blank to use clay.")));
    return dataKind(
        "water_body", declarations, List.of(new Group(WHERE, "Where"), new Group(WATER, "Water")));
  }

  /// A replacement crest may mark a retaining face instead of grading the downhill side.
  private static ElementKind terraceEdge() {
    var declarations =
        List.of(
            present(
                required("points", POSITIONS),
                in(
                        CREST,
                        "Crest points",
                        "Draw from one terrace boundary or traced crest to another, or close the line to replace a closed crest. Only X and Z are used.")
                    .singular("Point")),
            present(
                cornerRadii(),
                radiusFacts(
                    CREST,
                    "Round each corner between the first and last Crest points, in order, with an arc of this radius; use 0 for a sharp corner or leave blank to keep every corner sharp.")),
            present(
                required("level", INTEGER),
                elevation(
                        "Crest level",
                        "Set the Y coordinate of the top solid block along the upper edge of the step.")
                    .group(CREST)),
            present(
                Member.optional(required("face", ELEMENT)),
                in(
                    CREST,
                    "Retaining face",
                    "Name a retaining element to mark a downhill face instead of a ramp; Earthworks does not build the wall.")));
    return dataKind("terrace_edge", declarations, List.of(new Group(CREST, "Crest")));
  }

  /// One radius for each corner between the first and the last point of a line. Without the member
  /// every corner is sharp.
  private static Member cornerRadii() {
    return optional("radius", INTEGERS);
  }

  /// Suggests the bounds of each radius that the Engine's walked path takes.
  private static Builder radiusFacts(Name group, String description) {
    return blocks(group, "Corner radii", description)
        .singular("Corner radius")
        .minimum(0)
        .maximum(MAX_CORNER_RADIUS);
  }

  private static ElementKind dataKind(
      String name, List<Declaration> declarations, List<Group> groups) {
    return ElementKind.dataOnly(new Name(name), members(declarations))
        .withPresentation(new MemberPresentation.Kind(declarations, groups));
  }
}
