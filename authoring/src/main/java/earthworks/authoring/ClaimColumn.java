package earthworks.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.BlockState;

/// The claimed runs of one column, kept disjoint. A cell claimed twice keeps one claim, by one rule
/// for the claims of one formation ([#add]) and another for those of the formations that one
/// earthwork fits ([#addFitted]). It seals if either claim seals, spills if either claim spills and
/// is kept open if either claim keeps it open and neither spills. It is cleared only if no claim
/// that holds it writes a block there, and it is no sealing, spill or kept open cell. A caller
/// keeps a cell from sealing and also spilling or being kept open.
final class ClaimColumn {
  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());

  /// One run, keyed in the column by its lowest Y.
  record Span(
      int toY,
      BlockState original,
      Formation.Holding holding,
      boolean sealing,
      boolean spill,
      boolean keptOpen,
      boolean cleared) {
    /// The block that the cell counts as in the earthwork's solve: the original, but air where the
    /// structure still owes it. Half of a two-block plant counts as the plant even then, so that
    /// the earthwork takes the plant as its own original and can put it back whole.
    BlockState countsAs() {
      return GroundCover.halfOfPlant(original) ? original : leaves();
    }

    /// The block that the structure's plan leaves in a cell that it does not build: the original,
    /// but air where it still owes it.
    BlockState leaves() {
      return holding == Formation.Holding.OWED ? AIR : original;
    }

    private Span endingAt(int y) {
      return new Span(y, original, holding, sealing, spill, keptOpen, cleared);
    }

    /// Whether the structure holds the cell and writes a block there, as far as this claim says.
    boolean fills() {
      return holding == Formation.Holding.HELD && !cleared;
    }
  }

  /// A cell that was already claimed with another original.
  record Conflict(int y, BlockState original) {}

  private final NavigableMap<Integer, Span> spans = new TreeMap<>();

  /// Claims `fromY` through `toY`, both inclusive, for one formation. A cell claimed twice needs
  /// one original. It is held if either claim holds it, or else owed if either owes it, and seals
  /// if either claim seals. A conflict leaves the column as it was.
  Optional<Conflict> add(
      int fromY,
      int toY,
      BlockState original,
      Formation.Holding holding,
      boolean sealing,
      boolean cleared) {
    var added = new Span(toY, original, holding, sealing, false, false, cleared);
    return merge(fromY, added, ClaimColumn::inOneFormation);
  }

  /// Claims a run of one of the formations that an earthwork fits. A claim that owes a cell gives
  /// way to one that holds it or gives it back, whatever their originals. An owed half of a
  /// two-block plant does not: it conflicts with another original, since the structure that owes it
  /// would stop at what the other one builds there. Two that owe a cell with different originals
  /// leave it owed air. Otherwise the rule is that of [#add], so that the order of two formations
  /// decides nothing.
  Optional<Conflict> addFitted(
      int fromY,
      int toY,
      BlockState original,
      Formation.Holding holding,
      boolean sealing,
      boolean cleared) {
    var added = new Span(toY, original, holding, sealing, false, false, cleared);
    return merge(fromY, added, ClaimColumn::betweenFormations);
  }

  private static Optional<Span> inOneFormation(Span one, Span other) {
    if (!one.original().equals(other.original())) {
      return Optional.empty();
    }
    var holding = rank(one.holding()) >= rank(other.holding()) ? one.holding() : other.holding();
    boolean sealing = one.sealing() || other.sealing();
    boolean spill = one.spill() || other.spill();
    boolean keptOpen = (one.keptOpen() || other.keptOpen()) && !spill;
    boolean cleared =
        holding == Formation.Holding.HELD
            && !one.fills()
            && !other.fills()
            && !(sealing || spill || keptOpen);
    return Optional.of(
        new Span(one.toY(), one.original(), holding, sealing, spill, keptOpen, cleared));
  }

  private static Optional<Span> betweenFormations(Span one, Span other) {
    boolean isOneOwed = one.holding() == Formation.Holding.OWED;
    boolean isOtherOwed = other.holding() == Formation.Holding.OWED;
    if (isOneOwed && isOtherOwed) {
      var same = one.original().equals(other.original());
      var air = new Span(one.toY(), AIR, Formation.Holding.OWED, false, false, false, false);
      return Optional.of(same ? one : air);
    }
    if (isOneOwed || isOtherOwed) {
      var owed = isOneOwed ? one : other;
      var holder = isOneOwed ? other : one;
      boolean isConflict =
          GroundCover.halfOfPlant(owed.original()) && !owed.original().equals(holder.original());
      return isConflict ? Optional.empty() : Optional.of(holder);
    }
    return inOneFormation(one, other);
  }

  private static int rank(Formation.Holding holding) {
    return switch (holding) {
      case GIVING_BACK -> 0;
      case OWED -> 1;
      case HELD -> 2;
    };
  }

  /// Puts `added` over `fromY` through its top, with `both` making one claim of two at each cell
  /// that has one already, or nothing where they cannot share it.
  private Optional<Conflict> merge(
      int fromY, Span added, BiFunction<Span, Span, Optional<Span>> both) {
    int toY = added.toY();
    var floor = spans.floorEntry(fromY);
    int start = floor != null && floor.getValue().toY() >= fromY ? floor.getKey() : fromY;
    var overlapping = List.copyOf(spans.subMap(start, true, toY, true).navigableKeySet());
    var shared = new HashMap<Integer, Span>();
    for (int low : overlapping) {
      var span = Objects.requireNonNull(spans.get(low));
      var one = both.apply(span, added);
      if (one.isEmpty()) {
        return Optional.of(new Conflict(Math.max(low, fromY), span.original()));
      }
      shared.put(low, one.get());
    }

    // The next cell of the new run that no span covers yet. A long holds one past the top Y.
    long next = fromY;
    for (int low : overlapping) {
      var span = Objects.requireNonNull(spans.remove(low));
      if (low < fromY) {
        spans.put(low, span.endingAt(fromY - 1));
      }
      if (next < low) {
        spans.put((int) next, added.endingAt(low - 1));
      }
      spans.put(
          Math.max(low, fromY),
          Objects.requireNonNull(shared.get(low)).endingAt(Math.min(span.toY(), toY)));
      if (span.toY() > toY) {
        spans.put(toY + 1, span);
      }
      next = (long) span.toY() + 1;
    }
    if (next <= toY) {
      spans.put((int) next, added);
    }
    return Optional.empty();
  }

  /// Marks `fromY` through `toY`, both inclusive, as sealing. Returns the lowest of those cells
  /// that no claim holds, and then marks nothing.
  OptionalInt seal(int fromY, int toY) {
    return mark(fromY, toY, true, false, false);
  }

  /// Marks cells as a spill, as [#seal] marks them as sealing.
  OptionalInt spill(int fromY, int toY) {
    return mark(fromY, toY, false, true, false);
  }

  /// Marks cells as kept open, as [#seal] marks them as sealing. A spill stays a spill.
  OptionalInt keepOpen(int fromY, int toY) {
    return mark(fromY, toY, false, false, true);
  }

  /// The lowest of the cells `fromY` through `toY` that seals.
  OptionalInt lowestSeal(int fromY, int toY) {
    return lowest(fromY, toY, Span::sealing);
  }

  /// The lowest of the cells `fromY` through `toY` that spills.
  OptionalInt lowestSpill(int fromY, int toY) {
    return lowest(fromY, toY, Span::spill);
  }

  /// The lowest of the cells `fromY` through `toY` that is kept open and is no spill.
  OptionalInt lowestKeptOpen(int fromY, int toY) {
    return lowest(fromY, toY, Span::keptOpen);
  }

  private OptionalInt lowest(int fromY, int toY, Predicate<Span> marked) {
    var floor = spans.floorKey(fromY);
    int start = floor == null ? fromY : floor;
    for (var entry : spans.subMap(start, true, toY, true).entrySet()) {
      if (entry.getValue().toY() >= fromY && marked.test(entry.getValue())) {
        return OptionalInt.of(Math.max(entry.getKey(), fromY));
      }
    }
    return OptionalInt.empty();
  }

  private OptionalInt mark(int fromY, int toY, boolean sealing, boolean spill, boolean keptOpen) {
    long next = fromY;
    while (next <= toY) {
      var span = at((int) next);
      if (span.isEmpty() || span.get().holding() != Formation.Holding.HELD) {
        return OptionalInt.of((int) next);
      }
      next = (long) span.get().toY() + 1;
    }

    int start = spans.floorKey(fromY);
    for (int low : List.copyOf(spans.subMap(start, true, toY, true).navigableKeySet())) {
      var span = Objects.requireNonNull(spans.remove(low));
      int from = Math.max(low, fromY);
      int to = Math.min(span.toY(), toY);
      if (low < from) {
        spans.put(low, span.endingAt(from - 1));
      }
      boolean seals = sealing || span.sealing();
      boolean spilling = spill || span.spill();
      boolean open = (keptOpen || span.keptOpen()) && !spilling;
      boolean cleared = span.cleared() && !(seals || spilling || open);
      spans.put(
          from, new Span(to, span.original(), span.holding(), seals, spilling, open, cleared));
      if (span.toY() > to) {
        spans.put(to + 1, span);
      }
    }
    return OptionalInt.empty();
  }

  /// The claim on one cell, if any.
  Optional<Span> at(int y) {
    var floor = spans.floorEntry(y);
    return floor != null && floor.getValue().toY() >= y
        ? Optional.of(floor.getValue())
        : Optional.empty();
  }

  /// The runs from the bottom up, with touching runs that agree joined into one.
  List<Formation.Claim> claims(int x, int z) {
    var claims = new ArrayList<Formation.Claim>();
    for (var entry : spans.entrySet()) {
      var span = entry.getValue();
      var claim =
          new Formation.Claim(
              x,
              z,
              entry.getKey(),
              span.toY(),
              span.original(),
              span.holding(),
              span.sealing(),
              span.spill(),
              span.keptOpen(),
              span.cleared());
      if (!claims.isEmpty() && continues(claims.getLast(), claim)) {
        var below = claims.removeLast();
        claim =
            new Formation.Claim(
                x,
                z,
                below.fromY(),
                claim.toY(),
                claim.original(),
                claim.holding(),
                claim.sealing(),
                claim.spill(),
                claim.keptOpen(),
                claim.cleared());
      }
      claims.add(claim);
    }
    return claims;
  }

  /// Whether two runs of one column are one run written twice.
  static boolean continues(Formation.Claim below, Formation.Claim above) {
    return (long) below.toY() + 1 == above.fromY()
        && below.original().equals(above.original())
        && below.holding() == above.holding()
        && below.sealing() == above.sealing()
        && below.spill() == above.spill()
        && below.keptOpen() == above.keptOpen()
        && below.cleared() == above.cleared();
  }
}
