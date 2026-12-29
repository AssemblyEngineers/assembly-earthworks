package earthworks;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Reads layered terrain from AEWS v2 to v9. Later layouts add exact cells, openings, restorations,
/// cell-specific guards on authored writes and runs of cells that are kept open.
final class LayeredSolution {
  private static final long BELOW_WIRE_HEIGHTS = -2147483649L;
  private static final int ALL_CARDINAL_FACES = 15;
  private static final int EXACT_CELLS_VERSION = 3;
  private static final int OPENINGS_VERSION = 4;
  private static final int MIN_COLUMN_BYTES = 24;
  private static final int MATERIAL_RUN_BYTES = 12;
  private static final int KEPT_OPEN_BYTES = 8;
  private static final BlockState WATER_SOURCE =
      new BlockState("minecraft:water", Map.ofEntries(Map.entry("level", "0")));
  private final Payload file;
  private final Part[] palette;
  private final WorkArea area;
  private final List<String> natural;
  private final List<String> fillOver;
  private final List<Form> forms = new ArrayList<>();
  private final @Nullable SourceGuards sourceGuards;
  // V2 has no exact cell sections, so cuts can be emitted immediately.
  private final @Nullable ExactCells exact;
  // The runs that each column keeps open, for the columns that have any. Nothing is written there.
  private final TreeMap<Long, List<Box>> keptOpen = new TreeMap<>();

  LayeredSolution(
      Payload file, Part[] palette, WorkArea area, List<String> natural, List<String> fillOver)
      throws LoweringRefusal {
    this.file = file;
    this.palette = palette;
    this.area = area;
    this.natural = natural;
    this.fillOver = fillOver;
    sourceGuards =
        file.version >= Payload.SOURCE_GUARDS_VERSION ? new SourceGuards(file, palette) : null;
    exact = file.version >= EXACT_CELLS_VERSION ? new ExactCells(this) : null;
  }

  /// Checks each column and its incoming profile edges before emitting the column's writes.
  List<Form> read(Rational cutGrade, Rational fillGrade, Element element) throws LoweringRefusal {
    var grades = new LocalGrades(element);
    int count = file.count("layered columns", MIN_COLUMN_BYTES);
    var profiles = new Terrain.Profiles();
    long previousKey = 0;
    for (int i = 0; i < count; i++) {
      int x = file.readSignedInt("layered columns");
      int z = file.readSignedInt("layered columns");
      int intactY = file.readSignedInt("layered columns");
      int targetY = file.readSignedInt("layered columns");
      int faces = file.readSignedInt("layered columns");
      long columnKey = Terrain.key(x, z);
      // An empty band has its lower end above its upper end.
      int openingFrom = 1;
      int openingTo = 0;
      if (file.version >= OPENINGS_VERSION) {
        int openings = file.readSignedInt("layered columns");
        if (openings < 0 || openings > 1) {
          throw Payload.corrupt("a column opening count of " + openings + atColumn(x, z));
        }
        if (openings == 1) {
          openingFrom = file.readSignedInt("layered columns");
          openingTo = file.readSignedInt("layered columns");
          if (openingFrom >= openingTo || openingTo >= targetY) {
            throw Payload.corrupt(
                "an opening from y="
                    + openingFrom
                    + " to y="
                    + openingTo
                    + " is not below target y="
                    + targetY
                    + atColumn(x, z));
          }
        }
      }

      if (file.version >= Payload.KEPT_OPEN_VERSION) {
        readKeptOpen(x, z, columnKey, intactY, targetY);
      }

      if (i > 0 && columnKey <= previousKey) {
        throw Payload.corrupt("a layered column" + atColumn(x, z) + " is out of order or repeated");
      }
      if ((faces & ~ALL_CARDINAL_FACES) != 0) {
        throw Payload.corrupt("unrecognized step boundary flags (" + faces + ")" + atColumn(x, z));
      }
      previousKey = columnKey;

      boolean cutting = targetY < intactY;
      Rational slope = cutting ? cutGrade : fillGrade;
      String slopeLabel = cutting ? "Cut slope" : "Fill slope";
      boolean kept = area.keepsIntactTop(x, z, intactY);
      Rational westGrade = grades.between(x, z, (long) x - 1, z);
      Rational northGrade = grades.between(x, z, x, (long) z - 1);
      profiles.sample(x, z, targetY, faces, kept, slope, slopeLabel, westGrade, northGrade);

      readColumnWrites(x, z, columnKey, intactY, targetY, openingFrom, openingTo);
    }

    if (exact != null) exact.read();
    return forms;
  }

  /// Reads the runs that one column keeps open, from the bottom up and apart from one another. Each
  /// lies in the column's cut or fill, clear of its target.
  private void readKeptOpen(int x, int z, long columnKey, int intactY, int targetY)
      throws LoweringRefusal {
    int count = file.count("kept open runs", KEPT_OPEN_BYTES);
    if (count == 0) return;
    var runs = new ArrayList<Box>();
    long previousHigh = BELOW_WIRE_HEIGHTS;
    for (int i = 0; i < count; i++) {
      int low = file.readSignedInt("kept open runs");
      int high = file.readSignedInt("kept open runs");
      if (low > high
          || low <= previousHigh + 1
          || low <= StrictMath.min(intactY, targetY)
          || high > StrictMath.max(intactY, targetY)
          || low <= targetY && targetY <= high) {
        throw Payload.corrupt(
            "a run kept open from y=" + low + " to y=" + high + " is misplaced" + atColumn(x, z));
      }
      previousHigh = high;
      // Nothing is written here, so a Keep area may hold these cells.
      runs.add(new Box(new Position(x, low, z), new Position(x, high, z)));
    }
    keptOpen.put(columnKey, runs);
  }

  private boolean isKeptOpen(long columnKey, int low, int high) {
    List<Box> runs = keptOpen.get(columnKey);
    if (runs == null) return false;
    for (Box run : runs) {
      if (run.min().y() <= high && low <= run.max().y()) return true;
    }
    return false;
  }

  /// The lowest cell from `y` up that fill has to cover: one that is neither in the opening nor
  /// kept open. An empty opening has its lower end above its upper end.
  private long firstToFill(long columnKey, long y, int openingFrom, int openingTo) {
    long next = pastKeptOpen(columnKey, y);
    if (next >= openingFrom && next <= openingTo) {
      next = pastKeptOpen(columnKey, (long) openingTo + 1);
    }
    return next;
  }

  private long pastKeptOpen(long columnKey, long y) {
    List<Box> runs = keptOpen.get(columnKey);
    if (runs == null) return y;
    long next = y;
    for (Box run : runs) {
      if (run.min().y() <= next && next <= run.max().y()) next = run.max().y() + 1;
    }
    return next;
  }

  /// A cut takes its whole height, so a Keep area refuses it as one box. Where the column keeps
  /// cells open, only the pieces around them are checked, as they are emitted.
  private Box cutBox(long columnKey, int x, int z, int low, int high) throws LoweringRefusal {
    if (keptOpen.get(columnKey) == null) return area.checkedBox(x, z, low, high);
    return new Box(new Position(x, low, z), new Position(x, high, z));
  }

  /// V3 defers cut emission until exact placements have claimed any cells they replace.
  private void readColumnWrites(
      int x, int z, long columnKey, int intactY, int targetY, int openingFrom, int openingTo)
      throws LoweringRefusal {
    if (intactY > targetY) {
      Box cut = cutBox(columnKey, x, z, targetY + 1, intactY);
      if (exact == null) {
        forms.add(new Form.Removal(cut, natural));
      } else {
        exact.remainingCuts.put(columnKey, cut);
      }
    }
    readMaterialRuns(x, z, columnKey, intactY, targetY, openingFrom, openingTo);
  }

  /// Checks sorted, disjoint runs bounded by the target height and emits their materials. No run
  /// enters the opening or a run kept open, and these are the only gaps that fill may leave above
  /// intact ground.
  private void readMaterialRuns(
      int x, int z, long columnKey, int intactY, int targetY, int openingFrom, int openingTo)
      throws LoweringRefusal {
    boolean hasOpening = openingFrom <= openingTo;
    int count = file.count("material runs", MATERIAL_RUN_BYTES);
    long previousHigh = BELOW_WIRE_HEIGHTS;
    // Intact ground already backs a run. Above it, new fill cannot skip any cells.
    long highestBackedY = intactY;
    for (int i = 0; i < count; i++) {
      int low = file.readSignedInt("material runs");
      int high = file.readSignedInt("material runs");
      Part material = Terrain.readPart(file, palette, "material run");

      if (low <= previousHigh) {
        throw Payload.corrupt(
            "a material run overlaps another run or is out of order"
                + atColumn(x, z)
                + ", y="
                + low);
      }
      if (low > high || high > targetY) {
        throw Payload.corrupt(
            "a material run from y="
                + low
                + " to y="
                + high
                + " is reversed or extends above target y="
                + targetY
                + atColumn(x, z));
      }
      if (hasOpening && low <= openingTo && high >= openingFrom) {
        throw Payload.corrupt(
            "a material run from y="
                + low
                + " to y="
                + high
                + " enters the opening from y="
                + openingFrom
                + " to y="
                + openingTo
                + atColumn(x, z));
      }
      if (isKeptOpen(columnKey, low, high)) {
        throw Payload.corrupt(
            "a material run from y=" + low + " to y=" + high + " is kept open" + atColumn(x, z));
      }
      if (low > firstToFill(columnKey, highestBackedY + 1, openingFrom, openingTo)) {
        throw fillGap(x, z, highestBackedY + 1);
      }
      previousHigh = high;
      highestBackedY = StrictMath.max(highestBackedY, high);

      Box box = area.checkedBox(x, z, low, high);
      emit(box, material, fillOver, false);
      if (exact != null) exact.occupy(columnKey, box, "a material run");
    }
    if (highestBackedY < targetY) throw fillGap(x, z, highestBackedY + 1);
  }

  /// Emits one piece of a cut, leaving out the cells that its column keeps open.
  private void emitCut(Box box) throws LoweringRefusal {
    int x = (int) box.min().x();
    int z = (int) box.min().z();
    List<Box> runs = keptOpen.get(Terrain.key(x, z));
    if (runs == null) {
      emit(box, null, natural, true);
      return;
    }
    long next = box.min().y();
    for (Box run : runs) {
      if (run.max().y() < next || run.min().y() > box.max().y()) continue;
      if (next < run.min().y()) {
        var below = area.checkedBox(x, z, (int) next, (int) run.min().y() - 1);
        emit(below, null, natural, true);
      }
      next = run.max().y() + 1;
    }
    if (next <= box.max().y()) {
      emit(area.checkedBox(x, z, (int) next, (int) box.max().y()), null, natural, true);
    }
  }

  /// Splits an authored interval around each source guard while keeping its target and ordinary
  /// guard on the rest. Exact clears and placements use the same path with a one-cell interval.
  private void emit(Box box, @Nullable Part material, List<String> ordinary, boolean cut)
      throws LoweringRefusal {
    if (sourceGuards == null) {
      emitForm(box, material, ordinary);
      return;
    }
    int x = (int) box.min().x();
    int z = (int) box.min().z();
    int low = (int) box.min().y();
    int high = (int) box.max().y();
    long key = Terrain.key(x, z);
    long next = low;
    for (int index = sourceGuards.firstAtOrAfter(key, low);
        sourceGuards.inColumnThrough(index, key, high);
        index++) {
      int y = sourceGuards.heights[index];
      if (next < y) {
        emitForm(area.checkedBox(x, z, (int) next, y - 1), material, ordinary);
      }
      String predecessor = sourceGuards.claim(index, cut);
      emitForm(area.checkedBox(x, z, y, y), material, List.of(predecessor));
      next = (long) y + 1;
    }
    if (next <= high) {
      emitForm(next == low ? box : area.checkedBox(x, z, (int) next, high), material, ordinary);
    }
  }

  private void emitForm(Box box, @Nullable Part material, List<String> over) {
    if (material == null) forms.add(new Form.Removal(box, over));
    else forms.add(new Form.GuardedSolid(box, material, over));
  }

  private static LoweringRefusal fillGap(int x, int z, long firstMissingY) {
    return Payload.corrupt(
        "fill leaves a gap" + atColumn(x, z) + "; first missing y=" + firstMissingY);
  }

  private static String atColumn(int x, int z) {
    return " at x=" + x + ", z=" + z;
  }

  /// The sorted guard table may refine an authored operation only once and never add a write.
  private static final class SourceGuards {
    private static final int ENTRY_BYTES = 16;
    private final long[] columns;
    private final int[] heights;
    private final String[] blocks;
    private final boolean[] claimed;
    private final int version;
    private int unclaimed;

    SourceGuards(Payload file, Part[] palette) throws LoweringRefusal {
      version = file.version;
      String section = "source guards";
      int count = file.count(section, ENTRY_BYTES);
      columns = new long[count];
      heights = new int[count];
      blocks = new String[count];
      claimed = new boolean[count];
      unclaimed = count;
      for (int i = 0; i < count; i++) {
        int x = file.readSignedInt(section);
        int z = file.readSignedInt(section);
        int y = file.readSignedInt(section);
        long key = Terrain.key(x, z);
        if (i > 0 && !Terrain.precedes(columns[i - 1], heights[i - 1], key, y)) {
          throw Payload.corrupt("source guards are out of order or repeated" + atColumn(x, z));
        }
        var predecessor = Terrain.readPart(file, palette, section).content();
        validatePredecessor(file.version, predecessor);
        columns[i] = key;
        heights[i] = y;
        blocks[i] = predecessor.block();
      }
    }

    /// The state properties belong to the solve's exact evidence. The planner consumes its ID. V8
    /// guards a structure's block or a replanted plant, which may be any block but water that is
    /// not a source.
    private static void validatePredecessor(int version, BlockState predecessor)
        throws LoweringRefusal {
      if (WATER_SOURCE.equals(predecessor)) return;
      boolean water = WATER_SOURCE.block().equals(predecessor.block());
      if (version == Payload.SOURCE_GUARDS_VERSION
          || water && version >= Payload.CLAIM_GUARDS_VERSION) {
        throw Payload.corrupt("a source guard predecessor is not a water source");
      }
      if (version >= Payload.CLAIM_GUARDS_VERSION) return;
      if (!Terrain.plantingBlock(predecessor.block())
          || predecessor.equals(new BlockState(predecessor.block(), Map.ofEntries()))) {
        throw Payload.corrupt(
            "a source guard predecessor must be a water source or a planting state");
      }
    }

    /// Finds the first possible guard without scanning other columns or earlier cut segments.
    int firstAtOrAfter(long key, int y) {
      int low = 0;
      int high = columns.length;
      while (low < high) {
        int middle = (low + high) >>> 1;
        if (Terrain.precedes(columns[middle], heights[middle], key, y)) low = middle + 1;
        else high = middle;
      }
      return low;
    }

    boolean inColumnThrough(int index, long key, int high) {
      return index < columns.length && columns[index] == key && heights[index] <= high;
    }

    String claim(int index, boolean cut) throws LoweringRefusal {
      if (claimed[index]) throw Payload.corrupt("a source guard has more than one authored write");
      String block = blocks[index];
      if (!cut && version < Payload.CLAIM_GUARDS_VERSION && !WATER_SOURCE.block().equals(block)) {
        throw Payload.corrupt("a planting guard must belong to a ground cut");
      }
      claimed[index] = true;
      unclaimed--;
      return block;
    }

    void finish() throws LoweringRefusal {
      if (unclaimed != 0) throw Payload.corrupt("a source guard has no authored write");
    }
  }

  /// Guards v3 edits against overlapping material writes and splits cuts around placements. The
  /// enclosing solution is explicit: a nonstatic inner class makes javac call the unavailable
  /// `Objects.requireNonNull` in its constructor.
  private static final class ExactCells {
    private static final int CLEAR_SECTION = 0;
    private static final int PLACEMENT_SECTION = 1;
    private static final int EXACT_CELL_BYTES = 16;
    private static final int RESTORATION_BYTES = 20;
    // Pending cuts leave cells available to authored placements. V5 also records emitted cut
    // segments in occupancy so a restoration cannot claim any excavated cell.
    private final TreeMap<Long, @Nullable Box> remainingCuts = new TreeMap<>();
    private final TreeMap<Long, List<Box>> occupied = new TreeMap<>();
    private final LayeredSolution solution;

    private ExactCells(LayeredSolution solution) {
      this.solution = solution;
    }

    /// A cell cannot belong to both a material run and an exact edit, or to two exact edits.
    private void occupy(long columnKey, Box box, String section) throws LoweringRefusal {
      List<Box> intervals = occupied.get(columnKey);
      if (intervals == null) {
        intervals = new ArrayList<>();
        occupied.put(columnKey, intervals);
      }
      for (Box interval : intervals) {
        if (interval.min().y() <= box.max().y() && box.min().y() <= interval.max().y()) {
          throw Payload.corrupt(
              section
                  + " overlaps a material run or another block edit"
                  + atColumn((int) box.min().x(), (int) box.min().z())
                  + ", y="
                  + box.min().y());
        }
      }
      intervals.add(box);
    }

    /// Clears and placements retain their wire order. Restorations are disjoint from excavation, so
    /// they need no cut splitting. Remaining cuts still follow validated column order.
    private void read() throws LoweringRefusal {
      readSection(CLEAR_SECTION);
      readSection(PLACEMENT_SECTION);
      if (solution.file.version >= Payload.RESTORATIONS_VERSION) readRestorations();
      // Column-key order is exactly the declaration order validated above.
      for (Box cut : remainingCuts.values()) {
        if (cut != null) solution.emitCut(cut);
      }
      if (solution.sourceGuards != null) solution.sourceGuards.finish();
    }

    /// A retired cell can only replace its predecessor and cannot share any current write.
    private void readRestorations() throws LoweringRefusal {
      var file = solution.file;
      String section = "restorations";
      int count = file.count(section, RESTORATION_BYTES);
      long previousKey = 0;
      int previousY = 0;
      for (int i = 0; i < count; i++) {
        int x = file.readSignedInt(section);
        int z = file.readSignedInt(section);
        int y = file.readSignedInt(section);
        Part predecessor = Terrain.readPart(file, solution.palette, "restoration predecessor");
        Part original = Terrain.readPart(file, solution.palette, "restoration original");
        long key = Terrain.key(x, z);
        if (i > 0 && !Terrain.precedes(previousKey, previousY, key, y)) {
          throw Payload.corrupt(
              "restorations are out of order or repeated" + atColumn(x, z) + ", y=" + y);
        }
        previousKey = key;
        previousY = y;
        Box cell = solution.area.checkedBox(x, z, y, y);
        requireNotKeptOpen(key, x, z, y, "a restoration");
        if (containsHeight(remainingCuts.get(key), y)) {
          throw Payload.corrupt(
              "a restoration overlaps a ground cut" + atColumn(x, z) + ", y=" + y);
        }
        occupy(key, cell, "a restoration");
        emitRestoration(cell, predecessor, original);
      }
    }

    /// The pinned planner matches IDs. Only an explicit source is valid water evidence, and its ID
    /// is admitted at that restoration cell alone.
    private void emitRestoration(Box cell, Part predecessor, Part original) throws LoweringRefusal {
      var expected = predecessor.content();
      String block = expected.block();
      if (WATER_SOURCE.block().equals(block) && !WATER_SOURCE.equals(expected)) {
        throw Payload.corrupt("a water restoration predecessor is not a source");
      }
      var over = List.of(block);
      if ("minecraft:air".equals(original.content().block())) {
        solution.forms.add(new Form.Removal(cell, over));
      } else {
        solution.forms.add(new Form.GuardedSolid(cell, original, over));
      }
    }

    private static boolean containsHeight(@Nullable Box box, int y) {
      return box != null && box.min().y() <= y && y <= box.max().y();
    }

    /// Cell order is checked independently in each section, and occupancy spans all sections.
    private void readSection(int section) throws LoweringRefusal {
      Payload file = solution.file;
      String label =
          section == CLEAR_SECTION ? "version 3 block removals" : "version 3 block placements";
      int count = file.count(label, EXACT_CELL_BYTES);
      long previousKey = 0;
      int previousY = 0;
      for (int i = 0; i < count; i++) {
        int x = file.readSignedInt(label);
        int z = file.readSignedInt(label);
        int y = file.readSignedInt(label);
        long columnKey = Terrain.key(x, z);
        Part material = Terrain.readPart(file, solution.palette, label);

        if (i > 0 && !Terrain.precedes(previousKey, previousY, columnKey, y)) {
          throw Payload.corrupt(
              label + " are out of order or repeated" + atColumn(x, z) + ", y=" + y);
        }
        previousKey = columnKey;
        previousY = y;

        Box cell = solution.area.checkedBox(x, z, y, y);
        requireNotKeptOpen(columnKey, x, z, y, label);
        occupy(
            columnKey,
            cell,
            section == CLEAR_SECTION ? "a version 3 removal" : "a version 3 placement");
        splitCut(columnKey, x, z, y, section);
        if (section == CLEAR_SECTION) {
          solution.emit(cell, null, List.of(material.content().block()), false);
        } else {
          solution.emit(cell, material, solution.fillOver, false);
        }
      }
    }

    private void requireNotKeptOpen(long columnKey, int x, int z, int y, String section)
        throws LoweringRefusal {
      if (solution.isKeptOpen(columnKey, y, y)) {
        throw Payload.corrupt(section + " enters cells kept open" + atColumn(x, z) + ", y=" + y);
      }
    }

    /// A placement inside excavation consumes one cut cell. A redundant removal there is corrupt.
    private void splitCut(long columnKey, int x, int z, int y, int section) throws LoweringRefusal {
      Box cut = remainingCuts.get(columnKey);
      if (cut == null || !containsHeight(cut, y)) return;
      if (section == CLEAR_SECTION) {
        throw Payload.corrupt(
            "a version 3 removal overlaps a ground cut" + atColumn(x, z) + ", y=" + y);
      }

      if (y > cut.min().y()) {
        var lower = solution.cutBox(columnKey, x, z, (int) cut.min().y(), y - 1);
        if (solution.file.version >= Payload.RESTORATIONS_VERSION) {
          occupy(columnKey, lower, "a ground cut");
        }
        solution.emitCut(lower);
      }
      // The allow-listed map has no remove operation. An exhausted cut has no remaining box.
      if (y == cut.max().y()) {
        remainingCuts.put(columnKey, null);
      } else {
        remainingCuts.put(columnKey, solution.cutBox(columnKey, x, z, y + 1, (int) cut.max().y()));
      }
    }
  }

  /// A terrace may override the site grade only for a pair wholly inside its own box.
  private static final class LocalGrades {
    private static final Name TERRACES = new Name("terraces");
    private static final Name EDGE_SLOPE = new Name("edge_slope");
    // Both arrays are keyed by terrace declaration index. A null slope inherits the base grade.
    private final Box[] boxes;
    private final Rational[] slopes;

    /// Only explicitly declared slopes override the base grade.
    LocalGrades(Element element) throws LoweringRefusal {
      int count = element.has(TERRACES) ? element.count(TERRACES) : 0;
      boxes = new Box[count];
      slopes = new Rational[count];
      for (int i = 0; i < count; i++) {
        var terrace = element.record(TERRACES, i);
        boxes[i] = terrace.box(Engine.BOX_FIELD);
        if (!terrace.has(EDGE_SLOPE)) continue;
        Rational slope = terrace.number(EDGE_SLOPE);
        if (slope.numerator() <= 0) {
          throw Profile.nonPositiveSlope("Terrace slope", slope);
        }
        slopes[i] = slope;
      }
    }

    /// Returns the first declared local override covering both endpoints, or null for the base
    /// grade.
    @Nullable Rational between(int x, int z, long previousX, long previousZ) {
      for (int i = 0; i < boxes.length; i++) {
        if (slopes[i] != null
            && WorkArea.coversColumn(boxes[i], x, z)
            && WorkArea.coversColumn(boxes[i], previousX, previousZ)) {
          return slopes[i];
        }
      }
      return null;
    }
  }
}
