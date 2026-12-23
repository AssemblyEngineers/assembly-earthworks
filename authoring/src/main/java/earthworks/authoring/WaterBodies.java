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
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Excavates and lines water bodies without synthesizing missing banks.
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

  /// Describes one water body's bed elevation, highest source elevation and lining.
  private record Body(Name name, int bedTopY, int sourceTopY, BlockState shore) {
    StopSubject subject(String member) {
      return new StopSubject(name, Ground.name(member));
    }
  }

  static final BlockState SOURCE = new BlockState("minecraft:water", Map.of("level", "0"));
  private final Ground surveyedGround;
  // Both arrays use Ground's survey index. A bed and its banks share the same Body instance.
  private final Body[] bodyByBedColumn;
  private final Body[] bodyByBankColumn;
  private boolean footprintsFrozen;

  WaterBodies(Ground ground) {
    this.surveyedGround = ground;
    bodyByBedColumn = new Body[ground.columnCount];
    bodyByBankColumn = new Body[ground.columnCount];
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

    var body = new Body(element.name(), bedTopY, (int) level, new BlockState(shore, Map.of()));
    surveyFootprint(footprint, body, shape, rules);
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
    return bodyByBankColumn[column] != null;
  }

  /// Claims each bed and bank, refusing fluid displacement, crossings and unsurveyed sides.
  private void surveyFootprint(BitSet footprint, Body body, BasinShape shape, Grade rules) {
    int sourceTopY = body.sourceTopY;
    int bedTopY = body.bedTopY;
    for (int i = footprint.nextSetBit(0); i >= 0; i = footprint.nextSetBit(i + 1)) {
      Body other = isBedColumn(i) ? bodyByBedColumn[i] : bodyByBankColumn[i];
      if (other != null) {
        throw overlap(body, other, i);
      }
      if (rules.isFittedFormation[i]) {
        requireHoldingOpening(shape, body, i, rules, footprint);
      }

      requireBed(body, i);
      for (int y = bedTopY; y <= Math.max(sourceTopY, surveyedGround.intactTopY[i]); y++) {
        if (y > bedTopY && y <= sourceTopY && surveyedGround.sealed(i, y)) {
          throw floodedSeal(body, i, y);
        }
        if (surveyedGround.waterAt(surveyedGround.worldX[i], y, surveyedGround.worldZ[i])) {
          throw surveyedGround.stop(
              "Digging the bed for "
                  + body.name.text()
                  + " would change existing water or lava at Y "
                  + y
                  + ".",
              i,
              y);
        }
      }
      bodyByBedColumn[i] = body;
      surveyBanks(footprint, body, i);
    }
  }

  /// Requires ground or a structure's footing in the two cells under the water. A footing that
  /// stands higher than the ground must reach down to it, since Earthworks fills no void under one.
  private void requireBed(Body body, int column) {
    int bedTopY = body.bedTopY;
    for (int y = bedTopY; y >= bedTopY - 1; y--) {
      if (!surveyedGround.sealed(column, y)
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

  /// Lets a channel cross a fitted column only through an opening that holds it, and stops the job
  /// otherwise, naming the channel and the crossing.
  ///
  /// The opening must begin at the lowest water cell, just above the bed, and reach the water
  /// level. A lake never crosses a fitted formation.
  private void requireHoldingOpening(
      BasinShape shape, Body body, int column, Grade rules, BitSet footprint) {
    String channel = "The channel defined by Water body points for " + body.name.text();
    int level = body.sourceTopY;
    if (shape != BasinShape.CHANNEL) {
      throw surveyedGround
          .stop(
              "The lake defined by Water body points for "
                  + body.name.text()
                  + " overlaps a fitted road or other structure.",
              column,
              level)
          .at(body.subject("points"));
    }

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
      Body adjacentBank = bodyByBankColumn[adjacent];
      if (isBedColumn(adjacent) || adjacentBank != null && adjacentBank != body) {
        Body other = isBedColumn(adjacent) ? bodyByBedColumn[adjacent] : adjacentBank;
        throw overlap(body, other, adjacent);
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
      bodyByBankColumn[adjacent] = body;
    }
  }

  /// Names the water bodies whose beds or banks conflict.
  private Refusal overlap(Body body, Body other, int column) {
    return surveyedGround
        .stop(
            "The footprint defined by Water body points for "
                + body.name.text()
                + " overlaps or shares a bank with "
                + other.name.text()
                + ".",
            column,
            body.sourceTopY)
        .at(body.subject("points"));
  }

  /// Pins only after the full survey so a shore-hold conflict cannot hide a crossing.
  private void pinFootprint(BitSet footprint, Body body, Grade rules, int[] candidate) {
    for (int i = footprint.nextSetBit(0); i >= 0; i = footprint.nextSetBit(i + 1)) {
      for (int direction = 0; direction < 4; direction++) {
        int adjacent = surveyedGround.neighbour[i][direction];
        if (footprint.get(adjacent)) {
          // The road's height and the bed's differ, so the grade does not link them.
          if (rules.hasOpening[i] != rules.hasOpening[adjacent]) {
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
        rules.pin(i, body.bedTopY, 0, 0);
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

  /// Identifies the authorized source interval above a surveyed bed.
  boolean isSourceCell(int column, int y) {
    var body = bodyByBedColumn[column];
    return body != null && y > body.bedTopY && y <= body.sourceTopY;
  }

  /// Identifies columns whose surface comes from the water lining instead of the soil profile.
  ///
  /// Footprint validation requires an opening where a bed crosses a fitted column. The fitted row
  /// lines that bed below the opening, and its roof stays part of the surrounding soil patch.
  boolean usesStandaloneLining(int column, int target, boolean fittedFormation) {
    return !fittedFormation
        && (isBedColumn(column)
            || isBankColumn(column)
                && target == surveyedGround.intactTopY[column]
                && !surveyedGround.kept[column]);
  }

  /// Lines only natural bank faces that survive grading and are not already the shore material.
  boolean replacesSurface(int column, Grade grade, int target) {
    var body = bodyByBankColumn[column];
    if (body == null
        || !usesStandaloneLining(column, target, grade.isFittedFormation[column])
        || target <= body.bedTopY
        || target > body.sourceTopY + 1) {
      return false;
    }
    String existing = surveyedGround.block(column, target);
    return isKnownSealingBlock(existing) && !body.shore.block().equals(existing);
  }

  /// Joins contiguous natural faces whose material differs from the specified shore material.
  ///
  /// Gaps and cells already lined end a run. Gaps are left open for containment to reject: lining
  /// may replace an existing face but may not build a missing bank.
  ///
  /// A bed on a structure's footing is the exception. The shore goes into its sealing cells, from
  /// the ground up to the bed, as into any cell that a structure holds, and its blocks win there.
  List<Run> lining(int column, int target) {
    Body bed = bodyByBedColumn[column];
    boolean isBed = bed != null;
    Body body = isBed ? bed : bodyByBankColumn[column];
    int low = isBed ? Math.min(target, surveyedGround.intactTopY[column] + 1) : body.bedTopY + 1;
    int high = isBed ? target : Math.min(target, body.sourceTopY + 1);
    var runs = new ArrayList<Run>();
    int start = low;
    for (int y = low; y <= high; y++) {
      String block = surveyedGround.block(column, y);
      boolean natural = isKnownSealingBlock(block);
      boolean footing = isBed && !natural && surveyedGround.sealed(column, y);
      if (footing || natural && !block.equals(body.shore.block())) {
        continue;
      }
      if (y > start) {
        runs.add(new Run(start, y - 1, body.shore));
      }
      start = y + 1;
    }
    if (start <= high) {
      runs.add(new Run(start, high, body.shore));
    }
    return runs;
  }

  /// Lists every source as an exact write above the bed, never as a soil run.
  List<Placement> sources() {
    var cells = new ArrayList<Placement>();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      var body = bodyByBedColumn[i];
      if (body != null) {
        for (int y = body.bedTopY + 1; y <= body.sourceTopY; y++) {
          var cell =
              Cell.fromWorldCoordinates(surveyedGround.worldX[i], y, surveyedGround.worldZ[i]);
          cells.add(new Placement(cell, SOURCE));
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

  private static boolean falls(String id) {
    return id.equals("minecraft:sand")
        || id.equals("minecraft:red_sand")
        || id.equals("minecraft:gravel");
  }

  /// A bottom-up excavation must not let the next sand block fall before its expected write. The
  /// same constraint protects reverse delivery when restoring the original column.
  private void verifyExcavationOrder(int column, Body body) {
    for (int y = body.bedTopY + 2; y <= surveyedGround.intactTopY[column]; y++) {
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
        if (body == null && column >= 0) {
          body = bodyByBankColumn[column];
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
  /// The footprint survey requires a complete cardinal ring, so every bed neighbour is present.
  private void verifyContainment(String[][] reconstructedCells, int column, Body body) {
    String[] bedColumn = reconstructedCells[column];
    int bedYOffset = body.bedTopY - surveyedGround.minY;
    if (!stableSeal(reconstructedCells, column, body.bedTopY)
        || !surveyedGround.sealed(column, body.bedTopY - 1)
            && !isKnownSealingBlock(
                observedSealBlock(reconstructedCells, column, body.bedTopY - 1))) {
      throw gapUnderBed(body, column, body.bedTopY);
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
              body.bedTopY)
          .at(body.subject("shore"));
    }

    for (int y = body.bedTopY + 1; y <= body.sourceTopY; y++) {
      int yOffset = y - surveyedGround.minY;
      if (!SOURCE.block().equals(bedColumn[yOffset])) {
        throw surveyedGround.stop(
            "A water source is missing above the bed for " + body.name.text() + " at Y " + y + ".",
            column,
            y);
      }
      for (int adjacent : surveyedGround.neighbour[column]) {
        if (bodyByBedColumn[adjacent] != body && !stableSeal(reconstructedCells, adjacent, y)) {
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
