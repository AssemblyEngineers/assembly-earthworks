package earthworks.authoring;

import static earthworks.authoring.Grade.numberText;
import static earthworks.authoring.Ground.covers;
import static earthworks.authoring.Ground.name;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Traces absolute terrace levels before pinning their flats for the common grade solve.
final class Terraces {
  /// Trace window implied by the declaration's shape and axis choices.
  private enum TraceMode {
    CONTOUR,
    PARALLEL_TO_X,
    PARALLEL_TO_Z
  }

  private static final Member SHAPE =
      Member.optional(Member.choice(name("shape"), "contour", "axis"));

  // Kept ground is not a sample, band member, or route for a ramp.
  private static final int HELD_OUT = Integer.MIN_VALUE;
  final Ground surveyedGround;
  private final Grade grade;
  final Box box;
  final String terraceName;
  private final int terraceRow;
  final int elevationStep;
  private final String roundedHeightLabel;
  private final int minPatchWidth;
  final int xColumnCount;
  final int zColumnCount;
  // Local arrays and masks use offsetX * zColumnCount + offsetZ, relative to the box minimum.
  // This map translates that grid to Ground's survey column index.
  final int[] surveyColumnByLocalIndex;
  // Starts with the captured candidate heights, then holds quantized (and possibly merged) bands.
  final int[] bandTopY;
  // Each sequential flood reuses this storage; its visited local columns occupy [0, tail).
  final int[] localColumnQueue;
  // Rounded window means before quantization, used to test whether the hill leaves room for flats.
  private final int[] smoothedTopY;
  private final Rational slope;
  // Drawn crests must be pinned; only those marked as retaining faces sever the downhill joins.
  final BitSet drawnCrest = new BitSet();
  final BitSet retainingFace = new BitSet();

  /// Traces and merges each region before applying drawn replacements and pinning any flat.
  static void apply(Problem problem, Element element, Ground ground, Grade grade, int[] surface) {
    Name terraceMember = name("terraces");
    Name edgeMember = name("edges");
    int count = element.has(terraceMember) ? element.count(terraceMember) : 0;
    int lines = element.has(edgeMember) ? element.count(edgeMember) : 0;
    if (count == 0 && lines == 0) {
      return;
    }

    long defaultSmooth = element.setting(SiteDefaults.EDGE_SMOOTH).integerOrDefault();
    var regions = new ArrayList<Terraces>();
    var claimed = new BitSet(ground.columnCount);
    for (int i = 0; i < count; i++) {
      String terraceName = "Terrace " + (i + 1);
      var spec = element.record(terraceMember, i);
      var declaration = Declaration.read(spec, defaultSmooth, terraceName, ground, i);
      var region = new Terraces(ground, grade, declaration, terraceName, i);
      region.captureRegion(surface, claimed, declaration);
      region.trace(declaration.smoothingWidth(), declaration.mode());
      region.mergeNarrowBands();
      regions.add(region);
    }

    for (int i = 0; i < lines; i++) {
      Element edge = problem.named(element.element(edgeMember, i));
      applyEdge(regions, edge, ground, i);
    }

    // A failed width check must leave every terrace's candidate heights and pins unpublished.
    var ramps = new ArrayList<int[]>(count);
    for (var region : regions) {
      ramps.add(region.prepareRamps());
    }
    for (int i = 0; i < count; i++) {
      regions.get(i).pinFlats(surface, ramps.get(i));
    }
  }

  /// Looks up a drawn edge by its first point; rasterization checks all remaining columns.
  private static void applyEdge(List<Terraces> regions, Element edge, Ground ground, int edgeRow) {
    List<Position> points;
    try {
      points = edge.positions(name("points"));
    } catch (IllegalArgumentException _) {
      throw invalidEdge(edge, ground.bounds, "Crest points").at(ground.subject("edges", edgeRow));
    }
    if (points.size() < 2) {
      var refusal =
          new Refusal(
              "Crest points on '"
                  + edge.name().text()
                  + "' need at least two points; found "
                  + points.size()
                  + ".",
              ground.bounds);
      var crestPoints = new StopSubject(edge.name(), name("points"));
      throw attributePoints(refusal, edge, ground, edgeRow, crestPoints);
    }

    Position start = points.getFirst();
    for (var region : regions) {
      if (covers(region.box, start.x(), start.z())) {
        long declaredLevel;
        TerraceLine.Boundary boundary;
        try {
          declaredLevel = edge.integer(name("level"));
        } catch (IllegalArgumentException _) {
          throw invalidEdge(edge, region.box, "Crest level").at(ground.subject("edges", edgeRow));
        }
        try {
          boundary =
              edge.has(name("face"))
                  ? TerraceLine.Boundary.RETAINING_FACE
                  : TerraceLine.Boundary.GRADED_RAMP;
        } catch (IllegalArgumentException _) {
          throw invalidEdge(edge, region.box, "Retaining face")
              .at(ground.subject("edges", edgeRow));
        }

        String edgeName = "'" + edge.name().text() + "'";
        var crestLevel = new StopSubject(edge.name(), name("level"));
        int level =
            Ground.designInt("Crest level on " + edgeName, declaredLevel, region.box, crestLevel);
        var radii = CornerRadii.read(edge, points.size(), "Crest points", region.box);
        TerraceLine.replace(region, points, radii, level, boundary, crestLevel);
        return;
      }
    }
    var refusal =
        new Refusal(
            "The first of the Crest points on '"
                + edge.name().text()
                + "' (X "
                + start.x()
                + ", Z "
                + start.z()
                + ") is outside Terraces.",
            new Box(start, start));
    var firstPoint = new StopSubject(edge.name(), name("points"), 0);
    throw attributePoints(refusal, edge, ground, edgeRow, firstPoint);
  }

  /// An early point failure may have come from a different kind that also declares points.
  private static Refusal attributePoints(
      Refusal refusal, Element edge, Ground ground, int edgeRow, StopSubject points) {
    try {
      edge.has(name("face"));
      return refusal.at(points);
    } catch (IllegalArgumentException _) {
      return refusal.at(ground.subject("edges", edgeRow));
    }
  }

  /// Reports an invalid named reference at its terrace, or at the earthwork if no point is
  /// readable.
  private static Refusal invalidEdge(Element edge, Box where, String field) {
    return new Refusal(
        "Terrace edges must name a terrace edge. Could not read "
            + field
            + " on '"
            + edge.name().text()
            + "'.",
        where);
  }

  /// Validated terrace settings; an absent slope inherits the gentler site grade.
  private record Declaration(
      Box box,
      int elevationStep,
      int minPatchWidth,
      long smoothingWidth,
      Optional<Rational> edgeSlope,
      TraceMode mode) {
    /// Resolves inherited smoothing and validates dimensions before allocating the local grid.
    static Declaration read(
        RecordValue spec, long defaultSmooth, String terraceName, Ground ground, int row) {
      Box box = spec.box(name("box"));
      Rational step = spec.number(name("step"));
      Rational width = spec.number(name("min_width"));
      boolean validStep = isPositiveBlockCount(step);
      boolean validWidth = isPositiveBlockCount(width);
      if (!validStep || !validWidth) {
        String fields =
            validStep
                ? "Minimum flat width"
                : validWidth ? "Step height" : "Step height and Minimum flat width";
        StopSubject subject =
            validStep
                ? ground.subject("terraces", row, "min_width")
                : validWidth
                    ? ground.subject("terraces", row, "step")
                    : ground.subject("terraces", row);
        throw new Refusal(
                "Use a positive whole block count for "
                    + fields
                    + " in "
                    + terraceName
                    + ". The maximum is "
                    + Integer.MAX_VALUE
                    + " blocks. Step height is "
                    + numberText(step)
                    + " and Minimum flat width is "
                    + numberText(width)
                    + ".",
                box)
            .at(subject);
      }

      long smooth = smoothingWidth(spec, defaultSmooth, box, terraceName, ground, row);
      Optional<Rational> slope = edgeSlope(spec, box, terraceName, ground, row);
      return new Declaration(
          box,
          (int) step.numerator(),
          (int) width.numerator(),
          smooth,
          slope,
          traceMode(spec, box, terraceName, ground, row));
    }

    private static boolean isPositiveBlockCount(Rational count) {
      return count.denominator() == 1
          && count.numerator() > 0
          && count.numerator() <= Integer.MAX_VALUE;
    }

    /// A present zero turns off the filter rather than inheriting the site setting.
    private static long smoothingWidth(
        RecordValue spec, long siteWidth, Box box, String terraceName, Ground ground, int row) {
      Name edgeSmooth = name("edge_smooth");
      if (!spec.has(edgeSmooth)) {
        if (siteWidth < 0) {
          throw new Refusal(
              "Site Edge smoothing "
                  + siteWidth
                  + " cannot be negative. "
                  + terraceName
                  + " inherits that value.",
              box);
        }
        return siteWidth;
      }
      Rational width = spec.number(edgeSmooth);
      if (width.numerator() < 0 || width.denominator() != 1) {
        throw new Refusal(
                "Edge smoothing "
                    + numberText(width)
                    + " in "
                    + terraceName
                    + " must be zero or a positive whole column count.",
                box)
            .at(ground.subject("terraces", row, "edge_smooth"));
      }
      return width.numerator();
    }

    /// Each explicit slope has its own identity so neighboring terraces cannot join grade fronts.
    private static Optional<Rational> edgeSlope(
        RecordValue spec, Box box, String terraceName, Ground ground, int row) {
      Name edgeSlope = name("edge_slope");
      if (!spec.has(edgeSlope)) {
        return Optional.empty();
      }

      Rational slope = spec.number(edgeSlope);
      if (slope.numerator() <= 0) {
        throw new Refusal(
                "Terrace slope "
                    + numberText(slope)
                    + " in "
                    + terraceName
                    + " must be greater than zero.",
                box)
            .at(ground.subject("terraces", row, "edge_slope"));
      }
      return Optional.of(new Rational(slope.numerator(), slope.denominator()));
    }

    /// Decodes the paired schema choices once; contour smoothing is local in both directions.
    private static TraceMode traceMode(
        RecordValue spec, Box box, String terraceName, Ground ground, int row) {
      String shape = SHAPE.choices().get(spec.choiceOrDefault(SHAPE));
      Name axis = name("axis");
      if (shape.equals("axis")) {
        if (!spec.has(axis)) {
          throw new Refusal(
                  "Set Edge direction for "
                      + terraceName
                      + " when Terrace shape is Straight edges. Choose East to west or North to south.",
                  box)
              .at(ground.subject("terraces", row, "axis"));
        }
        return spec.choice(axis) == 0 ? TraceMode.PARALLEL_TO_X : TraceMode.PARALLEL_TO_Z;
      }
      if (spec.has(axis)) {
        String direction = spec.choice(axis) == 0 ? "East to west" : "North to south";
        throw new Refusal(
                "Edge direction "
                    + direction
                    + " must be blank when Terrace shape is Follow contours in "
                    + terraceName
                    + ".",
                box)
            .at(ground.subject("terraces", row, "axis"));
      }
      return TraceMode.CONTOUR;
    }
  }

  /// Allocates one rectangular grid for all phases of this terrace.
  private Terraces(
      Ground ground, Grade grade, Declaration declaration, String terraceName, int terraceRow) {
    surveyedGround = ground;
    this.grade = grade;
    this.terraceName = terraceName;
    this.terraceRow = terraceRow;
    box = declaration.box();
    elevationStep = declaration.elevationStep();
    roundedHeightLabel = "Y after rounding to Step height " + elevationStep + " in " + terraceName;
    minPatchWidth = declaration.minPatchWidth();
    Rational override = declaration.edgeSlope().orElse(null);
    slope = override != null ? override : gentlerSlope(grade.cutSlope, grade.fillSlope);

    // Every endpoint must be a survey coordinate. Widen the differences before multiplying
    // and check the rectangular footprint before allocating any work arrays.
    StopSubject boxSubject = subject("box");
    int minX = Ground.designInt("Box minimum X for " + terraceName, box.min().x(), box, boxSubject);
    int maxX = Ground.designInt("Box maximum X for " + terraceName, box.max().x(), box, boxSubject);
    int minZ = Ground.designInt("Box minimum Z for " + terraceName, box.min().z(), box, boxSubject);
    int maxZ = Ground.designInt("Box maximum Z for " + terraceName, box.max().z(), box, boxSubject);
    xColumnCount =
        Ground.designInt(
            "Box width along X in columns for " + terraceName,
            (long) maxX - minX + 1,
            box,
            boxSubject);
    zColumnCount =
        Ground.designInt(
            "Box width along Z in columns for " + terraceName,
            (long) maxZ - minZ + 1,
            box,
            boxSubject);
    long footprint = (long) xColumnCount * zColumnCount;
    if (footprint > ground.columnCount) {
      throw new Refusal(
              "The Box for "
                  + terraceName
                  + " covers "
                  + footprint
                  + " columns, but Areas cover only "
                  + ground.columnCount
                  + ".",
              box)
          .at(boxSubject);
    }

    int size = (int) footprint;
    surveyColumnByLocalIndex = new int[size];
    bandTopY = new int[size];
    localColumnQueue = new int[size];
    smoothedTopY = new int[size];
  }

  private StopSubject subject(String field) {
    return surveyedGround.subject("terraces", terraceRow, field);
  }

  /// Uses the more restrictive site grade for a ramp unless the terrace declares its own.
  private static Rational gentlerSlope(Rational cut, Rational fill) {
    var cutWeight =
        BigInteger.valueOf(cut.numerator()).multiply(BigInteger.valueOf(fill.denominator()));
    var fillWeight =
        BigInteger.valueOf(fill.numerator()).multiply(BigInteger.valueOf(cut.denominator()));
    return cutWeight.compareTo(fillWeight) < 0 ? cut : fill;
  }

  /// Maps the local grid to the survey, excluding kept columns from all terrace calculations.
  private void captureRegion(int[] surface, BitSet claimed, Declaration declaration) {
    boolean overridesSiteGrade = declaration.edgeSlope().isPresent();
    if (overridesSiteGrade) {
      grade.terraceSlopeRows.put(slope, terraceRow);
    }
    for (int localColumn = 0; localColumn < surveyColumnByLocalIndex.length; localColumn++) {
      long x = box.min().x() + localColumn / zColumnCount;
      long z = box.min().z() + localColumn % zColumnCount;
      int surveyColumn = surveyedGround.at(x, z);
      if (surveyColumn < 0) {
        throw new Refusal(
                "The Box for "
                    + terraceName
                    + " extends outside Areas at X "
                    + x
                    + ", Z "
                    + z
                    + ".",
                box)
            .at(subject("box"));
      }
      if (claimed.get(surveyColumn)) {
        throw surveyedGround
            .stop(
                "The Box for " + terraceName + " overlaps a Box in an earlier terrace.",
                surveyColumn,
                surface[surveyColumn])
            .at(subject("box"));
      }
      claimed.set(surveyColumn);
      surveyColumnByLocalIndex[localColumn] = surveyColumn;
      bandTopY[localColumn] = surveyedGround.kept[surveyColumn] ? HELD_OUT : surface[surveyColumn];
      if (overridesSiteGrade && !surveyedGround.kept[surveyColumn]) {
        grade.overrideTerraceSlope(surveyColumn, slope);
      }
    }
  }

  /// Resolves a cardinal neighbour on the local grid without crossing a row or box boundary.
  int neighbour(int localColumn, int direction) {
    return switch (direction) {
      case 0 -> localColumn >= zColumnCount ? localColumn - zColumnCount : -1;
      case 1 ->
          localColumn + zColumnCount < surveyColumnByLocalIndex.length
              ? localColumn + zColumnCount
              : -1;
      case 2 -> localColumn % zColumnCount > 0 ? localColumn - 1 : -1;
      default -> localColumn % zColumnCount < zColumnCount - 1 ? localColumn + 1 : -1;
    };
  }

  int localColumnAt(long x, long z) {
    return covers(box, x, z)
        ? Math.toIntExact((x - box.min().x()) * zColumnCount + z - box.min().z())
        : -1;
  }

  /// Rounds local averages to a multiple of the step without rescaling the hill.
  private void trace(long smoothingWidth, TraceMode mode) {
    int radius =
        Math.toIntExact(Math.min(smoothingWidth / 2, Math.max(xColumnCount, zColumnCount)));
    int extent =
        Ground.designInt(
            "The number of columns needed to average heights in the Box for " + terraceName,
            (xColumnCount + 1L) * (zColumnCount + 1L),
            box,
            subject("box"));
    int stride = zColumnCount + 1;
    long[] sums = new long[extent];
    int[] counts = new int[extent];
    sumSurface(stride, sums, counts);

    for (int x = 0; x < xColumnCount; x++) {
      for (int z = 0; z < zColumnCount; z++) {
        int localColumn = x * zColumnCount + z;
        if (bandTopY[localColumn] == HELD_OUT) {
          continue;
        }
        // An axis-aligned crest averages a full strip parallel to that axis.
        int minX = mode == TraceMode.PARALLEL_TO_X ? 0 : Math.max(0, x - radius);
        int maxX =
            mode == TraceMode.PARALLEL_TO_X ? xColumnCount : Math.min(xColumnCount, x + radius + 1);
        int minZ = mode == TraceMode.PARALLEL_TO_Z ? 0 : Math.max(0, z - radius);
        int maxZ =
            mode == TraceMode.PARALLEL_TO_Z ? zColumnCount : Math.min(zColumnCount, z + radius + 1);
        int minXMinZ = minX * stride + minZ;
        int minXMaxZ = minX * stride + maxZ;
        int maxXMinZ = maxX * stride + minZ;
        int maxXMaxZ = maxX * stride + maxZ;
        quantizeWindow(localColumn, sums, counts, minXMinZ, minXMaxZ, maxXMinZ, maxXMaxZ);
      }
    }
  }

  /// Removes the two outside strips and restores their double-subtracted corner. The center column
  /// participates, so the window contains at least one sample even beside kept ground.
  private void quantizeWindow(
      int localColumn,
      long[] sums,
      int[] counts,
      int minXMinZ,
      int minXMaxZ,
      int maxXMinZ,
      int maxXMaxZ) {
    long total = sums[maxXMaxZ] - sums[maxXMinZ] - sums[minXMaxZ] + sums[minXMinZ];
    long samples = counts[maxXMaxZ] - counts[maxXMinZ] - counts[minXMaxZ] + counts[minXMinZ];
    smoothedTopY[localColumn] = Math.toIntExact(Math.floorDiv(total + samples / 2, samples));

    long quantum = samples * elevationStep;
    long roundedBandY = Math.floorDiv(total + quantum / 2, quantum) * elevationStep;
    try {
      bandTopY[localColumn] = Ground.designInt(roundedHeightLabel, roundedBandY, box);
    } catch (Refusal refused) {
      throw refused.at(subject("step"));
    }
  }

  /// Prefix sums give a window's elevation and count in constant time, ignoring kept ground.
  private void sumSurface(int stride, long[] sums, int[] counts) {
    for (int x = 0; x < xColumnCount; x++) {
      long rowSum = 0;
      int rowCount = 0;
      for (int z = 0; z < zColumnCount; z++) {
        int localColumn = x * zColumnCount + z;
        if (bandTopY[localColumn] != HELD_OUT) {
          rowSum += bandTopY[localColumn];
          rowCount++;
        }
        int corner = (x + 1) * stride + z + 1;
        sums[corner] = sums[corner - stride] + rowSum;
        counts[corner] = counts[corner - stride] + rowCount;
      }
    }
  }

  /// Restarts after each merge because the patch's new neighbours change both width and votes.
  private void mergeNarrowBands() {
    int[] squares = new int[bandTopY.length];
    var seen = new BitSet(bandTopY.length);
    do {
      measureSquares(bandTopY, squares);
      seen.clear();
    } while (mergeFirstNarrowBand(squares, seen));
  }

  /// Measures the largest square ending at each column that stays at one band height. A ramp column
  /// or a kept column contributes zero, so a square cannot cross either.
  private void measureSquares(int[] candidateTopY, int[] squares) {
    for (int i = 0; i < bandTopY.length; i++) {
      int y = bandTopY[i];
      if (y == HELD_OUT || candidateTopY[i] != y) {
        squares[i] = 0;
        continue;
      }
      int x = i / zColumnCount;
      int z = i % zColumnCount;
      boolean sameCorners =
          x > 0
              && z > 0
              && bandTopY[i - 1] == y
              && bandTopY[i - zColumnCount] == y
              && bandTopY[i - zColumnCount - 1] == y;
      squares[i] =
          sameCorners
              ? 1
                  + Math.min(
                      squares[i - 1],
                      Math.min(squares[i - zColumnCount], squares[i - zColumnCount - 1]))
              : 1;
    }
  }

  /// Finds the first patch too narrow for a flat and merges it into a neighbouring band.
  private boolean mergeFirstNarrowBand(int[] squares, BitSet seen) {
    for (int start = 0; start < bandTopY.length; start++) {
      if (bandTopY[start] == HELD_OUT || seen.get(start)) {
        continue;
      }
      int count = collectPatch(seen, start);
      if (patchWidth(squares, count) >= minPatchWidth) {
        continue;
      }
      int y = bandTopY[start];
      var sharedEdges = sharedBandEdges(y, count);
      if (sharedEdges.isEmpty()) {
        continue;
      }

      int replacement = mergeLevel(y, sharedEdges);
      for (int i = 0; i < count; i++) {
        bandTopY[localColumnQueue[i]] = replacement;
      }
      return true;
    }
    return false;
  }

  /// Collects an equal-height cardinal patch in the reusable queue. Pre-marking ramp columns lets
  /// the same flood resolve the flats left inside a band.
  private int collectPatch(BitSet seen, int start) {
    int y = bandTopY[start];
    int count = 1;
    localColumnQueue[0] = start;
    seen.set(start);

    for (int head = 0; head < count; head++) {
      int column = localColumnQueue[head];
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = neighbour(column, direction);
        if (adjacent >= 0 && bandTopY[adjacent] == y && !seen.get(adjacent)) {
          seen.set(adjacent);
          localColumnQueue[count++] = adjacent;
        }
      }
    }
    return count;
  }

  /// Width is the side of the largest square wholly contained in this patch.
  private int patchWidth(int[] squares, int count) {
    int width = 0;
    for (int i = 0; i < count; i++) {
      width = Math.max(width, squares[localColumnQueue[i]]);
    }
    return width;
  }

  /// Counts edges shared with each neighbouring height so a narrow band can choose where to merge.
  private TreeMap<Integer, Integer> sharedBandEdges(int y, int count) {
    var sharedEdges = new TreeMap<Integer, Integer>();
    for (int i = 0; i < count; i++) {
      int column = localColumnQueue[i];
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = neighbour(column, direction);
        if (adjacent >= 0 && bandTopY[adjacent] != HELD_OUT && bandTopY[adjacent] != y) {
          sharedEdges.merge(bandTopY[adjacent], 1, Integer::sum);
        }
      }
    }
    return sharedEdges;
  }

  /// Prefers the nearest level, then the longest shared edge, then the lower level.
  private static int mergeLevel(int y, TreeMap<Integer, Integer> sharedEdges) {
    int best = sharedEdges.firstKey();
    for (var edge : sharedEdges.entrySet()) {
      int candidate = edge.getKey();
      long change = Math.abs((long) y - candidate);
      long bestChange = Math.abs((long) y - best);
      if (change < bestChange
          || change == bestChange
              && edge.getValue() > Objects.requireNonNull(sharedEdges.get(best))) {
        best = candidate;
      }
    }
    return best;
  }

  /// Measures the smoothed hill before quantization: merging levels must not hide a steep run. If
  /// even the average equals the ramp grade, the whole run is needed for the climb and not a single
  /// column remains for a flat.
  private void checkAverage(int direction) {
    long rise = 0;
    long run = 0;
    long steepest = 0;
    for (int start = 0; start < bandTopY.length; start++) {
      int previous = neighbour(start, direction ^ 1);
      if (bandTopY[start] == HELD_OUT
          || previous >= 0
              && bandTopY[previous] != HELD_OUT
              && grade.linked(
                  surveyColumnByLocalIndex[start],
                  surveyColumnByLocalIndex[previous],
                  direction ^ 1)) {
        continue;
      }
      int last = start;
      for (int adjacent = neighbour(last, direction);
          adjacent >= 0
              && bandTopY[adjacent] != HELD_OUT
              && grade.linked(
                  surveyColumnByLocalIndex[last], surveyColumnByLocalIndex[adjacent], direction);
          adjacent = neighbour(last, direction)) {
        steepest = Math.max(steepest, Math.abs((long) smoothedTopY[last] - smoothedTopY[adjacent]));
        run++;
        last = adjacent;
      }
      rise += Math.abs((long) smoothedTopY[start] - smoothedTopY[last]);
    }
    if (rise > 0) {
      var hillRise = BigInteger.valueOf(rise).multiply(BigInteger.valueOf(slope.denominator()));
      var rampRise = BigInteger.valueOf(run).multiply(BigInteger.valueOf(slope.numerator()));
      if (hillRise.compareTo(rampRise) >= 0) {
        throw tooSteep(Math.max(elevationStep, steepest + 1));
      }
    }
  }

  /// Locates a hill with no room for a flat and recommends a single-column rise that leaves room.
  private Refusal tooSteep(long fit) {
    return new Refusal(
            "The ground is too steep to leave a flat in "
                + terraceName
                + " at a Terrace slope of "
                + numberText(slope)
                + ". Try a Terrace slope of "
                + fit
                + " or use a Retaining face.",
            box)
        .at(subject("edge_slope"));
  }

  /// Insets the lower flats, except where a face severs the join, and checks their surviving width.
  private int[] prepareRamps() {
    var crests = collectCrests();
    checkAverage(1);
    checkAverage(3);

    int[] distance = new int[bandTopY.length];
    int[] ramp = bandTopY.clone();
    for (var crest : crests.entrySet()) {
      insetRamp(crest.getKey(), crest.getValue(), distance, ramp);
    }

    requireRemainingFlats(ramp);
    // Crest distances are no longer needed, so the same grid can hold the square sizes.
    requireFlatWidths(ramp, distance);
    return ramp;
  }

  /// Groups crests by elevation for multi-source fronts and records wall faces in place.
  private TreeMap<Integer, List<Integer>> collectCrests() {
    var crests = new TreeMap<Integer, List<Integer>>();
    for (int i = 0; i < bandTopY.length; i++) {
      if (bandTopY[i] == HELD_OUT) {
        continue;
      }
      boolean crest = false;
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = neighbour(i, direction);
        if (adjacent < 0 || bandTopY[adjacent] == HELD_OUT || bandTopY[adjacent] >= bandTopY[i]) {
          continue;
        }
        if (retainingFace.get(i)) {
          grade.addFace(surveyColumnByLocalIndex[i], direction);
        } else {
          crest = true;
        }
      }
      if (crest) {
        crests.computeIfAbsent(bandTopY[i], _ -> new ArrayList<>()).add(i);
      }
    }
    return crests;
  }

  /// Extends each crest into lower bands until the floored drop reaches their flat height.
  private void insetRamp(int crest, List<Integer> seeds, int[] distance, int[] ramp) {
    Arrays.fill(distance, -1);
    int tail = 0;
    for (int seed : seeds) {
      localColumnQueue[tail++] = seed;
      distance[seed] = 0;
    }
    for (int head = 0; head < tail; head++) {
      int localColumn = localColumnQueue[head];
      int run = distance[localColumn];
      long drop = floorRise(run);
      int target = (int) Math.max(bandTopY[localColumn], crest - drop);
      ramp[localColumn] = Math.max(ramp[localColumn], target);
      if (run > 0 && target == bandTopY[localColumn]) {
        continue;
      }

      for (int direction = 0; direction < 4; direction++) {
        int adjacent = neighbour(localColumn, direction);
        if (adjacent < 0
            || distance[adjacent] >= 0
            || bandTopY[adjacent] == HELD_OUT
            || bandTopY[adjacent] >= crest
            || !grade.linked(
                surveyColumnByLocalIndex[localColumn],
                surveyColumnByLocalIndex[adjacent],
                direction)) {
          continue;
        }
        distance[adjacent] = run + 1;
        localColumnQueue[tail++] = adjacent;
      }
    }
  }

  /// A ramp that consumes an entire band still stops at the slope that caused it.
  private void requireRemainingFlats(int[] ramp) {
    var seen = new BitSet(bandTopY.length);
    for (int start = 0; start < bandTopY.length; start++) {
      if (bandTopY[start] == HELD_OUT || seen.get(start) || ramp[start] == bandTopY[start]) {
        continue;
      }
      int count = collectPatch(seen, start);
      requireFlatInBand(ramp, bandTopY[start], count);
    }
  }

  /// If every column became ramp, use the highest adjoining band to explain the required rise.
  private void requireFlatInBand(int[] ramp, int y, int count) {
    int higher = y;
    for (int i = 0; i < count; i++) {
      int localColumn = localColumnQueue[i];
      if (ramp[localColumn] == y) {
        return;
      }
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = neighbour(localColumn, direction);
        if (adjacent >= 0) {
          higher = Math.max(higher, bandTopY[adjacent]);
        }
      }
    }
    if (higher > y) {
      throw tooSteep((long) higher - y);
    }
  }

  /// Measures each surviving flat independently, since an inset ramp can divide a single band. A
  /// crest pin on a ramp is still a pin, but contributes no flat area there.
  private void requireFlatWidths(int[] ramp, int[] squares) {
    measureSquares(ramp, squares);
    var seen = new BitSet(bandTopY.length);
    for (int i = 0; i < squares.length; i++) {
      if (squares[i] == 0) {
        seen.set(i);
      }
    }
    for (int start = seen.nextClearBit(0);
        start < squares.length;
        start = seen.nextClearBit(start + 1)) {
      int count = collectPatch(seen, start);
      int width = patchWidth(squares, count);
      if (width < minPatchWidth) {
        throw narrowFlat(start, width);
      }
    }
  }

  /// Locates the first column of the undersized flat and reports its largest contained square.
  private Refusal narrowFlat(int start, int width) {
    int y = bandTopY[start];
    return surveyedGround
        .stop(
            "The flat at Y "
                + y
                + " in "
                + terraceName
                + " fits a square of at most "
                + width
                + " by "
                + width
                + " blocks. Minimum flat width is "
                + minPatchWidth
                + " blocks.",
            surveyColumnByLocalIndex[start],
            y)
        .at(subject("min_width"));
  }

  /// Publishes the validated ramps and pins in band order.
  private void pinFlats(int[] surface, int[] ramp) {
    var seen = new BitSet(bandTopY.length);
    for (int start = 0; start < bandTopY.length; start++) {
      if (bandTopY[start] == HELD_OUT || seen.get(start)) {
        continue;
      }
      int count = collectPatch(seen, start);
      for (int i = 0; i < count; i++) {
        applyRampOrPin(surface, ramp, localColumnQueue[i]);
      }
    }
  }

  /// Applies the ramp unless intact ground is held. Drawn crests and movable flats must remain at
  /// band height through grading; unpinned ramp heights are only candidates.
  private void applyRampOrPin(int[] surface, int[] ramp, int localColumn) {
    int surveyColumn = surveyColumnByLocalIndex[localColumn];
    boolean flat = ramp[localColumn] == bandTopY[localColumn];
    if (!grade.holdIntactHeight[surveyColumn]) {
      surface[surveyColumn] = ramp[localColumn];
    }
    if (drawnCrest.get(localColumn) || !grade.holdIntactHeight[surveyColumn] && flat) {
      String heightLabel = drawnCrest.get(localColumn) ? "Crest level " : "The flat height Y ";
      try {
        grade.pin(
            surveyColumn, bandTopY[localColumn], 0, grade.faceMask[surveyColumn], heightLabel);
        if (!grade.holdIntactHeight[surveyColumn]) grade.terracePins.set(surveyColumn);
      } catch (Refusal refused) {
        throw refused
            .withReason(refused.getMessage() + " The affected ground is in " + terraceName + ".")
            .at(surveyedGround.subject("terraces", terraceRow));
      }
    }
  }

  /// Computes the exact whole-block drop without overflowing the numerator product.
  private long floorRise(int distance) {
    if (distance == 0) {
      return 0;
    }
    long numerator = slope.numerator();
    long denominator = slope.denominator();
    return numerator <= Long.MAX_VALUE / distance
        ? (long) distance * numerator / denominator
        : BigInteger.valueOf(distance)
            .multiply(BigInteger.valueOf(numerator))
            .divide(BigInteger.valueOf(denominator))
            .min(BigInteger.valueOf(Integer.MAX_VALUE))
            .longValueExact();
  }
}
