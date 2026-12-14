package earthworks.studio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// The cardinal graph of surveyed columns in the current area union. Missing interior neighbours
/// mark gaps in the evidence, even when they were edges of the saved survey.
final class GradeSurvey {
  private static final int[] DX = {-1, 1, 0, 0};
  private static final int[] DZ = {0, 0, -1, 1};
  private static final int DIRECTIONS = DX.length;

  private final List<SurveyedGround.Column> columns;
  final SurveyedGround surface;
  final boolean current;
  private final int[] neighbours;
  final int[] missingArea;
  final String[] holder;
  final boolean[] blending;
  final int[] minimum;
  final int[] maximum;
  final int[] upperKeep;
  final boolean[] lowerKeep;

  /// Builds the graph in survey order, the same order used to choose a held column's name.
  GradeSurvey(
      SurveyedGround surface, PadDesign design, PadDesign.Settings settings, boolean current)
      throws InterruptedException {
    this.surface = surface;
    this.current = current;
    columns = new ArrayList<>();
    var at = new HashMap<Long, Integer>();
    int scanned = 0;
    for (var column : surface.columns()) {
      checkpoint(scanned++);
      if (areaAt(design.areas(), column.x(), column.z()) < 0) continue;
      at.put(key(column.x(), column.z()), columns.size());
      columns.add(column);
    }

    int count = count();
    neighbours = new int[Math.multiplyExact(count, DIRECTIONS)];
    missingArea = new int[count];
    holder = new String[count];
    blending = new boolean[count];
    minimum = new int[count];
    maximum = new int[count];
    upperKeep = new int[count];
    lowerKeep = new boolean[count];
    Arrays.fill(missingArea, -1);
    Arrays.fill(upperKeep, -1);
    for (int i = 0; i < count; i++) {
      checkpoint(i);
      writableHeights(design.areas(), i);
      connectColumn(design.areas(), at, i);
      applyKeeps(design.keeps(), i);
    }
    if (surface.complete() && settings.shoreHold() >= 0) holdShore(settings);
  }

  int count() {
    return columns.size();
  }

  int x(int column) {
    return columns.get(column).x();
  }

  int z(int column) {
    return columns.get(column).z();
  }

  int intact(int column) {
    return columns.get(column).intact();
  }

  int candidate(int column) {
    var saved = columns.get(column);
    return current ? saved.candidate() : saved.intact();
  }

  boolean terracePin(int column) {
    return columns.get(column).terracePin();
  }

  boolean held(int column) {
    return holder[column] != null;
  }

  private int neighbour(int column, int direction) {
    return neighbours[column * DIRECTIONS + direction];
  }

  /// Cardinal distance and optional nearest seed, with -1 for columns a front cannot reach.
  int[] distances(List<Integer> seeds, int[] origin) throws InterruptedException {
    return flood(seeds, origin, Integer.MAX_VALUE);
  }

  /// Both grade and shore fronts use the same connectivity and leave survey gaps unbridged.
  private int[] flood(List<Integer> seeds, int[] origin, long maximumRun)
      throws InterruptedException {
    int[] distance = new int[count()];
    Arrays.fill(distance, -1);
    int[] queue = new int[count()];
    int head = 0;
    int tail = 0;
    for (int seed : seeds) {
      checkpoint(tail);
      distance[seed] = 0;
      if (origin != null) origin[seed] = seed;
      queue[tail++] = seed;
    }
    while (head < tail) {
      checkpoint(head);
      int column = queue[head++];
      int run = distance[column];
      if (run >= maximumRun) continue;
      for (int direction = 0; direction < DIRECTIONS; direction++) {
        int adjacent = neighbour(column, direction);
        if (adjacent >= 0 && distance[adjacent] < 0) {
          distance[adjacent] = run + 1;
          if (origin != null) origin[adjacent] = origin[column];
          queue[tail++] = adjacent;
        }
      }
    }
    return distance;
  }

  /// Runs between chunks of CPU work so context cancellation can interrupt a large survey.
  static void checkpoint(int offset) throws InterruptedException {
    if ((offset & 1023) == 0 && Thread.currentThread().isInterrupted()) {
      throw new InterruptedException("Pad level check cancelled");
    }
  }

  /// An exposed edge holds the intact height; a missing interior column calls for a new survey.
  private void connectColumn(List<SurveyBox> areas, Map<Long, Integer> at, int column) {
    boolean edge = false;
    int x = x(column);
    int z = z(column);
    for (int direction = 0; direction < DIRECTIONS; direction++) {
      long nx = (long) x + DX[direction];
      long nz = (long) z + DZ[direction];
      int adjacent = nx == (int) nx && nz == (int) nz ? at.getOrDefault(key(nx, nz), -1) : -1;
      neighbours[column * DIRECTIONS + direction] = adjacent;
      if (adjacent >= 0) continue;
      int area = areaAt(areas, nx, nz);
      if (area < 0) edge = true;
      else missingArea[column] = area;
    }
    if (edge) holder[column] = "Area " + (areaAt(areas, x, z) + 1) + "'s edge";
  }

  /// Fills must stay in the vertical area union from intact + 1 up; cuts from intact down.
  private void writableHeights(List<SurveyBox> areas, int column) {
    long low = intact(column);
    long high = low;
    long previousLow;
    long previousHigh;
    do {
      previousLow = low;
      previousHigh = high;
      for (var area : areas) {
        if (!covers(area, x(column), z(column))) continue;
        if (area.minimum().y() <= low && area.maximum().y() >= low) {
          long floor = area.minimum().y();
          low = floor <= surface.minY() ? surface.minY() : floor - 1;
        }
        if (area.minimum().y() <= high + 1 && area.maximum().y() > high)
          high = Math.min(surface.maxY(), area.maximum().y());
      }
    } while (low != previousLow || high != previousHigh);
    minimum[column] = (int) low;
    maximum[column] = (int) high;
  }

  /// Keeps containing the intact top hold its height. A keep above it still blocks any fill
  /// reaching the keep's first cell. A keep below it may affect a soil profile we cannot read.
  private void applyKeeps(List<SurveyBox> keeps, int column) {
    int intact = intact(column);
    for (int row = 0; row < keeps.size(); row++) {
      var box = keeps.get(row);
      if (!covers(box, x(column), z(column))) continue;
      long low = box.minimum().y();
      if (box.maximum().y() < intact) {
        lowerKeep[column] |= box.maximum().y() >= surface.minY();
      } else if (low <= intact) {
        if (!held(column)) holder[column] = "Keep area " + (row + 1);
      } else if (low <= maximum[column]) {
        maximum[column] = (int) (low - 1);
        upperKeep[column] = row;
      }
    }
  }

  /// The ungraded wet survey supplies the shore flood seeds, before any pad can move a column.
  private void holdShore(PadDesign.Settings settings) throws InterruptedException {
    int count = count();
    var wet = new ArrayList<Integer>();
    for (int i = 0; i < count; i++) {
      checkpoint(i);
      if (columns.get(i).wet()) wet.add(i);
    }
    if (wet.isEmpty()) return;

    long end = (long) settings.shoreHold() + settings.shoreBlend();
    var distance = flood(wet, null, end);
    for (int column = 0; column < count; column++) {
      checkpoint(column);
      int run = distance[column];
      if (run < 0) continue;
      if (run <= settings.shoreHold()) {
        if (!held(column)) holder[column] = "the shore";
      } else if (run < end) {
        blending[column] = true;
      }
    }
  }

  private static long key(long x, long z) {
    return x << 32 | (z & 0xffffffffL);
  }

  /// The first covering area names a column; the union covers its writes.
  private static int areaAt(List<SurveyBox> areas, long x, long z) {
    for (int i = 0; i < areas.size(); i++) if (covers(areas.get(i), x, z)) return i;
    return -1;
  }

  static boolean covers(SurveyBox box, long x, long z) {
    return box.minimum().x() <= x
        && x <= box.maximum().x()
        && box.minimum().z() <= z
        && z <= box.maximum().z();
  }
}
