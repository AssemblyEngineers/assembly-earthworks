package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.assemblyengine.studio.api.Jobs;
import org.junit.jupiter.api.Test;

/// Checks the index against direct interval intersections on sparse, overlapping boxes.
class GradeProtectionIndexTest {
  @Test
  void findsTheNearestInclusiveFacesAcrossOverlapsAndGaps() throws InterruptedException {
    var random = new Random(25);
    var boxes = IntStream.range(0, 300).mapToObj(_ -> sampleBox(random)).toList();
    var index = new GradeProtectionIndex(boxes, -20, 20);

    for (int x = -10; x <= 10; x++) {
      for (int z = -10; z <= 10; z++) {
        int low = random.nextInt(-20, 20);
        int high = random.nextInt(low, 21);
        assertContacts(index, boxes, x, z, low, high);
      }
    }
  }

  @Test
  void intersectsLongBoundsWithoutVisitingTheirVolume() throws InterruptedException {
    var huge =
        new Jobs.Box(
            new Jobs.Cell(Long.MIN_VALUE, Long.MIN_VALUE, -1),
            new Jobs.Cell(Long.MAX_VALUE, Long.MAX_VALUE, 0));
    var beyondSurvey = new Jobs.Cell(Long.MAX_VALUE, 0, 1);
    var index =
        new GradeProtectionIndex(
            List.of(huge, new Jobs.Box(beyondSurvey, beyondSurvey)),
            Integer.MIN_VALUE,
            Integer.MAX_VALUE);

    assertEquals(
        Integer.MIN_VALUE, index.first(Integer.MIN_VALUE, -1, Long.MIN_VALUE, Long.MAX_VALUE));
    assertEquals(
        Integer.MAX_VALUE, index.last(Integer.MAX_VALUE, 0, Long.MIN_VALUE, Long.MAX_VALUE));
    assertEquals(Long.MAX_VALUE, index.first(-1, 1, -2, 2));
    assertEquals(Long.MIN_VALUE, index.last(-1, 1, -2, 2));
  }

  private static Jobs.Box sampleBox(Random random) {
    int x = random.nextInt(-10, 11);
    int y = random.nextInt(-20, 21);
    int z = random.nextInt(-10, 11);
    return new Jobs.Box(
        new Jobs.Cell(x, y, z),
        new Jobs.Cell(x + random.nextInt(4), y + random.nextInt(5), z + random.nextInt(4)));
  }

  private static void assertContacts(
      GradeProtectionIndex index, List<Jobs.Box> boxes, int x, int z, int low, int high) {
    long first = Long.MAX_VALUE;
    long last = Long.MIN_VALUE;
    for (var box : boxes) {
      if (x < box.min().x() || x > box.max().x() || z < box.min().z() || z > box.max().z())
        continue;
      long from = Math.max(low, box.min().y());
      long to = Math.min(high, box.max().y());
      if (from <= to) {
        first = Math.min(first, from);
        last = Math.max(last, to);
      }
    }
    assertEquals(first, index.first(x, z, low, high));
    assertEquals(last, index.last(x, z, low, high));
  }
}
