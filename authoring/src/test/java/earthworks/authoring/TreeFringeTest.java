package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// A tree can touch the last captured column even when the work is well inside the site.
final class TreeFringeTest {
  private final CapturedWorld world = new CapturedWorld();

  private void oak(int x, int z) {
    world.raisedPadAt(5);
    world.replantNothing();
    world.captureBlock(x, 6, z, "minecraft:oak_log");
    world.captureBlock(x, 7, z, "minecraft:oak_log");
  }

  @ParameterizedTest
  @CsvSource({"west,0,5,-1,5", "east,10,5,11,5", "north,5,0,5,-1", "south,5,10,5,11"})
  void aTreeThatStaysDoesNotNeedAnotherChunk(
      String side, int x, int z, int missingX, int missingZ) {
    oak(x, z);
    var complete = assertInstanceOf(Solution.class, world.solve());
    world.omitCapturedColumn(missingX, missingZ);

    var edge = assertInstanceOf(Solution.class, world.solve(), side);

    assertEquals(complete.data(), edge.data());
    assertEquals(complete.storeFiles(), edge.storeFiles());
  }

  @ParameterizedTest
  @CsvSource({"west,0,5,-1,5", "east,10,5,11,5", "north,5,0,5,-1", "south,5,10,5,11"})
  void fellingNeedsTheChunkOnTheMissingSide(String side, int x, int z, int missingX, int missingZ) {
    oak(x, z);
    // A fallen trunk runs from the edge into the pad at X 5, Z 5.
    for (int step = 1; step <= 5; step++) {
      world.captureBlock(
          x + step * (x - missingX), 6, z + step * (z - missingZ), "minecraft:oak_log");
    }
    world.omitCapturedColumn(missingX, missingZ);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertEquals(1, stopped.stops().size());
    var reason = stopped.stops().getFirst().reason();
    assertTrue(reason.contains("tree crosses capture or areas edge"), reason);
    assertTrue(reason.contains("chunks to the " + side), reason);
  }

  @Test
  void aDryLeafAtTheCaptureEdgeDoesNotNeedASecondChunkForTheShoreSurvey() {
    oak(1, 5);
    world.captureBlock(0, 7, 5, "minecraft:birch_leaves");
    var complete = assertInstanceOf(Solution.class, world.solve());
    world.omitCapturedColumn(-1, 5);

    var edge = assertInstanceOf(Solution.class, world.solve());

    assertEquals(complete.data(), edge.data());
    assertEquals(complete.storeFiles(), edge.storeFiles());
  }

  @Test
  void aLeafWithoutAWaterloggedStateStillNeedsWaterEvidence() {
    oak(0, 5);
    world.captureState(new Position(0, 7, 5), new BlockState("minecraft:oak_leaves", Map.of()));
    world.omitCapturedColumn(-1, 5);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertTrue(stopped.stops().getFirst().reason().contains("Unknown cell at -1,7,5"));
  }

  @Test
  void anExcavationStillNeedsWaterEvidenceBesideADryLeaf() {
    oak(1, 5);
    world.captureBlock(0, 7, 5, "minecraft:birch_leaves");
    world.omitCapturedColumn(-1, 5);
    var ground = world.surveyFits();

    var refused = assertThrows(Refusal.class, () -> ground.hasWetContact(ground.at(1, 5), 7));

    assertTrue(refused.getMessage().contains("Unknown cell at -1,7,5"));
  }

  @Test
  void theShoreSurveyStillSeesFluidAgainstACapturedFace() {
    oak(1, 5);
    world.captureBlock(0, 7, 5, "minecraft:birch_leaves");
    world.captureBlock(0, 7, 6, "minecraft:lava");
    world.omitCapturedColumn(-1, 5);

    var ground = world.surveyFits();

    assertTrue(ground.wet[ground.at(0, 5)]);
  }

  @Test
  void aStructureCannotFellATreeAtTheCaptureEdge() {
    oak(0, 5);
    world.omitCapturedColumn(-1, 5);

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                VegetationClearing.plan(
                    world.problem(), List.of(new Position(0, 6, 5)), _ -> false));

    assertTrue(refused.getMessage().contains("cannot be cleared whole"), refused.getMessage());
    assertTrue(refused.getMessage().contains("chunks to the west"), refused.getMessage());
  }

  @Test
  void aStructureLookingBeyondTheTreeInsideSiteBoundsReportsTheMissingSide() {
    oak(1, 5);
    world.omitCapturedColumn(0, 5);

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                VegetationClearing.plan(
                    world.problem(), List.of(new Position(1, 6, 5)), _ -> false));

    assertTrue(refused.getMessage().contains("cannot be cleared whole"), refused.getMessage());
    assertTrue(refused.getMessage().contains("chunks to the west"), refused.getMessage());
  }

  @Test
  void aKnownNeighboringLogKeepsTheOriginalRefusal() {
    oak(0, 5);
    world.captureBlock(-1, 6, 5, "minecraft:oak_log");

    var refused =
        assertThrows(
            Refusal.class,
            () ->
                VegetationClearing.plan(
                    world.problem(), List.of(new Position(0, 6, 5)), _ -> false));

    assertEquals(
        "This tree cannot be cleared whole, because part of it lies beyond Site bounds or more"
            + " than 36 columns from the cells to clear. Details: tree crosses capture edge.",
        refused.getMessage());
  }

  @Test
  void anInteriorTreeKeepsTheRecordedSolutionAndGround() throws NoSuchAlgorithmException {
    oak(3, 5);
    world.captureBlock(3, 7, 5, "minecraft:oak_leaves");

    var solution = assertInstanceOf(Solution.class, world.solve());

    // Recorded on 266d6b1, before the fringe read changed.
    assertEquals(
        "555828af40569c581dc1774564185f2e27d2eb79f4506b9c8338059886e2b93a",
        digest(solution.data()));
    assertEquals(
        "8cee78ed7419bf4e75c831a74a25702f88501e7b900ae20ea049aeeb24de66b5",
        digest(solution.storeFiles().getFirst().data()));
  }

  private static String digest(ByteBuffer data) throws NoSuchAlgorithmException {
    var digest = MessageDigest.getInstance("SHA-256");
    digest.update(data.duplicate());
    return HexFormat.of().formatHex(digest.digest());
  }
}
