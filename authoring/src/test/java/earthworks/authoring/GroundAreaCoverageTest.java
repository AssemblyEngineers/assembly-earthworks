package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks indexed Area permission and diagnostic ownership against declaration order.
final class GroundAreaCoverageTest {
  private static final List<Box> STACKED_AREAS =
      List.of(
          box(-1, 7, -1, 0, 9, 0),
          box(0, 1, 0, 0, 3, 1),
          box(-1, 2, 0, 1, 4, 0),
          Ground.cell(0, 1, 0),
          box(0, 8, 0, 0, 10, 0),
          box(0, 10, 0, 0, 12, 0));

  private final CapturedWorld world = new CapturedWorld();

  @Test
  void indexedOwnershipMatchesInclusiveBoxChecksAcrossSharedColumns() {
    world.setSiteBounds(box(-1, 0, -1, 1, 12, 1));
    world.declareAreas(STACKED_AREAS);

    var ground = world.survey();

    for (int x = -1; x <= 1; x++) {
      for (int z = -1; z <= 1; z++) {
        assertColumnMatchesDeclarations(ground, x, z);
      }
    }
  }

  /// The reference scans the original boxes in row order, including unsurveyed columns and gaps.
  private static void assertColumnMatchesDeclarations(Ground ground, int x, int z) {
    int column = ground.at(x, z);
    for (int y = -1; y <= 13; y++) {
      int number = firstAreaNumber(x, y, z);
      assertEquals(number > 0, ground.withinAreas(x, y, z));
      if (column >= 0) {
        assertEquals(number, ground.areaNumberAt(column, y));
        assertEquals(number > 0, ground.writable(column, y));
      }
    }
  }

  private static int firstAreaNumber(int x, int y, int z) {
    for (int row = 0; row < STACKED_AREAS.size(); row++) {
      if (Ground.contains(STACKED_AREAS.get(row), x, y, z)) {
        return row + 1;
      }
    }
    return 0;
  }

  @Test
  void refusalsKeepTheFirstFootprintRowAndTheExistingExclusionPrecedence() {
    world.setSiteBounds(box(-1, 0, -1, 1, 12, 1));
    world.declareAreas(STACKED_AREAS);
    world.keep(box(0, 2, 0, 0, 6, 0));
    world.protect(box(0, 2, 0, 0, 10, 0));

    var ground = world.survey();
    int column = ground.at(0, 0);

    assertTrue(ground.writable(column, 1));
    assertFalse(ground.writable(column, 2));
    assertFalse(ground.writable(column, 6));
    assertFalse(ground.writable(column, 10));
    assertTrue(ground.writable(column, 11));
    assertEquals(1, ground.keepNumberAt(column, 2));
    assertEquals(0, ground.keepNumberAt(column, 10));
    assertEquals(subject("areas", 0), ground.areaSubject(column));
    var outside = ground.refusedWrite(column, 6).stop();
    assertEquals(
        "The terrain change at Y 6 is below Area 1, which starts at Y 7.", outside.reason());
    assertEquals(subject("areas", 0), outside.subject());
    var kept = ground.refusedWrite(column, 2).stop();
    assertEquals("The terrain change is blocked by Keep area 1.", kept.reason());
    assertEquals(subject("keep", 0), kept.subject());
    var protectedCell = ground.refusedWrite(column, 10).stop();
    assertEquals("Site protection prevents the terrain change here.", protectedCell.reason());
    assertTrue(protectedCell.subject().isEmpty());
  }

  @Test
  void earlierInvalidAreaWinsOverALaterUnrepresentableCoordinate() {
    long overflow = (long) Integer.MAX_VALUE + 1;
    Box outsideSite = box(0, overflow, 0, 0, overflow, 0);
    Box unrepresentable = box(overflow, 13, 0, overflow, 13, 0);
    world.declareAreas(List.of(Ground.cell(0, 0, 0), outsideSite, unrepresentable));

    var stopped = assertThrows(Ground.Refusal.class, world::survey).stop();

    assertEquals(outsideSite, stopped.box());
    assertEquals(subject("areas", 1), stopped.subject());
    assertTrue(stopped.reason().contains("area outside site bounds"));
  }

  @Test
  void unrepresentableCoordinateWinsOverSiteContainmentForTheSameArea() {
    long overflow = (long) Integer.MAX_VALUE + 1;
    Box invalid = box(0, 13, overflow, overflow, 13, overflow);
    world.declareAreas(List.of(Ground.cell(0, 0, 0), invalid));

    var stopped = assertThrows(Ground.Refusal.class, world::survey).stop();

    assertEquals(invalid, stopped.box());
    assertEquals(subject("areas", 1), stopped.subject());
    assertTrue(stopped.reason().contains("areas.box minimum Z must fit a signed 32-bit integer"));
  }

  @Test
  void unrepresentableSiteCeilingWinsOverAnInvalidAreaCoordinate() {
    long overflow = (long) Integer.MAX_VALUE + 1;
    Box site = box(0, 0, 0, 10, overflow, 10);
    world.setSiteBounds(site);
    world.declareAreas(List.of(box(0, 0, 0, overflow, 0, 0)));

    var stopped = assertThrows(Ground.Refusal.class, world::survey).stop();

    assertEquals(site, stopped.box());
    assertTrue(stopped.subject().isEmpty());
    assertTrue(stopped.reason().startsWith("Max Y in Site bounds is " + overflow));
  }

  @Test
  void sharedColumnSpansIncludeTheExtremeSignedElevations() {
    var memberships = new AreaCoverage.Memberships();
    memberships.add(new AreaCoverage.Interval(Integer.MAX_VALUE, Integer.MAX_VALUE, 0));
    memberships.add(new AreaCoverage.Interval(Integer.MIN_VALUE, Integer.MIN_VALUE, 1));
    memberships.add(new AreaCoverage.Interval(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 2));

    var index = memberships.index();

    assertEquals(1, index.rowAt(Integer.MIN_VALUE));
    assertEquals(-1, index.rowAt(Integer.MIN_VALUE + 1));
    assertEquals(2, index.rowAt(Integer.MAX_VALUE - 1));
    assertEquals(0, index.rowAt(Integer.MAX_VALUE));
  }

  @Test
  void repeatedPermissionPassesFindEveryWriteAmongTenThousandDisjointAreas() {
    int areaCount = 10_000;
    world.setSiteBounds(box(-areaCount, 4, 0, areaCount, 6, 0));
    var areas =
        IntStream.range(0, areaCount)
            .mapToObj(row -> Ground.cell(areaCount - 2 * row, 6, 0))
            .toList();
    world.declareAreas(areas);
    var ground = world.survey();

    for (int pass = 0; pass < 2; pass++) {
      for (int row = 0; row < areaCount; row++) {
        int column = ground.at(areas.get(row).min().x(), 0);
        assertEquals(areaCount - row - 1, column);
        assertTrue(ground.writable(column, 6));
        assertEquals(row + 1, ground.areaNumberAt(column, 6));
      }
    }
  }

  private static Optional<StopSubject> subject(String member, int row) {
    return Optional.of(new StopSubject(new Name("grade"), new Name(member), row, new Name("box")));
  }

  private static Box box(long minX, long minY, long minZ, long maxX, long maxY, long maxZ) {
    return new Box(new Position(minX, minY, minZ), new Position(maxX, maxY, maxZ));
  }
}
