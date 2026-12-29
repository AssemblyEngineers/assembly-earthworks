package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import java.util.Arrays;
import java.util.BitSet;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;

/// Matches a drawn replacement to the traced boundary between two adjacent terrace bands.
///
/// The crest mask contains only upper columns with a cardinal face against the lower band.
/// Selecting a replacement consumes the removed part of the mask before the side vote.
final class TerraceContour {
  // In Terraces.neighbour order (west, east, north, south), turning clockwise gives the
  // direction of travel along a face with the upper band on the right.
  private static final int[] FORWARD_BY_DOWNHILL = {2, 3, 1, 0};

  private final Terraces terrace;
  private final int upperBandY;
  private final int lowerBandY;
  private final BitSet crest = new BitSet();

  /// Traces the crest on the current bands, before the replacement can change their heights.
  TerraceContour(Terraces terrace, int upperBandY, int lowerBandY) {
    this.terrace = terrace;
    this.upperBandY = upperBandY;
    this.lowerBandY = lowerBandY;
    for (int column = 0; column < terrace.bandTopY.length; column++) {
      if (isAtLevel(column, upperBandY)) {
        for (int direction = 0; direction < 4; direction++) {
          if (isAtLevel(terrace.neighbour(column, direction), lowerBandY)) {
            crest.set(column);
            break;
          }
        }
      }
    }
  }

  boolean isEmpty() {
    return crest.isEmpty();
  }

  /// Removes the arc joining the nearest traced endpoints, or one complete loop for a closed path.
  /// Other traced crest columns stay in the separator used by the side vote.
  BitSet remainingAfterReplacement(int first, int last, int pointCount, Name edge) {
    int start = nearest(first);
    int end = first == last ? start : nearest(last);
    int[] parent = new int[terrace.bandTopY.length];
    Arrays.fill(parent, -1);
    int count = walkComponent(start, parent);
    if (parent[end] < 0) {
      throw terrace.surveyedGround.stop(
          "The first and last entries in Crest points (1 and "
              + pointCount
              + ") match different traced edges. Both must match the same traced edge.",
          terrace.surveyColumnByLocalIndex[last],
          upperBandY);
    }

    if (first == last) {
      removeClosedComponent(start, count);
      return crest;
    }
    for (int column = end; ; column = parent[column]) {
      crest.clear(column);
      if (column == start) {
        break;
      }
    }
    requireJoin(first, 1, edge);
    requireJoin(last, pointCount, edge);
    return crest;
  }

  /// Chooses the nearest traced column by squared distance. Ties retain raster order.
  private int nearest(int column) {
    int best = -1;
    long minimum = Long.MAX_VALUE;
    for (int i = crest.nextSetBit(0); i >= 0; i = crest.nextSetBit(i + 1)) {
      long dx = i / terrace.zColumnCount - column / terrace.zColumnCount;
      long dz = i % terrace.zColumnCount - column % terrace.zColumnCount;
      long distance = dx * dx + dz * dz;
      if (distance < minimum) {
        minimum = distance;
        best = i;
      }
    }
    return best;
  }

  /// Visits the matched component in raster order within each neighbourhood, preserving the
  /// shortest arc chosen for an open replacement. Some corners connect crest columns diagonally.
  private int walkComponent(int start, int[] parent) {
    int tail = 1;
    terrace.localColumnQueue[0] = start;
    parent[start] = start;
    for (int head = 0; head < tail; head++) {
      int column = terrace.localColumnQueue[head];
      int x = column / terrace.zColumnCount;
      int z = column % terrace.zColumnCount;
      int minX = Math.max(0, x - 1);
      int maxX = Math.min(terrace.xColumnCount - 1, x + 1);
      int minZ = Math.max(0, z - 1);
      int maxZ = Math.min(terrace.zColumnCount - 1, z + 1);
      for (int nearX = minX; nearX <= maxX; nearX++) {
        for (int nearZ = minZ; nearZ <= maxZ; nearZ++) {
          int adjacent = nearX * terrace.zColumnCount + nearZ;
          if (crest.get(adjacent) && parent[adjacent] < 0) {
            parent[adjacent] = column;
            terrace.localColumnQueue[tail++] = adjacent;
          }
        }
      }
    }
    return tail;
  }

  /// Checks the matched component before clearing any of its columns.
  private void removeClosedComponent(int start, int count) {
    if (!formsClosedLoop(count)) {
      throw terrace.surveyedGround.stop(
          "A closed path through Crest points must replace a single closed traced crest at Y "
              + upperBandY
              + ".",
          terrace.surveyColumnByLocalIndex[start],
          upperBandY);
    }
    for (int i = 0; i < count; i++) {
      crest.clear(terrace.localColumnQueue[i]);
    }
  }

  /// Tests closure using the shared faces of the two bands. Crest columns can have diagonal
  /// contacts or several downhill faces, so their adjacency alone cannot prove closure. One
  /// unambiguous walk must return to its start after visiting every face in the component.
  private boolean formsClosedLoop(int count) {
    CrestFace start = null;
    long faceCount = 0;
    for (int i = 0; i < count; i++) {
      int column = terrace.localColumnQueue[i];
      for (int direction = 0; direction < 4; direction++) {
        if (isAtLevel(terrace.neighbour(column, direction), lowerBandY)) {
          if (start == null) {
            start = new CrestFace(column, direction);
          }
          faceCount++;
        }
      }
    }

    if (start == null) {
      return false;
    }
    CrestFace face = start;
    for (long walked = 1; walked <= faceCount; walked++) {
      face = following(face);
      if (face == null) {
        return false;
      }
      if (face.equals(start)) {
        return walked == faceCount;
      }
    }
    return false;
  }

  /// A unit face is identified by the upper column and the direction toward its lower neighbour.
  private record CrestFace(int upperColumn, int downhill) {}

  /// Follows the face at its forward corner with the upper band still on the right. An end or a
  /// junction with four separating faces has no unique continuation.
  private @Nullable CrestFace following(CrestFace face) {
    int forward = FORWARD_BY_DOWNHILL[face.downhill()];
    int lower = terrace.neighbour(face.upperColumn(), face.downhill());
    int upperAhead = terrace.neighbour(face.upperColumn(), forward);
    int lowerAhead = terrace.neighbour(lower, forward);
    boolean turnsAlongUpper = isAtLevel(upperAhead, lowerBandY);
    boolean turnsAlongLower = isAtLevel(lowerAhead, upperBandY);
    if (turnsAlongUpper && turnsAlongLower) {
      return null;
    }
    if (turnsAlongUpper) {
      return new CrestFace(face.upperColumn(), forward);
    }
    if (turnsAlongLower) {
      return new CrestFace(lowerAhead, forward ^ 1);
    }
    if (isAtLevel(upperAhead, upperBandY) && isAtLevel(lowerAhead, lowerBandY)) {
      return new CrestFace(upperAhead, face.downhill());
    }
    return null;
  }

  private boolean isAtLevel(int column, int level) {
    return column >= 0 && terrace.bandTopY[column] == level;
  }

  /// An open replacement must reconnect to the surviving crest or reach the terrace boundary.
  private void requireJoin(int endpoint, int pointNumber, Name edge) {
    if (!joins(endpoint)) {
      throw terrace
          .surveyedGround
          .stop(
              "Point "
                  + pointNumber
                  + " in Crest points must meet its traced edge at Crest level "
                  + upperBandY
                  + " or the edge of the Box for "
                  + terrace.terraceName
                  + ".",
              terrace.surveyColumnByLocalIndex[endpoint],
              upperBandY)
          .at(new StopSubject(edge, name("points"), pointNumber - 1));
    }
  }

  /// The surviving crest may meet the endpoint at a corner.
  private boolean joins(int column) {
    int x = column / terrace.zColumnCount;
    int z = column % terrace.zColumnCount;
    if (x == 0 || x == terrace.xColumnCount - 1 || z == 0 || z == terrace.zColumnCount - 1) {
      return true;
    }
    for (int nearX = x - 1; nearX <= x + 1; nearX++) {
      for (int nearZ = z - 1; nearZ <= z + 1; nearZ++) {
        if (crest.get(nearX * terrace.zColumnCount + nearZ)) {
          return true;
        }
      }
    }
    return false;
  }
}
