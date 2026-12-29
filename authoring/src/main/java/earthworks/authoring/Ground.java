package earthworks.authoring;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Gap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.ElementAreaPath;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The intact survey grid shared by grading, material selection and verification.
final class Ground implements HistoryRules, Forest.Blocks {
  static final String AIR = "minecraft:air";

  /// A footing on rock bears only where the rock is three blocks deep.
  private static final int BEARING_DEPTH = 3;

  static final int[] DX = {-1, 1, 0, 0};
  static final int[] DZ = {0, 0, -1, 1};
  static final Set<String> ROCK =
      Set.of(
          "stone",
          "andesite",
          "granite",
          "diorite",
          "deepslate",
          "tuff",
          "calcite",
          "sandstone",
          "red_sandstone",
          "coal_ore",
          "copper_ore",
          "iron_ore",
          "gold_ore",
          "lapis_ore",
          "redstone_ore",
          "diamond_ore",
          "emerald_ore",
          "deepslate_coal_ore",
          "deepslate_copper_ore",
          "deepslate_iron_ore",
          "deepslate_gold_ore",
          "deepslate_lapis_ore",
          "deepslate_redstone_ore",
          "deepslate_diamond_ore",
          "deepslate_emerald_ore");
  static final Set<String> SOIL =
      Set.of(
          "grass_block",
          "dirt",
          "coarse_dirt",
          "rooted_dirt",
          "podzol",
          "mycelium",
          "gravel",
          "sand",
          "red_sand",
          "clay",
          "mud");

  /// Narrows a declared value to the authoring grid's integer units with a located refusal.
  static int designInt(String label, long value, Box box) {
    if ((int) value != value) {
      throw outOfRange(label, "expected a signed 32-bit integer", value, box);
    }
    return (int) value;
  }

  static int designInt(String label, long value, Box box, StopSubject subject) {
    if ((int) value != value) {
      throw outOfRange(label, "expected a signed 32-bit integer", value, box).at(subject);
    }
    return (int) value;
  }

  /// Locates a Box coordinate that the authoring grid cannot represent.
  private static void requireAreaCoordinate(String label, String coordinate, long value, Box box) {
    if ((int) value != value) {
      throw outOfRange(
          label, "areas.box " + coordinate + " must fit a signed 32-bit integer", value, box);
    }
  }

  /// Keeps the grid's exact representable type and overflowing value in the diagnostic.
  private static Refusal outOfRange(String label, String requirement, long value, Box box) {
    return new Refusal(
        label
            + " is "
            + value
            + ", outside the supported range. Details: "
            + requirement
            + "; got "
            + value
            + ".",
        box);
  }

  static Name name(String text) {
    return new Name(text);
  }

  static List<Box> optionalBoxes(Element element, String member) {
    var key = name(member);
    return element.has(key) ? declaredBoxes(element, key) : List.of();
  }

  private static List<Box> requiredBoxes(Element element, String member) {
    return declaredBoxes(element, name(member));
  }

  /// Keeps declaration order because the first work area owns an overlapping column.
  private static List<Box> declaredBoxes(Element element, Name key) {
    var result = new ArrayList<Box>();
    for (int i = 0; i < element.count(key); i++) {
      result.add(element.record(key, i).box(name("box")));
    }
    return List.copyOf(result);
  }

  static boolean covers(Box box, long x, long z) {
    return x >= box.min().x() && x <= box.max().x() && z >= box.min().z() && z <= box.max().z();
  }

  static boolean contains(Box box, long x, long y, long z) {
    return covers(box, x, z) && y >= box.min().y() && y <= box.max().y();
  }

  static Box cell(int x, int y, int z) {
    var position = new Position(x, y, z);
    return new Box(position, position);
  }

  static String boxCoordinates(Box box) {
    return coordinates(box.min()) + " to " + coordinates(box.max());
  }

  private static String coordinates(Position position) {
    return "(" + position.x() + ", " + position.y() + ", " + position.z() + ")";
  }

  /// Packs a column key so signed long order matches signed x, then signed z.
  static long key(int x, int z) {
    return (long) x << 32 | Integer.toUnsignedLong(z ^ Integer.MIN_VALUE);
  }

  static String shortId(String id) {
    return id.startsWith("minecraft:") ? id.substring(10) : id;
  }

  /// Treats ice and aquatic vegetation as fluid rather than material backing.
  static boolean fluid(String id) {
    return switch (id) {
      case "minecraft:water",
          "minecraft:lava",
          "minecraft:ice",
          "minecraft:frosted_ice",
          "minecraft:blue_ice",
          "minecraft:packed_ice",
          "minecraft:bubble_column",
          "minecraft:kelp",
          "minecraft:kelp_plant",
          "minecraft:seagrass",
          "minecraft:tall_seagrass" ->
          true;
      default -> false;
    };
  }

  static boolean air(String block) {
    return AIR.equals(block)
        || "minecraft:cave_air".equals(block)
        || "minecraft:void_air".equals(block);
  }

  /// The built-in rock and soil IDs with the ones a site adds to them.
  static Set<String> naturalGround(List<String> extra) {
    var blocks = new HashSet<String>();
    for (String rock : ROCK) {
      blocks.add("minecraft:" + rock);
    }
    for (String soil : SOIL) {
      blocks.add("minecraft:" + soil);
    }
    blocks.addAll(extra);
    return blocks;
  }

  final Set<String> natural = new HashSet<>();
  final List<Box> areas;
  final List<Box> keep;
  final List<Box> protectedBoxes;
  final Name earthwork;
  final Box bounds;

  // A survey column is the dense ordinal in the union of area footprints sorted by signed (x,z).
  // worldX/worldZ recover the coordinates; columnByKey maps the packed coordinates back to it.
  // areaId is the first area declaration covering the column, not permission to write at every Y.
  final int columnCount;
  final int minY;
  final int maxY;
  final int[] worldX;
  final int[] worldZ;
  // The intact top is the highest captured natural solid, not the top of the declared area.
  final int[] intactTopY;
  final int[] areaId;
  // neighbour[column][direction] is west, east, north, south; -1 is absent, direction ^ 1 opposite.
  final int[][] neighbour;
  // A missing neighbour marks a boundary. A keep holds the column only if it contains its top.
  final boolean[] boundary;
  final boolean[] wet;
  final boolean[] kept;
  // cells[column][y - minY] covers the full inclusive site height, even outside an area's Y range.
  final String[][] cells;
  private final Map<Long, Integer> columnByKey;
  private final AreaCoverage[] areaCoverage;
  private final WorldView intactWorld;
  private final SnapshotWorld capturedWorld;
  final SurveyClaims claims;
  private final List<Pad> pads;
  // The cells that a building of the design holds, which the survey reads as before the building.
  private final Set<Cell> builtCells = new HashSet<>();
  private final Set<Cell> cutFloors = new HashSet<>();
  // Highest non-lava fluid encountered from the sky down to intact ground across the whole survey.
  // Without such a sample the level is Integer.MIN_VALUE; it is not a per-body water surface.
  int waterLevel = Integer.MIN_VALUE;

  /// Tells which cells of the survey a building of this design holds, and the block that the survey
  /// reads in each of them. The candidates include blocks that can pass for terrain or trees.
  interface Buildings {
    Map<Cell, BlockState> find(HistoryRules survey, List<Cell> candidates);

    /// The earlier survey and the original runs of columns with writes, if any.
    default @Nullable IntactGround previous() {
      return null;
    }
  }

  Ground(Problem problem, Job job) {
    this(problem, job, problem.world(), new SurveyClaims(List.of(), Map.of()));
  }

  Ground(Problem problem, Job job, WorldView intact, SurveyClaims claims) {
    this(problem, job, intact, claims, (_, _) -> Map.of());
  }

  /// Captures columns before inferring waterlogged cells from the complete survey. `intact` shows
  /// each claimed cell as it was before its structure, once the claims are placed on the columns.
  Ground(Problem problem, Job job, WorldView intact, SurveyClaims claims, Buildings buildings) {
    Element element = problem.element();
    earthwork = element.name();
    bounds = problem.bounds();
    minY = designInt("Min Y in Site bounds", bounds.min().y(), bounds);
    maxY = designInt("Max Y in Site bounds", bounds.max().y(), bounds);
    areas = requiredBoxes(element, "areas");
    // Moving a distant earthwork must not invalidate the accepted survey. The Engine records
    // this intersection query, including an empty result, and repeats it when checking the solve.
    refuseSharedWork(problem.intersectingAreaPaths(areas));
    keep = optionalBoxes(element, "keep");
    pads = readPads(element);
    protectedBoxes = problem.protections();

    natural.addAll(naturalGround(SiteDefaults.extraNatural(element)));

    var columns = workColumns();
    columnCount = columns.size();
    if (columnCount == 0) {
      throw new Refusal(
              "Areas must contain at least one Box before solving. Details: earthwork has no work columns.",
              bounds)
          .at(subject("areas"));
    }
    worldX = new int[columnCount];
    worldZ = new int[columnCount];
    intactTopY = new int[columnCount];
    areaId = new int[columnCount];
    neighbour = new int[columnCount][4];
    boundary = new boolean[columnCount];
    wet = new boolean[columnCount];
    kept = new boolean[columnCount];
    cells = new String[columnCount][];
    columnByKey = new HashMap<>();
    areaCoverage = new AreaCoverage[columnCount];
    intactWorld = intact;
    capturedWorld = problem.world();
    this.claims = claims;
    claims.place(columns.keySet(), minY, maxY, earthwork, new DefaultBlockStates(problem));

    capture(columns, job, buildings);
    connectNeighbours();
    markWaterloggedSurfaces();
  }

  /// Stops before surveying even when neither earthwork would write the shared cells.
  private void refuseSharedWork(List<ElementAreaPath> peers) {
    for (var peer : peers) {
      var other = peer.area().box();
      for (int area = 0; area < areas.size(); area++) {
        var own = areas.get(area);
        long x = Math.max(own.min().x(), other.min().x());
        long y = Math.max(own.min().y(), other.min().y());
        long z = Math.max(own.min().z(), other.min().z());
        long endX = Math.min(own.max().x(), other.max().x());
        long endY = Math.min(own.max().y(), other.max().y());
        long endZ = Math.min(own.max().z(), other.max().z());

        if (x <= endX && y <= endY && z <= endZ) {
          var overlap = new Box(new Position(x, y, z), new Position(endX, endY, endZ));
          String peerName = peer.area().element().text();
          String path = peerName + "." + peer.memberPath();
          throw new Refusal(
                  "Area "
                      + (area + 1)
                      + " overlaps an area in "
                      + peerName
                      + ". Details: Work area overlaps "
                      + path
                      + ".",
                  overlap)
              .at(subject("areas", area, "box"));
        }
      }
    }
  }

  /// Expands each footprint once, retaining its Y interval at every covered column.
  private NavigableMap<Long, AreaCoverage.Memberships> workColumns() {
    var columns = new TreeMap<Long, AreaCoverage.Memberships>();
    for (int area = 0; area < areas.size(); area++) {
      Box box = areas.get(area);
      validateArea(box, area);
      Position min = box.min();
      Position max = box.max();
      // Both Y endpoints fit int because the validated Site bounds contain the Area.
      var interval = new AreaCoverage.Interval((int) min.y(), (int) max.y(), area);
      for (long x = min.x(); x <= max.x(); x++) {
        for (long z = min.z(); z <= max.z(); z++) {
          columns
              .computeIfAbsent(key((int) x, (int) z), _ -> new AreaCoverage.Memberships())
              .add(interval);
        }
      }
    }
    return columns;
  }

  /// Checks representable column coordinates before Site containment, in declaration order.
  private void validateArea(Box box, int area) {
    Position min = box.min();
    Position max = box.max();
    try {
      requireAreaCoordinate("Box Min X", "minimum X", min.x(), box);
      requireAreaCoordinate("Box Min Z", "minimum Z", min.z(), box);
      requireAreaCoordinate("Box Max X", "maximum X", max.x(), box);
      requireAreaCoordinate("Box Max Z", "maximum Z", max.z(), box);
    } catch (Refusal refused) {
      throw refused.at(subject("areas", area, "box"));
    }
    if (!contains(bounds, min.x(), min.y(), min.z())
        || !contains(bounds, max.x(), max.y(), max.z())) {
      throw new Refusal(
              "The Box for Area "
                  + (area + 1)
                  + " runs from "
                  + boxCoordinates(box)
                  + " and extends beyond Site bounds. Details: area outside site bounds.",
              box)
          .at(subject("areas", area, "box"));
    }
  }

  /// Freezes each column in index order, sharing equal IDs across the survey. A column with a block
  /// that would stop the solve finds its ground only once the buildings are known.
  private void capture(
      NavigableMap<Long, AreaCoverage.Memberships> columns, Job job, Buildings buildings) {
    int columnHeight = designInt("Height of Site bounds in blocks", (long) maxY - minY + 1, bounds);
    var ids = new HashMap<String, String>();
    var unexplained = new ArrayList<Cell>();
    var waiting = new ArrayList<Integer>();
    int column = 0;
    for (var entry : columns.entrySet()) {
      long key = entry.getKey();
      columnByKey.put(key, column);
      worldX[column] = (int) (key >> 32);
      worldZ[column] = (int) key ^ Integer.MIN_VALUE;
      var memberships = entry.getValue();
      areaId[column] = memberships.firstRow();
      if ((column & 63) == 0 && job.cancelled()) {
        throw new Refusal("Solve was cancelled while reading the ground.", bounds);
      }
      areaCoverage[column] = memberships.index();

      int found = unexplained.size();
      try {
        captureColumn(column, ids, columnHeight, unexplained, buildings.previous());
      } catch (Refusal refused) {
        throw refused.at(subject("areas", areaId[column], "box"));
      }
      if (unexplained.size() == found) {
        findGround(column);
      } else {
        waiting.add(column);
      }
      column++;
    }
    readBuildings(buildings.find(this, unexplained), ids);
    waiting.forEach(this::findGround);
  }

  /// Puts the block that the survey reads in each building cell in place of the captured one.
  private void readBuildings(Map<Cell, BlockState> found, Map<String, String> ids) {
    found.forEach((cell, state) -> {
      int column = at(cell.x(), cell.z());
      if (column >= 0 && cell.y() >= minY && cell.y() <= maxY) {
        cells[column][cell.y() - minY] = ids.computeIfAbsent(state.block(), block -> block);
      }
    });
    builtCells.addAll(found.keySet());
  }

  /// Captures a column across the full site height and adds possible building cells to the list.
  private void captureColumn(
      int column,
      Map<String, String> ids,
      int columnHeight,
      List<Cell> unexplained,
      @Nullable IntactGround previous) {
    long key = key(worldX[column], worldZ[column]);
    var survey = previous == null ? null : previous.survey.get(key);
    // A survey column can only have come from a previous survey.
    var saved = survey == null ? null : Objects.requireNonNull(previous).columns.get(key);
    var blocks = new String[columnHeight];
    cells[column] = blocks;
    int firstCandidate = unexplained.size();
    boolean onPad = saved == null && onPad(column);
    for (int offset = blocks.length - 1; offset >= 0; offset--) {
      int y = minY + offset;
      boolean claimed = claims.at(worldX[column], y, worldZ[column]).isPresent();
      if (claimed) {
        refuseClaimedData(column, y);
      }
      String id = readSnapshot(worldX[column], y, worldZ[column]);
      blocks[offset] = ids.computeIfAbsent(id, block -> block);
      if (!claimed
          && insideSurvey(column, y, id)
          && (stopsSurvey(id)
              || looksBuilt(id, y, survey, saved, onPad || unexplained.size() > firstCandidate))) {
        unexplained.add(new Cell(worldX[column], worldZ[column], y));
      }
    }
    if (saved == null && survey != null && !onPad && unexplained.size() > firstCandidate) {
      addAbove(column, survey, unexplained.get(firstCandidate).y(), unexplained);
    }
    addInitialLeaves(column, survey, onPad, unexplained);
  }

  /// Only occupied cells in the work area are candidates. A bee nest belongs to its tree.
  private boolean insideSurvey(int column, int y, String id) {
    return !air(id)
        && !id.equals("minecraft:bee_nest")
        && areaNumberAt(column, y) > 0
        && keepNumberAt(column, y) == 0;
  }

  /// A chimney can be above the first unexplained block, just as a wall can be below a roof.
  private void addAbove(
      int column, IntactGround.SurveyColumn survey, int firstY, List<Cell> candidates) {
    for (int y = maxY; y > firstY && y > survey.intact(); y--) {
      String id = block(column, y);
      if (looksBuilt(id, y, survey, null, true)
          && insideSurvey(column, y, id)
          && claims.at(worldX[column], y, worldZ[column]).isEmpty()) {
        candidates.add(new Cell(worldX[column], worldZ[column], y));
      }
    }
  }

  /// A level pad can leave no original column for the next survey. Ask about its leaves now as well
  /// as on the next solve, leaving existing foliage on a raised or cut pad to its runs.
  private void addInitialLeaves(
      int column,
      IntactGround.@Nullable SurveyColumn survey,
      boolean onPad,
      List<Cell> candidates) {
    if (survey != null || !onPad) {
      return;
    }
    int top = maxY;
    while (top > minY && !natural.contains(block(column, top))) {
      top--;
    }
    if (!isLevelPad(column, top)) {
      return;
    }
    for (int y = maxY; y > top; y--) {
      String id = block(column, y);
      if (Forest.leaf(id)
          && insideSurvey(column, y, id)
          && claims.at(worldX[column], y, worldZ[column]).isEmpty()) {
        candidates.add(new Cell(worldX[column], worldZ[column], y));
      }
    }
  }

  private boolean isLevelPad(int column, int top) {
    for (var pad : pads) {
      if (pad.level() == top && in(pad.box(), column)) {
        return true;
      }
    }
    return false;
  }

  /// A pad pins the entire column, even when its level already matches the ground.
  boolean onPad(int column) {
    for (var pad : pads) {
      if (in(pad.box(), column)) {
        return true;
      }
    }
    return false;
  }

  /// The survey needs the requested height before grading. Grade checks its range and conflicts.
  private record Pad(Box box, long level) {}

  private static List<Pad> readPads(Element element) {
    var key = name("pads");
    if (!element.has(key)) {
      return List.of();
    }
    var pads = new ArrayList<Pad>();
    for (int i = 0; i < element.count(key); i++) {
      var pad = element.record(key, i);
      pads.add(new Pad(pad.box(name("box")), pad.integer(name("level"))));
    }
    return List.copyOf(pads);
  }

  /// Above the old surface, the runs distinguish a new block from an existing tree. A level pad can
  /// have no writes at all, but a new grade there can still bury a post or fell it as a tree. A
  /// roof can still mark a building column after the pad is removed. Without a run, limit the
  /// questions to a pad or to a column with such evidence.
  private boolean looksBuilt(
      String id,
      int y,
      IntactGround.@Nullable SurveyColumn survey,
      IntactGround.@Nullable Column saved,
      boolean buildingColumn) {
    if (survey == null) {
      return buildingColumn && Forest.log(id);
    }
    if (y <= survey.intact()) {
      return false;
    }
    if (!natural.contains(id) && !Forest.log(id) && !Forest.leaf(id)) {
      return false;
    }
    if (saved == null) {
      return buildingColumn;
    }
    return !saved.writes().containsKey(y) && air(saved.original(y).block());
  }

  /// Whether a surveyed block is built, holds data or is unknown: anything but air, natural ground,
  /// fluid and what grows.
  boolean stopsSurvey(String id) {
    boolean isOrdinary = natural.contains(id) || fluid(id) || Forest.organism(id);
    return !air(id) && (VanillaTraits.BLOCK_ENTITY.contains(shortId(id)) || !isOrdinary);
  }

  /// Records the highest natural solid of a column and the water over it.
  private void findGround(int column) {
    boolean foundGround = false;
    for (int y = maxY; y >= minY && !foundGround; y--) {
      String id = block(column, y);
      if (fluid(id)) {
        wet[column] = true;
        if (!id.equals("minecraft:lava")) {
          waterLevel = Math.max(waterLevel, y);
        }
      }
      if (natural.contains(id)) {
        intactTopY[column] = y;
        foundGround = true;
      }
    }
    if (!foundGround) {
      throw stop(
              "No natural ground was found at this spot in Area "
                  + (areaId[column] + 1)
                  + " between Y "
                  + minY
                  + " and "
                  + maxY
                  + " in Site bounds. Details: no natural ground within site height.",
              column,
              minY)
          .at(subject("areas", areaId[column], "box"));
    }
    kept[column] = keepNumberAt(column, intactTopY[column]) > 0;
  }

  /// Whether a building of the design holds this cell and its block stands on the ground below.
  boolean builtOver(int x, int y, int z) {
    return builtCells.contains(new Cell(x, z, y))
        && !GroundCover.leavesOpen(standing(x, y, z).block());
  }

  /// A claim hides what stands in its cell from the survey. A block that holds data there is no
  /// structure's, since a plan could not give it back. Outside the Areas and inside a Keep box the
  /// element writes nothing, so what stands there is left alone, as it is without a claim.
  private void refuseClaimedData(int column, int y) {
    int area = areaNumberAt(column, y);
    if (area == 0 || keepNumberAt(column, y) > 0) {
      return;
    }
    int x = worldX[column];
    int z = worldZ[column];
    boolean hasData;
    String captured;
    try {
      hasData = capturedWorld.hasBlockEntity(x, y, z);
      captured = hasData ? capturedWorld.block(x, y, z) : null;
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to solve. Details: " + unknown.getMessage(),
          cell(x, y, z));
    }
    if (hasData) {
      throw stop(
              "The survey found a block that can store data in Area "
                  + area
                  + ": "
                  + captured
                  + ".",
              column,
              y)
          .at(subject("areas", area - 1, "box"));
    }
  }

  /// Connects the union of areas; only a missing neighbour makes a boundary.
  private void connectNeighbours() {
    for (int i = 0; i < columnCount; i++) {
      for (int direction = 0; direction < DX.length; direction++) {
        int adjacent = at((long) worldX[i] + DX[direction], (long) worldZ[i] + DZ[direction]);
        neighbour[i][direction] = adjacent;
        if (adjacent < 0) {
          boundary[i] = true;
        }
      }
    }
  }

  /// Includes columns with inferred surface waterlogging among the held-shore seeds.
  private void markWaterloggedSurfaces() {
    for (int i = 0; i < columnCount; i++) {
      if (wet[i]) {
        continue;
      }
      for (int y = intactTopY[i]; y <= maxY; y++) {
        if (waterAt(worldX[i], y, worldZ[i], false, boundary[i])) {
          wet[i] = true;
          break;
        }
      }
    }
  }

  @Override
  public int minY() {
    return minY;
  }

  @Override
  public int maxY() {
    return maxY;
  }

  /// Applies the same area and protection rules to active and retired writes.
  @Override
  public void verifyPermission(int x, int y, int z) {
    if (!permits(x, y, z)) {
      int column = at(x, z);
      var refused = column < 0 ? noAreaCovers(x, y, z) : refusedWrite(column, y);
      throw refused.withReason(
          refused.getMessage()
              + " Details: history write outside areas or inside keep/protection.");
    }
  }

  @Override
  public boolean permits(int x, int y, int z) {
    int column = at(x, z);
    return column >= 0 && writable(column, y);
  }

  @Override
  public boolean isNatural(String block) {
    return natural.contains(block);
  }

  /// An earthwork's lowerer admits only a former water source or planting outside its block rules.
  /// The planting case belongs to a ground cut, which history checks before asking this.
  @Override
  public boolean guardsPredecessor(BlockState captured) {
    return WaterBodies.SOURCE.equals(captured);
  }

  @Override
  public Optional<ClaimColumn.Span> claim(int x, int y, int z) {
    return claims.at(x, y, z);
  }

  /// An earthwork writes no block that connects to its neighbors, and history predicts its leaves.
  @Override
  public boolean isSettledForm(BlockState recorded, BlockState captured) {
    return false;
  }

  @Override
  public String acceptedWork() {
    return "earthwork";
  }

  @Override
  public StopSubject solvedSubject() {
    return subject("solved");
  }

  int at(long x, long z) {
    return x != (int) x || z != (int) z ? -1 : columnByKey.getOrDefault(key((int) x, (int) z), -1);
  }

  String block(int column, int y) {
    return cells[column][y - minY];
  }

  /// Reuses captured cells inside the survey and reads the intact snapshot elsewhere.
  @Override
  public String read(int x, int y, int z) {
    int column = at(x, z);
    if (column >= 0 && y >= minY && y <= maxY) {
      return block(column, y);
    }
    return readSnapshot(x, y, z);
  }

  @Override
  public @Nullable String peek(int x, int y, int z) {
    int column = at(x, z);
    if (column >= 0 && y >= minY && y <= maxY) {
      return block(column, y);
    }
    try {
      return intactWorld.block(x, y, z);
    } catch (IllegalStateException unknown) {
      return null;
    }
  }

  @Override
  public boolean isGround(String id) {
    return natural.contains(id);
  }

  /// Reads the intact capture, refusing at the exact cell when the snapshot does not cover it.
  private String readSnapshot(int x, int y, int z) {
    try {
      return intactWorld.block(x, y, z);
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to solve."
              + " Details: Intact snapshot has no known block at ("
              + x
              + ", "
              + y
              + ", "
              + z
              + "): "
              + unknown.getMessage(),
          cell(x, y, z));
    }
  }

  /// The block that stands at a cell now, which the intact survey can differ from.
  String captured(int column, int y) {
    return capturedWorld.block(worldX[column], y, worldZ[column]);
  }

  /// The state that stands at a cell now, which the intact survey can differ from.
  BlockState standing(int x, int y, int z) {
    try {
      return capturedWorld.blockState(x, y, z);
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to remove a whole plant. "
              + unknown.getMessage(),
          cell(x, y, z));
    }
  }

  /// Records the exact captured state for plan preflight, including when the intact survey replayed
  /// an original here. The Engine does not record the survey's block ID reads.
  void observeCapturedState(int column, int y) {
    observeCapturedState(worldX[column], y, worldZ[column]);
  }

  private void observeCapturedState(int x, int y, int z) {
    try {
      capturedWorld.blockState(x, y, z);
    } catch (IllegalStateException unknown) {
      throw new Refusal(
          "The ground capture is missing a block needed to check water contact or containment. "
              + unknown.getMessage(),
          cell(x, y, z));
    }
  }

  /// Checks the excavated cell and all six faces against intact ground before replay introduces any
  /// planned water. Exact observations bind the result to the current capture even when accepted
  /// history supplies an original block for the check.
  boolean hasWetContact(int column, int y) {
    int x = worldX[column];
    int z = worldZ[column];
    if (waterAt(x, y, z, true) || waterAt(x, y + 1, z, true) || waterAt(x, y - 1, z, true)) {
      return true;
    }
    for (int direction = 0; direction < DX.length; direction++) {
      if (waterAt(x + DX[direction], y, z + DZ[direction], true)) {
        return true;
      }
    }
    return false;
  }

  boolean waterAt(int x, int y, int z) {
    return waterAt(x, y, z, false);
  }

  /// Conservatively infers waterlogging from the captured water level or a face neighbour.
  private boolean waterAt(int x, int y, int z, boolean observe) {
    return waterAt(x, y, z, observe, false);
  }

  /// A shore survey may meet a dry leaf on the capture edge. Its state settles whether it holds
  /// water there. Actual contact checks still need every face they examine.
  private boolean waterAt(int x, int y, int z, boolean observe, boolean surveyEdge) {
    String block = readWaterEvidence(x, y, z, observe);
    if (fluid(block)) {
      return true;
    }
    if (!VanillaTraits.WATERLOGGABLE.contains(shortId(block))) {
      return false;
    }
    if (y <= waterLevel) {
      return true;
    }

    for (int direction = 0; direction < DX.length; direction++) {
      int nextX = x + DX[direction];
      int nextZ = z + DZ[direction];
      if (surveyEdge && Forest.leaf(block) && peek(nextX, y, nextZ) == null) {
        BlockState state = standing(x, y, z);
        if (block.equals(state.block()) && "false".equals(state.properties().get("waterlogged"))) {
          continue;
        }
      }
      if (fluid(readWaterEvidence(nextX, y, nextZ, observe))) {
        return true;
      }
    }
    return fluid(readWaterEvidence(x, y - 1, z, observe))
        || fluid(readWaterEvidence(x, y + 1, z, observe));
  }

  /// Observes local inputs to the waterlogging inference when they can affect a plan.
  private String readWaterEvidence(int x, int y, int z, boolean observe) {
    String block = read(x, y, z);
    if (observe) {
      observeCapturedState(x, y, z);
    }
    return block;
  }

  /// The block that the surveyed ground of this cell keeps under a surface at `target`, because a
  /// structure's block bears on it, or nothing where the profile lays the cell. A structure holds a
  /// block at most [#BEARING_DEPTH] cells above it with only ground between, so an earthwork lays
  /// no soil here: the structure was solved on what the cell holds, and it has to find the same
  /// there when it is solved again. A cell that a structure clears, keeps open or spills through
  /// bears nothing. Where the earthwork's own soil stands there instead, the cell is laid as the
  /// profile says, which is that soil again for as long as the profile does not change. A held cell
  /// itself is written as any other. Sand, red sand and gravel that would fall are not kept either.
  ///
  /// A cell that a structure gives back or owes keeps its ground whatever stands there, so the
  /// earthwork writes the block where the capture shows something else.
  ///
  /// @param isOpenedBelow whether an opening clears the cell below
  Optional<BlockState> keptUnderStructure(int column, int y, int target, boolean isOpenedBelow) {
    int x = worldX[column];
    int z = worldZ[column];
    String surveyed = block(column, y);
    var claim = claims.at(x, y, z);
    boolean isKept =
        y <= intactTopY[column]
            && natural.contains(surveyed)
            && !claims.holds(x, y, z)
            && isHeldOver(x, y, z, target)
            && !wouldFall(column, y, isOpenedBelow)
            && (claim.isPresent() || capturedWorld.block(x, y, z).equals(surveyed));
    if (!isKept) {
      return Optional.empty();
    }
    return Optional.of(
        claim
            .map(ClaimColumn.Span::original)
            .filter(original -> original.block().equals(surveyed))
            .orElseGet(() -> new BlockState(surveyed, Map.of())));
  }

  /// Whether the surveyed block of a cell is one that falls, with nothing solid to be left below.
  private boolean wouldFall(int column, int y, boolean isOpenedBelow) {
    String block = block(column, y);
    boolean isLoose =
        block.endsWith(":sand") || block.endsWith(":red_sand") || block.endsWith(":gravel");
    return isLoose
        && (isOpenedBelow
            || y == minY
            || keptOpen(column, y - 1)
            || !natural.contains(block(column, y - 1)));
  }

  private boolean isHeldOver(int x, int y, int z, int target) {
    for (int above = y + 1; above <= y + BEARING_DEPTH; above++) {
      if (claims.bears(x, above, z)) {
        return true;
      }
      if (above > target) {
        return false;
      }
    }
    return false;
  }

  boolean in(Box box, int column) {
    return covers(box, worldX[column], worldZ[column]);
  }

  Refusal stop(String reason, int column, int y) {
    return new Refusal(reason, cell(worldX[column], y, worldZ[column]));
  }

  StopSubject subject(String member) {
    return new StopSubject(earthwork, name(member));
  }

  StopSubject subject(String member, int row) {
    return new StopSubject(earthwork, name(member), row);
  }

  StopSubject subject(String member, int row, String field) {
    return new StopSubject(earthwork, name(member), row, name(field));
  }

  /// Uses the same first owning area as the captured survey column.
  Optional<StopSubject> areaSubject(int column) {
    return column >= 0 ? Optional.of(subject("areas", areaId[column], "box")) : Optional.empty();
  }

  Optional<StopSubject> keepSubject(int column) {
    return keepSubject(column, intactTopY[column]);
  }

  /// Finds the declared keep box holding this particular cell, not merely its column.
  Optional<StopSubject> keepSubject(int column, int y) {
    int number = keepNumberAt(column, y);
    return number > 0 ? Optional.of(subject("keep", number - 1, "box")) : Optional.empty();
  }

  /// Returns the first covering Area's one-based Inspector number, or zero outside all Areas.
  int areaNumberAt(int column, int y) {
    return areaCoverage[column].rowAt(y) + 1;
  }

  /// Returns the first containing Keep area's one-based Inspector number, or zero outside Keeps.
  int keepNumberAt(int column, int y) {
    for (int row = 0; row < keep.size(); row++) {
      if (contains(keep.get(row), worldX[column], y, worldZ[column])) {
        return row + 1;
      }
    }
    return 0;
  }

  /// Explains a refused write at a surveyed column: the first Area over the column when the cell
  /// lies above or below it, else the Keep area or the Engine protection that holds the cell. Every
  /// check that refuses a write uses it, so a stop never falls back to a bare collection.
  Refusal refusedWrite(int column, int y) {
    if (areaNumberAt(column, y) == 0) {
      int area = areaId[column];
      var box = areas.get(area);
      String boundary =
          y < box.min().y()
              ? "below Area " + (area + 1) + ", which starts at Y " + box.min().y()
              : "above Area " + (area + 1) + ", which ends at Y " + box.max().y();
      return stop("The terrain change at Y " + y + " is " + boundary + ".", column, y)
          .at(subject("areas", area, "box"));
    }
    int keepNumber = keepNumberAt(column, y);
    if (keepNumber > 0) {
      return stop("The terrain change is blocked by Keep area " + keepNumber + ".", column, y)
          .at(subject("keep", keepNumber - 1, "box"));
    }
    return stop("Site protection prevents the terrain change here.", column, y);
  }

  /// A column outside every Area footprint has no Area row to change, so only the collection is
  /// named.
  Refusal noAreaCovers(int x, int y, int z) {
    return new Refusal(
            "No Area covers the terrain change at X " + x + ", Z " + z + ".", cell(x, y, z))
        .at(subject("areas"));
  }

  /// Allows writes only inside a declared area and outside both keeps and Engine protections.
  boolean writable(int column, int y) {
    return areaNumberAt(column, y) > 0
        && keepNumberAt(column, y) == 0
        && !includesCell(protectedBoxes, worldX[column], y, worldZ[column]);
  }

  /// Whether a structure's sealing cell stands here for this earthwork, which takes one only inside
  /// an Area.
  boolean sealed(int column, int y) {
    return areaNumberAt(column, y) > 0 && claims.seals(worldX[column], y, worldZ[column]);
  }

  /// Whether a structure keeps this cell open, as a spill or otherwise. Such a cell is no bank and
  /// no bed, takes no water and holds nothing up, inside an Area or not.
  boolean keptOpen(int column, int y) {
    int x = worldX[column];
    int z = worldZ[column];
    return claims.spills(x, y, z) || claims.keptOpen(x, y, z);
  }

  /// Whether the earthwork writes and clears nothing at this cell, since a structure keeps it open
  /// and it is no spill.
  boolean holdsNoGround(int column, int y) {
    return keepsFloor(column, y)
        || claims.hasKeptOpen() && claims.keptOpen(worldX[column], y, worldZ[column]);
  }

  /// Both kinds of floor leave a gap in the clearing form. Only a floor the Engine knows the design
  /// built covers the soil below it.
  void keepFloor(Cell cell, boolean known) {
    cutFloors.add(cell);
    if (known) {
      builtCells.add(cell);
    }
  }

  boolean keepsFloor(int column, int y) {
    return !cutFloors.isEmpty() && cutFloors.contains(new Cell(worldX[column], worldZ[column], y));
  }

  boolean hasOpenGaps() {
    return !cutFloors.isEmpty() || claims.hasKeptOpen();
  }

  /// The runs of the cells `low` through `high` of a column that take nothing, from the bottom up.
  List<Gap> keptOpenGaps(int column, int low, int high) {
    var gaps = new ArrayList<Gap>();
    if (!hasOpenGaps()) {
      return gaps;
    }
    for (long y = low; y <= high; y++) {
      if (!holdsNoGround(column, (int) y)) {
        continue;
      }
      if (!gaps.isEmpty() && gaps.getLast().high() == y - 1) {
        gaps.set(gaps.size() - 1, new Gap(gaps.getLast().low(), (int) y));
      } else {
        gaps.add(new Gap((int) y, (int) y));
      }
    }
    return gaps;
  }

  /// Whether water beside this cell may leave through it. A spill counts for that only inside an
  /// Area, as a sealing cell counts as bank.
  boolean spills(int column, int y) {
    return areaNumberAt(column, y) > 0 && claims.spills(worldX[column], y, worldZ[column]);
  }

  boolean withinAreas(int x, int y, int z) {
    int column = at(x, z);
    return column >= 0 && areaNumberAt(column, y) > 0;
  }

  /// A cell on either face belongs to the inclusive protection box.
  private static boolean includesCell(List<Box> boxes, int x, int y, int z) {
    for (Box box : boxes) {
      if (contains(box, x, y, z)) {
        return true;
      }
    }
    return false;
  }
}
