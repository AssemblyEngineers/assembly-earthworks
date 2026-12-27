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
import java.util.LinkedHashMap;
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

/// Stands in for a dependent's structure that builds blocks: stone bricks at each of its cells, and
/// air at each it lists as `open`, which takes a plant there. It keeps the ground it covers in its
/// own store, so that moving it gives the old cells back. An abutment is the same structure with a
/// payload that tells its vacated cells apart. A tunnel is an abutment that writes air at its
/// cells, its passage, and stone bricks at its `lining`.
final class Pier implements Solver {
  private static final Name CELLS = new Name("cells");
  private static final Name OPEN = new Name("open");
  private static final Name CLEARS = new Name("clears");
  private static final Name LINING = new Name("lining");
  private static final Name SOLVED = new Name("solved");
  private static final int PIER_PAYLOAD = 1;
  private static final int ABUTMENT_PAYLOAD = 2;
  private static final BlockState BRICKS = new BlockState("minecraft:stone_bricks", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final List<String> PLANTS = List.of("minecraft:grass", "minecraft:tall_grass");

  private final boolean abutment;
  private final BlockState block;

  private Pier(boolean abutment, BlockState block) {
    this.abutment = abutment;
    this.block = block;
  }

  static Pier pier() {
    return new Pier(false, BRICKS);
  }

  static Pier abutment() {
    return new Pier(true, BRICKS);
  }

  static Pier tunnel() {
    return new Pier(true, AIR);
  }

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return build(problem);
    } catch (Refusal refused) {
      return refused.stopped();
    }
  }

  /// The history of one solve, told every cell that a formation claims and not yet finished.
  GroundHistory plan(Problem problem) {
    Element structure = problem.element();
    return plan(problem, cells(structure), cleared(structure).isEmpty() ? List.of() : PLANTS);
  }

  private static GroundHistory plan(
      Problem problem, Map<Position, BlockState> cells, List<String> plants) {
    Element pier = problem.element();
    var store = new StoreName(Optional.of(pier.name()), "ground.aeground");
    var history = GroundHistory.open(problem, SOLVED, store, plants);
    for (var cell : cells.entrySet()) {
      history.write(cell.getKey(), cell.getValue());
    }
    return history;
  }

  /// Each cell that the design writes into its formation, with the block it gets.
  private Map<Position, BlockState> cells(Element pier) {
    var cells = new LinkedHashMap<Position, BlockState>();
    for (Position cell : pier.positions(CELLS)) {
      cells.put(cell, block);
    }
    if (isTunnel() && pier.has(LINING)) {
      for (Position cell : pier.positions(LINING)) {
        cells.put(cell, BRICKS);
      }
    }
    for (Position cell : cleared(pier)) {
      cells.put(cell, AIR);
    }
    return cells;
  }

  /// The cells that an abutment empties and claims in its formation too.
  private List<Position> cleared(Element structure) {
    return abutment && !isTunnel() && structure.has(CLEARS)
        ? structure.positions(CLEARS)
        : List.of();
  }

  /// The cells that an abutment empties. A pier's kind and a tunnel's have no such member.
  private List<Position> opened(Element structure) {
    return abutment && !isTunnel() && structure.has(OPEN) ? structure.positions(OPEN) : List.of();
  }

  private boolean isTunnel() {
    return block.equals(AIR);
  }

  private Solution build(Problem problem) {
    Map<Position, BlockState> cells = cells(problem.element());
    List<Position> opened = opened(problem.element());
    for (Position cell : opened) {
      cells.put(cell, AIR);
    }
    boolean takesPlants = !opened.isEmpty() || !cleared(problem.element()).isEmpty();
    var history = plan(problem, cells, takesPlants ? PLANTS : List.of());
    var changes = history.finish();

    var payload = encode(changes, cells);
    String summary =
        "Pier of "
            + changes.sourceGuards().size()
            + " cells; restores "
            + changes.restorations().size()
            + ".";
    return new Solution(SOLVED, payload, summary, List.of(), List.of(history.encode(payload)));
  }

  /// Writes the layout that the engine part's lowerer reads.
  private ByteBuffer encode(Changes changes, Map<Position, BlockState> cells) {
    var bytes = new ByteArrayOutputStream();
    try (var data = new DataOutputStream(bytes)) {
      data.writeByte(abutment ? ABUTMENT_PAYLOAD : PIER_PAYLOAD);
      data.writeInt(changes.sourceGuards().size() + changes.restorations().size());
      for (var guard : changes.sourceGuards()) {
        if (abutment) data.writeByte(0);
        change(data, guard.cell(), cells.get(guard.cell()), guard.predecessor());
      }
      for (var restoration : changes.restorations()) {
        if (abutment) data.writeByte(1);
        change(data, restoration.cell(), restoration.original(), restoration.predecessor());
      }
    } catch (IOException impossible) {
      throw new UncheckedIOException("Could not encode the pier's changes", impossible);
    }
    return ByteBuffer.wrap(bytes.toByteArray());
  }

  static void change(DataOutput data, Position at, BlockState state, BlockState over)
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
