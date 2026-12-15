package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolGesture;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;

/// Collects terrain geometry in world cells; sections produce only a guide.
enum TerrainGesture implements Tool {
  GRADE("grade_area", "earthwork", "areas", new BoxGesture()),
  TERRACE("terrace", "earthwork", "terraces", new BoxGesture()),
  LANDFORM("landform", "landform", "points", new SequenceGesture(3, 4096, true)),
  RIDGE("landform_line", "landform", "points", new SequenceGesture(2, 4096, false)),
  WATER("water", "water_body", "points", new SequenceGesture(3, 4096, true)),
  CANAL("water_line", "water_body", "points", new SequenceGesture(2, 4096, false)),
  SMOOTH("smooth", "earthwork", "smooth", new BoxGesture()),
  KEEP("keep", "earthwork", "keep", new BoxGesture()),
  SECTION("section", "earthwork", "", new SequenceGesture(2, 2, false));

  private static final Name SHAPE = new Name("shape");

  /// Only scratch creates a shape and profile. A redraw keeps both from the bound element.
  private enum Mode {
    SCRATCH,
    REDRAW,
    INCOMPATIBLE
  }

  private final Name name;
  private final Name kind;
  private final String member;
  private final ToolGesture gesture;

  TerrainGesture(String name, String kind, String member, ToolGesture gesture) {
    this.name = new Name(name);
    this.kind = new Name(kind);
    this.member = member;
    this.gesture = gesture;
  }

  /// Declares both outlines and open paths since their point-count and closure rules differ.
  static void register(AuthoringRegistry registry) {
    for (var tool : values()) {
      registry.tool(
          new ToolDeclaration(
              tool.name,
              List.of(tool.kind),
              List.of(),
              tool,
              List.of(),
              List.of(),
              Optional.of(tool.gesture)));
    }
  }

  @Override
  public Session scratch(Name kind, Name element) {
    return new Drawing(this, List.of(), Mode.SCRATCH, OptionalInt.empty());
  }

  @Override
  public Session begin(Element element) {
    var existing = new ArrayList<String>();
    if (gesture instanceof BoxGesture) {
      var key = new Name(member);
      if (this == GRADE || element.has(key)) {
        for (int i = 0; i < element.count(key); i++) {
          existing.add(row(element.record(key, i)));
        }
      }
    }
    var mode = matchesBoundShape(element) ? Mode.REDRAW : Mode.INCOMPATIBLE;
    var writtenRadiusCount =
        mode == Mode.REDRAW && drawsFittedLine() && element.has(CornerRadii.MEMBER)
            ? OptionalInt.of(element.integers(CornerRadii.MEMBER).size())
            : OptionalInt.empty();
    return new Drawing(this, existing, mode, writtenRadiusCount);
  }

  /// The two fitted line tools use a walked path. Sections only draw a guide.
  private boolean drawsFittedLine() {
    return this == RIDGE || this == CANAL;
  }

  /// A fitted redraw preserves the shape. Match its closure using the kind's choice order.
  private boolean matchesBoundShape(Element element) {
    if (!(gesture instanceof SequenceGesture sequence) || this == SECTION) return true;

    int shape = element.choice(SHAPE);
    return switch (this) {
      case LANDFORM, RIDGE ->
          switch (shape) {
            case 0, 2 -> sequence.closed(); // Hill and bowl.
            case 1, 3 -> !sequence.closed(); // Ridge and valley.
            default -> false;
          };
      case WATER, CANAL ->
          switch (shape) {
            case 0 -> sequence.closed(); // Lake.
            case 1 -> !sequence.closed(); // Channel.
            default -> false;
          };
      default -> throw new IllegalStateException("expected a fitted shape");
    };
  }

  /// Preserves existing box settings when the drawn box is appended.
  private String row(RecordValue record) {
    var box = record.box(new Name("box"));
    var text = new StringBuilder("{ box = ").append(box(box.min(), box.max()));
    if (this == TERRACE) {
      for (String field : List.of("step", "min_width", "edge_smooth", "edge_slope")) {
        var key = new Name(field);
        if (field.startsWith("edge_") && !record.has(key)) continue;
        Rational value = record.number(key);
        text.append(' ').append(field).append(" = ").append(value.numerator());
        if (value.denominator() != 1) text.append('/').append(value.denominator());
      }
      for (String field : List.of("shape", "axis")) {
        var key = new Name(field);
        if (!record.has(key)) continue;
        var words = field.equals("shape") ? List.of("contour", "axis") : List.of("x", "z");
        text.append(' ').append(field).append(" = ").append(words.get(record.choice(key)));
      }
    } else if (this == SMOOTH) {
      text.append(" radius = ").append(record.integer(new Name("radius")));
    }
    return text.append(" }").toString();
  }

  private static String position(Position point) {
    return "[" + point.x() + "," + point.y() + "," + point.z() + "]";
  }

  /// Normalizes opposite picked corners on every axis, not by lexicographic position.
  private static String box(Position a, Position b) {
    var low = new Position(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z()));
    var high = new Position(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z()));
    return "{ min = " + position(low) + " max = " + position(high) + " }";
  }

  /// Captured geometry and the proposal being previewed belong to this session alone.
  private static final class Drawing implements Session {
    private final TerrainGesture tool;
    private final List<String> rows;
    private final Mode mode;
    private final OptionalInt writtenRadiusCount;
    private State preview = empty();

    Drawing(TerrainGesture tool, List<String> rows, Mode mode, OptionalInt writtenRadiusCount) {
      this.tool = tool;
      this.rows = rows;
      this.mode = mode;
      this.writtenRadiusCount = writtenRadiusCount;
    }

    private static State empty() {
      return new State(List.of(), new Proposal(List.of()));
    }

    @Override
    public State gesture(GestureInput input) {
      var edits = new ArrayList<Edit>();
      List<OverlayMark> overlay;
      if (tool.gesture instanceof BoxGesture && input instanceof BoxInput(var a, var b)) {
        String bounds = box(a, b);
        String area = "{ box = " + bounds + " }";
        var items = new ArrayList<>(rows);
        items.add(
            switch (tool) {
              case TERRACE -> "{ box = " + bounds + " step = 4 min_width = 16 }";
              case SMOOTH -> "{ box = " + bounds + " radius = 3 }";
              case GRADE, KEEP -> area;
              default -> throw new IllegalStateException("expected a box tool");
            });
        if (mode == Mode.SCRATCH && tool != GRADE) {
          edits.add(new Edit(new Name("areas"), "[" + area + "]"));
        }
        edits.add(new Edit(new Name(tool.member), "[" + String.join(", ", items) + "]"));
        overlay = List.of();
      } else if (tool.gesture instanceof SequenceGesture geometry
          && input instanceof SequenceInput(var points)) {
        validateSequence(geometry, points);
        overlay =
            geometry.closed()
                ? List.of(new OverlayOutline(points, true, OverlayStyle.PROPOSED))
                : List.of(
                    new OverlayLine(
                        points, tool == SECTION ? OverlayStyle.GUIDE : OverlayStyle.PROPOSED));
        if (tool != SECTION) {
          String positions =
              points.stream()
                  .map(TerrainGesture::position)
                  .collect(Collectors.joining(",", "[", "]"));
          edits.add(new Edit(new Name(tool.member), positions));
          if (mode == Mode.SCRATCH) setDimensions(edits, points.getFirst().y());
        }
      } else throw new ToolInputRefused();
      preview = new State(List.of(), new Proposal(edits), overlay);
      return preview;
    }

    /// Validates before publishing either the overlay or the point edit.
    private void validateSequence(SequenceGesture geometry, List<Position> points) {
      if (mode == Mode.INCOMPATIBLE) throw new ToolInputRefused();
      if (points.size() < geometry.min() || points.size() > geometry.max())
        throw new ToolInputRefused();

      if (tool.drawsFittedLine()) {
        if (Line.firstRepeatedColumn(points).isPresent()) throw new ToolInputRefused();
        // Redraw only replaces points, so the existing radius list must fit the new line.
        if (writtenRadiusCount.isPresent()
            && !CornerRadii.hasOnePerInnerCorner(points.size(), writtenRadiusCount.getAsInt())) {
          throw new ToolInputRefused();
        }
        return;
      }

      long unique = points.stream().map(p -> List.of(p.x(), p.z())).distinct().count();
      if (unique < geometry.min()) throw new ToolInputRefused();
    }

    /// Scratch shapes need a valid initial profile. Redrawing an existing shape leaves its profile
    /// alone.
    private void setDimensions(List<Edit> edits, long y) {
      boolean water = tool == WATER || tool == CANAL;
      String shape =
          switch (tool) {
            case WATER -> "lake";
            case CANAL -> "channel";
            case LANDFORM -> "hill";
            case RIDGE -> "ridge";
            default -> throw new IllegalStateException("expected a fitted shape");
          };
      edits.add(Edit.word(SHAPE, new Name(shape)));
      edits.add(new Edit(new Name(water ? "depth" : "height"), "1"));
      if (water) edits.add(new Edit(new Name("level"), Long.toString(y)));
      if (tool.drawsFittedLine()) edits.add(new Edit(new Name("width"), "3"));
    }

    @Override
    public State state() {
      return preview;
    }

    @Override
    public Proposal commit() {
      return preview.proposal();
    }

    @Override
    public void cancel() {
      preview = empty();
    }

    @Override
    public State move(Name handle, int index, Point to) {
      throw new ToolInputRefused();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      throw new ToolInputRefused();
    }

    @Override
    public State remove(Name handle, int index) {
      throw new ToolInputRefused();
    }
  }
}
