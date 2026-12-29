package earthworks.authoring;

import static earthworks.authoring.Ground.name;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.IntPredicate;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;

/// Grades a candidate surface against engineering pins, immovable ground and cardinal faces.
final class Grade {
  private static final IntPredicate ALL_COLUMNS = _ -> true;
  private static final Member SHORELINE =
      Member.optional(Member.choice(name("shoreline"), "hold", "change"));
  private static final Member CUT_SLOPE = Member.optional(name("cut_slope"), Member.Type.NUMBER);
  private static final Member FILL_SLOPE = Member.optional(name("fill_slope"), Member.Type.NUMBER);
  private static final Member BENCH_EVERY =
      Member.optional(name("bench_every"), Member.Type.INTEGER);
  private static final Member BENCH_WIDTH =
      Member.optional(name("bench_width"), Member.Type.INTEGER);

  // Every per-column slot uses the survey index defined by Ground. A pinnedTopY is meaningful
  // only with hasPin; a held column keeps its intactTopY. Clearance and bench interval are
  // vertical blocks; bench width and shore distances count cardinal columns. A shore distance
  // of -1 means no wet seed was reached within the hold and blend range. A null terrace slope
  // inherits the base grade; the same slope object identifies columns of one declared terrace.
  final Ground surveyedGround;
  final Element design;
  final Rational cutSlope;
  final Rational fillSlope;
  final int benchIntervalY;
  final int benchWidthColumns;
  final int[] pinnedTopY;
  final int[] clearanceAbove;
  final int[] faceMask;
  final boolean[] hasPin;
  final boolean[] holdIntactHeight;
  final long maxChange;
  final boolean[] isFittedFormation;
  // For water stops, an opening takes precedence over an unheld row, then a fitted row.
  private final Name[] fittedNames;
  final boolean[] hasUnheldRow;
  // An opening keeps the inclusive band openingFromY through openingToY of a fitted column clear.
  final boolean[] hasOpening;
  final int[] openingFromY;
  final int[] openingToY;
  @Nullable WaterBodies water;
  final Rational[] terraceSlopeByColumn;
  final Map<Rational, Integer> terraceSlopeRows = new IdentityHashMap<>();
  final BitSet terracePins = new BitSet(0);
  private boolean hasTerraceOverrides;

  /// The setting that asked for a pinned height, kept so a stop can name it and the direction to
  /// move it.
  record PinSource(String name, long level, StopSubject subject) {}

  /// The element's zero-based fit index, its name and the agreements between fitted rows.
  record Source(int fit, Name name, RowsGivingWay givingWay) {}

  final PinSource[] pinSource;
  final boolean changeShore;
  final int[] shoreDistanceColumns;
  final int shoreHold;
  final int shoreBlend;

  /// Reads the grade, holds intact boundaries and water, and then admits explicit pads.
  Grade(Ground ground, Element element) {
    surveyedGround = ground;
    design = element;
    cutSlope = positiveSlope(element, CUT_SLOPE, "Cut slope");
    fillSlope = positiveSlope(element, FILL_SLOPE, "Fill slope");
    benchIntervalY = bench(BENCH_EVERY, "Bench interval");
    benchWidthColumns = bench(BENCH_WIDTH, "Bench width");
    Name limit = name("max_change");
    maxChange = element.has(limit) ? element.integer(limit) : Long.MAX_VALUE;
    if (maxChange < 0) {
      throw new Refusal(
              "Height change limit cannot be negative. It is " + maxChange + ".",
              surveyedGround.bounds)
          .at(surveyedGround.subject("max_change"));
    }

    pinnedTopY = new int[surveyedGround.columnCount];
    clearanceAbove = new int[surveyedGround.columnCount];
    faceMask = new int[surveyedGround.columnCount];
    hasPin = new boolean[surveyedGround.columnCount];
    pinSource = new PinSource[surveyedGround.columnCount];
    holdIntactHeight = surveyedGround.kept.clone();
    isFittedFormation = new boolean[surveyedGround.columnCount];
    fittedNames = new Name[surveyedGround.columnCount];
    hasUnheldRow = new boolean[surveyedGround.columnCount];
    hasOpening = new boolean[surveyedGround.columnCount];
    openingFromY = new int[surveyedGround.columnCount];
    openingToY = new int[surveyedGround.columnCount];
    terraceSlopeByColumn = new Rational[surveyedGround.columnCount];
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (surveyedGround.boundary[i]) {
        holdIntactHeight[i] = true;
      }
    }

    changeShore = SHORELINE.choices().get(element.choiceOrDefault(SHORELINE)).equals("change");
    shoreHold =
        nonnegativeInt(
            "Shore hold distance", element.setting(SiteDefaults.SHORE_HOLD).integerOrDefault());
    shoreBlend =
        nonnegativeInt(
            "Shore blend distance", element.setting(SiteDefaults.SHORE_BLEND).integerOrDefault());
    shoreDistanceColumns = new int[surveyedGround.columnCount];
    Arrays.fill(shoreDistanceColumns, -1);
    if (!changeShore) {
      holdShore();
    }
    pinPads(element);
  }

  /// Reads the declared slope or its site default; neither may describe a level or descending ramp.
  private Rational positiveSlope(Element element, Member member, String label) {
    Rational slope = element.numberOrSetting(member);
    if (slope.numerator() <= 0) {
      var refusal =
          new Refusal(
              label + " " + numberText(slope) + " must be greater than zero.",
              surveyedGround.bounds);
      throw attributeSetting(refusal, surveyedGround, element, member.name().text());
    }
    return slope;
  }

  /// Identifies an earthwork override without misattributing an inherited site setting.
  static Refusal attributeSetting(Refusal refusal, Ground ground, Element design, String member) {
    return design.has(name(member)) ? refusal.at(ground.subject(member)) : refusal;
  }

  /// Reads a bench setting and attributes a refusal only when the earthwork overrides it.
  private int bench(Member member, String label) {
    try {
      return nonnegativeInt(label, design.integerOrSetting(member));
    } catch (Refusal refused) {
      throw attributeSetting(refused, surveyedGround, design, member.name().text());
    }
  }

  /// Widths, distances and intervals must fit the grid's integer units before narrowing.
  private int nonnegativeInt(String label, long value) {
    if (value < 0 || value > Integer.MAX_VALUE) {
      throw new Refusal(
          label
              + " "
              + value
              + " is outside the supported range of 0 to "
              + Integer.MAX_VALUE
              + " blocks.",
          surveyedGround.bounds);
    }
    return (int) value;
  }

  /// Floods from captured water only as far as the shore hold and blend require.
  private void holdShore() {
    int[] queue = new int[surveyedGround.columnCount];
    int head = 0;
    int tail = 0;
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (surveyedGround.wet[i]) {
        shoreDistanceColumns[i] = 0;
        queue[tail++] = i;
      }
    }

    while (head < tail) {
      int column = queue[head++];
      int distance = shoreDistanceColumns[column];
      if (distance <= shoreHold) {
        holdIntactHeight[column] = true;
      }
      if (distance >= (long) shoreHold + shoreBlend) {
        continue;
      }
      for (int adjacent : surveyedGround.neighbour[column]) {
        if (adjacent >= 0 && shoreDistanceColumns[adjacent] < 0) {
          shoreDistanceColumns[adjacent] = distance + 1;
          queue[tail++] = adjacent;
        }
      }
    }
  }

  /// Holds work columns inside each pad at its requested top, without clearance or faces.
  private void pinPads(Element element) {
    var pads = name("pads");
    if (!element.has(pads)) {
      return;
    }

    int noClearance = 0;
    int noFaces = 0;
    for (int i = 0; i < element.count(pads); i++) {
      var pad = element.record(pads, i);
      var box = pad.box(name("box"));
      String padName = "Pad " + (i + 1);
      StopSubject level = surveyedGround.subject("pads", i, "level");
      int y = Ground.designInt("Pad level for " + padName, pad.integer(name("level")), box, level);
      String heightLabel = padName + "'s level ";
      var source = new PinSource(padName, y, level);
      for (int column = 0; column < surveyedGround.columnCount; column++) {
        if (surveyedGround.in(box, column)) {
          try {
            pin(column, y, noClearance, noFaces, heightLabel);
            pinSource[column] = source;
          } catch (Refusal refused) {
            throw refused.at(level);
          }
        }
      }
    }
  }

  /// Whether an opening keeps a cell of a column clear.
  boolean isOpened(int column, int y) {
    return hasOpening[column] && y >= openingFromY[column] && y <= openingToY[column];
  }

  /// Installs fitted pins and face cuts from one declared fit that has no openings.
  Optional<OutsideRows> formation(List<Formation.Row> rows, StopSubject subject) {
    return formation(rows, List.of(), subject);
  }

  /// Installs fitted pins, face cuts and openings from one declared fit, in the columns that the
  /// Areas cover. A row or opening in any other column has no effect: this earthwork surveys no
  /// ground there to pin or to check it against.
  ///
  /// @return the rows that are outside, or empty when every row is inside
  Optional<OutsideRows> formation(
      List<Formation.Row> rows, List<Formation.Opening> openings, StopSubject subject) {
    return formation(Optional.empty(), rows, openings, subject);
  }

  /// Installs one fit's formation as above. With a source, its rows that give way pin nothing, and
  /// a stop where it disagrees with an earlier fit names two structures.
  Optional<OutsideRows> formation(
      Optional<Source> source,
      List<Formation.Row> rows,
      List<Formation.Opening> openings,
      StopSubject subject) {
    var outside = pinFittedRows(source, rows, subject);
    for (var opening : openings) {
      int column = surveyedGround.at(opening.x(), opening.z());
      if (column >= 0) {
        if (!hasOpening[column] && source.isPresent()) {
          fittedNames[column] = source.get().name();
        }
        mergeOpening(opening, column, subject);
      }
    }
    return OutsideRows.of(outside, rows.size());
  }

  /// Marks each column where a formation has a row and holds no cell. A lake lets a structure stand
  /// only where the formation that has the row writes a cell.
  void markUnheldRows(Formation.Decoded formation, Name name) {
    var held = new HashSet<Long>();
    for (var claim : formation.claims()) {
      if (claim.holding() == Formation.Holding.HELD
          && claim.fromY() <= surveyedGround.maxY
          && claim.toY() >= surveyedGround.minY) {
        held.add(Ground.key(claim.x(), claim.z()));
      }
    }
    for (var row : formation.rows()) {
      int column = surveyedGround.at(row.x(), row.z());
      if (column >= 0 && !held.contains(Ground.key(row.x(), row.z()))) {
        if (!hasOpening[column] && !hasUnheldRow[column]) {
          fittedNames[column] = name;
        }
        hasUnheldRow[column] = true;
      }
    }
  }

  /// Pins each fitted column at its top and records its clearance and faces. Returns the rows that
  /// no Area covers, which pin nothing. A stop numbers a row by its place among all of them.
  private List<Formation.Row> pinFittedRows(
      Optional<Source> source, List<Formation.Row> rows, StopSubject subject) {
    var outside = new ArrayList<Formation.Row>();
    int rowNumber = 0;
    for (var row : rows) {
      rowNumber++;
      int column = surveyedGround.at(row.x(), row.z());
      if (column < 0) {
        outside.add(row);
        continue;
      }
      if (source.isPresent() && givesWay(source.get(), row)) {
        continue;
      }
      if (source.isPresent()) {
        requireAgreement(source.get(), column, row);
        if (fittedNames[column] == null) {
          fittedNames[column] = source.get().name();
        }
      }
      isFittedFormation[column] = true;
      try {
        pin(column, row.topY(), row.clearAbove(), row.faceMask(), "The fitted height Y ");
      } catch (Refusal refused) {
        throw refused
            .withReason(
                refused.getMessage()
                    + " See fitted surface row "
                    + rowNumber
                    + " under Landforms to fit.")
            .at(subject);
      }
    }
    return outside;
  }

  /// A formation installed without a source has no design name to report.
  String fittedStructure(int column) {
    Name name = fittedNames[column];
    return name == null ? "a structure" : "the structure " + name.text();
  }

  private static boolean givesWay(Source source, Formation.Row row) {
    return source.givingWay().contains(source.fit(), row.x(), row.z());
  }

  /// Stops where an earlier fit's row fixed this column at another height.
  private void requireAgreement(Source source, int column, Formation.Row row) {
    if (!isFittedFormation[column] || !hasPin[column] || pinnedTopY[column] == row.topY()) {
      return;
    }
    var clash = Objects.requireNonNull(source.givingWay().clashAt(row.x(), row.z()));
    throw surveyedGround
        .stop(clash.reason(), column, clash.height())
        .at(surveyedGround.subject("fits", clash.fit()));
  }

  /// Each fitted column can hold one inclusive opening band. Identical requests share that band.
  private void mergeOpening(Formation.Opening opening, int column, StopSubject subject) {
    requireClearableOpening(opening, column, subject);

    if (hasOpening[column]
        && (openingFromY[column] != opening.fromY() || openingToY[column] != opening.toY())) {
      throw surveyedGround
          .stop(
              "The opening from Y "
                  + opening.fromY()
                  + " to Y "
                  + opening.toY()
                  + " under Landforms to fit conflicts with an earlier opening from Y "
                  + openingFromY[column]
                  + " to Y "
                  + openingToY[column]
                  + " in the same column.",
              column,
              opening.fromY())
          .at(subject);
    }

    hasOpening[column] = true;
    openingFromY[column] = opening.fromY();
    openingToY[column] = opening.toY();
  }

  /// Checks that Earthworks may clear every cell of the opening under the fitted surface.
  ///
  /// A cell of the band must be air, a dry plant, or natural ground that lies at or below the
  /// intact surface, and the work must be able to write what it takes. Anything else, such as a
  /// built block, a fluid or a waterlogged plant, stops the job at that cell. Vegetation clearing
  /// later decides whether the plants and trees here can be taken.
  private void requireClearableOpening(Formation.Opening opening, int column, StopSubject subject) {
    int intactY = surveyedGround.intactTopY[column];
    if (opening.fromY() < surveyedGround.minY) {
      throw surveyedGround
          .stop(
              "The opening from Y "
                  + opening.fromY()
                  + " to Y "
                  + opening.toY()
                  + " under Landforms to fit starts below the site's lowest Y "
                  + surveyedGround.minY
                  + ".",
              column,
              opening.fromY())
          .at(subject);
    }

    if (hasPin[column] && opening.toY() == pinnedTopY[column] - 1) {
      throw surveyedGround
          .stop(
              "The opening from Y "
                  + opening.fromY()
                  + " to Y "
                  + opening.toY()
                  + " under Landforms to fit leaves a roof one cell thick: it ends directly under"
                  + " the surface at Y "
                  + pinnedTopY[column]
                  + ", which would have no solid ground beneath it.",
              column,
              opening.toY())
          .at(subject);
    }

    for (int y = opening.fromY(); y <= opening.toY(); y++) {
      // The structure that keeps a cell open clears it itself.
      if (surveyedGround.holdsNoGround(column, y)) {
        continue;
      }
      String block = surveyedGround.block(column, y);
      boolean isDryPlant =
          Forest.organism(block)
              && !surveyedGround.waterAt(
                  surveyedGround.worldX[column], y, surveyedGround.worldZ[column]);
      boolean isClearable =
          Ground.air(block) || isDryPlant || y <= intactY && surveyedGround.natural.contains(block);
      if (!isClearable) {
        throw surveyedGround
            .stop(
                "The opening from Y "
                    + opening.fromY()
                    + " to Y "
                    + opening.toY()
                    + " under Landforms to fit holds "
                    + block
                    + " at Y "
                    + y
                    + ", which Earthworks cannot clear.",
                column,
                y)
            .at(subject);
      }
      if (!Ground.air(block) && !surveyedGround.writable(column, y)) {
        throw surveyedGround.refusedWrite(column, y);
      }
    }
  }

  /// A cell cannot both be clear and hold the solid block that a structure seals water with.
  void requireSolidSeal(int column, int y, StopSubject subject) {
    String clear = null;
    if (hasOpening[column] && y >= openingFromY[column] && y <= openingToY[column]) {
      clear =
          "an opening from Y " + openingFromY[column] + " to Y " + openingToY[column] + " keeps";
    } else if (hasPin[column]
        && y > pinnedTopY[column]
        && y <= (long) pinnedTopY[column] + clearanceAbove[column]) {
      clear = "the clear space above the fitted surface at Y " + pinnedTopY[column] + " keeps";
    }
    if (clear != null) {
      throw surveyedGround
          .stop(
              "A structure under Landforms to fit seals water with the cell at Y "
                  + y
                  + ", but "
                  + clear
                  + " it empty.",
              column,
              y)
          .at(subject);
    }
  }

  /// Merges compatible pins at the same height; neither a pin nor clearance may leave bounds.
  void pin(int column, int y, int clearance, int requestedFaces) {
    pin(column, y, clearance, requestedFaces, "The requested height Y ");
  }

  /// Attributes any incompatible height to the setting or surface that requests it.
  void pin(int column, int y, int clearance, int requestedFaces, String heightLabel) {
    if (hasPin[column] && pinnedTopY[column] != y) {
      throw surveyedGround.stop(
          heightLabel + y + " conflicts with ground already fixed at Y " + pinnedTopY[column] + ".",
          column,
          y);
    }
    if (holdIntactHeight[column] && surveyedGround.intactTopY[column] != y) {
      throw surveyedGround.stop(
          heightLabel
              + y
              + " would move "
              + heldGround(surveyedGround, column)
              + ", which must stay at Y "
              + surveyedGround.intactTopY[column]
              + ".",
          column,
          y);
    }

    if (y < surveyedGround.minY || y > surveyedGround.maxY) {
      throw surveyedGround.stop(
          heightLabel
              + y
              + " is outside the site height range of Y "
              + surveyedGround.minY
              + " to Y "
              + surveyedGround.maxY
              + ".",
          column,
          y);
    }
    long clearanceTopY = (long) y + clearance;
    if (clearanceTopY > surveyedGround.maxY) {
      throw surveyedGround.stop(
          "There is not enough vertical room for the required clear space. The "
              + clearance
              + " blocks above Y "
              + y
              + " reach Y "
              + clearanceTopY
              + ", above the site maximum of Y "
              + surveyedGround.maxY
              + ".",
          column,
          y);
    }

    hasPin[column] = true;
    pinnedTopY[column] = y;
    clearanceAbove[column] = Math.max(clearanceAbove[column], clearance);
    faceMask[column] |= requestedFaces;
  }

  /// Identifies why this captured ground must stay at its original height.
  static String heldGround(Ground surveyedGround, int column) {
    if (surveyedGround.boundary[column]) {
      return "ground at the edge of Area " + (surveyedGround.areaId[column] + 1);
    }
    if (surveyedGround.kept[column]) {
      int number = 0;
      for (var box : surveyedGround.keep) {
        number++;
        if (Ground.contains(
            box,
            surveyedGround.worldX[column],
            surveyedGround.intactTopY[column],
            surveyedGround.worldZ[column])) {
          return "ground in Keep area " + number;
        }
      }
    }
    return "ground near the shoreline (Existing shorelines is set to Keep the shore)";
  }

  /// Uses the same held-ground precedence as the reason: area edge, keep box, then shoreline.
  static Optional<StopSubject> heldGroundSubject(Ground ground, int column) {
    if (ground.boundary[column]) {
      return ground.areaSubject(column);
    }
    if (ground.kept[column]) {
      return ground.keepSubject(column);
    }
    return Optional.of(ground.subject("shoreline"));
  }

  /// Shows a whole block count without a fraction and preserves fractional values exactly.
  static String numberText(Rational value) {
    return value.denominator() == 1
        ? Long.toString(value.numerator())
        : value.numerator() + "/" + value.denominator();
  }

  void addFace(int column, int direction) {
    faceMask[column] |= 1 << direction;
  }

  /// Sets the local grade, separate from registration of the declaration that owns it.
  void overrideTerraceSlope(int column, Rational slope) {
    terraceSlopeByColumn[column] = slope;
    hasTerraceOverrides = true;
  }

  /// Locates the override by object identity, since different terraces may use the same grade.
  static StopSubject terraceSlopeSubject(
      Ground ground, Map<Rational, Integer> rows, Rational slope) {
    Integer row = rows.get(slope);
    return row == null ? ground.subject("terraces") : ground.subject("terraces", row, "edge_slope");
  }

  /// An adjacency is traversable only if neither endpoint declares its side as a face.
  boolean linked(int column, int adjacent, int direction) {
    return adjacent >= 0
        && (faceMask[column] & 1 << direction) == 0
        && (faceMask[adjacent] & 1 << (direction ^ 1)) == 0;
  }

  /// Permits the ceiling of an exact grade rise between two raster samples.
  boolean allows(long rise, long run, Rational slope) {
    if (rise <= 0) {
      return true;
    }
    var precedingRise =
        BigInteger.valueOf(rise - 1).multiply(BigInteger.valueOf(slope.denominator()));
    var exactRise = BigInteger.valueOf(run).multiply(BigInteger.valueOf(slope.numerator()));
    return precedingRise.compareTo(exactRise) < 0;
  }

  /// Finds the greatest whole rise whose ramp and intervening benches fit the distance.
  private int allowance(int distance, Rational slope) {
    int lower = 0;
    int upper =
        (int) Math.min(Integer.MAX_VALUE, (long) surveyedGround.maxY - surveyedGround.minY + 1);
    while (lower < upper) {
      int rise = lower + (int) (((long) upper - lower + 1) / 2);
      long benches =
          benchIntervalY == 0 ? 0 : ((long) (rise - 1) / benchIntervalY) * benchWidthColumns;
      if (distance >= benches && rampFits(distance - benches, rise, slope)) {
        lower = rise;
      } else {
        upper = rise - 1;
      }
    }
    return lower;
  }

  private static boolean rampFits(long run, int rise, Rational slope) {
    var required = BigInteger.valueOf(rise).multiply(BigInteger.valueOf(slope.denominator()));
    var available = BigInteger.valueOf(run).multiply(BigInteger.valueOf(slope.numerator()));
    return required.compareTo(available) <= 0;
  }

  /// Constrains the intervention, then rounds its ties to intact ground and blends the shore.
  int[] clamp(int[] candidate) {
    var engineeringPins = new TreeMap<Integer, List<Integer>>();
    var intactAnchors = new TreeMap<Integer, List<Integer>>();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (hasPin[i]) {
        engineeringPins.computeIfAbsent(pinnedTopY[i], _ -> new ArrayList<>()).add(i);
      }
      if (holdIntactHeight[i]) {
        intactAnchors.computeIfAbsent(surveyedGround.intactTopY[i], _ -> new ArrayList<>()).add(i);
      }
    }

    var limits = new HeightLimits(surveyedGround);
    GradeFront front = hasTerraceOverrides ? new TerracedFront() : new UniformFront();
    limits.kind = HeightLimits.PIN;
    front.constrain(engineeringPins, limits, ALL_COLUMNS);

    // Freeze the footprint now: anchors may constrain existing work, not start work at a cliff.
    IntPredicate intervention = freezeIntervention(candidate, limits);
    limits.kind = HeightLimits.ANCHOR;
    front.constrain(intactAnchors, limits, intervention);

    int[] target = boundedTarget(candidate, limits);
    int[] rounded = roundTieIns(candidate, target, limits);
    blendShore(rounded);
    checkChangeLimit(rounded);
    return rounded;
  }

  /// Measures the final change from intact ground, after tie-ins and shoreline blending.
  private void checkChangeLimit(int[] target) {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      long change = Math.abs((long) target[i] - surveyedGround.intactTopY[i]);
      if (change > maxChange) {
        throw surveyedGround
            .stop(
                "The proposed ground would move "
                    + change
                    + " blocks, exceeding the Height change limit of "
                    + maxChange
                    + " blocks.",
                i,
                target[i])
            .at(surveyedGround.subject("max_change"));
      }
    }
  }

  /// Selects pins and columns displaced from intact ground under engineering limits alone.
  private IntPredicate freezeIntervention(int[] candidate, HeightLimits limits) {
    var intervention = new boolean[surveyedGround.columnCount];
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      intervention[i] = hasPin[i] || surveyedGround.intactTopY[i] != limits.clamp(i, candidate[i]);
    }
    return column -> intervention[column];
  }

  /// Propagates limits once per shared source height and tightens only the selected columns.
  private interface GradeFront {
    /// Propagates each source height from all its seeds, tightening only the selected columns.
    default void constrain(
        Map<Integer, List<Integer>> groups, HeightLimits limits, IntPredicate columns) {
      for (var group : groups.entrySet()) {
        spread(group.getValue(), group.getKey(), limits, columns);
      }
    }

    void spread(List<Integer> seeds, int height, HeightLimits limits, IntPredicate columns);
  }

  /// Integrates local grades without carrying a terrace's override across its boundary.
  private final class TerracedFront implements GradeFront {
    private final TerraceFront cutFront =
        new TerraceFront(Grade.this, cutSlope, "Cut slope", "cut_slope");
    private final TerraceFront fillFront =
        cutSlope.equals(fillSlope)
            ? cutFront
            : new TerraceFront(Grade.this, fillSlope, "Fill slope", "fill_slope");

    @Override
    public void spread(List<Integer> seeds, int height, HeightLimits limits, IntPredicate columns) {
      cutFront.spread(seeds);
      if (cutFront != fillFront) {
        fillFront.spread(seeds);
      }
      for (int i = 0; i < surveyedGround.columnCount; i++) {
        if (columns.test(i)) {
          limits.tighten(i, height, cutFront.allowance(i), fillFront.allowance(i), -1);
        }
      }
    }
  }

  /// Reuses one shortest-path queue and the cut/fill allowances for all equal-height groups.
  private final class UniformFront implements GradeFront {
    private final int[] distance = new int[surveyedGround.columnCount];
    private final int[] queue = new int[surveyedGround.columnCount];
    private final int[] cutAllowance = new int[surveyedGround.columnCount];
    private final int[] fillAllowance = new int[surveyedGround.columnCount];
    private final int[] origin = new int[surveyedGround.columnCount];

    UniformFront() {
      Arrays.fill(cutAllowance, -1);
      Arrays.fill(fillAllowance, -1);
    }

    /// Applies the nearest pin of this height, walking cardinal edges without crossing a face.
    @Override
    public void spread(List<Integer> seeds, int height, HeightLimits limits, IntPredicate columns) {
      Arrays.fill(distance, -1);
      int head = 0;
      int tail = 0;
      for (int seed : seeds) {
        distance[seed] = 0;
        origin[seed] = seed;
        queue[tail++] = seed;
      }

      while (head < tail) {
        int column = queue[head++];
        int run = distance[column];
        if (cutAllowance[run] < 0) {
          cutAllowance[run] = allowance(run, cutSlope);
          fillAllowance[run] = allowance(run, fillSlope);
        }
        if (columns.test(column)) {
          limits.tighten(column, height, cutAllowance[run], fillAllowance[run], origin[column]);
        }
        for (int direction = 0; direction < 4; direction++) {
          int adjacent = surveyedGround.neighbour[column][direction];
          if (linked(column, adjacent, direction) && distance[adjacent] < 0) {
            distance[adjacent] = run + 1;
            origin[adjacent] = origin[column];
            queue[tail++] = adjacent;
          }
        }
      }
    }
  }

  /// Intersects elevations reachable from each source under its cut and fill grades.
  private static final class HeightLimits {
    static final byte PIN = 1;
    static final byte ANCHOR = 2;
    private final int[] minimum;
    private final int[] maximum;
    // The nearest seed and kind of the front that set each bound; none for the site's own range.
    private final int[] minimumSeed;
    private final int[] maximumSeed;
    private final byte[] minimumKind;
    private final byte[] maximumKind;
    byte kind;

    HeightLimits(Ground ground) {
      minimum = new int[ground.columnCount];
      maximum = new int[ground.columnCount];
      minimumSeed = new int[ground.columnCount];
      maximumSeed = new int[ground.columnCount];
      minimumKind = new byte[ground.columnCount];
      maximumKind = new byte[ground.columnCount];
      Arrays.fill(minimum, ground.minY);
      Arrays.fill(maximum, ground.maxY);
    }

    void tighten(int column, int height, int cut, int fill, int seed) {
      long highest = (long) height + cut;
      if (highest < maximum[column]) {
        maximum[column] = (int) highest;
        maximumSeed[column] = seed;
        maximumKind[column] = seed < 0 ? 0 : kind;
      }
      long lowest = (long) height - fill;
      if (lowest > minimum[column]) {
        minimum[column] = (int) lowest;
        minimumSeed[column] = seed;
        minimumKind[column] = seed < 0 ? 0 : kind;
      }
    }

    int clamp(int column, int y) {
      return Math.max(minimum[column], Math.min(maximum[column], y));
    }
  }

  /// Keeps pins and held heights exact. Opposing ramps round down independently, so their integer
  /// limits can cross by one block even when the exact grades meet. A wider gap is a collision.
  private int[] boundedTarget(int[] candidate, HeightLimits limits) {
    var target = new int[surveyedGround.columnCount];
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      int minimum = limits.minimum[i];
      int maximum = limits.maximum[i];
      if ((long) minimum - maximum > 1) {
        throw slopesCannotMeet(limits);
      }
      if (!holdIntactHeight[i]) {
        target[i] = hasPin[i] ? pinnedTopY[i] : limits.clamp(i, candidate[i]);
        continue;
      }

      int intact = surveyedGround.intactTopY[i];
      boolean boundaryChanged = !hasPin[i] && candidate[i] != intact && surveyedGround.boundary[i];
      if (intact < minimum - 1L || intact > maximum + 1L || boundaryChanged) {
        if (!boundaryChanged) {
          var held = new Party(heldOwner(i), null);
          boolean above = intact < minimum - 1L;
          String detail =
              " "
                  + capitalised(heldGround(surveyedGround, i))
                  + " must stay at Y "
                  + intact
                  + ", while the slopes allow Y "
                  + minimum
                  + " to Y "
                  + maximum
                  + " here.";
          throw unreachable(
                  i,
                  intact,
                  above ? party(limits.minimumKind[i], limits.minimumSeed[i]) : held,
                  above ? held : party(limits.maximumKind[i], limits.maximumSeed[i]),
                  above ? minimum - 1L - intact : intact - maximum - 1L,
                  detail,
                  "The slope cannot meet " + heldGround(surveyedGround, i) + ".")
              .at(heldGroundSubject(surveyedGround, i));
        }
        String reason =
            "The proposed ground would reach Y "
                + candidate[i]
                + " at the edge of Area "
                + (surveyedGround.areaId[i] + 1)
                + ", where ground must stay at Y "
                + intact
                + ".";
        throw surveyedGround.stop(reason, i, intact).at(heldGroundSubject(surveyedGround, i));
      }
      target[i] = intact;
    }
    return target;
  }

  /// Whose slope reaches a column: a pad Studio can edit, held ground, or nothing it can name.
  private record Party(String owner, @Nullable PinSource pad) {}

  private @Nullable Party party(byte kind, int seed) {
    if (seed < 0) {
      return null;
    }
    if (kind == HeightLimits.PIN) {
      var pad = pinSource[seed];
      return pad == null ? null : new Party(pad.name(), pad);
    }
    return kind == HeightLimits.ANCHOR ? new Party(heldOwner(seed), null) : null;
  }

  /// "Area 1", "Keep area 2" or "the shoreline": whose ground is held at this column.
  private String heldOwner(int column) {
    if (surveyedGround.boundary[column]) {
      return "Area " + (surveyedGround.areaId[column] + 1);
    }
    if (surveyedGround.kept[column]) {
      int number = 0;
      for (var box : surveyedGround.keep) {
        number++;
        if (Ground.contains(
            box,
            surveyedGround.worldX[column],
            surveyedGround.intactTopY[column],
            surveyedGround.worldZ[column])) {
          return "Keep area " + number;
        }
      }
    }
    return "the shoreline";
  }

  private static String capitalised(String text) {
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  /// Names the pad whose level the slopes cannot reach and the way to move it. A pad is the setting
  /// a builder changes, so it is named on whichever side of the gap it stands. Anything else keeps
  /// the general sentence, with the same facts after it.
  private Refusal unreachable(
      int column,
      int y,
      @Nullable Party raiser,
      @Nullable Party lowerer,
      long slack,
      String detail,
      String generic) {
    if (raiser != null && raiser.pad() != null) {
      var pad = raiser.pad();
      return surveyedGround
          .stop(
              pad.name()
                  + "'s level of "
                  + pad.level()
                  + " is above what "
                  + slopesOf(lowerer)
                  + " can reach (highest "
                  + (pad.level() - slack)
                  + ")."
                  + detail,
              column,
              y)
          .at(pad.subject());
    }
    if (lowerer != null && lowerer.pad() != null) {
      var pad = lowerer.pad();
      return surveyedGround
          .stop(
              pad.name()
                  + "'s level of "
                  + pad.level()
                  + " is below what "
                  + slopesOf(raiser)
                  + " can reach (lowest "
                  + (pad.level() + slack)
                  + ")."
                  + detail,
              column,
              y)
          .at(pad.subject());
    }
    return surveyedGround.stop(generic + detail, column, y);
  }

  private static String slopesOf(@Nullable Party party) {
    return party == null ? "the slopes around it" : party.owner() + "'s slopes";
  }

  /// The widest crossing decides how far a level must move, so it speaks for the whole stop.
  private Refusal slopesCannotMeet(HeightLimits limits) {
    int worst = 0;
    long widest = 0;
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      long gap = (long) limits.minimum[i] - limits.maximum[i];
      if (gap > widest) {
        widest = gap;
        worst = i;
      }
    }
    var raiser = party(limits.minimumKind[worst], limits.minimumSeed[worst]);
    var lowerer = party(limits.maximumKind[worst], limits.maximumSeed[worst]);
    String detail =
        " At X "
            + surveyedGround.worldX[worst]
            + ", Z "
            + surveyedGround.worldZ[worst]
            + " the ground must be at least Y "
            + limits.minimum[worst]
            + (raiser == null ? "" : " to meet " + raiser.owner())
            + " but no higher than Y "
            + limits.maximum[worst]
            + (lowerer == null ? "" : " to meet " + lowerer.owner())
            + ".";
    return unreachable(
        worst,
        limits.maximum[worst],
        raiser,
        lowerer,
        widest - 1,
        detail,
        "The slopes cannot meet here.");
  }

  /// Rounds a tie to a neighbour unchanged by this clamp, even if that neighbour is itself pinned.
  /// Read the frozen target so rounding one tie cannot move the next. Weight the center twice to
  /// soften the junction without giving one neighbour as much influence as the local grade.
  private int[] roundTieIns(int[] candidate, int[] target, HeightLimits limits) {
    int[] rounded = target.clone();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (holdIntactHeight[i] || hasPin[i] || target[i] == candidate[i]) {
        continue;
      }
      long sum = 2L * target[i];
      int count = 2;
      boolean meetsCandidate = false;
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = surveyedGround.neighbour[i][direction];
        if (linked(i, adjacent, direction)) {
          sum += target[adjacent];
          count++;
          meetsCandidate |= target[adjacent] == candidate[adjacent];
        }
      }
      if (meetsCandidate) {
        int average = (int) Math.floorDiv(sum + count / 2, count);
        rounded[i] = limits.clamp(i, average);
      }
    }
    return rounded;
  }

  /// Tapers displacement linearly toward the shore hold, without moving a conflicting pin.
  private void blendShore(int[] rounded) {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      int blendRun = shoreDistanceColumns[i] - shoreHold;
      if (shoreDistanceColumns[i] < 0 || blendRun <= 0 || blendRun >= shoreBlend) {
        continue;
      }
      long displacement = (long) rounded[i] - surveyedGround.intactTopY[i];
      int blended =
          Math.toIntExact(surveyedGround.intactTopY[i] + displacement * blendRun / shoreBlend);
      if (hasPin[i] && blended != rounded[i]) {
        throw surveyedGround.stop(
            "Shore blend distance "
                + shoreBlend
                + " would blend the ground to Y "
                + blended
                + ", but the ground must stay at Y "
                + pinnedTopY[i]
                + ".",
            i,
            pinnedTopY[i]);
      }
      rounded[i] = blended;
    }
  }
}
