package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import earthworks.authoring.Forest.ForestCell;
import earthworks.authoring.IntactGround.Column;
import earthworks.authoring.IntactGround.Run;
import earthworks.authoring.IntactGround.Write;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;

/// Checks the composed leaf footprint and its independent saved-ground representation.
final class LeafWriteStatesTest {
  private static final BlockState AIR = new BlockState(Ground.AIR, Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState LOG =
      new BlockState("minecraft:stripped_oak_wood", Map.of("axis", "z"));
  private static final BlockState BARE_LEAF = new BlockState("minecraft:oak_leaves", Map.of());

  @Test
  void findsRestoredLogThroughBothEditedAndRetainedLeavesWithinSixFaces() {
    var history = new IntactGround(0, 12);
    var restoredLog = at(0);
    var removedLog = new ForestCell(4, 8, 0);
    var logRestoration = new Write(LOG, AIR);
    var logRemoval = new Write(AIR, LOG);
    var wetLeaf = leaf(7, false, true);
    addWrite(history, restoredLog, LOG, logRestoration);
    addWrite(history, removedLog, LOG, logRemoval);
    addWrite(history, at(2), AIR, new Write(wetLeaf, AIR));
    for (int x : List.of(4, 6, 7)) {
      addWrite(history, at(x), AIR, new Write(leaf(7), AIR));
    }
    var capture =
        new Capture(
            Map.of(at(1), leaf(7, true, false), at(3), leaf(1), at(5), leaf(2), removedLog, LOG));

    LeafWriteStates.record(history, capture, Set.of());

    assertEquals(Optional.of(leaf(2, false, true)), writeAt(history, at(2)).applied());
    assertEquals(Optional.of(leaf(4)), writeAt(history, at(4)).applied());
    assertEquals(Optional.of(leaf(6)), writeAt(history, at(6)).applied());
    assertEquals(Optional.of(leaf(7)), writeAt(history, at(7)).applied());
    assertEquals(logRestoration, writeAt(history, restoredLog));
    assertEquals(logRemoval, writeAt(history, removedLog));
    assertFalse(history.columns.containsKey(Ground.key(1, 0)));
    assertFalse(history.columns.containsKey(Ground.key(3, 0)));
    assertFalse(history.columns.containsKey(Ground.key(5, 0)));
  }

  @Test
  void countsTheCapturedBlockRatherThanTheTargetAtACellSetAside() {
    var history = new IntactGround(0, 12);
    var waiting = new Write(LOG, AIR);
    addWrite(history, at(0), LOG, waiting);
    addWrite(history, at(1), AIR, new Write(leaf(1), AIR));
    var capture = new Capture(Map.of(at(0), STONE));

    LeafWriteStates.record(history, capture, Set.of(new SolvedWriter.Cell(0, 0, 7)));

    assertEquals(Optional.of(leaf(7)), writeAt(history, at(1)).applied());
    assertEquals(waiting, writeAt(history, at(0)));
  }

  @Test
  void leavesMaskedDistanceInPlaceAndPreservesTheTargetOfAKeptLeaf() {
    var history = new IntactGround(0, 12);
    var kept = leaf(5, true, false);
    var capture = new Capture(Map.of(at(2), LOG));
    addWrite(history, at(0), leaf(6), new Write(leaf(6), leaf(1)));
    addWrite(history, at(1), AIR, new Write(kept, AIR));
    addWrite(history, at(3), AIR, new Write(BARE_LEAF, AIR));

    LeafWriteStates.record(history, capture, Set.of());

    assertEquals(new Write(leaf(6), leaf(1), Optional.of(leaf(1))), writeAt(history, at(0)));
    assertEquals(Optional.of(kept), writeAt(history, at(1)).applied());
    assertEquals(Optional.empty(), writeAt(history, at(3)).applied());
  }

  @Test
  void savedGroundV6StoresTheAppliedStateIndependentlyOfTheOriginalTargetAndWitness()
      throws IOException {
    // One surveyed column. Y 0 restores the original leaf at distance 2 from air, and the plan
    // applies distance 1. Y 1 places stone from air and has no separate applied palette index.
    byte[] golden =
        HexFormat.of()
            .parseHex(
                """
                4145475306ca7b7333032bd3997d54309f7ec80433afa74d2b8ad4cd27ff3f2ed873
                11aa83000000000000000100000001fffffffb000000080000000000000001030000
                0004146d696e6563726166743a6f616b5f6c6561766573000000030864697374616e
                636501320a70657273697374656e740566616c73650b77617465726c6f6767656405
                66616c73650d6d696e6563726166743a61697200000000146d696e6563726166743a
                6f616b5f6c6561766573000000030864697374616e636501310a7065727369737465
                6e740566616c73650b77617465726c6f676765640566616c73650f6d696e65637261
                66743a73746f6e650000000000000001fffffffb0000000800000002000000010000
                00000000000100000001000000020000000000000000000000010000000200000001
                0000000300000001fffffffffb01a453
                """
                    .replace("\n", ""));
    var solved = ByteBuffer.wrap("solved".getBytes(StandardCharsets.US_ASCII));

    var store = IntactGround.decode(ByteBuffer.wrap(golden), solved, 0, 1);
    var column = store.columns.get(Ground.key(-5, 8));

    assertEquals(leaf(2), column.original(0));
    assertEquals(new Write(leaf(2), AIR, Optional.of(leaf(1))), column.writes().get(0));
    assertEquals(new Write(STONE, AIR), column.writes().get(1));
    assertEquals(ByteBuffer.wrap(golden), store.encode(solved));
  }

  private static BlockState leaf(int distance) {
    return leaf(distance, false, false);
  }

  private static BlockState leaf(int distance, boolean persistent, boolean waterlogged) {
    return new BlockState(
        BARE_LEAF.block(),
        Map.of(
            "distance", Integer.toString(distance),
            "persistent", Boolean.toString(persistent),
            "waterlogged", Boolean.toString(waterlogged)));
  }

  private static ForestCell at(int x) {
    return new ForestCell(x, 7, 0);
  }

  private static Write writeAt(IntactGround history, ForestCell cell) {
    return history.columns.get(Ground.key(cell.x(), cell.z())).writes().get(cell.y());
  }

  /// Saves an original only for the exact elevation being authored in the test.
  private static void addWrite(
      IntactGround history, ForestCell cell, BlockState original, Write write) {
    long key = Ground.key(cell.x(), cell.z());
    var column =
        history.columns.getOrDefault(
            key, new Column(List.of(new Run(history.maxY, AIR)), new TreeMap<>()));
    column = column.withOriginal(history.minY, cell.y(), original);
    column.writes().put(cell.y(), write);
    history.columns.put(key, column);
  }

  /// Only the explicitly retained cells have a known state in this support capture.
  private record Capture(Map<ForestCell, BlockState> cells) implements SolveHistory.StoreJob {
    @Override
    public Optional<ByteBuffer> accepted() {
      throw new AssertionError("Leaf prediction reads the final proposed footprint");
    }

    @Override
    public BlockState state(int x, int y, int z) {
      var state = cells.get(new ForestCell(x, y, z));
      if (state == null) throw new IllegalStateException("Uncaptured cell");
      return state;
    }

    @Override
    public boolean hasBlockEntity(int x, int y, int z) {
      throw new AssertionError("Leaf support uses block roles");
    }
  }
}
