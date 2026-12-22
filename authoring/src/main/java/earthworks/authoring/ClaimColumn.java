package earthworks.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;

/// The claimed runs of one column, kept disjoint. A cell claimed twice keeps one claim when both
/// name the same original, and is held if either claim holds it.
final class ClaimColumn {
  /// One run, keyed in the column by its lowest Y.
  record Span(int toY, BlockState original, Formation.Holding holding) {}

  /// A cell that was already claimed with another original.
  record Conflict(int y, BlockState original) {}

  private final NavigableMap<Integer, Span> spans = new TreeMap<>();

  /// Claims `fromY` through `toY`, both inclusive. A conflict leaves the column as it was.
  Optional<Conflict> add(int fromY, int toY, BlockState original, Formation.Holding holding) {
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
        spans.put(low, new Span(fromY - 1, original, span.holding()));
      }
      if (next < low) {
        spans.put((int) next, new Span(low - 1, original, holding));
      }
      var both = span.holding() == Formation.Holding.HELD ? span.holding() : holding;
      spans.put(Math.max(low, fromY), new Span(Math.min(span.toY(), toY), original, both));
      if (span.toY() > toY) {
        spans.put(toY + 1, new Span(span.toY(), original, span.holding()));
      }
      next = (long) span.toY() + 1;
    }
    if (next <= toY) {
      spans.put((int) next, new Span(toY, original, holding));
    }
    return Optional.empty();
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
          new Formation.Claim(x, z, entry.getKey(), span.toY(), span.original(), span.holding());
      if (!claims.isEmpty() && continues(claims.getLast(), claim)) {
        var below = claims.removeLast();
        claim =
            new Formation.Claim(
                x, z, below.fromY(), claim.toY(), claim.original(), claim.holding());
      }
      claims.add(claim);
    }
    return claims;
  }

  /// Whether two runs of one column are one run written twice.
  static boolean continues(Formation.Claim below, Formation.Claim above) {
    return (long) below.toY() + 1 == above.fromY()
        && below.original().equals(above.original())
        && below.holding() == above.holding();
  }
}
