package fixture.road.authoring;

import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import earthworks.authoring.VanillaTraits;
import earthworks.authoring.VegetationClearing;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Stands in for a dependent's structure that needs room: a box that has to be free of trees and
/// plants. It takes the blocks to remove from Earthworks, and judges the ground under the box by
/// Earthworks' definition with a rule of its own on top, which is that only rock bears a footing.
/// It can ask for the crowns to be cut, so that a tree with no log in the box stays.
final class Clearance implements Solver {
  private static final Name BOX = new Name("box");
  private static final Name SOLVED = new Name("solved");
  private static final int PAYLOAD = 1;
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());

  private final VegetationClearing.Crowns crowns;

  Clearance() {
    this(VegetationClearing.Crowns.KEEP);
  }

  Clearance(VegetationClearing.Crowns crowns) {
    this.crowns = crowns;
  }

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return clear(problem);
    } catch (Refusal refused) {
      return refused.at(new StopSubject(problem.element().name(), BOX)).stopped();
    }
  }

  private Solution clear(Problem problem) {
    Box box = problem.element().box(BOX);
    var clears = supported(problem, cells(box));
    String summary = "Clears " + clears.size() + " blocks. " + footing(problem, box);
    return new Solution(SOLVED, encode(clears), summary, List.of());
  }

  /// The export does not check support, since it cannot know what else a structure writes. Snow on
  /// a felled crown would be left on nothing, so the plants that the Engine names are taken too. A
  /// log, leaf or vine that it names is not added, since that would fell the tree it belongs to and
  /// then whatever that tree holds up. The solve stops there, as at any other block. The exception
  /// is a leaf or vine where the crowns are cut: adding one fells nothing, so it is taken too. A
  /// persistent leaf then stops the solve, since a cut does not take it from the box.
  private List<VegetationClearing.Clear> supported(Problem problem, List<Position> room) {
    var cells = new HashSet<>(room);
    while (true) {
      var clears = VegetationClearing.plan(problem, cells, _ -> false, crowns);
      var removed = clears.stream().map(VegetationClearing.Clear::cell).toList();
      var stranded = removed.isEmpty() ? List.<Position>of() : problem.stranded(removed);
      if (stranded.isEmpty()) {
        return clears;
      }
      for (Position left : stranded) {
        var block = problem.world().block((int) left.x(), (int) left.y(), (int) left.z());
        if (!canTake(block) || !cells.add(left)) {
          throw new Refusal(
              "Clearing the room would leave " + block + " without support.", at(left));
        }
      }
    }
  }

  private boolean canTake(String block) {
    boolean crown = VanillaTraits.leaves().contains(block) || block.equals("minecraft:vine");
    return VanillaTraits.foliage().contains(block)
        || crown && crowns == VegetationClearing.Crowns.CUT;
  }

  private static Box at(Position cell) {
    return new Box(cell, cell);
  }

  private static List<Position> cells(Box box) {
    var cells = new ArrayList<Position>();
    for (long x = box.min().x(); x <= box.max().x(); x++) {
      for (long y = box.min().y(); y <= box.max().y(); y++) {
        for (long z = box.min().z(); z <= box.max().z(); z++) {
          cells.add(new Position(x, y, z));
        }
      }
    }
    return cells;
  }

  private static String footing(Problem problem, Box box) {
    var ground = NaturalGround.read(problem);
    int under = Math.toIntExact(box.min().y() - 1);
    int columns = 0;
    int bearing = 0;
    for (long x = box.min().x(); x <= box.max().x(); x++) {
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        var state = problem.world().blockState(Math.toIntExact(x), under, Math.toIntExact(z));
        columns++;
        if (ground.kindOf(state) == NaturalGround.Kind.ROCK) {
          bearing++;
        }
      }
    }
    return bearing + " of " + columns + " columns stand on rock.";
  }

  /// Writes the pier's layout: each removal is a change to air over the captured block.
  private static ByteBuffer encode(List<VegetationClearing.Clear> clears) {
    var bytes = new ByteArrayOutputStream();
    try (var data = new DataOutputStream(bytes)) {
      data.writeByte(PAYLOAD);
      data.writeInt(clears.size());
      for (var clear : clears) {
        Pier.change(data, clear.cell(), AIR, clear.predecessor());
      }
    } catch (IOException impossible) {
      throw new UncheckedIOException("Could not encode the clearance", impossible);
    }
    return ByteBuffer.wrap(bytes.toByteArray());
  }
}
