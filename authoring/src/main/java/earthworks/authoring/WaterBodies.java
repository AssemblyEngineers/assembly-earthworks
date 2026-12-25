package earthworks.authoring;

import static earthworks.authoring.Ground.ROCK;
import static earthworks.authoring.Ground.SOIL;
import static earthworks.authoring.Ground.air;
import static earthworks.authoring.Ground.cell;
import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Placement;
import earthworks.authoring.SolvedWriter.Run;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Excavates and lines water bodies without synthesizing missing banks.
///
/// Two bodies may stand on the two sides of one bank column, as at a lock gate or a weir, where
/// structures seal or spill every cell there that either holds water against. A structure may stand
/// in a lake, as a bridge does on its piers: the cells that it holds are no water.
final class WaterBodies {
  /// Classifies whether the captured surface biome can hold liquid water.
  enum Climate {
    STABLE,
    FREEZES,
    UNKNOWN
  }

  /// Certifies liquid water only where the vanilla biome's temperature stays above freezing. Above
  /// the altitude correction boundary, marginal climates need position-dependent noise.
  static Climate climate(SnapshotWorld world, int x, int y, int z) {
    String biome;
    try {
      biome = world.biome(x, y, z);
    } catch (IllegalStateException missing) {
      return Climate.UNKNOWN;
    }
    return switch (biome) {
      case "minecraft:snowy_plains",
          "minecraft:snowy_beach",
          "minecraft:snowy_taiga",
          "minecraft:ice_spikes",
          "minecraft:grove",
          "minecraft:snowy_slopes",
          "minecraft:frozen_peaks",
          "minecraft:jagged_peaks",
          "minecraft:frozen_river" ->
          Climate.FREEZES;
      case "minecraft:desert",
          "minecraft:badlands",
          "minecraft:wooded_badlands",
          "minecraft:eroded_badlands",
          "minecraft:savanna",
          "minecraft:savanna_plateau",
          "minecraft:windswept_savanna",
          "minecraft:beach",
          "minecraft:plains",
          "minecraft:sunflower_plains",
          "minecraft:forest",
          "minecraft:flower_forest",
          "minecraft:birch_forest",
          "minecraft:old_growth_birch_forest",
          "minecraft:dark_forest",
          "minecraft:jungle",
          "minecraft:bamboo_jungle",
          "minecraft:sparse_jungle",
          "minecraft:mangrove_swamp",
          "minecraft:swamp",
          "minecraft:river",
          "minecraft:ocean",
          "minecraft:warm_ocean",
          "minecraft:lukewarm_ocean",
          "minecraft:deep_lukewarm_ocean",
          "minecraft:deep_ocean",
          "minecraft:cold_ocean",
          "minecraft:deep_cold_ocean",
          "minecraft:mushroom_fields",
          "minecraft:lush_caves",
          "minecraft:dripstone_caves" ->
          y <= 319 ? Climate.STABLE : Climate.UNKNOWN;
      case "minecraft:taiga",
          "minecraft:old_growth_pine_taiga",
          "minecraft:old_growth_spruce_taiga",
          "minecraft:windswept_hills",
          "minecraft:windswept_forest",
          "minecraft:windswept_gravelly_hills",
          "minecraft:stony_shore",
          "minecraft:meadow",
          "minecraft:cherry_grove",
          "minecraft:stony_peaks" ->
          // Even the coldest of these (0.2) stays above 0.15 through Y96:
          // the altitude penalty is bounded by (96 - 80 + 8) * 0.05 / 40.
          y <= 96 ? Climate.STABLE : Climate.UNKNOWN;
      default -> Climate.UNKNOWN;
    };
  }

  /// Supplies captured climate evidence at a water surface cell.
  interface Biomes {
    /// Returns unknown when the captured surface biome cannot be read.
    Climate at(int x, int y, int z);
  }

  /// Classifies the registered body shapes for footprint and crossing policy.
  private enum BasinShape {
    LAKE,
    CHANNEL
  }

  /// Describes one water body's shape, bed elevation, highest source elevation and lining.
  private record Body(Name name, BasinShape shape, int bedTopY, int sourceTopY, BlockState shore) {
    StopSubject subject(String member) {
      return new StopSubject(name, Ground.name(member));
    }
  }

  /// A lake with every column of its outline, those that structures take out of it too.
  private record Outline(Body lake, BitSet columns) {}

  private static final String TAKE_AWAY =
      "take the structure away first (move it off the lake, or roll back the plans that built it)";

  static final BlockState SOURCE = new BlockState("minecraft:water", Map.of("level", "0"));
  private final Ground surveyedGround;
  // Both arrays use Ground's survey index. A bed and its banks share the same Body instance. A bank
  // column holds its bodies in Landforms to fit order, and null where it is no bank.
  private final Body[] bodyByBedColumn;
  private final Body[][] bodiesByBankColumn;
  // The highest cell of each bed column's bed. It is the body's bed, or higher where a structure
  // stands on ground that lies above that. Such a column is marked as stood in.
  private final int[] bedTopByColumn;
  private final boolean[] stoodIn;
  private final List<Body> bodies = new ArrayList<>();
  private final List<Outline> lakes = new ArrayList<>();
  private boolean footprintsFrozen;

  WaterBodies(Ground ground) {
    this.surveyedGround = ground;
    bodyByBedColumn = new Body[ground.columnCount];
    bodiesByBankColumn = new Body[ground.columnCount][];
    bedTopByColumn = new int[ground.columnCount];
    stoodIn = new boolean[ground.columnCount];
  }

  /// Checks a body's full footprint before pinning its bed and severing bed-to-bank edges.
  void add(Element element, long level, Grade rules, int[] candidate) {
    if (footprintsFrozen) {
      throw new IllegalStateException("cannot add a water body after its footprints are frozen");
    }
    String bodyName = element.name().text();
    var shape =
        switch (element.choice(name("shape"))) {
          case 1 -> BasinShape.CHANNEL;
          default -> BasinShape.LAKE;
        };
    int bedTopY = validateBedTopY(element, bodyName, level);

    var shoreMember = name("shore");
    String shore = element.has(shoreMember) ? element.resourceId(shoreMember) : "minecraft:clay";
    if (!isKnownSealingBlock(shore)) {
      throw new Refusal(
              "Bed and bank material "
                  + shore
                  + " for "
                  + bodyName
                  + " must be a known solid terrain block.",
              surveyedGround.bounds)
          .at(new StopSubject(element.name(), shoreMember));
    }
    var widthMember = name("width");
    var points = element.positions(name("points"));
    BitSet footprint;
    if (shape == BasinShape.CHANNEL) {
      if (!element.has(widthMember)) {
        throw new Refusal(
                "Channel width is required for " + bodyName + " with Water body shape Channel.",
                surveyedGround.bounds)
            .at(new StopSubject(element.name(), widthMember));
      }
      long width = element.integer(widthMember);
      var radii =
          CornerRadii.read(element, points.size(), "Water body points", surveyedGround.bounds);
      footprint = BasinFootprint.channel(surveyedGround, bodyName, points, radii, width);
    } else {
      if (element.has(widthMember)) {
        throw new Refusal(
                "Channel width "
                    + element.integer(widthMember)
                    + " columns for "
                    + bodyName
                    + " must be left blank for Water body shape Lake or pond.",
                surveyedGround.bounds)
            .at(new StopSubject(element.name(), widthMember));
      }
      CornerRadii.requireNone(element, "Water body shape Lake or pond", surveyedGround.bounds);
      footprint = BasinFootprint.lake(surveyedGround, bodyName, points);
    }

    var body =
        new Body(element.name(), shape, bedTopY, (int) level, new BlockState(shore, Map.of()));
    bodies.add(body);
    if (shape == BasinShape.LAKE) {
      lakes.add(new Outline(body, (BitSet) footprint.clone()));
      standStructures(footprint, body, rules);
    }
    surveyFootprint(footprint, body, rules);
    pinFootprint(footprint, body, rules, candidate);
  }

  /// Leaves room for the bed and backing under the sources and a surveyed cell above them.
  private int validateBedTopY(Element element, String bodyName, long level) {
    long lowestSourceTopY = (long) surveyedGround.minY + 2;
    long highestSourceTopY = (long) surveyedGround.maxY - 1;
    if (level < lowestSourceTopY || level > highestSourceTopY) {
      throw new Refusal(
              "Water level Y "
                  + level
                  + " for "
                  + bodyName
                  + " is outside the supported range. Choose Y "
                  + lowestSourceTopY
                  + " to "
                  + highestSourceTopY
                  + ".",
              surveyedGround.bounds)
          .at(new StopSubject(element.name(), name("level")));
    }
    long depth = element.integer(name("depth"));
    long maxDepth = Math.min(Integer.MAX_VALUE, level - surveyedGround.minY - 1);
    if (depth < 1 || depth > maxDepth) {
      throw new Refusal(
              "Water depth "
                  + depth
                  + " blocks for "
                  + bodyName
                  + " is outside the range allowed at Water level Y "
                  + level
                  + ". Choose 1 to "
                  + maxDepth
                  + " blocks.",
              surveyedGround.bounds)
          .at(new StopSubject(element.name(), name("depth")));
    }
    return (int) (level - depth);
  }

  /// Hands the footprints to the verifier without exposing mutable arrays or cloning them.
  void freezeFootprints() {
    footprintsFrozen = true;
  }

  boolean isBedColumn(int column) {
    return bodyByBedColumn[column] != null;
  }

  boolean isBankColumn(int column) {
    return bodiesByBankColumn[column] != null;
  }

  /// Lets structures stand in a lake, and stops at any other fitted column. A column whose
  /// structure holds the ground up to the water or above it gets no water, so it leaves the
  /// footprint and is a bank like any other. Below the water, its bed rises to that ground.
  private void standStructures(BitSet footprint, Body body, Grade rules) {
    for (int i = footprint.nextSetBit(0); i >= 0; i = footprint.nextSetBit(i + 1)) {
      if (!rules.isFittedFormation[i]) {
        continue;
      }
      var obstacle = obstacleToStanding(i, body, rules);
      if (obstacle.isPresent()) {
        throw surveyedGround
            .stop(
                "The lake defined by Water body points for "
                    + body.name.text()
                    + " overlaps a fitted road or other structure. "
                    + obstacle.get(),
                i,
                body.sourceTopY)
            .at(body.subject("points"));
      }
      if (rules.pinnedTopY[i] >= body.sourceTopY) {
        footprint.clear(i);
      } else {
        stoodIn[i] = true;
      }
    }
  }

  /// Why no structure stands in a fitted column of a lake, and what to do about it. A structure
  /// stands where the formation that has the row writes a cell, which may be a footing at or under
  /// the row as much as a leg over it: a row without one says nothing about which cells the water
  /// may fill. The row's ground may not lie below the lake's bed, which it would open, nor above
  /// the intact ground, which the lake would have to build up. An opening would let the water
  /// through.
  private Optional<String> obstacleToStanding(int column, Body body, Grade rules) {
    int groundY = rules.pinnedTopY[column];
    String move = "Move the structure or the lake so that they do not meet here.";
    if (rules.hasOpening[column]) {
      return Optional.of(
          "It keeps an opening under its surface here, which the water would run through. " + move);
    }
    if (groundY < body.bedTopY) {
      return Optional.of(
          "Its ground here is at Y "
              + groundY
              + ", under the lake's bed at Y "
              + body.bedTopY
              + ". Keep the bed no higher than that ground, or "
              + TAKE_AWAY
              + ", change the lake, and then place the structure again.");
    }
    if (groundY > surveyedGround.intactTopY[column]) {
      return Optional.of(
          "Its ground here is at Y "
              + groundY
              + ", above the ground at Y "
              + surveyedGround.intactTopY[column]
              + ", and a lake builds no ground up. Solve the structure again on this ground, or move"
              + " it off the lake.");
    }
    if (rules.hasUnheldRow[column]) {
      return Optional.of(
          "It holds no cell of this column, so the lake cannot tell where it stands. " + move);
    }
    return Optional.empty();
  }

  /// Stops where a lowered lake would leave its own water in a structure's block: a cell above the
  /// new level that a structure holds, that holds water now, and that lies no higher than an
  /// accepted solve filled this lake. The block would keep its water, which would then flow out.
  /// Any other water is judged as ground is.
  void requireNoStrandedWater(SolveHistory history) {
    for (var outline : lakes) {
      var columns = outline.columns();
      int filledTopY = Integer.MIN_VALUE;
      for (int i = columns.nextSetBit(0); i >= 0; i = columns.nextSetBit(i + 1)) {
        var top = history.acceptedWaterTop(surveyedGround.worldX[i], surveyedGround.worldZ[i]);
        filledTopY = Math.max(filledTopY, top.orElse(Integer.MIN_VALUE));
      }
      for (int i = columns.nextSetBit(0); i >= 0; i = columns.nextSetBit(i + 1)) {
        requireNoStrandedWater(
            outline.lake(), i, Math.min(filledTopY, surveyedGround.maxY), history);
      }
    }
  }

  private void requireNoStrandedWater(Body lake, int column, int filledTopY, SolveHistory history) {
    int x = surveyedGround.worldX[column];
    int z = surveyedGround.worldZ[column];
    for (int y = lake.sourceTopY + 1; y <= filledTopY; y++) {
      if (holds(column, y) && history.showsSource(Cell.fromWorldCoordinates(x, y, z))) {
        throw surveyedGround
            .stop(
                "Water level Y "
                    + lake.sourceTopY
                    + " for "
                    + lake.name.text()
                    + " would leave water in the block at X "
                    + x
                    + ", Y "
                    + y
                    + ", Z "
                    + z
                    + ", which a structure holds, and the lake was filled that high before. To lower"
                    + " it, "
                    + TAKE_AWAY
                    + ", lower the lake, and then place the structure again.",
                column,
                y)
            .at(lake.subject("level"));
      }
    }
  }

  private boolean holds(int column, int y) {
    return surveyedGround.claims.holds(
        surveyedGround.worldX[column], y, surveyedGround.worldZ[column]);
  }

  /// Claims each bed and bank, refusing fluid displacement, crossings and unsurveyed sides.
  private void surveyFootprint(BitSet footprint, Body body, Grade rules) {
    for (int i = footprint.nextSetBit(0); i >= 0; i = footprint.nextSetBit(i + 1)) {
      if (isBedColumn(i) || isBankColumn(i)) {
        Body other = isBedColumn(i) ? bodyByBedColumn[i] : bodiesByBankColumn[i][0];
        throw overlap(body, other, i);
      }
      if (rules.isFittedFormation[i] && !stoodIn[i]) {
        requireHoldingOpening(body, i, rules, footprint);
      }

      int bedUnderWaterY = stoodIn[i] ? rules.pinnedTopY[i] : body.bedTopY;
      requireBed(body, i, bedUnderWaterY);
      requireClearVolume(body, i, bedUnderWaterY);
      bodyByBedColumn[i] = body;
      bedTopByColumn[i] = bedUnderWaterY;
      surveyBanks(footprint, body, i);
    }
  }

  /// Refuses a seal or a spill where the water goes, and water or lava that is there already.
  private void requireClearVolume(Body body, int column, int bedUnderWaterY) {
    int sourceTopY = body.sourceTopY;
    int bedTopY = body.bedTopY;
    for (int y = bedTopY; y <= Math.max(sourceTopY, surveyedGround.intactTopY[column]); y++) {
      if (y > bedUnderWaterY && y <= sourceTopY && surveyedGround.sealed(column, y)) {
        throw floodedSeal(body, column, y);
      }
      if (y > bedTopY && y <= sourceTopY && surveyedGround.keptOpen(column, y)) {
        throw floodedSpill(body, column, y);
      }
      if (surveyedGround.waterAt(surveyedGround.worldX[column], y, surveyedGround.worldZ[column])) {
        throw surveyedGround.stop(
            "Digging the bed for "
                + body.name.text()
                + " would change existing water or lava at Y "
                + y
                + ".",
            column,
            y);
      }
    }
  }

  /// Requires ground or a structure's footing in the two cells under the water. A footing that
  /// stands higher than the ground must reach down to it, since Earthworks fills no void under one.
  /// A bed raised to a structure's ground takes no spill up to that ground either.
  private void requireBed(Body body, int column, int bedUnderWaterY) {
    int bedTopY = body.bedTopY;
    for (int y = bedUnderWaterY; y >= bedTopY - 1; y--) {
      if (surveyedGround.keptOpen(column, y)
          || y <= bedTopY
              && !surveyedGround.sealed(column, y)
              && !isKnownSealingBlock(surveyedGround.block(column, y))) {
        throw gapUnderBed(body, column, y);
      }
    }
    for (int y = bedTopY - 2; y > surveyedGround.intactTopY[column]; y--) {
      if (!surveyedGround.sealed(column, y)) {
        throw gapUnderBed(body, column, y);
      }
    }
  }

  /// A sealing cell is a bank or a bed, never a place for water.
  private Refusal floodedSeal(Body body, int column, int y) {
    return surveyedGround
        .stop(
            "Water body points for "
                + body.name.text()
                + " would put water at Y "
                + y
                + " in a cell that a structure fills to seal water.",
            column,
            y)
        .at(body.subject("points"));
  }

  /// A spill is a way out of a body, so no source may go in it.
  private Refusal floodedSpill(Body body, int column, int y) {
    return surveyedGround
        .stop(
            "Water body points for "
                + body.name.text()
                + " would put water at Y "
                + y
                + " in a spill that a structure keeps open.",
            column,
            y)
        .at(body.subject("points"));
  }

  /// Lets a channel cross a fitted column only through an opening that holds it, and stops the job
  /// otherwise, naming the channel and the crossing.
  ///
  /// The opening must begin at the lowest water cell, just above the bed, and reach the water
  /// level. A lake has no crossing, only [structures that stand in it](#standStructures).
  private void requireHoldingOpening(Body body, int column, Grade rules, BitSet footprint) {
    String channel = "The channel defined by Water body points for " + body.name.text();
    int level = body.sourceTopY;
    if (!rules.hasOpening[column]) {
      boolean spansPartOfTheWidth = hasOpeningBeside(column, rules, footprint);
      String reason =
          spansPartOfTheWidth
              ? channel
                  + " crosses a road where the opening is too narrow: this column of the channel"
                  + " has no opening. The opening must span the channel's full width."
              : channel
                  + " crosses a road. Provide a span from Urban Infrastructure that holds"
                  + " an opening here.";
      throw surveyedGround.stop(reason, column, level).at(body.subject("points"));
    }

    int firstWaterY = body.bedTopY + 1;
    int opensFrom = rules.openingFromY[column];
    int opensTo = rules.openingToY[column];
    String opening = "the opening from Y " + opensFrom + " to Y " + opensTo;
    if (opensTo < level) {
      throw surveyedGround
          .stop(
              channel
                  + " crosses a road where "
                  + opening
                  + " is too low: it must reach Water level Y "
                  + level
                  + ".",
              column,
              level)
          .at(body.subject("points"));
    }
    if (opensFrom != firstWaterY) {
      throw surveyedGround
          .stop(
              channel
                  + " crosses a road where "
                  + opening
                  + " is misplaced: it must begin at Y "
                  + firstWaterY
                  + ", just above the bed.",
              column,
              firstWaterY)
          .at(body.subject("points"));
    }
  }

  /// Tells a crossing with no opening from one whose opening stops short of the channel's width.
  /// Only an opening in a column of this channel counts: an opening that belongs to another
  /// structure nearby says nothing about this crossing.
  private boolean hasOpeningBeside(int column, Grade rules, BitSet footprint) {
    for (int adjacent : surveyedGround.neighbour[column]) {
      if (adjacent >= 0 && footprint.get(adjacent) && rules.hasOpening[adjacent]) {
        return true;
      }
    }
    return false;
  }

  /// Requires a surveyed ring without a neighbouring body or an uncertified connection.
  private void surveyBanks(BitSet footprint, Body body, int column) {
    for (int adjacent : surveyedGround.neighbour[column]) {
      if (adjacent < 0) {
        throw surveyedGround
            .stop(
                "The bank around Water body points for "
                    + body.name.text()
                    + " extends outside Areas.",
                column,
                body.sourceTopY)
            .at(body.subject("points"));
      }
      if (footprint.get(adjacent)) {
        continue;
      }
      if (!isBankOf(adjacent, body)) {
        addBank(adjacent, body);
      }
      for (int y = body.bedTopY + 1; y <= body.sourceTopY; y++) {
        if (surveyedGround.waterAt(
            surveyedGround.worldX[adjacent], y, surveyedGround.worldZ[adjacent])) {
          throw surveyedGround.stop(
              "Existing water or lava touches the bank for "
                  + body.name.text()
                  + " at Y "
                  + y
                  + ". The snapshot must show water sources and sealed banks.",
              adjacent,
              y);
        }
      }
    }
  }

  private boolean isBankOf(int column, Body body) {
    return isBankColumn(column) && Arrays.asList(bodiesByBankColumn[column]).contains(body);
  }

  /// Makes a column the body's bank. A second body shares it only where a structure seals or spills
  /// each cell that any of its bodies holds water against, so no bank of ground is shared.
  private void addBank(int column, Body body) {
    if (!isBankColumn(column)) {
      bodiesByBankColumn[column] = new Body[] {body};
      return;
    }

    Body[] sharing =
        Arrays.copyOf(bodiesByBankColumn[column], bodiesByBankColumn[column].length + 1);
    sharing[sharing.length - 1] = body;
    for (Body beside : sharing) {
      for (int y = beside.bedTopY + 1; y <= beside.sourceTopY; y++) {
        if (!surveyedGround.sealed(column, y) && !surveyedGround.spills(column, y)) {
          throw overlap(body, sharing[0], column, y)
              .withReason(
                  overlapReason(body, sharing[0])
                      + " They may share a bank only where a structure seals or spills each block"
                      + " beside their water.");
        }
      }
    }
    bodiesByBankColumn[column] = sharing;
  }

  /// Names the water bodies whose beds or banks conflict.
  private Refusal overlap(Body body, Body other, int column) {
    return overlap(body, other, column, body.sourceTopY);
  }

  private Refusal overlap(Body body, Body other, int column, int y) {
    return surveyedGround.stop(overlapReason(body, other), column, y).at(body.subject("points"));
  }

  private static String overlapReason(Body body, Body other) {
    return "The footprint defined by Water body points for "
        + body.name.text()
        + " overlaps or shares a bank with "
        + other.name.text()
        + ".";
  }

  /// Pins only after the full survey so a shore-hold conflict cannot hide a crossing.
  private void pinFootprint(BitSet footprint, Body body, Grade rules, int[] candidate) {
    for (int i = footprint.nextSetBit(0); i >= 0; i = footprint.nextSetBit(i + 1)) {
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = surveyedGround.neighbour[i][direction];
        if (footprint.get(adjacent)) {
          // A road's height and the bed's differ, as does a bed raised to a structure's ground, so
          // the grade does not link them.
          if (rules.hasOpening[i] != rules.hasOpening[adjacent]
              || bedTopByColumn[i] != bedTopByColumn[adjacent]) {
            rules.addFace(i, direction);
          }
          continue;
        }
        rules.addFace(i, direction);
        if (!rules.hasPin[adjacent]) {
          try {
            rules.pin(adjacent, candidate[adjacent], 0, 0);
          } catch (Refusal refused) {
            throw refused.withReason(
                "The bank for "
                    + body.name.text()
                    + " cannot stay at its planned height. "
                    + refused.getMessage());
          }
        }
      }
      if (rules.hasOpening[i]) {
        // The road keeps its fitted height; its opening holds the water above the bed.
        continue;
      }
      try {
        rules.pin(i, bedTopByColumn[i], 0, 0);
      } catch (Refusal refused) {
        throw refused.withReason(
            "The bed for "
                + body.name.text()
                + " cannot be set at the height required by Water level Y "
                + body.sourceTopY
                + " and Water depth "
                + (body.sourceTopY - body.bedTopY)
                + " blocks. "
                + refused.getMessage());
      }
    }
  }

  /// Explains a missing seal underneath the surveyed or reconstructed bed.
  private Refusal gapUnderBed(Body body, int column, int gapY) {
    return surveyedGround.stop(
        "There is a gap underneath the bed for "
            + body.name.text()
            + " at Water depth "
            + (body.sourceTopY - body.bedTopY)
            + " blocks and Water level Y "
            + body.sourceTopY
            + ".",
        column,
        gapY);
  }

  /// Recognizes terrain suitable for a seal, including falling blocks that need backing.
  static boolean isKnownSealingBlock(String block) {
    String id = shortId(block);
    return ROCK.contains(id) || SOIL.contains(id) && !id.equals("mud");
  }

  /// Identifies the authorized source interval above a surveyed bed. A cell of a lake that a
  /// structure holds is no water.
  boolean isSourceCell(int column, int y) {
    var body = bodyByBedColumn[column];
    return body != null
        && y > bedTopByColumn[column]
        && y <= body.sourceTopY
        && !(body.shape == BasinShape.LAKE && holds(column, y));
  }

  /// Identifies columns whose surface comes from the water lining instead of the soil profile.
  ///
  /// Footprint validation requires an opening where a channel's bed crosses a fitted column. The
  /// fitted row lines that bed below the opening, and its roof stays part of the surrounding soil
  /// patch. A lake's bed that a structure stands in is lined like the rest of the lake.
  boolean usesStandaloneLining(int column, int target, boolean fittedFormation) {
    return stoodIn[column]
        || !fittedFormation
            && (isBedColumn(column)
                || isBankColumn(column)
                    && target == surveyedGround.intactTopY[column]
                    && !surveyedGround.kept[column]);
  }

  /// Lines only natural bank faces that survive grading and are not already the shore material.
  boolean replacesSurface(int column, Grade grade, int target) {
    return isBankColumn(column)
        && usesStandaloneLining(column, target, grade.isFittedFormation[column])
        && liningAt(column, target) != null;
  }

  /// Joins contiguous natural faces whose material differs from the specified shore material.
  ///
  /// Gaps and cells already lined end a run. Gaps are left open for containment to reject: lining
  /// may replace an existing face but may not build a missing bank. A spill cell is left as it is,
  /// and so is the cell directly over one where the shore would fall.
  ///
  /// A bed on a structure's footing is the exception. The shore goes into its sealing cells, from
  /// the ground up to the bed, as into any cell that a structure holds, and its blocks win there.
  List<Run> lining(int column, int target) {
    int low;
    int high;
    if (isBedColumn(column)) {
      low = Math.min(target, surveyedGround.intactTopY[column] + 1);
      high = target;
    } else {
      low = Integer.MAX_VALUE;
      high = Integer.MIN_VALUE;
      for (Body body : bodiesByBankColumn[column]) {
        low = Math.min(low, body.bedTopY + 1);
        high = Math.max(high, Math.min(target, body.sourceTopY + 1));
      }
    }

    var runs = new ArrayList<Run>();
    for (int y = low; y <= high; y++) {
      BlockState shore = liningAt(column, y);
      if (shore == null) {
        continue;
      }
      var below = runs.isEmpty() ? null : runs.getLast();
      if (below != null && below.high() == y - 1 && below.material().equals(shore)) {
        runs.set(runs.size() - 1, new Run(below.low(), y, shore));
      } else {
        runs.add(new Run(y, y, shore));
      }
    }
    return runs;
  }

  /// The shore that lines a cell of a bed or bank column, or null where the cell stays as it is.
  private BlockState liningAt(int column, int y) {
    boolean isBed = isBedColumn(column);
    Body body = isBed ? bodyByBedColumn[column] : bankLining(column, y);
    if (body == null || surveyedGround.keptOpen(column, y)) {
      return null;
    }
    String block = surveyedGround.block(column, y);
    boolean isLined =
        isKnownSealingBlock(block)
            ? !block.equals(body.shore.block())
            : isBed && surveyedGround.sealed(column, y);
    // A shore that falls would drop into a spill right under it.
    boolean staysBare = falls(body.shore.block()) && surveyedGround.keptOpen(column, y - 1);
    return isLined && !staysBare ? body.shore : null;
  }

  /// The stop for a falling shore that would stand on a spill, or null where no bank lining with
  /// one reaches the cell or the earthwork may not write it. The caller has a falling block there
  /// and judges whether the column takes a lining.
  Refusal shoreOverSpill(int column, int y, Name spill) {
    Body body = isBankColumn(column) ? bankLining(column, y) : null;
    if (body == null || !falls(body.shore.block()) || !surveyedGround.writable(column, y)) {
      return null;
    }
    return surveyedGround
        .stop(
            "The shore "
                + body.shore.block()
                + " for "
                + body.name.text()
                + " would fall into the spill of "
                + spill.text()
                + " under it.",
            column,
            y)
        .at(body.subject("shore"));
  }

  /// The first body in Landforms to fit whose bank lining reaches this cell: from just above its
  /// bed to one block over its water. Null between the levels of two bodies, and above them.
  private Body bankLining(int column, int y) {
    for (Body body : bodiesByBankColumn[column]) {
      if (y > body.bedTopY && y <= body.sourceTopY + 1) {
        return body;
      }
    }
    return null;
  }

  /// Lists every source as an exact write above the bed, never as a soil run.
  List<Placement> sources() {
    var cells = new ArrayList<Placement>();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      var body = bodyByBedColumn[i];
      if (body != null) {
        for (int y = bedTopByColumn[i] + 1; y <= body.sourceTopY; y++) {
          if (isSourceCell(i, y)) {
            var cell =
                Cell.fromWorldCoordinates(surveyedGround.worldX[i], y, surveyedGround.worldZ[i]);
            cells.add(new Placement(cell, SOURCE));
          }
        }
      }
    }
    return cells;
  }

  /// A falling face seals only when its uninterrupted stack reaches non-falling ground, or a
  /// sealing cell. Containment does not ask what stands in a sealing cell: the structure's promise
  /// is for the block it builds there, so a planned one and a built one answer alike.
  private boolean stableSeal(String[][] reconstructedCells, int column, int y) {
    for (int i = y - surveyedGround.minY; i >= 0; i--) {
      if (surveyedGround.keptOpen(column, surveyedGround.minY + i)) {
        return false;
      }
      if (surveyedGround.sealed(column, surveyedGround.minY + i)) {
        return true;
      }
      String id = observedSealBlock(reconstructedCells, column, surveyedGround.minY + i);
      if (!isKnownSealingBlock(id)) {
        return false;
      }
      if (!falls(id)) {
        return true;
      }
    }
    return false;
  }

  /// Containment uses the reconstructed block, but plan preflight must replay the exact capture at
  /// every cell in the seal, including ones the plan will leave alone.
  private String observedSealBlock(String[][] reconstructedCells, int column, int y) {
    surveyedGround.observeCapturedState(column, y);
    return reconstructedCells[column][y - surveyedGround.minY];
  }

  static boolean falls(String id) {
    return id.equals("minecraft:sand")
        || id.equals("minecraft:red_sand")
        || id.equals("minecraft:gravel");
  }

  /// A bottom-up excavation must not let the next sand block fall before its expected write. The
  /// same constraint protects reverse delivery when restoring the original column.
  private void verifyExcavationOrder(int column, Body body) {
    for (int y = bedTopByColumn[column] + 2; y <= surveyedGround.intactTopY[column]; y++) {
      if (falls(surveyedGround.block(column, y))) {
        throw surveyedGround.stop(
            "Digging the bed for "
                + body.name.text()
                + " would temporarily leave falling blocks unsupported at Y "
                + y
                + ".",
            column,
            y);
      }
    }
  }

  /// Checks real containment gaps before an unavailable captured biome can hide them.
  void verify(String[][] reconstructedCells, List<Placement> sources, Biomes biomes) {
    placeSources(reconstructedCells, sources);
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      Body body = bodyByBedColumn[i];
      if (body != null) {
        verifyContainment(reconstructedCells, i, body);
      }
    }
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      if (bodyByBedColumn[i] != null) verifyExcavationOrder(i, bodyByBedColumn[i]);
    }
    verifyClimate(biomes);
  }

  /// Adds only authorized sources to empty final cells without altering the intact survey.
  private void placeSources(String[][] reconstructedCells, List<Placement> sources) {
    for (var source : sources) {
      var cell = source.cell();
      int column = surveyedGround.at(cell.x(), cell.z());
      int y = cell.y();
      if (column < 0
          || !isSourceCell(column, y)
          || !surveyedGround.writable(column, y)
          || !SOURCE.equals(source.material())) {
        Body body = column < 0 ? null : bodyByBedColumn[column];
        if (body == null && column >= 0 && isBankColumn(column)) {
          body = bodiesByBankColumn[column][0];
        }
        String reason =
            body == null
                ? "The proposed water source cannot be placed here."
                : "The proposed water source for " + body.name.text() + " cannot be placed here.";
        throw new Refusal(reason, cell(cell.x(), y, cell.z()));
      }
      int yOffset = y - surveyedGround.minY;
      String existing = reconstructedCells[column][yOffset];
      if (!air(existing) || surveyedGround.waterAt(cell.x(), y, cell.z())) {
        throw surveyedGround.stop(
            "Adding water here for "
                + bodyByBedColumn[column].name.text()
                + " would replace existing blocks or fluids. The planned block is "
                + existing
                + ".",
            column,
            y);
      }

      // Untouched entries still share surveyed arrays; clone only before the first edit.
      if (reconstructedCells[column] == surveyedGround.cells[column]) {
        reconstructedCells[column] = reconstructedCells[column].clone();
      }
      reconstructedCells[column][yOffset] = SOURCE.block();
    }
  }

  /// Tests each source's actual final backing and every exposed bank face at its elevation.
  ///
  /// The footprint survey requires a complete cardinal ring, so every bed neighbour is present. A
  /// source may stand beside a spill, which is the one side where nothing holds it. A cell that a
  /// structure holds in the water is checked like a source, since its block may be waterlogged.
  private void verifyContainment(String[][] reconstructedCells, int column, Body body) {
    String[] bedColumn = reconstructedCells[column];
    int bedTopY = bedTopByColumn[column];
    int bedYOffset = bedTopY - surveyedGround.minY;
    if (!stableSeal(reconstructedCells, column, bedTopY)
        || !surveyedGround.sealed(column, bedTopY - 1)
            && !isKnownSealingBlock(observedSealBlock(reconstructedCells, column, bedTopY - 1))) {
      throw gapUnderBed(body, column, bedTopY);
    }
    if (!body.shore.block().equals(bedColumn[bedYOffset])) {
      throw surveyedGround
          .stop(
              "Bed and bank material "
                  + body.shore.block()
                  + " is missing from the bed for "
                  + body.name.text()
                  + ". The bed block is "
                  + bedColumn[bedYOffset]
                  + ".",
              column,
              bedTopY)
          .at(body.subject("shore"));
    }

    for (int y = bedTopY + 1; y <= body.sourceTopY; y++) {
      int yOffset = y - surveyedGround.minY;
      if (isSourceCell(column, y) && !SOURCE.block().equals(bedColumn[yOffset])) {
        throw surveyedGround.stop(
            "A water source is missing above the bed for " + body.name.text() + " at Y " + y + ".",
            column,
            y);
      }
      for (int adjacent : surveyedGround.neighbour[column]) {
        boolean isSameWater = bodyByBedColumn[adjacent] == body && y > bedTopByColumn[adjacent];
        if (!isSameWater
            && !surveyedGround.spills(adjacent, y)
            && !stableSeal(reconstructedCells, adjacent, y)) {
          String block = reconstructedCells[adjacent][yOffset];
          throw surveyedGround
              .stop(
                  "There is a gap in bank containment for "
                      + body.name.text()
                      + " at Water level Y "
                      + body.sourceTopY
                      + ". The bank block here is "
                      + block
                      + ".",
                  adjacent,
                  y)
              .at(body.subject("level"));
        }
      }
    }
  }

  /// Says where water may leave: one sentence for each body and formation whose spill a source
  /// stands beside, naming the first such cell by X, Z and Y. Bodies come in Landforms to fit
  /// order.
  List<String> spillReports() {
    var reports = new ArrayList<String>();
    for (Body body : bodies) {
      var named = new HashSet<Name>();
      for (int i = 0; i < surveyedGround.columnCount; i++) {
        if (bodyByBedColumn[i] != body) {
          continue;
        }
        for (int y = bedTopByColumn[i] + 1; y <= body.sourceTopY; y++) {
          for (int adjacent : surveyedGround.neighbour[i]) {
            if (!isSourceCell(i, y)
                || bodyByBedColumn[adjacent] == body
                || !surveyedGround.spills(adjacent, y)) {
              continue;
            }
            int x = surveyedGround.worldX[adjacent];
            int z = surveyedGround.worldZ[adjacent];
            Name formation = surveyedGround.claims.spillFormation(x, y, z);
            if (named.add(formation)) {
              reports.add(
                  "Water leaves "
                      + body.name.text()
                      + " at a spill of "
                      + formation.text()
                      + ", at "
                      + x
                      + " "
                      + y
                      + " "
                      + z
                      + ".");
            }
          }
        }
      }
    }
    return reports;
  }

  /// Requires non-freezing captured biome evidence at every surface column, not a site default.
  private void verifyClimate(Biomes biomes) {
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      var body = bodyByBedColumn[i];
      if (body == null) {
        continue;
      }
      var climate = biomes.at(surveyedGround.worldX[i], body.sourceTopY, surveyedGround.worldZ[i]);
      if (climate != Climate.STABLE) {
        String reason =
            climate == Climate.FREEZES
                ? "Water in "
                    + body.name.text()
                    + " freezes here at Water level Y "
                    + body.sourceTopY
                    + "."
                : "The captured surface biome cannot be read or does not confirm "
                    + "that water stays liquid here at Water level Y "
                    + body.sourceTopY
                    + " for "
                    + body.name.text()
                    + ".";
        throw surveyedGround.stop(reason, i, body.sourceTopY).at(body.subject("level"));
      }
    }
  }
}
