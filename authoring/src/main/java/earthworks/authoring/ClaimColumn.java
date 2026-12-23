package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;

/// The claimed runs of one column, kept disjoint. A cell claimed twice keeps one claim when both
/// name the same original, is held if either claim holds it and seals if either claim seals.
final class ClaimColumn {
  /// One run, keyed in the column by its lowest Y.
  record Span(int toY, BlockState original, Formation.Holding holding, boolean sealing) {}

  /// A cell that was already claimed with another original.
  record Conflict(int y, BlockState original) {}

  private final NavigableMap<Integer, Span> spans = new TreeMap<>();

  /// Claims `fromY` through `toY`, both inclusive. A conflict leaves the column as it was.
  Optional<Conflict> add(
      int fromY, int toY, BlockState original, Formation.Holding holding, boolean sealing) {
    var floor = spans.floorEntry(fromY);
    int start = floor != null && floor.getValue().toY() >= fromY ? floor.getKey() : fromY;
    var overlapping = List.copyOf(spans.subMap(start, true, toY, true).navigableKeySet());
    for (int low : overlapping) {
      var span = spans.get(low);
      if (!span.original().equals(original)) {
        return Optional.of(new Conflict(Math.max(low, fromY), span.original()));
      }
    }

    // The next cell of the new run that no span covers yet. A long holds one past the top Y.
    long next = fromY;
    for (int low : overlapping) {
      var span = spans.remove(low);
      if (low < fromY) {
        spans.put(low, new Span(fromY - 1, original, span.holding(), span.sealing()));
      }
      if (next < low) {
        spans.put((int) next, new Span(low - 1, original, holding, sealing));
      }
      var both = span.holding() == Formation.Holding.HELD ? span.holding() : holding;
      spans.put(
          Math.max(low, fromY),
          new Span(Math.min(span.toY(), toY), original, both, sealing || span.sealing()));
      if (span.toY() > toY) {
        spans.put(toY + 1, new Span(span.toY(), original, span.holding(), span.sealing()));
      }
      next = (long) span.toY() + 1;
    }
    if (next <= toY) {
      spans.put((int) next, new Span(toY, original, holding, sealing));
    }
    return Optional.empty();
  }

  /// Marks `fromY` through `toY`, both inclusive, as sealing. Returns the lowest of those cells
  /// that no claim holds, and then marks nothing.
  OptionalInt seal(int fromY, int toY) {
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
      var span = spans.remove(low);
      int from = Math.max(low, fromY);
      int to = Math.min(span.toY(), toY);
      if (low < from) {
        spans.put(low, new Span(from - 1, span.original(), span.holding(), span.sealing()));
      }
      spans.put(from, new Span(to, span.original(), span.holding(), true));
      if (span.toY() > to) {
        spans.put(to + 1, new Span(span.toY(), span.original(), span.holding(), span.sealing()));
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
              x, z, entry.getKey(), span.toY(), span.original(), span.holding(), span.sealing());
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
                claim.sealing());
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
        && below.sealing() == above.sealing();
  }
}
