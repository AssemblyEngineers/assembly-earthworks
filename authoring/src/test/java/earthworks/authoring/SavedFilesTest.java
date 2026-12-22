package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import earthworks.authoring.SolvedWriter.Placement;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What a solve does when an earthwork's solved file or saved ground cannot be read.
final class SavedFilesTest {
  private static final Name SOLVED = new Name("solved");
  private static final Name GRADE = new Name("grade");
  private static final BlockState GRASS =
      new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
  private static final BlockState TRUNK = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
  private static final String RESTORE_BOTH =
      "Restore the Saved solution and Saved ground from version control.";
  private static final String DAMAGED_GROUND =
      RESTORE_BOTH
          + " If you cannot, delete both and solve again. The blocks there now then count as"
          + " original ground, so a later removal does not bring back what was first replaced. The"
          + " Saved ground is damaged. Details: intact-ground store: ";
  private final CapturedWorld world = new CapturedWorld();

  /// The ways that a solved payload stops being readable.
  enum UnreadableSolution {
    LATER_VERSION(payload -> checksummed(with(payload, 4, 9))),
    ANOTHER_TYPE(payload -> checksummed(with(payload, 0, 'Z'))),
    CHANGED_BYTE(payload -> with(payload, 20, payload[20] ^ 1)),
    INCOMPLETE(payload -> new byte[] {payload[0], payload[1], payload[2]});

    private final UnaryOperator<byte[]> damage;

    UnreadableSolution(UnaryOperator<byte[]> damage) {
      this.damage = damage;
    }
  }

  /// The ways that saved ground is damaged, with the detail that each stop ends on.
  enum DamagedGround {
    CHANGED_BYTE(store -> with(store, 20, store[20] ^ 1), "checksum"),
    INCOMPLETE(store -> new byte[] {store[0], store[1]}, "truncated"),
    ANOTHER_TYPE(store -> checksummed(with(store, 0, 'Z')), "unsupported header"),
    VERSION_ONE(store -> checksummed(with(store, 4, 1)), "unsupported header"),
    EXTRA_BYTE(
        store -> checksummed(Arrays.copyOf(store, store.length + 1)),
        "1 trailing bytes after the column section");

    private final UnaryOperator<byte[]> damage;
    private final String detail;

    DamagedGround(UnaryOperator<byte[]> damage, String detail) {
      this.damage = damage;
      this.detail = detail;
    }
  }

  @ParameterizedTest
  @EnumSource(UnreadableSolution.class)
  void unreadableSolutionIsStaleAndSolvesToTheSameBytes(UnreadableSolution kind) {
    var accepted = acceptPadAt(4);
    var intact = solved();
    damageSolution(accepted, kind.damage);

    var refusal = assertThrows(LoweringRefusal.class, world::lowerSolved);
    var again = solved();

    assertEquals("stale_solution", refusal.getMessage());
    assertEquals(intact.data(), again.data());
    assertEquals(intact.storeFiles(), again.storeFiles());
  }

  @Test
  void unreadableSolutionStillGivesBackWhatTheSavedGroundRecords() throws Exception {
    var built = buildPadAt(3);
    world.raisedPadAt(7);
    var intact = solved();
    damageSolution(built, UnreadableSolution.CHANGED_BYTE.damage);

    var again = solved();

    assertEquals(intact.data(), again.data());
    world.acceptSolution(again);
    var removed = world.lowerSolved().stream().filter(Form.Removal.class::isInstance).toList();
    assertTrue(!removed.isEmpty(), "the old pad must be given back");
  }

  @Test
  void savedGroundFromAnotherSolveStopsAtTheFirstCellThatDoesNotFit() throws Exception {
    var built = buildPadAt(4);
    damageSolution(built, UnreadableSolution.CHANGED_BYTE.damage);
    world.captureBlock(4, 7, 5, "minecraft:bricks");

    var stop = stopped();

    assertTrue(
        stop.summary().startsWith("This block changed since the Saved solution was accepted."),
        stop::summary);
    assertEquals(Ground.cell(4, 7, 5), stop.stops().getFirst().box());
  }

  @Test
  void readableSolutionThatDoesNotMatchTheSavedGroundStops() {
    var first = acceptPadAt(3);
    world.raisedPadAt(7);
    var second = solved();
    world.acceptProposal(with(second, second.data(), first.storeFiles().getFirst().data()));

    var stop = stopped();

    assertEquals(
        "Restore the Saved solution and Saved ground from the same commit, then solve again. Saved"
            + " ground could not be loaded with the Saved solution. Details: intact-ground store:"
            + " does not match solved file",
        stop.summary());
  }

  @ParameterizedTest
  @EnumSource(DamagedGround.class)
  void damagedSavedGroundStops(DamagedGround kind) {
    var accepted = acceptPadAt(4);
    damageGround(accepted, kind.damage);

    var stop = stopped();

    assertEquals(DAMAGED_GROUND + kind.detail, stop.summary());
  }

  @ParameterizedTest
  @EnumSource(DamagedGround.class)
  void damagedSavedGroundStopsBesideAnUnreadableSolutionToo(DamagedGround kind) {
    var accepted = acceptPadAt(4);
    damageGround(accepted, kind.damage);
    var ground = world.accepted().storeFiles().getFirst().data();
    world.acceptProposal(
        with(accepted, read(accepted.data(), UnreadableSolution.LATER_VERSION.damage), ground));

    var stop = stopped();

    assertEquals(DAMAGED_GROUND + kind.detail, stop.summary());
  }

  /// A version byte above 127 is a later version too, and not a negative one.
  @Test
  void savedGroundFromALaterVersionSaysToUpdate() {
    for (int version : new int[] {7, 200}) {
      var accepted = acceptPadAt(4);
      damageGround(accepted, store -> checksummed(with(store, 4, version)));

      var stop = stopped();

      assertEquals(
          "Update Earthworks, or restore the Saved solution and Saved ground from before that"
              + " version wrote them. A later version of Earthworks wrote the Saved ground."
              + " Details: intact-ground store: version "
              + version,
          stop.summary());
      world.clearAcceptedSolution();
    }
  }

  @Test
  void unreadableSolutionDoesNotExcuseAnotherHeightRange() {
    var accepted = acceptPadAt(4);
    damageSolution(accepted, UnreadableSolution.CHANGED_BYTE.damage);
    world.setSiteBounds(new Box(new Position(0, -1, 0), new Position(10, 12, 10)));

    var stop = stopped();

    assertEquals(
        "Saved ground could not be loaded with the Saved solution. Details: intact-ground store:"
            + " height interval changed",
        stop.summary());
  }

  @Test
  void unreadableSolutionWithoutSavedGroundStops() {
    var accepted = acceptPadAt(4);
    world.clearAcceptedSolution();
    world.acceptSolution(
        new Solution(
            SOLVED, read(accepted.data(), UnreadableSolution.LATER_VERSION.damage), "", List.of()));

    var stop = stopped();

    assertTrue(
        stop.summary().startsWith("Restore the Saved ground paired with the Saved solution"),
        stop::summary);
  }

  /// The saved solution is the only evidence that this element planted a tree, so without it the
  /// planned removal of that tree stops instead of taking a block that may be someone else's.
  @Test
  void plantingThatOnlyTheSolutionIdentifiesStaysWhenItCannotBeRead() throws IOException {
    var payload = plantedCut();
    world.captureBlock(4, 5, 5, TRUNK.block());
    accept(payload, 5, new IntactGround.Write(TRUNK, GRASS));
    assertInstanceOf(Solution.class, world.solve());
    damageSolution(world.accepted(), UnreadableSolution.LATER_VERSION.damage);

    var stop = stopped();

    assertEquals(
        RESTORE_BOTH
            + " The Saved solution cannot be read, so Earthworks cannot tell whether it planted this"
            + " block. The planned change cannot replace minecraft:oak_log {axis=y} with"
            + " minecraft:air.",
        stop.summary());
    assertEquals(Ground.cell(4, 5, 5), stop.stops().getFirst().box());
  }

  /// The footprint in the solution shows that a legacy record is a finished restoration. Without it
  /// the record stays, and other ground that has taken the cell since stops the solve.
  @Test
  void finishedRestorationStaysTrackedWhenTheSolutionCannotBeRead() throws IOException {
    world.raisedPadAt(8);
    var payload = emptyPayload();
    accept(payload, 3, new IntactGround.Write(GRASS, GRASS));
    world.captureBlock(4, 3, 5, "minecraft:andesite");
    assertInstanceOf(Solution.class, world.solve());
    damageSolution(world.accepted(), UnreadableSolution.LATER_VERSION.damage);

    var stop = stopped();

    assertTrue(
        stop.summary().startsWith("This block changed since the Saved solution was accepted."),
        stop::summary);
    assertEquals(Ground.cell(4, 3, 5), stop.stops().getFirst().box());
  }

  private Solution solved() {
    return assertInstanceOf(Solution.class, world.solve());
  }

  private Stopped stopped() {
    return assertInstanceOf(Stopped.class, world.solve());
  }

  private Solution acceptPadAt(int x) {
    world.raisedPadAt(x);
    var solution = solved();
    world.acceptProposal(solution);
    return solution;
  }

  /// Accepts a pad and applies its fill to the captured plain.
  private Solution buildPadAt(int x) throws Exception {
    var solution = acceptPadAt(x);
    for (var form : world.lowerSolved()) {
      var solid = assertInstanceOf(Form.GuardedSolid.class, form);
      var box = solid.box();
      for (long y = box.min().y(); y <= box.max().y(); y++) {
        world.captureBlock(
            new Position(box.min().x(), y, box.min().z()), solid.part().content().block());
      }
    }
    return solution;
  }

  private void damageSolution(Solution accepted, UnaryOperator<byte[]> damage) {
    var ground = accepted.storeFiles().getFirst().data();
    world.acceptProposal(with(accepted, read(accepted.data(), damage), ground));
  }

  private void damageGround(Solution accepted, UnaryOperator<byte[]> damage) {
    var ground = read(accepted.storeFiles().getFirst().data(), damage);
    world.acceptProposal(with(accepted, accepted.data(), ground));
  }

  private static Solution with(Solution solution, ByteBuffer payload, ByteBuffer ground) {
    var store = new StoreFile(CapturedStore.ground(GRADE), ground);
    return new Solution(solution.member(), payload, "", List.of(), List.of(store));
  }

  private static ByteBuffer read(ByteBuffer source, UnaryOperator<byte[]> damage) {
    var bytes = new byte[source.remaining()];
    source.duplicate().get(bytes);
    return ByteBuffer.wrap(damage.apply(bytes));
  }

  private static byte[] with(byte[] bytes, int offset, int value) {
    var changed = bytes.clone();
    changed[offset] = (byte) value;
    return changed;
  }

  private static byte[] checksummed(byte[] bytes) {
    var crc = new CRC32();
    crc.update(bytes, 0, bytes.length - Integer.BYTES);
    ByteBuffer.wrap(bytes).putInt(bytes.length - Integer.BYTES, (int) crc.getValue());
    return bytes;
  }

  /// A payload that cuts the cell at (4, 5, 5) and plants a bare log there.
  private ByteBuffer plantedCut() throws IOException {
    world.raisedPadAt(4, 4);
    var cut = new Layered(4, 5, 5, 4, 0, List.of());
    var planting = new Placement(new Cell(4, 5, 5), new BlockState(TRUNK.block(), Map.of()));
    return payload(List.of(cut), List.of(planting));
  }

  private ByteBuffer emptyPayload() throws IOException {
    return payload(List.of(), List.of());
  }

  private ByteBuffer payload(List<Layered> rows, List<Placement> placements) throws IOException {
    var bytes = new ByteArrayOutputStream();
    SolvedWriter.layered(
        bytes,
        world.grading(world.survey()).design,
        rows,
        List.of(),
        placements,
        List.of(),
        List.of());
    return ByteBuffer.wrap(bytes.toByteArray());
  }

  /// Accepts a payload with saved ground that records one write in the column at (4, 5).
  private void accept(ByteBuffer payload, int y, IntactGround.Write write) throws IOException {
    var ground = new IntactGround(0, 12);
    var column =
        new IntactGround.Column(
            List.of(new IntactGround.Run(12, GRASS)), new TreeMap<>(Map.of(y, write)));
    ground.columns.put(Ground.key(4, 5), column);
    var store = new StoreFile(CapturedStore.ground(GRADE), ground.encode(payload));
    world.acceptProposal(new Solution(SOLVED, payload, "", List.of(), List.of(store)));
  }
}
