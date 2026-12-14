package earthworks.authoring;

import static earthworks.authoring.Forest.UP;
import static earthworks.authoring.Ground.air;
import static earthworks.authoring.Ground.key;
import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.shortId;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.Forest.Tree;
import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.SolvedWriter.Layered;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Samples intact columns, including empty ones, to match vegetation density.
final class Replant {
  private static final int SAMPLE_RADIUS = 12;
  private static final int MAX_TREE_CELLS = 2_500;
  private static final String GRASS = "minecraft:grass_block";
  private static final String PLANTING_SAMPLE = "replant_from";
  private static final Member PLANTING_SLOPE =
      Member.optional(name("replant_slope"), Member.Type.NUMBER);

  /// Only single-cell plants that can be placed safely with their default block state.
  private static final Set<String> SIMPLE =
      Set.of(
          "grass",
          "short_grass",
          "fern",
          "dandelion",
          "poppy",
          "blue_orchid",
          "allium",
          "azure_bluet",
          "red_tulip",
          "orange_tulip",
          "white_tulip",
          "pink_tulip",
          "oxeye_daisy",
          "cornflower",
          "lily_of_the_valley",
          "dead_bush");

  /// An intact ground surface that may or may not have vegetation above it.
  private record Sample(ForestCell ground, String surface) {}

  private final Landscape landscape;
  private final Ground surveyedGround;
  private final Rational maxPlantingSlope;

  /// Null uses unchanged nearby dry columns. An explicit box may be outside the work areas.
  private final Box explicitDonorBox;

  /// Reads the planting grade limit and an optional alternative to nearby intact donor ground.
  Replant(Landscape landscape, Element element) {
    this.landscape = landscape;
    surveyedGround = landscape.surveyedGround;
    var replantFrom = name(PLANTING_SAMPLE);
    maxPlantingSlope = element.numberOrDefault(PLANTING_SLOPE);
    if (maxPlantingSlope.numerator() < 0) {
      String slope = maxPlantingSlope.numerator() + "/" + maxPlantingSlope.denominator();
      throw new Refusal(
              "Planting slope limit is "
                  + slope
                  + " and cannot be negative. Details: replant_slope must be nonnegative; got "
                  + slope
                  + ".",
              surveyedGround.bounds)
          .at(surveyedGround.subject("replant_slope"));
    }

    explicitDonorBox = element.has(replantFrom) ? element.box(replantFrom) : null;
    if (explicitDonorBox != null
        && (!isBlockPosition(explicitDonorBox.min()) || !isBlockPosition(explicitDonorBox.max()))) {
      throw new Refusal(
              "Planting sample area runs from "
                  + Ground.boxCoordinates(explicitDonorBox)
                  + " and has coordinates outside the supported range."
                  + " Details: replant_from coordinates must fit signed 32-bit blocks.",
              explicitDonorBox)
          .at(surveyedGround.subject(PLANTING_SAMPLE));
    }
  }

  /// The captured-world API addresses each block with signed 32-bit coordinates.
  private static boolean isBlockPosition(Position position) {
    return (int) position.x() == position.x()
        && (int) position.y() == position.y()
        && (int) position.z() == position.z();
  }

  /// Chooses the donor policy once before matching the finished columns.
  void place(List<Layered> rows) {
    if (explicitDonorBox == null) {
      var nearby = nearbySamples();
      plantFrom(
          rows, landscape.forest, (row, surface, seed) -> sampleNearby(nearby, row, surface, seed));
    } else {
      var source = new Forest(surveyedGround);
      Map<String, List<Sample>> bySurface;
      try {
        bySurface = explicitSamples(source);
      } catch (Refusal refused) {
        throw refused.at(surveyedGround.subject(PLANTING_SAMPLE));
      }
      plantFrom(rows, source, (_, surface, seed) -> sampleSurface(bySurface, surface, seed));
    }
  }

  /// Selects an intact donor for the destination column and exposed substrate, or no sample.
  @FunctionalInterface
  private interface DonorSelection {
    Sample sample(Layered row, String surface, long seed);
  }

  /// Matches each gentle changed column to an intact sample on the same substrate.
  private void plantFrom(List<Layered> rows, Forest source, DonorSelection donors) {
    for (var row : rows) {
      int column = surveyedGround.at(row.x(), row.z());
      if (row.intactY() == row.targetY() || landscape.grade.hasPin[column] || !gentle(column)) {
        continue;
      }
      String surface = finishedSurface(column, row);
      long seed = mix(key(row.x(), row.z()));
      Sample sample = donors.sample(row, surface, seed);
      if (sample != null) {
        var destination = new ForestCell(row.x(), row.targetY() + 1, row.z());
        placeSample(source, sample, destination);
      }
    }
  }

  /// Offers only dry, untouched columns as nearby donors, whether vegetated or not.
  ///
  /// Sampling bare columns as well as vegetated ones preserves the local planting density.
  private Map<Long, Sample> nearbySamples() {
    var samples = new HashMap<Long, Sample>();
    for (int i = 0; i < surveyedGround.columnCount; i++) {
      int y = surveyedGround.intactTopY[i];
      if (landscape.target[i] == y && !surveyedGround.wet[i]) {
        var ground = new ForestCell(surveyedGround.worldX[i], y, surveyedGround.worldZ[i]);
        samples.put(key(ground.x(), ground.z()), new Sample(ground, surveyedGround.block(i, y)));
      }
    }
    return samples;
  }

  /// Captures and partitions the explicit donor box before assigning samples by substrate.
  ///
  /// The box supplies its own substrate mix, including bare columns to preserve its density.
  private Map<String, List<Sample>> explicitSamples(Forest source) {
    var samples = new ArrayList<Sample>();
    for (long x = explicitDonorBox.min().x(); x <= explicitDonorBox.max().x(); x++) {
      for (long z = explicitDonorBox.min().z(); z <= explicitDonorBox.max().z(); z++) {
        var sample = captureSourceColumn(source, (int) x, (int) z);
        if (sample != null) {
          samples.add(sample);
        }
      }
    }
    source.partition();

    var bySurface = new HashMap<String, List<Sample>>();
    for (Sample sample : samples) {
      bySurface.computeIfAbsent(sample.surface, _ -> new ArrayList<>()).add(sample);
      if (treeOnDirt(sample, source)) {
        bySurface.computeIfAbsent(GRASS, _ -> new ArrayList<>()).add(sample);
      }
    }
    return bySurface;
  }

  /// Captures all donor vegetation but uses only the highest natural block as the substrate.
  private Sample captureSourceColumn(Forest source, int x, int z) {
    Sample sample = null;
    for (long y = explicitDonorBox.max().y(); y >= explicitDonorBox.min().y(); y--) {
      String block = surveyedGround.read(x, (int) y, z);
      source.capture(x, (int) y, z, block);
      if (sample == null && surveyedGround.natural.contains(block)) {
        sample = new Sample(new ForestCell(x, (int) y, z), block);
      }
    }
    return sample;
  }

  /// Reads the substrate that will actually be exposed, including any replacement layer.
  private String finishedSurface(int column, Layered row) {
    String surface = surveyedGround.block(column, row.targetY());
    for (var run : row.runs()) {
      if (run.high() == row.targetY()) {
        surface = run.material().block();
      }
    }
    return surface;
  }

  /// Uses deterministic reservoir sampling over the local cardinal-radius donor window.
  ///
  /// Signed x/z iteration and a seed derived from the destination column keep resampling stable.
  private Sample sampleNearby(Map<Long, Sample> samples, Layered row, String surface, long seed) {
    int count = 0;
    Sample donor = null;
    for (int offsetX = -SAMPLE_RADIUS; offsetX <= SAMPLE_RADIUS; offsetX++) {
      for (int offsetZ = -SAMPLE_RADIUS; offsetZ <= SAMPLE_RADIUS; offsetZ++) {
        if (Math.abs(offsetX) + Math.abs(offsetZ) > SAMPLE_RADIUS) {
          continue;
        }
        Sample sample = samples.get(key(row.x() + offsetX, row.z() + offsetZ));
        if (sample == null
            || !sample.surface.equals(surface)
                && !(surface.equals(GRASS) && treeOnDirt(sample, landscape.forest))) {
          continue;
        }
        count++;
        if (Long.remainderUnsigned(mix(seed + count), count) == 0) {
          donor = sample;
        }
      }
    }
    return donor;
  }

  private static Sample sampleSurface(
      Map<String, List<Sample>> bySurface, String surface, long seed) {
    List<Sample> matching = bySurface.get(surface);
    return matching == null
        ? null
        : matching.get((int) Long.remainderUnsigned(seed, matching.size()));
  }

  /// Uses finished blocks and never falls back to copying a partial or data-bearing tree.
  private void placeSample(Forest source, Sample sample, ForestCell destination) {
    ForestCell root = sample.ground.step(UP);
    Tree tree = source.treeByCell.get(root);
    if (tree != null
        && tree.root.equals(root)
        && !tree.incomplete
        && !tree.containsData
        && tree.cells().size() <= MAX_TREE_CELLS) {
      // Losing any part of the crown changes the shape, so skip rather than copy a fragment.
      if (source.hasWholeCrown(tree)) {
        placeTree(source, tree, root, destination);
      }
      return;
    }

    String plant = source.capturedVegetation.get(root);
    if (plant != null && SIMPLE.contains(shortId(plant)) && space(destination)) {
      landscape.planted.put(destination, plant);
    }
  }

  /// Checks the whole translated tree before recording any of its placements.
  private void placeTree(Forest source, Tree tree, ForestCell root, ForestCell destination) {
    int offsetX = destination.x() - root.x();
    int offsetY = destination.y() - root.y();
    int offsetZ = destination.z() - root.z();
    var copy = new TreeMap<ForestCell, String>();
    for (ForestCell part : tree.cells()) {
      ForestCell translated = part.shift(offsetX, offsetY, offsetZ);
      if (!space(translated)) {
        return;
      }
      copy.put(translated, source.capturedVegetation.get(part));
    }
    landscape.planted.putAll(copy);
  }

  /// Treats natural trunk-base dirt as grass so grass slopes can still sample native trees.
  private static boolean treeOnDirt(Sample sample, Forest source) {
    if (!sample.surface.equals("minecraft:dirt")) {
      return false;
    }
    ForestCell root = sample.ground.step(UP);
    Tree tree = source.treeByCell.get(root);
    return tree != null && tree.root.equals(root);
  }

  /// Checks the configured slope in every surveyed cardinal direction.
  private boolean gentle(int column) {
    long limit = maxPlantingSlope.numerator() / maxPlantingSlope.denominator();
    for (int adjacent : surveyedGround.neighbour[column]) {
      if (adjacent >= 0
          && Math.abs((long) landscape.target[adjacent] - landscape.target[column]) > limit) {
        return false;
      }
    }
    return true;
  }

  /// Accepts air or a cell vacated by this solve, but never protected or fitted space.
  private boolean space(ForestCell position) {
    int column = landscape.column(position);
    int y = position.y();
    if (column < 0
        || y <= landscape.target[column]
        || !surveyedGround.writable(column, y)
        || landscape.grade.hasPin[column]
        || y <= landscape.target[column] + landscape.grade.clearanceAbove[column]
        || landscape.planted.containsKey(position)) {
      return false;
    }

    // Above the finished top, even intact natural solid is vacant if the cut removes it.
    String block = surveyedGround.block(column, y);
    return air(block)
        || landscape.exactClears.containsKey(position)
        || y <= surveyedGround.intactTopY[column] && surveyedGround.natural.contains(block);
  }

  /// Mixes only the column key and sample index; no world state or random seed enters the choice.
  private static long mix(long value) {
    value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
    value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
    return value ^ (value >>> 31);
  }
}
