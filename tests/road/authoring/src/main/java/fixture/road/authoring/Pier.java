package fixture.road.authoring;

import earthworks.authoring.GroundHistory;
import earthworks.authoring.GroundHistory.Changes;
import earthworks.authoring.Refusal;
import java.io.ByteArrayOutputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Stands in for a dependent's structure that builds blocks: stone bricks at each of its cells. It
/// keeps the ground it covers in its own store, so that moving it gives the old cells back.
final class Pier implements Solver {
  private static final Name CELLS = new Name("cells");
  private static final Name SOLVED = new Name("solved");
  private static final int PAYLOAD_VERSION = 1;
  private static final BlockState BRICKS = new BlockState("minecraft:stone_bricks", Map.of());

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return build(problem);
    } catch (Refusal refused) {
      return refused.stopped();
    }
  }

  private static Solution build(Problem problem) {
    Element pier = problem.element();
    var store = new StoreName(Optional.of(pier.name()), "ground.aeground");
    var history = GroundHistory.open(problem, SOLVED, store, List.of());
    for (Position cell : pier.positions(CELLS)) {
      history.write(cell, BRICKS);
    }
    var changes = history.finish();

    var payload = encode(changes);
    String summary =
        "Pier of "
            + changes.sourceGuards().size()
            + " cells; restores "
            + changes.restorations().size()
            + ".";
    return new Solution(SOLVED, payload, summary, List.of(), List.of(history.encode(payload)));
  }

  /// Writes the layout that the engine part's lowerer reads.
  private static ByteBuffer encode(Changes changes) {
    var bytes = new ByteArrayOutputStream();
    try (var data = new DataOutputStream(bytes)) {
      data.writeByte(PAYLOAD_VERSION);
      data.writeInt(changes.sourceGuards().size() + changes.restorations().size());
      for (var guard : changes.sourceGuards()) {
        change(data, guard.cell(), BRICKS, guard.predecessor());
      }
      for (var restoration : changes.restorations()) {
        change(data, restoration.cell(), restoration.original(), restoration.predecessor());
      }
    } catch (IOException impossible) {
      throw new UncheckedIOException("Could not encode the pier's changes", impossible);
    }
    return ByteBuffer.wrap(bytes.toByteArray());
  }

  private static void change(DataOutput data, Position at, BlockState state, BlockState over)
      throws IOException {
    data.writeInt(Math.toIntExact(at.x()));
    data.writeInt(Math.toIntExact(at.y()));
    data.writeInt(Math.toIntExact(at.z()));
    token(data, state.block());
    data.writeInt(state.properties().size());
    for (var property : state.properties().entrySet()) {
      token(data, property.getKey());
      token(data, property.getValue());
    }
    token(data, over.block());
  }

  /// Block IDs and properties are ASCII and shorter than a length byte can count.
  private static void token(DataOutput data, String token) throws IOException {
    data.writeByte(token.length());
    data.writeBytes(token);
  }
}
