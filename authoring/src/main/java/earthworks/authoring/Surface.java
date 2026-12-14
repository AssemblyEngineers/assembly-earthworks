package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import earthworks.authoring.Ground.Refusal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.OptionalInt;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;

/// Prepares the terrain candidate before pins and grade limits constrain its final shape.
final class Surface {
  private Surface() {}

  /// Interpolates across damaged ground using only opposing trusted samples.
  ///
  /// May return the input unchanged; take ownership before applying mutable landforms.
  static int[] repair(Ground ground, String earthworkName, List<Box> boxes, int[] before) {
    if (boxes.isEmpty()) {
      return before;
    }

    var masked = new boolean[ground.columnCount];
    for (Box box : boxes) {
      for (int i = 0; i < ground.columnCount; i++) {
        if (ground.in(box, i)) {
          masked[i] = true;
        }
      }
    }

    var result = before.clone();
    for (int i = 0; i < ground.columnCount; i++) {
      if (masked[i]) {
        result[i] = interpolate(ground, earthworkName, boxes, masked, before, i);
      }
    }
    return result;
  }

  /// Averages the available cardinal-axis predictions, rounding each prediction to a block.
  private static int interpolate(
      Ground ground,
      String earthworkName,
      List<Box> boxes,
      boolean[] masked,
      int[] before,
      int column) {
    long predictions = 0;
    int axes = 0;
    for (int axis = 0; axis < 4; axis += 2) {
      int negative = column;
      int positive = column;
      int negativeDistance = 0;
      int positiveDistance = 0;
      while (negative >= 0 && masked[negative]) {
        negative = ground.neighbour[negative][axis];
        negativeDistance++;
      }
      while (positive >= 0 && masked[positive]) {
        positive = ground.neighbour[positive][axis + 1];
        positiveDistance++;
      }

      if (negative >= 0 && positive >= 0) {
        int span = negativeDistance + positiveDistance;
        long weighted =
            (long) before[negative] * positiveDistance + (long) before[positive] * negativeDistance;
        predictions += Math.floorDiv(weighted + span / 2, span);
        axes++;
      }
    }
    if (axes == 0) {
      // Every masked column has at least one Repair area; name the first one in declaration order.
      int area = 0;
      while (!ground.in(boxes.get(area), column)) {
        area++;
      }
      throw ground
          .stop(
              "The ground inside the Box for Repair area "
                  + (area + 1)
                  + " in "
                  + earthworkName
                  + " needs undamaged ground on two opposite sides.",
              column,
              before[column])
          .at(ground.subject("repair", area, "box"));
    }
    return Math.toIntExact(Math.floorDiv(predictions + axes / 2, axes));
  }

  /// Takes a median from the frozen candidate, excluding detached terrain.
  ///
  /// May return the input unchanged; take ownership before applying mutable landforms.
  static int[] smooth(Ground ground, Element earthwork, int[] before) {
    var member = name("smooth");
    if (!earthwork.has(member)) {
      return before;
    }

    var result = before.clone();
    var samples = new int[ground.columnCount];
    int[] grounded = connectedSurface(ground);
    for (int n = 0; n < earthwork.count(member); n++) {
      var spec = earthwork.record(member, n);
      Box box = spec.box(name("box"));
      long radius = spec.integer(name("radius"));
      if (radius < 1 || radius > Integer.MAX_VALUE) {
        throw new Refusal(
                "Smoothing radius "
                    + radius
                    + " blocks for Smoothing area "
                    + (n + 1)
                    + " in "
                    + earthwork.name().text()
                    + " is outside the supported range. Choose 1 to "
                    + Integer.MAX_VALUE
                    + " blocks.",
                box)
            .at(ground.subject("smooth", n, "radius"));
      }

      for (int i = 0; i < ground.columnCount; i++) {
        if (!ground.in(box, i)) {
          continue;
        }
        int used = collectSamples(ground, before, grounded, samples, i, radius);
        Arrays.sort(samples, 0, used);
        result[i] = samples[used / 2];
        if (grounded[i] < ground.intactTopY[i]) {
          result[i] = Math.min(result[i], grounded[i]);
        }
      }
    }
    return result;
  }

  /// Fills the reusable sample buffer from a square window clipped to the surveyed bounds.
  ///
  /// The center contributes a sample, so a window clipped to a single column still has a median.
  private static int collectSamples(
      Ground ground, int[] before, int[] grounded, int[] samples, int column, long radius) {
    long minX = Math.max(ground.bounds.min().x(), ground.worldX[column] - radius);
    long maxX = Math.min(ground.bounds.max().x(), ground.worldX[column] + radius);
    long minZ = Math.max(ground.bounds.min().z(), ground.worldZ[column] - radius);
    long maxZ = Math.min(ground.bounds.max().z(), ground.worldZ[column] + radius);
    int used = 0;
    for (long x = minX; x <= maxX; x++) {
      for (long z = minZ; z <= maxZ; z++) {
        int sample = ground.at(x, z);
        if (sample >= 0) {
          samples[used++] =
              grounded[sample] == ground.intactTopY[sample]
                  ? before[sample]
                  : Math.min(before[sample], grounded[sample]);
        }
      }
    }
    return used;
  }

  /// Six-face connectivity distinguishes detached terrain from an intact cave roof.
  private static int[] connectedSurface(Ground ground) {
    int columnHeight = ground.cells[0].length;
    int total = Math.multiplyExact(columnHeight, ground.columnCount);
    // The queue and bitset index cellId = column * columnHeight + yOffset.
    var seen = new BitSet(total);
    int[] queue = new int[total];
    int tail = seedConnectedSurface(ground, columnHeight, seen, queue);

    int[] connectedTopY = new int[ground.columnCount];
    Arrays.fill(connectedTopY, ground.minY);
    for (int head = 0; head < tail; head++) {
      int cellId = queue[head];
      int column = cellId / columnHeight;
      int yOffset = cellId % columnHeight;
      connectedTopY[column] = Math.max(connectedTopY[column], ground.minY + yOffset);

      for (int direction = 0; direction < 6; direction++) {
        int adjacent = direction < 4 ? ground.neighbour[column][direction] : column;
        int adjacentYOffset = direction == 4 ? yOffset - 1 : direction == 5 ? yOffset + 1 : yOffset;
        if (adjacent < 0 || adjacentYOffset < 0 || adjacentYOffset >= columnHeight) {
          continue;
        }
        int adjacentCellId = adjacent * columnHeight + adjacentYOffset;
        if (!seen.get(adjacentCellId)
            && ground.natural.contains(ground.cells[adjacent][adjacentYOffset])) {
          seen.set(adjacentCellId);
          queue[tail++] = adjacentCellId;
        }
      }
    }
    return connectedTopY;
  }

  /// Treats natural solids touching the bottom or sides as backed by ground beyond the survey.
  private static int seedConnectedSurface(
      Ground ground, int columnHeight, BitSet seen, int[] queue) {
    int tail = 0;
    for (int column = 0; column < ground.columnCount; column++) {
      int topYOffset = ground.boundary[column] ? ground.intactTopY[column] - ground.minY : 0;
      for (int yOffset = 0; yOffset <= topYOffset; yOffset++) {
        if (ground.natural.contains(ground.cells[column][yOffset])) {
          int cellId = column * columnHeight + yOffset;
          seen.set(cellId);
          queue[tail++] = cellId;
        }
      }
    }
    return tail;
  }

  /// Distinguishes closed outlines from line crests and excavation from built-up terrain.
  private enum LandformShape {
    HILL,
    RIDGE,
    BOWL,
    VALLEY;

    boolean hasOutline() {
      return this == HILL || this == BOWL;
    }

    boolean excavates() {
      return this == BOWL || this == VALLEY;
    }

    String label() {
      return switch (this) {
        case HILL -> "Hill";
        case RIDGE -> "Ridge";
        case BOWL -> "Bowl";
        case VALLEY -> "Valley";
      };
    }
  }

  /// Holds decoded geometry, the radius of each point of a ridge or valley's line, vertical rise
  /// and the optional minimum bowl elevation.
  private record LandformSpec(
      LandformShape shape,
      List<Position> points,
      List<Long> radii,
      int requestedRise,
      int width,
      OptionalInt floorY) {}

  /// Applies a grade-limited displacement based on whole-block distance to a crest or outline.
  static void landform(Ground ground, Element form, int fitRow, int[] surface, Grade rule) {
    String formName = form.name().text();
    LandformSpec spec;
    try {
      spec = readLandform(form, formName, ground.bounds);
    } catch (IllegalArgumentException unsupportedFit) {
      throw new Refusal(
              "Could not read the settings for "
                  + formName
                  + " in Landforms to fit. "
                  + unsupportedFit.getMessage(),
              ground.bounds)
          .at(ground.subject("fits", fitRow));
    }

    int[] weights =
        spec.shape.hasOutline()
            ? outlineWeights(ground, form, surface, spec)
            : lineWeights(ground, form, spec);
    int peak = 0;
    for (int weight : weights) {
      peak = Math.max(peak, weight);
    }
    if (peak == 0) {
      throw new Refusal(
              "Landform points for " + formName + " do not cover any ground inside Areas.",
              ground.bounds)
          .at(new StopSubject(form.name(), name("points")));
    }

    // An outline normalizes interior distance by the deepest surveyed sample. A ridge or
    // valley fades from its centerline to zero at the declared width, even if no centerline
    // column was sampled. Bowls and valleys use cut grade; hills and ridges use fill grade.
    int availableRun = spec.shape.hasOutline() ? peak : spec.width;
    var slope = spec.shape.excavates() ? rule.cutSlope : rule.fillSlope;
    if (!rule.allows(spec.requestedRise, availableRun, slope)) {
      throw new Refusal(
              "Rise or depth "
                  + spec.requestedRise
                  + " blocks for "
                  + formName
                  + " with Landform shape "
                  + spec.shape.label()
                  + " is too large for "
                  + (spec.shape.excavates() ? "Cut slope " : "Fill slope ")
                  + slope.numerator()
                  + "/"
                  + slope.denominator()
                  + " over "
                  + availableRun
                  + " available columns.",
              ground.bounds)
          .at(new StopSubject(form.name(), name("height")));
    }

    applyDisplacements(ground, form, surface, spec, weights, availableRun);
  }

  /// Weighs each column inside a hill or bowl outline by its whole-block distance to the outline.
  private static int[] outlineWeights(
      Ground ground, Element form, int[] surface, LandformSpec spec) {
    int[] weights = new int[ground.columnCount];
    for (int i = 0; i < ground.columnCount; i++) {
      try {
        weights[i] = outlineWeight(spec, ground.worldX[i], ground.worldZ[i]);
      } catch (ArithmeticException outsideGeometryRange) {
        throw ground
            .stop(
                "Landform points for "
                    + form.name().text()
                    + " span too far for Landform shape "
                    + spec.shape.label()
                    + ".",
                i,
                surface[i])
            .at(new StopSubject(form.name(), name("points")));
      }
    }
    return weights;
  }

  /// Weighs each column a ridge or valley's [Line], with its corner radii, reaches by `width -
  /// abs(across)`, the taper at the whole-cell offset of the line the column is on. Where offset
  /// lines reach one column, the band gives it the offset of least size, so the column takes its
  /// greatest weight.
  private static int[] lineWeights(Ground ground, Element form, LandformSpec spec) {
    List<BandCell> band;
    try {
      band = new Line(spec.points, spec.radii).reach(spec.width);
    } catch (IllegalArgumentException unfit) {
      throw new Refusal(
              "The line through Landform points for "
                  + form.name().text()
                  + (CornerRadii.rounds(spec.radii) ? " with its Corner radii" : "")
                  + " cannot be laid with Taper distance "
                  + spec.width
                  + " blocks for Landform shape "
                  + spec.shape.label()
                  + ".",
              ground.bounds)
          .at(
              new StopSubject(
                  form.name(),
                  CornerRadii.unfitMember(
                      spec.points, spec.radii, line -> line.reach(spec.width))));
    }

    int[] weights = new int[ground.columnCount];
    for (var cell : band) {
      int column = ground.at(cell.at().x(), cell.at().z());
      if (column >= 0) {
        weights[column] = (int) (spec.width - Math.abs(cell.across()));
      }
    }
    return weights;
  }

  /// Decodes the registered shape order and checks the geometry before sampling any columns.
  private static LandformSpec readLandform(Element form, String formName, Box bounds) {
    var shapeMember = name("shape");
    int choice = form.choice(shapeMember);
    var shape =
        switch (choice) {
          case 0 -> LandformShape.HILL;
          case 1 -> LandformShape.RIDGE;
          case 2 -> LandformShape.BOWL;
          case 3 -> LandformShape.VALLEY;
          default ->
              throw new Refusal(
                      "Landform shape choice " + choice + " for " + formName + " is not supported.",
                      bounds)
                  .at(new StopSubject(form.name(), shapeMember));
        };
    var heightMember = name("height");
    long rise = form.integer(heightMember);
    if (rise < 1 || rise > Integer.MAX_VALUE) {
      throw new Refusal(
              "Rise or depth "
                  + rise
                  + " blocks for "
                  + formName
                  + " is outside the supported range. Choose 1 to "
                  + Integer.MAX_VALUE
                  + " blocks.",
              bounds)
          .at(new StopSubject(form.name(), heightMember));
    }
    var pointsMember = name("points");
    List<Position> points = form.positions(pointsMember);
    int minimumPoints = shape.hasOutline() ? 3 : 2;
    if (points.size() < minimumPoints) {
      throw new Refusal(
              "Landform points for "
                  + formName
                  + " contain "
                  + points.size()
                  + " points. The Landform shape "
                  + shape.label()
                  + " needs at least "
                  + minimumPoints
                  + ".",
              bounds)
          .at(new StopSubject(form.name(), pointsMember));
    }

    int width = readWidth(form, formName, bounds, shape);
    OptionalInt floorY = readFloor(form, formName, bounds, shape);
    List<Long> radii;
    if (shape.hasOutline()) {
      CornerRadii.requireNone(form, "Landform shape " + shape.label(), bounds);
      radii = CornerRadii.sharp(points.size());
    } else {
      radii = CornerRadii.read(form, points.size(), "Landform points", bounds);
    }
    return new LandformSpec(shape, points, radii, (int) rise, width, floorY);
  }

  /// Requires a positive taper distance for a ridge or valley.
  private static int readWidth(Element form, String formName, Box bounds, LandformShape shape) {
    if (shape.hasOutline()) {
      return 0;
    }
    var member = name("width");
    boolean hasWidth = form.has(member);
    long declaredWidth = hasWidth ? form.integer(member) : 0;
    if (declaredWidth < 1 || declaredWidth > Integer.MAX_VALUE) {
      throw new Refusal(
              (hasWidth ? "Taper distance " + declaredWidth + " blocks" : "Taper distance")
                  + " for "
                  + formName
                  + (hasWidth
                      ? " is outside the supported range for Landform shape "
                      : " is required for Landform shape ")
                  + shape.label()
                  + ". Choose 1 to "
                  + Integer.MAX_VALUE
                  + " blocks.",
              bounds)
          .at(new StopSubject(form.name(), member));
    }
    return (int) declaredWidth;
  }

  /// Reads an optional bowl floor within the supported height range.
  private static OptionalInt readFloor(
      Element form, String formName, Box bounds, LandformShape shape) {
    var floorMember = name("floor");
    if (shape != LandformShape.BOWL || !form.has(floorMember)) {
      return OptionalInt.empty();
    }
    long declaredFloorY = form.integer(floorMember);
    if (declaredFloorY < Integer.MIN_VALUE || declaredFloorY > Integer.MAX_VALUE) {
      throw new Refusal(
              "Bowl floor Y "
                  + declaredFloorY
                  + " for "
                  + formName
                  + " is outside the supported height range. Choose Y "
                  + Integer.MIN_VALUE
                  + " to "
                  + Integer.MAX_VALUE
                  + ".",
              bounds)
          .at(new StopSubject(form.name(), floorMember));
    }
    return OptionalInt.of((int) declaredFloorY);
  }

  /// Applies rounded displacements in place; a bowl floor never raises the old surface.
  private static void applyDisplacements(
      Ground ground, Element form, int[] surface, LandformSpec spec, int[] weights, int run) {
    boolean excavates = spec.shape.excavates();
    for (int i = 0; i < weights.length; i++) {
      if (weights[i] <= 0) {
        continue;
      }
      int displacement = Math.toIntExact(((long) spec.requestedRise * weights[i] + run / 2) / run);
      long displacedY =
          excavates ? (long) surface[i] - displacement : (long) surface[i] + displacement;
      if (displacedY < Integer.MIN_VALUE || displacedY > Integer.MAX_VALUE) {
        throw ground
            .stop(
                "Rise or depth "
                    + spec.requestedRise
                    + " blocks for "
                    + form.name().text()
                    + " with Landform shape "
                    + spec.shape.label()
                    + " would move the ground outside the supported height range. The target would"
                    + " be Y "
                    + displacedY
                    + ".",
                i,
                surface[i])
            .at(new StopSubject(form.name(), name("height")));
      }
      int target = (int) displacedY;
      if (spec.floorY.isPresent()) {
        target = Math.min(surface[i], Math.max(target, spec.floorY.getAsInt()));
      }
      surface[i] = target;
    }
  }

  /// Accumulates ray crossings for a closed outline and the distance to its nearest edge.
  private static int outlineWeight(LandformSpec spec, long x, long z) {
    List<Position> points = spec.points;
    boolean inside = false;
    int distance = Integer.MAX_VALUE;
    for (int i = 0; i < points.size(); i++) {
      var start = points.get(i);
      var end = points.get((i + 1) % points.size());
      long dx = end.x() - start.x();
      long dz = end.z() - start.z();
      long offsetX = x - start.x();
      long offsetZ = z - start.z();
      long cross =
          Math.subtractExact(Math.multiplyExact(dx, offsetZ), Math.multiplyExact(dz, offsetX));
      if ((start.z() > z) != (end.z() > z) && ((cross > 0) == (dz > 0))) {
        inside = !inside;
      }
      distance = Math.min(distance, segmentDistance(dx, dz, offsetX, offsetZ, cross, end, x, z));
    }
    return inside ? distance : 0;
  }

  /// Measures to the perpendicular projection when it lies on the segment, or an endpoint.
  private static int segmentDistance(
      long dx, long dz, long offsetX, long offsetZ, long cross, Position end, long x, long z) {
    long lengthSquared = Math.addExact(Math.multiplyExact(dx, dx), Math.multiplyExact(dz, dz));
    long projection =
        Math.addExact(Math.multiplyExact(dx, offsetX), Math.multiplyExact(dz, offsetZ));
    BigInteger squared;
    if (projection <= 0 || projection >= lengthSquared) {
      if (projection > 0) {
        offsetX = x - end.x();
        offsetZ = z - end.z();
      }
      squared = BigInteger.valueOf(offsetX).pow(2).add(BigInteger.valueOf(offsetZ).pow(2));
    } else {
      squared = BigInteger.valueOf(cross).pow(2).divide(BigInteger.valueOf(lengthSquared));
    }
    return squared.sqrt().min(BigInteger.valueOf(Integer.MAX_VALUE)).intValue();
  }
}
