package earthworks.authoring;

import static earthworks.authoring.CapturedWorld.GRASS_TOP;
import static earthworks.authoring.CapturedWorld.originalState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Fits formations that reach past the Areas of an earthwork.
///
/// The ground is the control plain: grass at Y 5 over dirt at Y 4 over stone, in a site of X and Z
/// 0 to 10. The Area covers X and Z 2 to 8, so its boundary columns are on 2 and 8.
final class OutsideFormationTest {
  private static final Box AREA = box(2, 2, 8, 8);
  private static final int RAISED = GRASS_TOP + 1;

  private final CapturedWorld world = new CapturedWorld();

  @BeforeEach
  void declareTheArea() {
    world.allowSlopes(1);
    world.limitAreaTo(AREA);
  }

  private static Box box(int minX, int minZ, int maxX, int maxZ) {
    return new Box(new Position(minX, 0, minZ), new Position(maxX, 12, maxZ));
  }

  private static Solution solved(Outcome outcome) {
    if (outcome instanceof Stopped stopped) {
      throw new AssertionError(stopped.summary() + " " + stopped.stops());
    }
    return assertInstanceOf(Solution.class, outcome);
  }

  private static Stop stop(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size());
    return stopped.stops().getFirst();
  }

  private static byte[] payload(Solution solution) {
    var data = solution.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return bytes;
  }

  private static Optional<StopSubject> fit(int row) {
    return Optional.of(new StopSubject(new Name("grade"), new Name("fits"), row));
  }

  private void fitRoad(Formation.Builder road) throws IOException {
    world.fitRoadOnly(road);
  }

  @Nested
  class Boundary {
    @ParameterizedTest
    @CsvSource({"2, 5", "8, 5", "5, 2", "5, 8"})
    void aRowOnEachBoundaryIsInsideOnEveryRun(int x, int z) throws Exception {
      fitRoad(Formation.builder().column(x, z, RAISED, 0));

      var first = stop(world.solve());
      var second = stop(world.solve());

      assertEquals(
          "The fitted height Y 6 would move ground at the edge of Area 1, which must stay at Y 5."
              + " See fitted surface row 1 under Landforms to fit.",
          first.reason());
      assertEquals(first, second);
    }

    @ParameterizedTest
    @CsvSource({"1, 5", "9, 5", "5, 1", "5, 9"})
    void aRowOnePastEachBoundaryIsNotCheckedAgainstTheGround(int x, int z) throws Exception {
      fitRoad(Formation.builder().column(5, 5, RAISED, 0).column(x, z, 9, 0));

      var first = solved(world.solve());
      var second = solved(world.solve());

      assertEquals(
          Map.of(new Position(5, RAISED, 5), "minecraft:grass_block"),
          onlyTops(world.apply(first), RAISED));
      assertArrayEquals(payload(first), payload(second));
      assertEquals(first.summary(), second.summary());
    }

    @Test
    void aStopNumbersItsRowAmongAllOfThem() throws Exception {
      fitRoad(Formation.builder().column(1, 5, 9, 0).column(8, 5, RAISED, 0));

      var reason = stop(world.solve()).reason();

      assertTrue(reason.endsWith(" See fitted surface row 2 under Landforms to fit."), reason);
    }

    @Test
    void aClaimOnTheBoundaryHidesTheStructureFromTheSurvey() throws Exception {
      world.captureBlock(8, 6, 5, "minecraft:stone_bricks");
      fitRoad(Formation.builder().hold(8, 5, 6, 6, originalState(Ground.AIR)));

      solved(world.solve());
    }
  }

  /// Two Areas, on X 1 to 3 and X 7 to 9, with a road over both and the gap between them.
  @Nested
  class TwoAreas {
    private static final int BED = GRASS_TOP - 3;

    /// The row at X 2 stands two blocks above the edge rows beside it, which only their faces
    /// allow. The west edge row also clears a block above itself.
    private static Formation.Builder road() {
      return Formation.builder()
          .column(1, 5, GRASS_TOP, 1)
          .face(1, 5, GRASS_TOP, Formation.Side.EAST)
          .column(2, 5, GRASS_TOP + 2, 0)
          .column(3, 5, GRASS_TOP, 0)
          .face(3, 5, GRASS_TOP, Formation.Side.WEST)
          .column(5, 5, 40, 0)
          .column(8, 5, RAISED, 0)
          .column(2, 3, GRASS_TOP, 0)
          .opening(2, 3, BED, BED + 1)
          .column(5, 3, 40, 0)
          .opening(5, 3, BED, BED + 1)
          .column(8, 3, GRASS_TOP, 0)
          .opening(8, 3, BED, BED + 1);
    }

    /// Plants stand on both edge rows of the west Area and on its edge beside them.
    @Test
    void eachAreaFitsItsRowsAndOpeningsAndAnEdgeRowKeepsWhatItAsks() throws Exception {
      world.declareAreas(List.of(box(1, 2, 3, 8), box(7, 2, 9, 8)));
      world.clearAllVegetation();
      world.captureBlock(1, RAISED, 5, "minecraft:grass");
      world.captureBlock(1, RAISED, 4, "minecraft:grass");
      world.captureBlock(3, RAISED, 5, "minecraft:grass");
      fitRoad(road());

      var solution = solved(world.solve());
      var changed = world.apply(solution);

      assertEquals("minecraft:grass_block", changed.get(new Position(2, GRASS_TOP + 2, 5)));
      assertEquals("minecraft:grass_block", changed.get(new Position(8, RAISED, 5)));
      for (int x : new int[] {2, 8}) {
        assertEquals(Ground.AIR, changed.get(new Position(x, BED, 3)));
        assertEquals(Ground.AIR, changed.get(new Position(x, BED + 1, 3)));
      }
      assertEquals(Ground.AIR, changed.get(new Position(1, RAISED, 5)), "cleared by the clearance");
      assertEquals(Ground.AIR, changed.get(new Position(1, RAISED, 4)), "no row holds it");
      assertFalse(changed.containsKey(new Position(3, RAISED, 5)), "a fitted column keeps it");
      assertTrue(
          solution
              .summary()
              .endsWith(" Fit 1, road: 2 of 8 rows are outside the Areas, from 5 40 3 to 5 40 5."),
          solution::summary);
    }

    /// The Area reaches from Y 4 to 8 in a site from Y 0 to 12, and the ground stands at Y 5.
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            10 | The slopes cannot meet here. At X 5, Z 2 the ground must be at least Y 7 but no\
             higher than Y 5 to meet Area 1.
            2  | The terrain change at Y 3 is below Area 1, which starts at Y 4.
            20 | The fitted height Y 20 is outside the site height range of Y 0 to Y 12. See fitted\
             surface row 1 under Landforms to fit.
            -3 | The fitted height Y -3 is outside the site height range of Y 0 to Y 12. See fitted\
             surface row 1 under Landforms to fit.
            """)
    void aRowInsideAtAHeightOutOfReachStillStops(int height, String reason) throws Exception {
      world.declareAreas(List.of(new Box(new Position(1, 4, 2), new Position(9, 8, 8))));
      fitRoad(Formation.builder().column(5, 5, height, 0).column(8, 5, GRASS_TOP, 0));

      assertEquals(reason, stop(world.solve()).reason());
    }

    @Test
    void aRowInsideAKeepBoxStillStops() throws Exception {
      world.keep(box(5, 5, 5, 5));
      fitRoad(Formation.builder().column(5, 5, RAISED, 0).column(8, 5, GRASS_TOP, 0));

      assertEquals(
          "The fitted height Y 6 would move ground in Keep area 1, which must stay at Y 5. See"
              + " fitted surface row 1 under Landforms to fit.",
          stop(world.solve()).reason());
    }
  }

  private static Map<Position, String> onlyTops(Map<Position, String> changed, int y) {
    return changed.entrySet().stream()
        .filter(cell -> cell.getKey().y() == y)
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  @Nested
  class OutsideRowsHaveNoEffect {
    /// Rows that no earthwork could grade: above the site, too tall a clearance and walls.
    private static Formation.Builder impossible(Formation.Builder road) {
      return road.column(9, 5, 40, 0)
          .column(9, 6, -40, 0)
          .column(10, 5, GRASS_TOP, 1000)
          .face(1, 5, 9, Formation.Side.EAST);
    }

    @Test
    void theEditsAreThoseOfTheRowsInsideAlone() throws Exception {
      fitRoad(Formation.builder().column(5, 5, RAISED, 0));
      var alone = payload(solved(world.solve()));
      fitRoad(impossible(Formation.builder().column(5, 5, RAISED, 0)));

      var withRowsOutside = payload(solved(world.solve()));

      assertArrayEquals(alone, withRowsOutside);
    }

    @Test
    void twoFormationsMayDisagreeOutsideTheAreas() throws Exception {
      var low =
          world.registerFormation(
              "low", Formation.builder().column(5, 5, RAISED, 0).column(9, 5, 7, 0));
      var high =
          world.registerFormation(
              "high", Formation.builder().column(5, 5, RAISED, 0).column(9, 5, 8, 0));
      world.fitFormations(low, high);

      solved(world.solve());
    }

    /// A tunnel along Z 5 whose bore leaves the Area after X 8, where the last two columns could
    /// not be cleared: one holds planks and one opening starts below the site.
    @Test
    void onlyTheOpeningCellsInsideTheAreasAreCleared() throws Exception {
      var tunnel = Formation.builder();
      for (int x = 7; x <= 10; x++) {
        tunnel.column(x, 5, GRASS_TOP, 0).opening(x, 5, x == 10 ? -4 : 2, 3);
      }
      var other =
          Formation.builder()
              .column(7, 6, GRASS_TOP, 0)
              .column(9, 5, GRASS_TOP, 0)
              .opening(9, 5, 1, 2);
      world.captureBlock(9, 2, 5, "minecraft:oak_planks");
      world.fitFormations(
          world.registerFormation("tunnel", tunnel), world.registerFormation("other", other));

      var changed = world.apply(solved(world.solve()));

      assertEquals(
          Map.of(
              new Position(7, 2, 5),
              Ground.AIR,
              new Position(7, 3, 5),
              Ground.AIR,
              new Position(8, 2, 5),
              Ground.AIR,
              new Position(8, 3, 5),
              Ground.AIR),
          changed);
    }

    @Test
    void aMalformedFileStillStopsWithItsBadRowOutside() throws Exception {
      var bytes = new ByteArrayOutputStream();
      Formation.builder().column(5, 5, RAISED, 0).column(9, 5, 7, 0).writeTo(bytes);
      var file = bytes.toByteArray();
      file[file.length - 1] = 16;
      world.fitFormations(world.registerFormationFile("road", file));

      var stop = stop(world.solve());

      assertEquals(
          "The saved formation for road in Landforms to fit cannot be read (formation face mask at"
              + " (9, 5) has unknown bits: 16).",
          stop.reason());
      assertEquals(fit(0), stop.subject());
    }
  }

  @Nested
  class NothingInside {
    private static final String STOP_FOR_FAR =
        "Extend Areas to take in part of the formation of far, or remove far from Landforms to"
            + " fit. All of its rows are outside the Areas (2 of 2), from 9 7 1 to 10 9 6.";
    private static final String BOTH_OUTSIDE =
        " 2 of 2 rows are outside the Areas, from 9 7 1 to 10 9 6.";

    /// Two rows and an opening, all outside the Area.
    private static Formation.Builder far() {
      return Formation.builder().column(9, 6, 9, 0).opening(9, 6, 2, 3).column(10, 1, 7, 0);
    }

    /// A claim outside the Area and one above the site take effect nowhere, and the claim of the
    /// earlier formation is not this one's.
    @Test
    void aFormationWithNothingThatTakesEffectStopsAtItsFit() throws Exception {
      var near =
          world.registerFormation(
              "near",
              Formation.builder()
                  .column(5, 5, RAISED, 0)
                  .hold(5, 5, 9, 9, originalState(Ground.AIR)));
      var far =
          world.registerFormation(
              "far",
              far()
                  .hold(9, 5, 9, 9, originalState(Ground.AIR))
                  .hold(5, 5, 40, 40, originalState(Ground.AIR)));
      world.fitFormations(near, far);

      var stop = stop(world.solve());

      assertEquals(STOP_FOR_FAR, stop.reason());
      assertEquals(new Box(new Position(9, 7, 1), new Position(10, 9, 6)), stop.box());
      assertEquals(fit(1), stop.subject());
    }

    @Test
    void aCellHeldInsideTheAreasLetsTheSolveGoOnWithEveryRowReported() throws Exception {
      fitRoad(far().hold(8, 5, 9, 9, originalState(Ground.AIR)));

      var summary = solved(world.solve()).summary();

      assertTrue(summary.endsWith(" Fit 1, road:" + BOTH_OUTSIDE), summary);
    }

    @Test
    void aCellGivenBackInsideTheAreasLetsTheSolveGoOn() throws Exception {
      fitRoad(far().giveBack(5, 5, 9, 9, originalState(Ground.AIR)));

      var summary = solved(world.solve()).summary();

      assertTrue(summary.endsWith(" Fit 1, road:" + BOTH_OUTSIDE), summary);
    }

    /// The saved ground still writes the three cells of a fill after the Area has left them, so a
    /// claim there takes effect and a claim above them does not.
    @Test
    void aClaimOnASavedCellOutsideEveryAreaLetsTheSolveGoOn() throws Exception {
      var fill = Formation.builder().column(5, 5, RAISED, 0);
      fitRoad(fill);
      var filled = solved(world.solve());
      world.apply(filled).forEach(world::captureBlock);
      world.acceptProposal(filled);
      world.limitAreaTo(box(0, 0, 3, 10));

      fitRoad(
          Formation.builder().column(5, 5, RAISED, 0).hold(5, 5, 9, 9, originalState(Ground.AIR)));
      var unwritten = stop(world.solve()).reason();
      fitRoad(
          Formation.builder()
              .column(5, 5, RAISED, 0)
              .hold(5, 5, GRASS_TOP - 1, GRASS_TOP - 1, originalState("minecraft:dirt"))
              .hold(5, 5, GRASS_TOP, GRASS_TOP, originalState("minecraft:grass_block"))
              .hold(5, 5, RAISED, RAISED, originalState(Ground.AIR)));
      var summary = solved(world.solve()).summary();

      assertTrue(unwritten.startsWith("Extend Areas to take in part"), unwritten);
      assertTrue(
          summary.endsWith(" Fit 1, road: 1 of 1 rows is outside the Areas, from 5 6 5 to 5 6 5."),
          summary);
    }

    @Test
    void theStopComesBeforeTheFaultOfALaterFit() throws Exception {
      var bytes = new ByteArrayOutputStream();
      far().writeTo(bytes);
      var damaged = bytes.toByteArray();
      damaged[0]++;
      var far = world.registerFormation("far", far());
      world.fitFormations(far, world.registerFormationFile("broken", damaged));

      var stop = stop(world.solve());

      assertEquals(STOP_FOR_FAR, stop.reason());
      assertEquals(fit(0), stop.subject());
    }

    @Test
    void aFormationOfClaimsAloneHasNoRowToBeOutside() throws Exception {
      fitRoad(Formation.builder().hold(9, 5, 6, 6, originalState(Ground.AIR)));

      solved(world.solve());
    }
  }

  @Nested
  class Report {
    /// Two columns inside the Area with no work to do, so the whole report is the count.
    private static Formation.Builder road() {
      return Formation.builder().column(5, 5, GRASS_TOP, 0).column(8, 5, GRASS_TOP, 0);
    }

    private static final String WITHOUT_OUTSIDE_ROWS =
        "Independent terrain checks passed for 49 columns; cut 0, fill 0, vegetation removed 0,"
            + " planted 0, retained trees 0.";

    private String summaryOf(Formation.Builder... roads) throws IOException {
      var names = new Name[roads.length];
      for (int i = 0; i < roads.length; i++) {
        names[i] = world.registerFormation("road" + i, roads[i]);
      }
      world.fitFormations(names);
      return solved(world.solve()).summary();
    }

    @Test
    void aFitWithEveryRowInsideAddsNothing() throws Exception {
      assertEquals(WITHOUT_OUTSIDE_ROWS, summaryOf(road()));
    }

    @Test
    void aFitWithRowsOutsideIsNamedWithTheirCountAndBox() throws Exception {
      var summary =
          summaryOf(
              road(),
              road().column(9, 7, 4, 0).column(10, 1, 8, 0).column(1, 9, 6, 0),
              road(),
              road().column(9, 5, 7, 0));

      assertEquals(
          WITHOUT_OUTSIDE_ROWS
              + " Fit 2, road1: 3 of 5 rows are outside the Areas, from 1 4 1 to 10 8 9."
              + " Fit 4, road3: 1 of 3 rows is outside the Areas, from 9 7 5 to 9 7 5.",
          summary);
    }

    @Test
    void theReportStaysOnceTheEarthworkHasAnAcceptedSolution() throws Exception {
      fitRoad(road().column(9, 5, 7, 0));
      var accepted = solved(world.solve());
      world.acceptProposal(accepted);

      assertEquals(accepted.summary(), solved(world.solve()).summary());
      assertTrue(accepted.summary().contains("1 of 3 rows is outside"), accepted::summary);
    }

    @Test
    void everyFitWithRowsOutsideIsNamedHoweverManyThereAre() throws Exception {
      var roads = new Formation.Builder[200];
      for (int i = 0; i < roads.length; i++) {
        roads[i] = road().column(9, 5, 7, 0);
      }

      var summary = summaryOf(roads);

      var expected = new StringBuilder(WITHOUT_OUTSIDE_ROWS);
      for (int i = 0; i < roads.length; i++) {
        expected.append(
            " Fit "
                + (i + 1)
                + ", road"
                + i
                + ": 1 of 3 rows is outside the Areas, from 9 7 5 to"
                + " 9 7 5.");
      }
      assertEquals(expected.toString(), summary);
    }
  }

  /// A deck along X 1 to 37 at Z 4 to 6, raised a block at each end and high over the middle, with
  /// a pier there that both earthworks would refuse.
  @Nested
  class TwoEnds {
    private static final Box WEST = box(0, 2, 8, 8);
    private static final Box EAST = box(30, 2, 38, 8);

    @BeforeEach
    void stretchTheSite() {
      world.setSiteBounds(box(0, 0, 40, 10));
      world.captureBlock(19, 6, 5, "minecraft:chest");
    }

    private static Formation.Builder bridge(int deck) {
      var bridge = Formation.builder().hold(19, 5, 6, 8, originalState(Ground.AIR));
      for (int x = 1; x <= 37; x++) {
        for (int z = 4; z <= 6; z++) {
          boolean isAbutment = x >= 3 && x <= 4 || x >= 34 && x <= 35;
          boolean isSpan = x > 8 && x < 30;
          bridge.column(x, z, isSpan ? deck : isAbutment ? RAISED : GRASS_TOP, 1);
        }
      }
      return bridge;
    }

    private Map<Position, String> solveEnd(Box area) throws Exception {
      world.limitAreaTo(area);
      return world.apply(solved(world.solve()));
    }

    @Test
    void theEarthworkAtEachEndShapesItsOwnGroundAlone() throws Exception {
      fitRoad(bridge(11));

      world.limitAreaTo(WEST);
      var westSolution = solved(world.solve());
      var west = world.apply(westSolution);
      var east = solveEnd(EAST);

      assertEquals(abutmentColumns(3), columns(west));
      assertEquals(abutmentColumns(34), columns(east));
      assertTrue(
          westSolution
              .summary()
              .endsWith(
                  " Fit 1, road: 87 of 111 rows are outside the Areas, from 9 5 4 to 37 11 6."),
          westSolution::summary);
    }

    private static Set<String> abutmentColumns(int x) {
      return Set.of(x + " 4", x + " 5", x + " 6", (x + 1) + " 4", (x + 1) + " 5", (x + 1) + " 6");
    }

    private static Set<String> columns(Map<Position, String> changed) {
      return changed.keySet().stream()
          .map(cell -> cell.x() + " " + cell.z())
          .collect(Collectors.toSet());
    }

    @Test
    void aChangeToTheSpanLeavesTheTerrainEditsAsTheyWere() throws Exception {
      world.limitAreaTo(WEST);
      fitRoad(bridge(11));
      var accepted = solved(world.solve());
      world.acceptProposal(accepted);
      fitRoad(bridge(12).column(39, 9, 7, 0));

      var again = solved(world.solve());

      assertArrayEquals(payload(accepted), payload(again));
    }
  }
}
