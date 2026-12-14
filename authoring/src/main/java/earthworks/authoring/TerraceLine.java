package earthworks.authoring;

import static earthworks.authoring.Ground.Refusal;
import static earthworks.authoring.Ground.name;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Replaces a connected crest with a drawn separator between its adjacent bands.
final class TerraceLine {
  /// A drawn crest either feeds a graded ramp or severs its downhill join.
  enum Boundary {
    GRADED_RAMP,
    RETAINING_FACE
  }

  private TerraceLine() {}

  /// Traces the new crest through its points, each rounded by its radius, removes the old arc and
  /// assigns each side to an elevation.
  static void replace(
      Terraces terrace,
      List<Position> path,
      List<Long> radii,
      int upperBandY,
      Boundary boundary,
      StopSubject level) {
    Name edge = level.element();
    String edgeName = "'" + edge.text() + "'";
    int lowerBandY =
        Ground.designInt(
            "Lower step Y from Crest level "
                + upperBandY
                + " on "
                + edgeName
                + " and Step height "
                + terrace.elevationStep
                + " in "
                + terrace.terraceName,
            (long) upperBandY - terrace.elevationStep,
            terrace.box,
            level);
    BitSet oldCrest = tracedContour(terrace, upperBandY, lowerBandY);
    if (oldCrest.isEmpty()) {
      throw new Refusal(
              "Crest level "
                  + upperBandY
                  + " on "
                  + edgeName
                  + " does not match any traced edge in "
                  + terrace.terraceName
                  + ".",
              terrace.box)
          .at(level);
    }
    BitSet drawnLine;
    try {
      drawnLine = raster(terrace, path, radii, upperBandY, lowerBandY, edge);
      if (drawnLine.cardinality() < 2) {
        throw new Refusal(
            "Crest points on " + edgeName + " must cover at least two ground columns.",
            new Box(path.getFirst(), path.getFirst()));
      }

      int first = terrace.localColumnAt(path.getFirst().x(), path.getFirst().z());
      int last = terrace.localColumnAt(path.getLast().x(), path.getLast().z());
      BitSet separator = replaceArc(terrace, oldCrest, first, last, path.size(), edge);
      separator.or(drawnLine);
      reclassify(terrace, drawnLine, separator, upperBandY, lowerBandY);
    } catch (Refusal refused) {
      throw refused.at(new StopSubject(edge, name("points")));
    }

    for (int i = drawnLine.nextSetBit(0); i >= 0; i = drawnLine.nextSetBit(i + 1)) {
      terrace.bandTopY[i] = upperBandY;
    }
    terrace.drawnCrest.or(drawnLine);
    if (boundary == Boundary.RETAINING_FACE) {
      terrace.retainingFace.or(drawnLine);
    }
  }

  /// Finds the upper columns of the traced boundary between the specified adjacent levels.
  private static BitSet tracedContour(Terraces terrace, int upperBandY, int lowerBandY) {
    var oldCrest = new BitSet();
    for (int i = 0; i < terrace.bandTopY.length; i++) {
      if (terrace.bandTopY[i] != upperBandY) {
        continue;
      }
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = terrace.neighbour(i, direction);
        if (adjacent >= 0 && terrace.bandTopY[adjacent] == lowerBandY) {
          oldCrest.set(i);
          break;
        }
      }
    }
    return oldCrest;
  }

  /// Covers the drawn crest with the cells of a one-wide [Line] through its points, refusing a line
  /// that crosses itself, leaves the box or its two steps, or crosses another drawn crest.
  private static BitSet raster(
      Terraces terrace,
      List<Position> path,
      List<Long> radii,
      int upperBandY,
      int lowerBandY,
      Name edge) {
    for (int point = 0; point < path.size(); point++) {
      requireLocalColumn(terrace, path.get(point), point + 1, edge);
    }
    Line line = layLine(terrace, path, radii, edge);
    var crossing = line.crossing();
    if (crossing.isPresent()) {
      var cell = crossing.get();
      throw terrace.surveyedGround.stop(
          "The path through Crest points crosses itself at Crest level " + upperBandY + ".",
          terrace.surveyColumnByLocalIndex[requireCellInBox(terrace, cell)],
          upperBandY);
    }

    var drawnLine = new BitSet();
    for (var cell : line.cells(1)) {
      int localColumn = requireCellInBox(terrace, cell.at());
      requireOneOfTwoSteps(terrace, localColumn, upperBandY, lowerBandY);
      drawnLine.set(localColumn);
    }
    return drawnLine;
  }

  /// Lays the crest's line through its points, each rounded by its radius.
  ///
  /// Two points in one column are checked here, before the Engine lays the path, so the stop names
  /// the two points rather than reporting only that the line cannot be laid. A line the Engine
  /// cannot lay stops at the radii when the same points could be laid with every corner sharp.
  private static Line layLine(Terraces terrace, List<Position> path, List<Long> radii, Name edge) {
    for (int point = 1; point < path.size(); point++) {
      var start = path.get(point - 1);
      var end = path.get(point);
      if (start.x() == end.x() && start.z() == end.z()) {
        throw new Refusal(
            "Point " + point + " and Point " + (point + 1) + " in Crest points share a column.",
            new Box(start, start));
      }
    }
    try {
      return new Line(path, radii);
    } catch (IllegalArgumentException unfit) {
      var member = CornerRadii.unfitMember(path, radii, line -> line.cells(1));
      throw new Refusal(
              "The path through Crest points"
                  + (CornerRadii.rounds(radii) ? " with its Corner radii" : "")
                  + " cannot be laid as a line.",
              terrace.box)
          .at(new StopSubject(edge, member));
    }
  }

  /// Locates a declared point before rasterization, so out-of-region refusals name the endpoint.
  private static int requireLocalColumn(
      Terraces terrace, Position point, int pointNumber, Name edge) {
    int localColumn = terrace.localColumnAt(point.x(), point.z());
    if (localColumn < 0) {
      throw new Refusal(
              "Point "
                  + pointNumber
                  + " in Crest points (X "
                  + point.x()
                  + ", Z "
                  + point.z()
                  + ") is outside the Box for "
                  + terrace.terraceName
                  + ".",
              new Box(point, point))
          .at(new StopSubject(edge, name("points"), pointNumber - 1));
    }
    return localColumn;
  }

  /// Locates a cell of the drawn line, refusing one outside the terrace's box.
  private static int requireCellInBox(Terraces terrace, Position cell) {
    int localColumn = terrace.localColumnAt(cell.x(), cell.z());
    if (localColumn < 0) {
      throw new Refusal(
          "The path through Crest points leaves the Box for "
              + terrace.terraceName
              + " at X "
              + cell.x()
              + ", Z "
              + cell.z()
              + ".",
          new Box(cell, cell));
    }
    return localColumn;
  }

  /// A drawn crest separates the two steps it was drawn between and no other drawn crest.
  private static void requireOneOfTwoSteps(
      Terraces terrace, int localColumn, int upperBandY, int lowerBandY) {
    int bandY = terrace.bandTopY[localColumn];
    if (bandY != upperBandY && bandY != lowerBandY) {
      throw terrace.surveyedGround.stop(
          "The path through Crest points crosses another terrace edge or leaves its two steps. Expected Y "
              + lowerBandY
              + " or Y "
              + upperBandY
              + ", found Y "
              + bandY
              + ".",
          terrace.surveyColumnByLocalIndex[localColumn],
          upperBandY);
    }
    if (terrace.drawnCrest.get(localColumn)) {
      throw terrace.surveyedGround.stop(
          "The path through Crest points crosses another terrace edge at Crest level "
              + upperBandY
              + ".",
          terrace.surveyColumnByLocalIndex[localColumn],
          upperBandY);
    }
  }

  /// Removes the arc joining the nearest traced endpoints, or the whole loop for a closed path.
  private static BitSet replaceArc(
      Terraces terrace, BitSet oldCrest, int first, int last, int pointCount, Name edge) {
    int start = nearest(terrace, oldCrest, first);
    int end = nearest(terrace, oldCrest, last);
    int[] parent = new int[terrace.bandTopY.length];
    Arrays.fill(parent, -1);
    int count = walkContour(terrace, oldCrest, start, parent);
    if (parent[end] < 0) {
      throw terrace.surveyedGround.stop(
          "The first and last entries in Crest points (1 and "
              + pointCount
              + ") match different traced edges. Both must match the same traced edge.",
          terrace.surveyColumnByLocalIndex[last],
          terrace.bandTopY[end]);
    }

    // The contour walk is finished; consume its mask as the surviving portion of the separator.
    BitSet remainingOldCrest = oldCrest;
    if (first == last) {
      for (int i = 0; i < count; i++) {
        remainingOldCrest.clear(terrace.localColumnQueue[i]);
      }
      return remainingOldCrest;
    }
    for (int localColumn = end; ; localColumn = parent[localColumn]) {
      remainingOldCrest.clear(localColumn);
      if (localColumn == start) {
        break;
      }
    }
    int firstPointNumber = 1;
    requireJoin(terrace, first, remainingOldCrest, terrace.bandTopY[start], firstPointNumber, edge);
    requireJoin(terrace, last, remainingOldCrest, terrace.bandTopY[end], pointCount, edge);
    return remainingOldCrest;
  }

  /// Follows diagonal as well as cardinal contacts: upper cells of a continuous contour can touch
  /// only at a corner. This walk selects the old arc, not either side of the line.
  private static int walkContour(Terraces terrace, BitSet oldCrest, int start, int[] parent) {
    int tail = 1;
    terrace.localColumnQueue[0] = start;
    parent[start] = start;
    for (int head = 0; head < tail; head++) {
      int localColumn = terrace.localColumnQueue[head];
      int x = localColumn / terrace.zColumnCount;
      int z = localColumn % terrace.zColumnCount;
      int minX = Math.max(0, x - 1);
      int maxX = Math.min(terrace.xColumnCount - 1, x + 1);
      int minZ = Math.max(0, z - 1);
      int maxZ = Math.min(terrace.zColumnCount - 1, z + 1);
      for (int nearX = minX; nearX <= maxX; nearX++) {
        for (int nearZ = minZ; nearZ <= maxZ; nearZ++) {
          int adjacent = nearX * terrace.zColumnCount + nearZ;
          if (oldCrest.get(adjacent) && parent[adjacent] < 0) {
            parent[adjacent] = localColumn;
            terrace.localColumnQueue[tail++] = adjacent;
          }
        }
      }
    }
    return tail;
  }

  /// Only components touching the replacement crest can switch to their majority band.
  private static void reclassify(
      Terraces terrace, BitSet drawnLine, BitSet separator, int upperBandY, int lowerBandY) {
    var side = new SideFlood(terrace, drawnLine, separator, upperBandY, lowerBandY);
    boolean hasHighSide = false;
    boolean hasLowSide = false;
    for (int start = 0; start < terrace.bandTopY.length; start++) {
      if (side.seen.get(start)
          || (terrace.bandTopY[start] != upperBandY && terrace.bandTopY[start] != lowerBandY)) {
        continue;
      }
      side.collect(start);
      if (!side.touchesLine) {
        continue;
      }
      if (side.upperMinusLowerVotes == 0) {
        throw terrace.surveyedGround.stop(
            "One side of the path through Crest points has equal numbers of columns at Y "
                + lowerBandY
                + " and Y "
                + upperBandY
                + ", so its level is ambiguous.",
            terrace.surveyColumnByLocalIndex[start],
            upperBandY);
      }

      boolean upperWins = side.upperMinusLowerVotes > 0;
      hasHighSide |= upperWins;
      hasLowSide |= !upperWins;
      for (int j = 0; j < side.columnCount; j++) {
        terrace.bandTopY[terrace.localColumnQueue[j]] = upperWins ? upperBandY : lowerBandY;
      }
    }
    if (!hasHighSide || !hasLowSide) {
      throw new Refusal(
          "The path through Crest points must separate ground at Y "
              + lowerBandY
              + " from ground at Y "
              + upperBandY
              + ".",
          terrace.box);
    }
  }

  /// Collects and counts one cardinal component at a time. Diagonal contact across a separator does
  /// not connect its two sides. The input separator becomes the visited mask.
  private static final class SideFlood {
    private final Terraces terrace;
    private final BitSet drawnLine;
    private final BitSet seen;
    private final int upperBandY;
    private final int lowerBandY;
    private int columnCount;
    private int upperMinusLowerVotes;
    private boolean touchesLine;

    /// Borrows the separator mask, which no later phase needs in its original form.
    SideFlood(
        Terraces terrace, BitSet drawnLine, BitSet separator, int upperBandY, int lowerBandY) {
      this.terrace = terrace;
      this.drawnLine = drawnLine;
      this.seen = separator;
      this.upperBandY = upperBandY;
      this.lowerBandY = lowerBandY;
    }

    /// Leaves local column indices in the queue until the caller has applied their majority vote.
    void collect(int start) {
      upperMinusLowerVotes = 0;
      touchesLine = false;
      columnCount = 1;
      terrace.localColumnQueue[0] = start;
      seen.set(start);

      for (int head = 0; head < columnCount; head++) {
        int localColumn = terrace.localColumnQueue[head];
        upperMinusLowerVotes += terrace.bandTopY[localColumn] == upperBandY ? 1 : -1;
        for (int direction = 0; direction < 4; direction++) {
          int adjacent = terrace.neighbour(localColumn, direction);
          if (adjacent < 0) {
            continue;
          }
          touchesLine |= drawnLine.get(adjacent);
          if (!seen.get(adjacent)
              && (terrace.bandTopY[adjacent] == upperBandY
                  || terrace.bandTopY[adjacent] == lowerBandY)) {
            seen.set(adjacent);
            terrace.localColumnQueue[columnCount++] = adjacent;
          }
        }
      }
    }
  }

  /// An open replacement must reconnect to the surviving crest or reach the terrace boundary.
  private static void requireJoin(
      Terraces terrace,
      int endpoint,
      BitSet remainingOldCrest,
      int upperBandY,
      int pointNumber,
      Name edge) {
    if (!joins(terrace, endpoint, remainingOldCrest)) {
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

  /// Requires a connection to the terrace boundary or a remaining crest cell within one step.
  private static boolean joins(Terraces terrace, int localColumn, BitSet remainingOldCrest) {
    int x = localColumn / terrace.zColumnCount;
    int z = localColumn % terrace.zColumnCount;
    if (x == 0 || x == terrace.xColumnCount - 1 || z == 0 || z == terrace.zColumnCount - 1) {
      return true;
    }
    for (int nearX = x - 1; nearX <= x + 1; nearX++) {
      for (int nearZ = z - 1; nearZ <= z + 1; nearZ++) {
        if (remainingOldCrest.get(nearX * terrace.zColumnCount + nearZ)) {
          return true;
        }
      }
    }
    return false;
  }

  /// Chooses the nearest traced column by squared distance; ties retain raster order.
  private static int nearest(Terraces terrace, BitSet oldCrest, int localColumn) {
    int best = -1;
    long minimum = Long.MAX_VALUE;
    for (int i = oldCrest.nextSetBit(0); i >= 0; i = oldCrest.nextSetBit(i + 1)) {
      long dx = i / terrace.zColumnCount - localColumn / terrace.zColumnCount;
      long dz = i % terrace.zColumnCount - localColumn % terrace.zColumnCount;
      long distance = dx * dx + dz * dz;
      if (distance < minimum) {
        minimum = distance;
        best = i;
      }
    }
    return best;
  }
}
