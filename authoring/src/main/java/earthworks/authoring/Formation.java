package earthworks.authoring;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;

/// A frozen request for pinned terrain and severed grade adjacencies, with the cells that the
/// structure asking for it builds over.
///
/// An earthwork that fits it uses the rows, openings and claims in the columns that its Areas
/// cover, so a long structure can publish all of itself to the earthworks at its two ends.
///
/// A file without a claim is version 1, or version 2 when it has an opening. A file with a claim is
/// version 3, or version 4 when a claim keeps cells open or clears them.
public final class Formation {
  private static final int MAGIC = 0x4145464d;
  private static final int ROWS_ONLY_VERSION = 1;
  private static final int OPENINGS_VERSION = 2;
  private static final int CLAIMS_VERSION = 3;
  private static final int EMPTY_CELLS_VERSION = 4;
  private static final int HEADER_BYTES = 9;
  private static final int ROW_BYTES = 20;
  private static final int COUNT_BYTES = 4;
  private static final int OPENING_BYTES = 16;
  private static final int WEST_FACE = 0x01;
  private static final int EAST_FACE = 0x02;
  private static final int NORTH_FACE = 0x04;
  private static final int SOUTH_FACE = 0x08;
  private static final int ALL_FACES = WEST_FACE | EAST_FACE | NORTH_FACE | SOUTH_FACE;
  private static final int UNSPECIFIED_CLEARANCE = -1;

  /// Cardinal adjacencies carry fixed bits that do not depend on enum declaration order.
  public enum Side {
    WEST(WEST_FACE),
    EAST(EAST_FACE),
    NORTH(NORTH_FACE),
    SOUTH(SOUTH_FACE);

    private final int mask;

    Side(int mask) {
      this.mask = mask;
    }
  }

  /// A decoded pin and its nonnegative clearance in blocks above the top cell.
  ///
  /// The wire mask uses west `0x01`, east `0x02`, north `0x04` and south `0x08`.
  public record Row(int x, int z, int topY, int clearAbove, int faceMask) {}

  /// A band of clear cells in one column, from `fromY` through `toY`, both inclusive.
  ///
  /// The band lies below the top cell of the column's row, which stays solid.
  public record Opening(int x, int z, int fromY, int toY) {}

  /// Whether a structure's blocks stand in claimed cells for good.
  public enum Holding {
    /// The structure writes these cells. Its blocks win only as `STRUCTURE` or `ENVELOPE` parts
    /// that are not air, where a `STRUCTURE` part is one of a role of class `BODY`, `SURFACE`,
    /// `OVERLAY`, `EDGE` or `FIXTURE`. A cell that the structure keeps clear needs
    /// [Builder#keepOpen], an opening or clearance in its formation, since a claim alone does not
    /// keep earth out of it. A cell where the structure sets air is claimed with [Builder#clear].
    HELD,
    /// The structure no longer writes these cells, but its blocks still stand there until the plan
    /// replaces them.
    GIVING_BACK,
    /// The structure let these cells go and the plan leaves air in them, but its history still owes
    /// each the original, to put back later. The earthwork plans such a cell as air, and where it
    /// starts to track the cell it saves air too. Half of a two-block plant is the exception: the
    /// earthwork surveys and saves the plant.
    OWED
  }

  /// A run of cells in one column, from `fromY` through `toY`, both inclusive, that a structure
  /// builds over.
  ///
  /// The earthwork that fits the formation surveys each of these cells as `original`, whatever
  /// stands there, except that it surveys an [Holding#OWED] one as air, unless `original` is half
  /// of a two-block plant. A `sealing` run is a held one that the structure fills with solid,
  /// stable blocks, which a water body takes as bank and bed ([Builder#seal]). A `spill` run is a
  /// held one that the structure keeps open for water to leave through ([Builder#spill]). A run
  /// that is `keptOpen` is a held one that stays empty of ground ([Builder#keepOpen]). A run that
  /// is `cleared` is a held one where the structure sets air, so no ground is kept as surveyed on
  /// its account ([Builder#clear]).
  public record Claim(
      int x,
      int z,
      int fromY,
      int toY,
      BlockState original,
      Holding holding,
      boolean sealing,
      boolean spill,
      boolean keptOpen,
      boolean cleared) {
    /// Keeps the flags to the cells that a structure writes, since a block being given back goes. A
    /// cell cannot seal and also spill or be kept open. A spill is open already, so a run that is
    /// both is a spill and `keptOpen` reads false. A spill and a run that is kept open bear
    /// nothing, as a cleared run does, and a sealing run gets a block, so `cleared` reads false for
    /// all three.
    public Claim {
      requireHeld(sealing, "seal", holding);
      requireHeld(spill, "spill", holding);
      requireHeld(keptOpen, "be kept open", holding);
      requireHeld(cleared, "be cleared", holding);
      if (sealing && spill) {
        throw new IllegalArgumentException("a claim cannot both seal and spill");
      }
      if (sealing && keptOpen) {
        throw new IllegalArgumentException("a claim cannot both seal and be kept open");
      }
      keptOpen = keptOpen && !spill;
      cleared = cleared && !sealing && !spill && !keptOpen;
    }

    private static void requireHeld(boolean marked, String can, Holding holding) {
      if (marked && holding != Holding.HELD) {
        throw new IllegalArgumentException("only a held claim can " + can + "; got " + holding);
      }
    }

    /// A claim that is not cleared.
    public Claim(
        int x,
        int z,
        int fromY,
        int toY,
        BlockState original,
        Holding holding,
        boolean sealing,
        boolean spill,
        boolean keptOpen) {
      this(x, z, fromY, toY, original, holding, sealing, spill, keptOpen, false);
    }

    /// A claim that is not kept open or cleared.
    public Claim(
        int x,
        int z,
        int fromY,
        int toY,
        BlockState original,
        Holding holding,
        boolean sealing,
        boolean spill) {
      this(x, z, fromY, toY, original, holding, sealing, spill, false, false);
    }

    /// A claim that is no spill and is not kept open or cleared.
    public Claim(
        int x, int z, int fromY, int toY, BlockState original, Holding holding, boolean sealing) {
      this(x, z, fromY, toY, original, holding, sealing, false, false, false);
    }

    /// A claim that neither seals nor spills, and is not kept open or cleared.
    public Claim(int x, int z, int fromY, int toY, BlockState original, Holding holding) {
      this(x, z, fromY, toY, original, holding, false, false, false, false);
    }
  }

  /// The rows, openings and claims of one decoded formation file.
  public record Decoded(List<Row> rows, List<Opening> openings, List<Claim> claims) {
    /// A formation without claims.
    public Decoded(List<Row> rows, List<Opening> openings) {
      this(rows, openings, List.of());
    }
  }

  /// A run of cells in one column, before the rest of the column is known to be final.
  private record Band(int fromY, int toY) {}

  /// Sorts columns by signed x and then signed z for canonical encoding.
  private record Key(int x, int z) implements Comparable<Key> {
    @Override
    public int compareTo(Key other) {
      int byX = Integer.compare(x, other.x);
      return byX == 0 ? Integer.compare(z, other.z) : byX;
    }

    @Override
    public String toString() {
      return "(" + x + ", " + z + ")";
    }
  }

  private Formation() {}

  /// Starts an empty formation request.
  public static Builder builder() {
    return new Builder();
  }

  /// Holds the assembled request until encoding; a face-only pin has no explicit clearance.
  private static final class PendingColumn {
    final int topY;
    int clearance = UNSPECIFIED_CLEARANCE;
    int faceMask;

    PendingColumn(int topY) {
      this.topY = topY;
    }
  }

  /// Merges column and face requests, rejecting conflicting heights or explicit clearances.
  public static final class Builder {
    private final NavigableMap<Key, PendingColumn> columns = new TreeMap<>();
    private final NavigableMap<Key, Band> openings = new TreeMap<>();
    private final NavigableMap<Key, ClaimColumn> claims = new TreeMap<>();
    private final NavigableMap<Key, List<Band>> seals = new TreeMap<>();
    private final NavigableMap<Key, List<Band>> spills = new TreeMap<>();
    private final NavigableMap<Key, List<Band>> keptOpen = new TreeMap<>();

    private Builder() {}

    /// Claims the cells `fromY` through `toY`, both inclusive, of a column for a structure that
    /// writes them. The column needs no top.
    ///
    /// The earthwork that fits this formation surveys each cell as `original`, the state it had
    /// before the structure was built, and accepts whatever stands there now. Properties that
    /// `original` leaves out take the registry's defaults. `GroundHistory.addClaimsTo` declares the
    /// claims of a structure that keeps its ground in a [GroundHistory].
    ///
    /// The structure's blocks win these cells only as `STRUCTURE` or `ENVELOPE` parts that are not
    /// air, as [Holding#HELD] says. A claim alone does not keep earth out of a cell. A cell that
    /// the structure keeps empty of ground needs [#keepOpen], an [#opening] or clearance from
    /// [#column].
    ///
    /// @throws IllegalArgumentException if `fromY` is above `toY`, if the block ID or a property is
    ///   not 1 to 255 characters from `a` to `z`, `0` to `9` and `_./:-`, or if a cell is already
    ///   claimed with another original
    public Builder hold(int x, int z, int fromY, int toY, BlockState original) {
      return claim(new Key(x, z), fromY, toY, original, Holding.HELD, false);
    }

    /// Claims cells in which the structure sets air, such as the space that it takes out of a
    /// hillside or through the lower half of a plant. They are held in every way but one: an
    /// earthwork keeps the ground below a structure's block as it was surveyed, and no block bears
    /// on that ground here. The arguments are those of `hold`. `GroundHistory.addClaimsTo` declares
    /// these cells for the writes that are air.
    ///
    /// A cell that another claim of this formation holds is not cleared, and neither is one that is
    /// sealed. The earthwork may still fill a cleared cell; one that stays empty of ground needs
    /// [#keepOpen], an [#opening] or clearance from [#column].
    ///
    /// @throws IllegalArgumentException as `hold` does
    public Builder clear(int x, int z, int fromY, int toY, BlockState original) {
      return claim(new Key(x, z), fromY, toY, original, Holding.HELD, true);
    }

    /// Claims cells that a structure no longer writes while its blocks still stand in them, so that
    /// the plan can replace them with the earthwork's ground.
    ///
    /// The arguments are those of `hold`. A cell claimed both ways is held, and one that is also
    /// owed is owed.
    ///
    /// A claim restores nothing by itself. Where the earthwork makes no change at a cell, the
    /// structure's own restoration puts `original` back there, and the claim hides the standing
    /// block from the survey meanwhile.
    ///
    /// @throws IllegalArgumentException as `hold` does
    public Builder giveBack(int x, int z, int fromY, int toY, BlockState original) {
      return claim(new Key(x, z), fromY, toY, original, Holding.GIVING_BACK, false);
    }

    /// Claims cells that a structure has let go while its history still owes each `original`, which
    /// the plan does not put back. `GroundHistory.addClaimsTo` declares such a cell.
    ///
    /// The arguments are those of `hold`. A cell that is also held is held, and one that is also
    /// given back is owed. Where another formation that the earthwork fits holds or gives back the
    /// cell, its claim counts instead, whatever original it names.
    ///
    /// @throws IllegalArgumentException as `hold` does
    public Builder owe(int x, int z, int fromY, int toY, BlockState original) {
      return claim(new Key(x, z), fromY, toY, original, Holding.OWED, false);
    }

    /// Says that the structure fills the cells `fromY` through `toY`, both inclusive, of a column
    /// with blocks that are solid and stable, so that a water body takes them as bank or bed,
    /// whether they are built yet or not. Each cell also needs a `hold`, before or after this call,
    /// which `GroundHistory.addClaimsTo` declares for the cells that a structure writes.
    ///
    /// Earthworks cannot see the blocks and does not check them. Seal only cells that get a block
    /// which fills its cell, lets no water through or in, does not fall and stays in water.
    ///
    /// The earthwork stops where a sealed cell is in an opening or in the clear space above a
    /// column, or where it would put water there.
    ///
    /// @throws IllegalArgumentException if `fromY` is above `toY`
    public Builder seal(int x, int z, int fromY, int toY) {
      return mark(seals, "seal", new Key(x, z), fromY, toY);
    }

    /// Says that water may leave through the cells `fromY` through `toY`, both inclusive, of a
    /// column, as over a weir's crest or through an open lock gate. Each cell also needs a `hold`,
    /// before or after this call. A cell cannot seal and spill. A spill needs no [#keepOpen], and a
    /// cell that is both is a spill.
    ///
    /// Earthworks counts such a cell neither as bank nor as water, puts no block in it and does not
    /// follow the water beyond it. The structure keeps the cell open and contains what leaves.
    ///
    /// @throws IllegalArgumentException if `fromY` is above `toY`
    public Builder spill(int x, int z, int fromY, int toY) {
      return mark(spills, "spill", new Key(x, z), fromY, toY);
    }

    /// Says that the cells `fromY` through `toY`, both inclusive, of a column hold no ground, such
    /// as the passage of a tunnel or the trough of an aqueduct. The structure writes its own air or
    /// water there. The column needs no top and takes any number of these runs. Each cell also
    /// needs a `hold`, before or after this call. A cell cannot seal and be kept open.
    ///
    /// The earthwork that fits this formation neither fills nor clears such a cell, and lets no
    /// block fall or rest on it. It counts the cell neither as bank nor as bed, puts no water in it
    /// and stops where water would touch it. Unlike a [#spill], it is no way out for water. The
    /// earthwork stops where its own surface would be in such a cell, or directly on one.
    ///
    /// @throws IllegalArgumentException if `fromY` is above `toY`
    public Builder keepOpen(int x, int z, int fromY, int toY) {
      return mark(keptOpen, "keep open", new Key(x, z), fromY, toY);
    }

    private Builder mark(
        NavigableMap<Key, List<Band>> marks, String kind, Key key, int fromY, int toY) {
      if (fromY > toY) {
        throw new IllegalArgumentException(
            "formation "
                + kind
                + " at "
                + key
                + " must not have fromY above toY; got "
                + fromY
                + ", "
                + toY);
      }
      marks.computeIfAbsent(key, _ -> new ArrayList<>()).add(new Band(fromY, toY));
      return this;
    }

    private Builder claim(
        Key key, int fromY, int toY, BlockState original, Holding holding, boolean cleared) {
      Objects.requireNonNull(original, "a claim needs an original block state");
      if (fromY > toY) {
        throw new IllegalArgumentException(
            "formation claim at "
                + key
                + " must not have fromY above toY; got "
                + fromY
                + ", "
                + toY);
      }
      requireEncodable(original);
      var column = claims.computeIfAbsent(key, _ -> new ClaimColumn());
      var conflict = column.add(fromY, toY, original, holding, false, cleared);
      if (conflict.isPresent()) {
        throw new IllegalArgumentException(
            "formation claims disagree at "
                + key
                + ", Y "
                + conflict.get().y()
                + ": existing "
                + conflict.get().original()
                + ", requested "
                + original);
      }
      return this;
    }

    /// Refuses a state that the file cannot hold while the caller can still tell which it was.
    private static void requireEncodable(BlockState state) {
      var tokens = new ArrayList<String>();
      tokens.add(state.block());
      state.properties().forEach((name, value) -> tokens.addAll(List.of(name, value)));
      for (String token : tokens) {
        if (token.isEmpty()
            || token.length() > SolvedWriter.MAX_TOKEN_BYTES
            || !token.chars().allMatch(SolvedWriter::isAsciiTokenCharacter)) {
          throw new IllegalArgumentException("formation claim has an invalid token: " + token);
        }
      }
    }

    /// Keeps the cells `fromY` through `toY`, both inclusive, of a column clear below its top.
    ///
    /// The column also needs a top from `column` or `face`, which may come before or after this
    /// call. Declaring the same opening again changes nothing. Earthworks fills around the opening
    /// and never into it, and a channel can cross a road through it.
    ///
    /// @throws IllegalArgumentException if `fromY` is not below `toY`, if `toY` is not below the
    ///   column's top Y (checked here when the column exists, and always when the formation is
    ///   written), or if the column already has a different opening
    public Builder opening(int x, int z, int fromY, int toY) {
      var key = new Key(x, z);
      if (fromY >= toY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must have fromY below toY; got "
                + fromY
                + ", "
                + toY);
      }
      var column = columns.get(key);
      if (column != null) {
        requireBelowTop(key, new Band(fromY, toY), column.topY);
      }
      var band = new Band(fromY, toY);
      var existing = openings.putIfAbsent(key, band);
      if (existing != null && !existing.equals(band)) {
        throw new IllegalArgumentException(
            "formation openings disagree at "
                + key
                + ": existing "
                + existing.fromY
                + " to "
                + existing.toY
                + ", requested "
                + fromY
                + " to "
                + toY);
      }
      return this;
    }

    /// Requires the opening to leave the column's top cell solid.
    private static void requireBelowTop(Key key, Band band, int topY) {
      if (band.toY >= topY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must end below the column's top Y "
                + topY
                + "; got "
                + band.toY);
      }
    }

    /// Requires each opening to belong to a pinned column and to end below that column's top.
    private void validateOpenings() {
      for (var entry : openings.entrySet()) {
        var column = columns.get(entry.getKey());
        if (column == null) {
          throw new IllegalArgumentException(
              "formation opening at "
                  + entry.getKey()
                  + " has no column; declare the column or a face first");
        }
        requireBelowTop(entry.getKey(), entry.getValue(), column.topY);
      }
    }

    /// Marks every sealed, spill and kept open cell in its claim. Marking again changes nothing.
    private void applyMarks() {
      for (var entry : seals.entrySet()) {
        var column = claims.get(entry.getKey());
        for (var band : entry.getValue()) {
          // An earlier write may already have marked the column.
          var open =
              column == null ? OptionalInt.empty() : column.lowestKeptOpen(band.fromY, band.toY);
          refuseSealed("keep open", entry.getKey(), open, "be kept open");
          var unheld =
              column == null ? OptionalInt.of(band.fromY) : column.seal(band.fromY, band.toY);
          refuseUnheld("seal", entry.getKey(), unheld, "sealed cell");
        }
      }

      for (var entry : spills.entrySet()) {
        var column = claims.get(entry.getKey());
        for (var band : entry.getValue()) {
          var sealed =
              column == null ? OptionalInt.empty() : column.lowestSeal(band.fromY, band.toY);
          refuseSealed("spill", entry.getKey(), sealed, "spill");
          var unheld =
              column == null ? OptionalInt.of(band.fromY) : column.spill(band.fromY, band.toY);
          refuseUnheld("spill", entry.getKey(), unheld, "spill cell");
        }
      }

      for (var entry : keptOpen.entrySet()) {
        var column = claims.get(entry.getKey());
        for (var band : entry.getValue()) {
          var sealed =
              column == null ? OptionalInt.empty() : column.lowestSeal(band.fromY, band.toY);
          refuseSealed("keep open", entry.getKey(), sealed, "be kept open");
          var unheld =
              column == null ? OptionalInt.of(band.fromY) : column.keepOpen(band.fromY, band.toY);
          refuseUnheld("keep open", entry.getKey(), unheld, "cell kept open");
        }
      }
    }

    private static void refuseSealed(String kind, Key key, OptionalInt sealed, String other) {
      if (sealed.isPresent()) {
        throw new IllegalArgumentException(
            "formation "
                + kind
                + " at "
                + key
                + ", Y "
                + sealed.getAsInt()
                + " is sealed; a cell cannot seal and "
                + other);
      }
    }

    private static void refuseUnheld(String kind, Key key, OptionalInt unheld, String cell) {
      if (unheld.isPresent()) {
        throw new IllegalArgumentException(
            "formation "
                + kind
                + " at "
                + key
                + ", Y "
                + unheld.getAsInt()
                + " has no hold; hold each "
                + cell);
      }
    }

    /// Pins a surface and sets its requested clearance without changing any adjoining faces.
    ///
    /// @throws IllegalArgumentException if clearance is negative or the column already has a
    ///   different top Y or explicit clearance
    public Builder column(int x, int z, int topY, int clearAbove) {
      var key = new Key(x, z);
      if (clearAbove < 0) {
        throw new IllegalArgumentException(
            "formation clearance at " + key + " must be nonnegative; got " + clearAbove);
      }
      var column = pin(key, topY);
      if (column.clearance != UNSPECIFIED_CLEARANCE && column.clearance != clearAbove) {
        throw new IllegalArgumentException(
            "formation clearances disagree at "
                + key
                + ": existing "
                + column.clearance
                + ", requested "
                + clearAbove);
      }
      column.clearance = clearAbove;
      return this;
    }

    /// Pins a surface and severs a cardinal adjacency; a face alone requires no clearance.
    ///
    /// @throws IllegalArgumentException if the column already has a different top Y
    public Builder face(int x, int z, int topY, Side side) {
      int faceMask = side.mask;
      var column = pin(new Key(x, z), topY);
      column.faceMask |= faceMask;
      return this;
    }

    /// Merges requests only when their top Y agrees, regardless of which was declared first.
    private PendingColumn pin(Key key, int topY) {
      var column = columns.get(key);
      if (column == null) {
        column = new PendingColumn(topY);
        columns.put(key, column);
      } else if (column.topY != topY) {
        throw new IllegalArgumentException(
            "formation heights disagree at "
                + key
                + ": existing Y "
                + column.topY
                + ", requested Y "
                + topY);
      }
      return column;
    }

    /// Writes the canonical formation to a file, replacing any existing contents.
    ///
    /// @throws IllegalArgumentException if an opening has no column or does not end below its top,
    ///   if a sealed, spill or kept open cell has no hold, or if a cell seals and also spills or is
    ///   kept open
    /// @throws IOException if opening or writing the formation file fails
    public void writeTo(Path file) throws IOException {
      validateOpenings();
      applyMarks();
      try (var stream = Files.newOutputStream(file)) {
        writeTo(stream);
      }
    }

    /// Writes sorted big-endian rows without closing the caller's stream. A formation with a claim
    /// is written in version 3, or in version 4 when a claim keeps cells open or clears them. One
    /// without a claim is written in version 1, or in version 2 when it has an opening.
    ///
    /// @throws IllegalArgumentException if an opening has no column or does not end below its top,
    ///   if a sealed, spill or kept open cell has no hold, or if a cell seals and also spills or is
    ///   kept open
    /// @throws IOException if the stream fails to accept the formation bytes
    public void writeTo(OutputStream stream) throws IOException {
      validateOpenings();
      applyMarks();
      var runs = new ArrayList<Claim>();
      claims.forEach((key, column) -> runs.addAll(column.claims(key.x, key.z)));
      var output = new DataOutputStream(stream);
      output.writeInt(MAGIC);
      int version = version(runs);
      output.writeByte(version);
      output.writeInt(columns.size());

      for (var entry : columns.entrySet()) {
        Key key = entry.getKey();
        PendingColumn column = entry.getValue();
        output.writeInt(key.x);
        output.writeInt(key.z);
        output.writeInt(column.topY);
        output.writeInt(column.clearance == UNSPECIFIED_CLEARANCE ? 0 : column.clearance);
        output.writeInt(column.faceMask);
      }

      if (version >= OPENINGS_VERSION) {
        writeOpenings(output);
      }
      if (version >= CLAIMS_VERSION) {
        ClaimSection.write(output, runs);
      }
    }

    /// The oldest version that holds everything declared, so that older readers still read it.
    private int version(List<Claim> runs) {
      if (runs.stream().anyMatch(claim -> claim.keptOpen() || claim.cleared())) {
        return EMPTY_CELLS_VERSION;
      }
      if (!runs.isEmpty()) {
        return CLAIMS_VERSION;
      }
      return openings.isEmpty() ? ROWS_ONLY_VERSION : OPENINGS_VERSION;
    }

    private void writeOpenings(DataOutputStream output) throws IOException {
      output.writeInt(openings.size());
      for (var entry : openings.entrySet()) {
        output.writeInt(entry.getKey().x);
        output.writeInt(entry.getKey().z);
        output.writeInt(entry.getValue().fromY);
        output.writeInt(entry.getValue().toY);
      }
    }
  }

  /// Reads canonical formation rows without moving the caller's buffer position.
  ///
  /// Use [#decode(ByteBuffer)] for a file that may hold openings or claims. This method accepts
  /// rows only.
  ///
  /// @throws IllegalArgumentException if the header, length, column order, clearance or face mask
  ///   is invalid, or if the file holds an opening or a claim
  public static List<Row> read(ByteBuffer source) {
    var decoded = decode(source);
    if (!decoded.openings().isEmpty()) {
      throw new IllegalArgumentException(
          "formation holds openings; read it with Formation.decode so none is dropped");
    }
    if (!decoded.claims().isEmpty()) {
      throw new IllegalArgumentException(
          "formation holds claims; read it with Formation.decode so none is dropped");
    }
    return decoded.rows();
  }

  /// Reads canonical formation rows, openings and claims, in versions 1 to 4, without moving the
  /// caller's buffer position. A version 1 file has no openings, only versions 3 and 4 have claims,
  /// and only version 4 keeps cells open.
  ///
  /// @throws IllegalArgumentException if the header, length, column order, clearance, face mask,
  ///   any opening or any claim is invalid
  public static Decoded decode(ByteBuffer source) {
    var input = source.slice().order(ByteOrder.BIG_ENDIAN);
    if (input.remaining() < HEADER_BYTES || input.getInt() != MAGIC) {
      throw new IllegalArgumentException("invalid formation header");
    }
    int version = input.get();
    if (version < ROWS_ONLY_VERSION || version > EMPTY_CELLS_VERSION) {
      throw new IllegalArgumentException("invalid formation header");
    }
    int count = input.getInt();
    long rowsBytes = (long) count * ROW_BYTES;
    long trailerBytes = version == ROWS_ONLY_VERSION ? 0 : COUNT_BYTES;
    if (count < 0 || input.remaining() < rowsBytes + trailerBytes) {
      throw new IllegalArgumentException("invalid formation length");
    }
    var rows = readRows(input, count);
    var openings =
        version == ROWS_ONLY_VERSION ? List.<Opening>of() : readOpenings(input, rows, version);
    var claims = version >= CLAIMS_VERSION ? ClaimSection.read(input, version) : List.<Claim>of();
    if (input.hasRemaining()) {
      throw new IllegalArgumentException("invalid formation length");
    }
    return new Decoded(rows, openings, claims);
  }

  /// Reads the sorted rows shared by every version.
  private static List<Row> readRows(ByteBuffer input, int count) {
    var result = new ArrayList<Row>(count);
    Key previous = null;
    for (int i = 0; i < count; i++) {
      var key = new Key(input.getInt(), input.getInt());
      if (previous != null && previous.compareTo(key) >= 0) {
        throw new IllegalArgumentException("formation column " + key + " must follow " + previous);
      }
      int topY = input.getInt();
      int clearAbove = input.getInt();
      int faceMask = input.getInt();
      if (clearAbove < 0) {
        throw new IllegalArgumentException(
            "formation clearance at " + key + " must be nonnegative; got " + clearAbove);
      }
      if ((faceMask & ~ALL_FACES) != 0) {
        throw new IllegalArgumentException(
            "formation face mask at " + key + " has unknown bits: " + faceMask);
      }

      result.add(new Row(key.x, key.z, topY, clearAbove, faceMask));
      previous = key;
    }

    return List.copyOf(result);
  }

  /// Reads the opening section and checks each opening against its row. It ends a version 2 file,
  /// and the claims follow it in versions 3 and 4.
  private static List<Opening> readOpenings(ByteBuffer input, List<Row> rows, int version) {
    int count = input.getInt();
    long bytes = (long) count * OPENING_BYTES;
    if (count < 0
        || bytes > input.remaining()
        || version == OPENINGS_VERSION && bytes != input.remaining()) {
      throw new IllegalArgumentException("invalid formation length");
    }

    var topByColumn = new TreeMap<Key, Integer>();
    for (var row : rows) {
      topByColumn.put(new Key(row.x(), row.z()), row.topY());
    }
    var result = new ArrayList<Opening>(count);
    Key previous = null;
    for (int i = 0; i < count; i++) {
      var key = new Key(input.getInt(), input.getInt());
      int fromY = input.getInt();
      int toY = input.getInt();
      if (previous != null && previous.compareTo(key) >= 0) {
        throw new IllegalArgumentException(
            "formation opening " + key + " must follow " + previous + " and be unique");
      }
      Integer topY = topByColumn.get(key);
      if (topY == null) {
        throw new IllegalArgumentException("formation opening at " + key + " has no row");
      }
      if (fromY >= toY || toY >= topY) {
        throw new IllegalArgumentException(
            "formation opening at "
                + key
                + " must satisfy fromY < toY < top Y "
                + topY
                + "; got "
                + fromY
                + ", "
                + toY);
      }

      result.add(new Opening(key.x, key.z, fromY, toY));
      previous = key;
    }

    return List.copyOf(result);
  }
}
