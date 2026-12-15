package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.studio.FrozenSurface.Column;
import earthworks.studio.SurveyBox.Cell;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Checks rendered heights and labels against independently specified saved file and box geometry.
class SurfaceReviewTest {
  @Test
  void handSpecifiedFixtureHasOneCutAndOneFillWithoutCountingVegetation() throws Exception {
    byte[] file = Files.readAllBytes(Path.of("fixture/data/solved/grade.solved"));
    var surface = FrozenSurface.read(file);
    var overlay =
        EarthworkOverlay.displacement(surface, EarthworkOverlay.Terrain.CURRENT)
            .orElseThrow()
            .primitives();

    assertEquals(1, surface.fill());
    assertEquals(1, surface.cut());
    assertEquals(2, overlay.size());
    var fill = assertInstanceOf(Viewport.ShadedColumn.class, overlay.getFirst());
    assertEquals("earth-fill", fill.colorToken());
    assertEquals(-60, fill.minimum().y());
    assertEquals(-59, fill.maximum().y());
    var cut = assertInstanceOf(Viewport.ShadedColumn.class, overlay.getLast());
    assertEquals("earth-cut", cut.colorToken());
    assertEquals(-61, cut.minimum().y());
    assertEquals(-60, cut.maximum().y());
  }

  @ParameterizedTest
  @ValueSource(ints = {2, 3})
  void layeredSolutionsMeasureDisplacementNotMaterialRunsOrVegetation(int version)
      throws Exception {
    byte[] file = LayeredFixture.solution(version);

    var surface = FrozenSurface.read(file);

    assertEquals(3, surface.fill());
    assertEquals(0, surface.cut());
    assertEquals(List.of(new Column(5, 5, -61, -58)), surface.columns());
  }

  @Test
  void versionFourReadsBothColumnLayoutsAndKeepsTheOpeningOutOfFill() throws IOException {
    var surface = FrozenSurface.read(LayeredFixture.opened());
    var solid =
        FrozenSurface.read(
            LayeredFixture.solution(3, new Column(5, 5, -61, -56), new Column(6, 5, -58, -60)));

    assertEquals(-56, surface.columns().getFirst().target());
    assertEquals(
        Optional.of(new FrozenSurface.Band(-59, -57)), surface.columns().getFirst().opening());
    assertEquals(new Column(6, 5, -58, -60), surface.columns().getLast());
    assertEquals(3, surface.fill());
    assertEquals(2, surface.cut());
    assertEquals(2, FrozenSurface.cellsMoved(surface, solid));
    assertEquals(0, FrozenSurface.cellsMoved(solid, surface));
  }

  @ParameterizedTest
  @CsvSource({"-1,-59,-58", "2,-59,-58", "1,-58,-59", "1,-59,-59", "1,-59,-56"})
  void versionFourRefusesInvalidOpeningCountsAndBands(int count, int from, int to)
      throws IOException {
    byte[] file = LayeredFixture.opened(count, from, to);

    var failure = assertThrows(IOException.class, () -> FrozenSurface.read(file));

    assertTrue(failure.getMessage().contains("opening"));
  }

  @ParameterizedTest
  @EnumSource(EarthworkOverlay.Terrain.class)
  void versionFourShadesOnEitherSideOfTheOpeningInEveryPreview(EarthworkOverlay.Terrain terrain)
      throws IOException {
    var surface = FrozenSurface.read(LayeredFixture.opened());

    var prisms = EarthworkOverlay.displacement(surface, terrain).orElseThrow().primitives();

    assertEquals(3, prisms.size());
    assertPrism(prisms.get(0), 5, -60, -59, terrain.fill);
    assertPrism(prisms.get(1), 5, -57, -55, terrain.fill);
    assertPrism(prisms.get(2), 6, -59, -57, terrain.cut);
  }

  private static void assertPrism(
      Viewport.Primitive primitive, int x, int from, int to, String token) {
    var prism = assertInstanceOf(Viewport.ShadedColumn.class, primitive);
    assertEquals(new Workspace.Point(x, from, 5), prism.minimum());
    assertEquals(new Workspace.Point(x + 1, to, 6), prism.maximum());
    assertEquals(token, prism.colorToken());
  }

  @Test
  void restorationsCarryNoVolumeAndAreValidatedBeforeShading() throws Exception {
    var restored = FrozenSurface.read(LayeredFixture.restored(1, 3, 7, -59, 0, 1));
    assertEquals(3, restored.fill());
    assertEquals(0, restored.cut());
    assertEquals(
        Optional.of(new FrozenSurface.Band(-59, -57)), restored.columns().getFirst().opening());

    assertThrows(
        IOException.class, () -> FrozenSurface.read(LayeredFixture.restored(1, 3, 7, -59, 0)));
    assertThrows(
        IOException.class, () -> FrozenSurface.read(LayeredFixture.restored(1, 3, 7, -59, 2, 0)));
    assertThrows(
        IOException.class,
        () -> FrozenSurface.read(LayeredFixture.restored(2, 3, 7, -59, 0, 1, 3, 7, -59, 1, 0)));
  }

  @ParameterizedTest
  @ValueSource(ints = {6, 7})
  void sourceGuardRefinesAnExistingCutWithoutChangingItsVolume(int version) throws Exception {
    var guarded = FrozenSurface.read(LayeredFixture.guarded(version, 1, 5, 5, -60, 1));

    assertEquals(2, guarded.cut());
    assertEquals(0, guarded.fill());
    assertEquals(List.of(new Column(5, 5, -59, -61)), guarded.columns());
    assertEquals(0, guarded.exact().restored().size());
    assertThrows(
        IOException.class,
        () -> FrozenSurface.read(LayeredFixture.guarded(version, 1, 5, 5, -60, 2)));
  }

  @Test
  void damagedChecksumRefusesAllShading() throws Exception {
    byte[] file = Files.readAllBytes(Path.of("fixture/data/solved/grade.solved"));
    file[file.length - 1] ^= 1;

    assertThrows(IOException.class, () -> FrozenSurface.read(file));
  }

  @Test
  void independentlyFramedRepeatedColumnsAreRefusedBeforeDrawing() throws Exception {
    var column = new Column(4, 5, 1, 3);
    var repeated = LayeredFixture.solution(2, column, column);
    var reversed = LayeredFixture.solution(2, column, new Column(4, -5, 1, 3));
    assertThrows(IOException.class, () -> FrozenSurface.read(repeated));
    assertThrows(IOException.class, () -> FrozenSurface.read(reversed));
    assertThrows(IOException.class, () -> FrozenSurface.read(Arrays.copyOf(repeated, 12)));
  }

  @Test
  void equalVolumesDistinguishDisjointExtentsAndOppositeChangesAtOnePosition() throws Exception {
    var before =
        FrozenSurface.read(
            LayeredFixture.solution(
                2,
                new Column(-5, 8, 0, 1),
                new Column(0, -3, 0, 3),
                new Column(0, 2, 4, 2),
                new Column(1, 0, 0, 1)));
    var after =
        FrozenSurface.read(
            LayeredFixture.solution(
                2,
                new Column(-4, 0, 2, 0),
                new Column(0, -3, 1, 4),
                new Column(0, 2, 2, 3),
                new Column(2, 0, 0, 1)));

    assertEquals(before.cut(), after.cut());
    assertEquals(before.fill(), after.fill());
    assertEquals(5, FrozenSurface.cellsMoved(before, after));
    assertEquals(5, FrozenSurface.cellsMoved(after, before));
    assertEquals(
        "Same counts, different cells: 5 cells moved",
        TerrainComparison.of(after, Optional.of(before)).compact());
  }

  @Test
  void oneCellStopStillDrawsTwelveDistinctOutsideEdgesAndFramesItsCentre() {
    var cell = new Cell(-4, -11, 2);
    var box = new SurveyBox(cell, cell);

    var lines = EarthworkOverlay.boxes(List.of(box), "cad-conflict").orElseThrow().primitives();
    var frame = box.frame();

    assertEquals(12, lines.stream().distinct().count());
    assertEquals(-3.5, frame.target().x());
    assertEquals(-10.5, frame.target().y());
    assertEquals(2.5, frame.target().z());
    for (var primitive : lines)
      assertEquals("cad-conflict", assertInstanceOf(Viewport.Line.class, primitive).colorToken());
  }

  @Test
  void oversizedLayersAreNeverPartial() {
    var columns =
        IntStream.rangeClosed(0, EarthworkOverlay.MAX_PRIMITIVES)
            .mapToObj(x -> new Column(x, 0, 0, 1))
            .toList();
    var surface = new FrozenSurface(columns, 0, columns.size());
    assertEquals(
        Optional.empty(), EarthworkOverlay.displacement(surface, EarthworkOverlay.Terrain.CURRENT));
    assertEquals(columns.size(), surface.fill());
  }

  @Test
  void cancellationStopsTheChecksumShadingSectionAndComparisonScans() throws IOException {
    var bytes = LayeredFixture.solution(3);
    var surface = FrozenSurface.read(bytes);
    var reads = new AtomicInteger();
    var saved = new FrozenSurface(countedColumns(100_000, reads, 0), 0, 100_000);
    Thread.currentThread().interrupt();
    try {
      assertThrows(CancellationException.class, () -> FrozenSurface.read(bytes));
      assertThrows(
          CancellationException.class,
          () -> EarthworkOverlay.displacement(surface, EarthworkOverlay.Terrain.CURRENT));
      assertThrows(
          CancellationException.class,
          () ->
              TerrainSection.along(
                  surface, new Cell(5, 0, 5), new Cell(6, 0, 5), EarthworkOverlay.Terrain.CURRENT));
      assertThrows(CancellationException.class, () -> FrozenSurface.cellsMoved(saved, surface));
      assertEquals(0, reads.get(), "saved columns read after cancellation");
    } finally {
      Thread.interrupted();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void cancellationStopsBothTheSavedAdvanceAndTheProposedTail(boolean scanSaved) {
    var reads = new AtomicInteger();
    int cancelAfter = scanSaved ? 1 : 2;
    var scan = new FrozenSurface(countedColumns(100, reads, cancelAfter), 0, 100);
    var single = new FrozenSurface(List.of(new Column(scanSaved ? 50 : -1, 0, 0, 1)), 0, 1);

    try {
      assertThrows(
          CancellationException.class,
          () -> FrozenSurface.cellsMoved(scanSaved ? scan : single, scanSaved ? single : scan));
      assertEquals(cancelAfter, reads.get());
    } finally {
      Thread.interrupted();
    }
  }

  /// Counts reads independently of timing while standing in for an ordered saved surface.
  private static List<Column> countedColumns(int count, AtomicInteger reads, int cancelAfter) {
    return new AbstractList<>() {
      @Override
      public Column get(int index) {
        if (reads.incrementAndGet() == cancelAfter) Thread.currentThread().interrupt();
        return new Column(index, 0, 0, 1);
      }

      @Override
      public int size() {
        return count;
      }
    };
  }

  @Test
  void subscriptionsCloseIndependentlyDuringDelivery() {
    var profile = new TerrainSection();
    var calls = new AtomicInteger();
    Runnable same = calls::incrementAndGet;
    var first = profile.listen(same);
    profile.listen(same);
    first.close();
    first.close();
    var next = new Registration[1];
    profile.listen(() -> next[0].close());
    next[0] = profile.listen(same);
    profile.publish(List.of());
    assertEquals(1, calls.get());
  }

  @Test
  void reverseSectionDoesNotInterpolateOverUnsavedGround() {
    var surface =
        new FrozenSurface(
            List.of(new Column(0, 0, 2, 3), new Column(1, 0, 3, 3), new Column(3, 0, 5, 4)), 1, 1);

    var trace =
        TerrainSection.along(
            surface, new Cell(3, 0, 0), new Cell(0, 0, 0), EarthworkOverlay.Terrain.CURRENT);
    var lines = trace.lines();

    assertEquals("Gaps mark columns with no recorded height.", trace.guidance());
    assertEquals(
        List.of("Intact ground", "Target", "Intact ground", "Target"),
        lines.stream().map(Line::label).toList());
    assertEquals(List.of(new Point(0, 5), new Point(0.5, 5)), lines.getFirst().points());
    assertEquals(new Point(1.5, 3), lines.get(2).points().getFirst());
    assertEquals(new Point(3, 3), lines.getLast().points().getLast());
  }
}
