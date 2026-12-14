package earthworks.studio;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/// The exact writes of one kind, in the solution's (x, z, y) order. Keep primitive triples so a
/// large solution needs no object per cell and two solutions can be compared in one pass.
final class CellLocations {
  private static final int DIMENSIONS = 3;
  static final CellLocations EMPTY = new CellLocations(new int[0]);
  private final int[] coordinates;

  private CellLocations(int[] coordinates) {
    this.coordinates = coordinates;
  }

  /// A clear in the first layout has no palette index. A restoration has two, for the predecessor
  /// and the original. The Engine owns the rules for applying those materials.
  static CellLocations read(ByteBuffer input, int indices, int paletteSize) throws IOException {
    int size = input.getInt();
    int bytes = Integer.BYTES * (DIMENSIONS + indices);
    if (size < 0 || size > input.remaining() / bytes)
      throw new IOException("Invalid cell count in the solved file.");
    if (size == 0) return EMPTY;
    var coordinates = new int[DIMENSIONS * size];
    for (int start = 0; start < coordinates.length; start += DIMENSIONS) {
      FrozenSurface.checkActive();
      for (int i = 0; i < DIMENSIONS; i++) coordinates[start + i] = input.getInt();
      if (start > 0 && compare(coordinates, start - DIMENSIONS, coordinates, start) >= 0)
        throw new IOException("Solved cells repeat or are out of order.");
      for (int i = 0; i < indices; i++) {
        int index = input.getInt();
        if (index < 0 || index >= paletteSize)
          throw new IOException("Solved cell refers to a missing material.");
      }
    }
    return new CellLocations(coordinates);
  }

  int size() {
    return coordinates.length / DIMENSIONS;
  }

  /// When the totals match every new position replaces exactly one old position.
  int movedFrom(CellLocations before) {
    if (size() != before.size()) throw new IllegalArgumentException("Cell counts differ.");
    int prior = 0;
    int moved = 0;
    for (int start = 0; start < coordinates.length; start += DIMENSIONS) {
      FrozenSurface.checkActive();
      while (prior < before.coordinates.length
          && compare(before.coordinates, prior, coordinates, start) < 0) {
        prior += DIMENSIONS;
      }
      if (prior == before.coordinates.length
          || compare(before.coordinates, prior, coordinates, start) != 0) moved++;
    }
    return moved;
  }

  private static int compare(int[] first, int a, int[] second, int b) {
    return Arrays.compare(first, a, a + DIMENSIONS, second, b, b + DIMENSIONS);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof CellLocations cells && Arrays.equals(coordinates, cells.coordinates);
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(coordinates);
  }
}
