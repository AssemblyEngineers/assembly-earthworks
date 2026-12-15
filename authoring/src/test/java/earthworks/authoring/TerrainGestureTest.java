package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/// Worker gestures persist drawn geometry without replacing settings the builder already chose.
class TerrainGestureTest {
  private static final BoxInput DRAWN =
      new BoxInput(new Position(3, -10, 5), new Position(-2, 12, 1));
  private static final String DRAWN_BOX = "{ min = [-2,-10,1] max = [3,12,5] }";
  private static final String EXISTING_BOX = "{ min = [-5,0,-7] max = [-4,1,-6] }";
  private static final SequenceInput SHAPE =
      new SequenceInput(
          List.of(new Position(0, -12, 0), new Position(5, 3, 0), new Position(5, 8, 7)));
  private static final String POINTS = "[[0,-12,0],[5,3,0],[5,8,7]]";
  private static final SequenceInput LINE = new SequenceInput(SHAPE.points().subList(0, 2));
  private static final String LINE_POINTS = "[[0,-12,0],[5,3,0]]";

  @Test
  void smoothAppendsTheNewBoxWithTheDefaultRadiusAndPreservesTheOldRadius() {
    var session = TerrainGesture.SMOOTH.begin(withRecords("smooth", List.of(existingBox(7))));

    session.gesture(DRAWN);

    String expected =
        "[{ box = " + EXISTING_BOX + " radius = 7 }, { box = " + DRAWN_BOX + " radius = 3 }]";
    assertEquals(List.of(edit("smooth", expected)), session.commit().edits());
  }

  @Test
  void keepAppendsABoxWithoutChangingExistingLimits() {
    var session = TerrainGesture.KEEP.begin(withRecords("keep", List.of(existingBox(0))));

    session.gesture(DRAWN);

    assertEquals(
        List.of(edit("keep", "[{ box = " + EXISTING_BOX + " }, { box = " + DRAWN_BOX + " }]")),
        session.commit().edits());
  }

  @Test
  void aTerraceStartsWithFourBlockStepsAndSixteenBlockMinimumWidth() {
    var session = TerrainGesture.TERRACE.begin(withRecords("terraces", List.of()));

    session.gesture(DRAWN);

    assertEquals(
        List.of(edit("terraces", "[{ box = " + DRAWN_BOX + " step = 4 min_width = 16 }]")),
        session.commit().edits());
  }

  @Test
  void redrawingOverATerraceKeepsItsShapeAndAxisAsBareWords() {
    var session = TerrainGesture.TERRACE.begin(withRecords("terraces", List.of(existingTerrace())));

    session.gesture(DRAWN);

    String expected =
        "[{ box = "
            + EXISTING_BOX
            + " step = 2 min_width = 8 shape = axis axis = z },"
            + " { box = "
            + DRAWN_BOX
            + " step = 4 min_width = 16 }]";
    assertEquals(List.of(edit("terraces", expected)), session.commit().edits());
  }

  @Test
  void gradeSuppliesTheNewEarthworksRequiredAreasMember() {
    var session = TerrainGesture.GRADE.scratch(new Name("earthwork"), new Name("earthwork_2"));

    session.gesture(DRAWN);

    assertEquals(List.of(edit("areas", "[{ box = " + DRAWN_BOX + " }]")), session.commit().edits());
  }

  @ParameterizedTest
  @CsvSource({
    "LANDFORM, landform, landform_2, hill",
    "RIDGE, landform, landform_3, ridge",
    "WATER, water_body, water_2, lake",
    "CANAL, water_body, water_3, channel"
  })
  void newFittedElementsHaveTheDefaultsForTheirGesture(
      TerrainGesture tool, String kind, String name, String shape) {
    var session = tool.scratch(new Name(kind), new Name(name));
    boolean closed = tool == TerrainGesture.LANDFORM || tool == TerrainGesture.WATER;

    session.gesture(closed ? SHAPE : LINE);

    var points = edit("points", closed ? POINTS : LINE_POINTS);
    var shapeEdit = edit("shape", shape);
    var height = edit("height", "1");
    var depth = edit("depth", "1");
    var level = edit("level", "-12");
    var width = edit("width", "3");
    var expected =
        switch (tool) {
          case LANDFORM -> List.of(points, shapeEdit, height);
          case RIDGE -> List.of(points, shapeEdit, height, width);
          case WATER -> List.of(points, shapeEdit, depth, level);
          case CANAL -> List.of(points, shapeEdit, depth, level, width);
          default -> throw new AssertionError(tool);
        };
    assertEquals(expected, session.commit().edits());
  }

  @ParameterizedTest
  @CsvSource({
    "hill, 0, LANDFORM, RIDGE, true",
    "ridge, 1, RIDGE, LANDFORM, false",
    "bowl, 2, LANDFORM, RIDGE, true",
    "valley, 3, RIDGE, LANDFORM, false",
    "lake, 0, WATER, CANAL, true",
    "channel, 1, CANAL, WATER, false"
  })
  void redrawingRequiresTheBoundShapeToMatchTheTool(
      String shape,
      int choice,
      TerrainGesture matching,
      TerrainGesture mismatched,
      boolean closed) {
    var element = withShape(choice);
    var wrong = mismatched.begin(element);

    assertThrows(ToolInputRefused.class, () -> wrong.gesture(closed ? LINE : SHAPE), shape);
    assertTrue(wrong.state().overlay().isEmpty());
    assertTrue(wrong.commit().edits().isEmpty());

    var right = matching.begin(element);
    if (closed) assertThrows(ToolInputRefused.class, () -> right.gesture(LINE), shape);
    var preview = right.gesture(closed ? SHAPE : LINE);

    if (closed) {
      assertTrue(assertInstanceOf(OverlayOutline.class, preview.overlay().getFirst()).closed());
    } else {
      assertInstanceOf(OverlayLine.class, preview.overlay().getFirst());
    }
    assertEquals(List.of(edit("points", closed ? POINTS : LINE_POINTS)), right.commit().edits());
  }

  @Test
  void aSectionNeedsTwoHorizontalPositionsAndCommitsNoEdit() {
    var session = TerrainGesture.SECTION.begin(withRecords("", List.of()));
    var sameColumn = List.of(new Position(5, 0, 1), new Position(5, 3, 1));
    var crossedColumns = List.of(new Position(5, 0, 1), new Position(4, 3, 1));

    assertThrows(ToolInputRefused.class, () -> session.gesture(new SequenceInput(sameColumn)));
    var preview = session.gesture(new SequenceInput(crossedColumns));

    assertEquals(1, preview.overlay().size());
    assertTrue(session.commit().edits().isEmpty());
  }

  @ParameterizedTest
  @EnumSource(
      value = TerrainGesture.class,
      names = {"RIDGE", "CANAL"})
  void anOpenDrawingRefusesAdjacentPointsInTheSameColumn(TerrainGesture tool) {
    var repeated = List.of(new Position(4, 5, 4), new Position(4, 9, 4), new Position(4, 5, 7));
    var kind = new Name(tool == TerrainGesture.RIDGE ? "landform" : "water_body");
    var session = tool.scratch(kind, new Name("drawn"));

    assertThrows(IllegalArgumentException.class, () -> Line.sharp(repeated));
    assertThrows(ToolInputRefused.class, () -> session.gesture(new SequenceInput(repeated)));
    assertThrows(
        ToolInputRefused.class, () -> session.gesture(new SequenceInput(repeated.reversed())));

    assertTrue(session.state().overlay().isEmpty());
    assertTrue(session.commit().edits().isEmpty());
  }

  @Test
  void aChannelRefusesTheSameFirstRepeatedColumnAsSolve() {
    var world = new CapturedWorld();
    var points =
        List.of(
            new Position(2, 8, 3),
            new Position(4, 9, 4),
            new Position(4, 5, 4),
            new Position(7, 5, 4),
            new Position(7, 9, 4));
    var session = TerrainGesture.CANAL.begin(world.fitChannel(points, 1, null));

    var stopped = assertInstanceOf(Stopped.class, world.solve());
    var stop = stopped.stops().getFirst();

    assertEquals(
        Optional.of(new StopSubject(new Name("canal"), new Name("points"))), stop.subject());
    assertEquals(
        "In Water body points for canal, Point 2 and Point 3 share the channel position (4, 4).",
        stop.reason());
    assertThrows(ToolInputRefused.class, () -> session.gesture(new SequenceInput(points)));
    assertTrue(session.state().overlay().isEmpty());
    assertTrue(session.commit().edits().isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"RIDGE, 1", "RIDGE, 3", "CANAL, 1"})
  void anOpenRedrawCanReturnToAColumnWithoutCollapsingALeg(TerrainGesture tool, int shape) {
    var points =
        List.of(
            new Position(4, 5, 4),
            new Position(7, 9, 4),
            new Position(7, 3, 7),
            new Position(4, 6, 7),
            new Position(4, -2, 4),
            new Position(1, 8, 4));
    var session = tool.begin(withShape(shape));

    var preview = session.gesture(new SequenceInput(points));
    var repeated = new SequenceInput(List.of(points.getFirst(), points.get(4), points.getLast()));
    assertThrows(ToolInputRefused.class, () -> session.gesture(repeated));

    assertEquals(
        points, assertInstanceOf(OverlayLine.class, preview.overlay().getFirst()).points());
    assertEquals(preview, session.state());
    assertEquals(
        List.of(edit("points", "[[4,5,4],[7,9,4],[7,3,7],[4,6,7],[4,-2,4],[1,8,4]]")),
        session.commit().edits());
    assertFalse(Line.sharp(points).cells(1).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"LANDFORM, 0", "LANDFORM, 2", "WATER, 0"})
  void redrawingAPolygonKeepsAnExplicitClosingPoint(TerrainGesture tool, int shape) {
    var points =
        List.of(
            SHAPE.points().get(0),
            SHAPE.points().get(1),
            SHAPE.points().get(2),
            new Position(0, 41, 0));
    var session = tool.begin(withShape(shape));

    var preview = session.gesture(new SequenceInput(points));

    var outline = assertInstanceOf(OverlayOutline.class, preview.overlay().getFirst());
    assertTrue(outline.closed());
    assertEquals(points, outline.points());
    assertEquals(
        List.of(edit("points", "[[0,-12,0],[5,3,0],[5,8,7],[0,41,0]]")), session.commit().edits());
  }

  @Test
  void aCorrectedRidgeKeepsWrittenElevationsAndSolvesTheSameInPlan() {
    var world = new CapturedWorld();
    world.allowSlopes(1);
    var first = List.of(new Position(4, 5, 4), new Position(4, 9, 5), new Position(4, 5, 7));
    var revised = List.of(new Position(4, -12, 4), new Position(4, 0, 5), new Position(4, 21, 7));
    var ridge = CapturedWorld.ridge(first, 1, 2);
    var session = TerrainGesture.RIDGE.begin(ridge);

    var firstPreview = session.gesture(new SequenceInput(first));
    var revisedPreview = session.gesture(new SequenceInput(revised));
    var ground = world.survey();
    var firstSurface = ground.intactTopY.clone();
    var revisedSurface = ground.intactTopY.clone();
    Surface.landform(ground, ridge, 0, firstSurface, world.grading(ground));
    Surface.landform(
        ground, CapturedWorld.ridge(revised, 1, 2), 0, revisedSurface, world.grading(ground));

    assertEquals(
        List.of(edit("points", "[[4,5,4],[4,9,5],[4,5,7]]")), firstPreview.proposal().edits());
    var expected = List.of(edit("points", "[[4,-12,4],[4,0,5],[4,21,7]]"));
    assertEquals(expected, revisedPreview.proposal().edits());
    assertEquals(expected, session.commit().edits());
    assertEquals(CapturedWorld.GRASS_TOP + 1, firstSurface[ground.at(4, 5)]);
    assertArrayEquals(firstSurface, revisedSurface);
  }

  @Test
  void redrawingAChannelWithTwoRadiiRefusesAOneCornerLine() {
    var world = new CapturedWorld();
    world.allowSlopes(3);
    var solver = new EarthworkSolver((_, _, _) -> WaterBodies.Climate.STABLE);
    var corners =
        List.of(
            new Position(2, 5, 2),
            new Position(8, 9, 2),
            new Position(8, 5, 8),
            new Position(2, 7, 8));
    var radii = List.of(3L, 1L);
    var channel = world.fitChannel(corners, 3, radii);
    var session = TerrainGesture.CANAL.begin(channel);
    var shorter = new SequenceInput(corners.subList(0, 3));

    assertInstanceOf(Solution.class, world.solve(solver));
    world.fitChannel(shorter.points(), 3, radii);
    var stopped = assertInstanceOf(Stopped.class, world.solve(solver));
    var stop = stopped.stops().getFirst();
    assertEquals(
        Optional.of(new StopSubject(new Name("canal"), new Name("radius"))), stop.subject());
    assertTrue(stop.reason().contains("2 entries, but its 3 Water body points have 1 corner"));

    assertThrows(ToolInputRefused.class, () -> session.gesture(shorter));
    assertTrue(session.state().overlay().isEmpty());
    assertTrue(session.state().proposal().edits().isEmpty());

    var corrected = List.of(corners.get(0), corners.get(1), corners.get(2), new Position(3, 7, 8));
    var preview = session.gesture(new SequenceInput(corrected));
    world.fitChannel(corrected, 3, radii);

    var expected = List.of(edit("points", "[[2,5,2],[8,9,2],[8,5,8],[3,7,8]]"));
    assertEquals(expected, preview.proposal().edits());
    assertEquals(expected, session.commit().edits());
    assertEquals(radii, channel.integers(new Name("radius")));
    assertInstanceOf(Solution.class, world.solve(solver));
  }

  @Test
  void anExplicitEmptyRadiusListOnlyFitsALineWithoutInnerCorners() {
    var valley = CapturedWorld.lineLandform(CapturedWorld.VALLEY, LINE.points(), List.of(), 1, 2);
    var session = TerrainGesture.RIDGE.begin(valley);

    assertThrows(ToolInputRefused.class, () -> session.gesture(SHAPE));
    var preview = session.gesture(LINE);

    assertEquals(List.of(edit("points", LINE_POINTS)), preview.proposal().edits());
    assertEquals(preview.proposal(), session.commit());
  }

  private static Edit edit(String member, String text) {
    return new Edit(new Name(member), text);
  }

  /// Exposes the bound choice and an unset radius list.
  private static Element withShape(int choice) {
    return proxy(
        Element.class,
        (_, method, args) -> {
          return switch (method.getName()) {
            case "choice" -> {
              assertEquals(new Name("shape"), args[0]);
              yield choice;
            }
            case "has" -> {
              assertEquals(new Name("radius"), args[0]);
              yield false;
            }
            default -> throw new AssertionError(method);
          };
        });
  }

  /// Exposes just the declared row list, so drawing cannot read any unrelated member.
  private static Element withRecords(String member, List<RecordValue> rows) {
    return proxy(
        Element.class,
        (_, method, args) -> {
          assertTrue(!member.isEmpty(), method.getName());
          assertEquals(new Name(member), args[0]);
          return switch (method.getName()) {
            case "has" -> !rows.isEmpty();
            case "count" -> rows.size();
            case "record" -> rows.get((int) args[1]);
            default -> throw new AssertionError(method);
          };
        });
  }

  private static RecordValue existingBox(long radius) {
    var box = new Box(new Position(-5, 0, -7), new Position(-4, 1, -6));
    return proxy(
        RecordValue.class,
        (_, method, args) -> {
          return switch (method.getName()) {
            case "box" -> {
              assertEquals(new Name("box"), args[0]);
              yield box;
            }
            case "integer" -> {
              assertEquals(new Name("radius"), args[0]);
              yield radius;
            }
            default -> throw new AssertionError(method);
          };
        });
  }

  /// A terrace that already chose the axis shape along z, with no edge settings.
  private static RecordValue existingTerrace() {
    var box = new Box(new Position(-5, 0, -7), new Position(-4, 1, -6));
    return proxy(
        RecordValue.class,
        (_, method, args) -> {
          return switch (method.getName()) {
            case "box" -> box;
            case "has" -> args[0].equals(new Name("shape")) || args[0].equals(new Name("axis"));
            case "number" -> new Rational(args[0].equals(new Name("step")) ? 2 : 8, 1);
            case "choice" -> 1;
            default -> throw new AssertionError(method);
          };
        });
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }
}
