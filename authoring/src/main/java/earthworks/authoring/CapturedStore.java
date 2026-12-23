package earthworks.authoring;

import java.nio.ByteBuffer;
import java.util.Optional;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Pairs a solved payload with one element's captured, review-only history.
record CapturedStore(Problem problem, StoreName store) implements SolveHistory.StoreJob {
  /// The history that an earthwork keeps for itself.
  CapturedStore(Problem problem) {
    this(problem, ground(problem.element().name()));
  }

  static StoreName ground(Name element) {
    return new StoreName(Optional.of(element), "ground.aeground");
  }

  @Override
  public Optional<ByteBuffer> accepted() {
    return problem.storeFile(store);
  }

  @Override
  public BlockState state(int x, int y, int z) {
    return problem.world().blockState(x, y, z);
  }

  @Override
  public String block(int x, int y, int z) {
    return problem.world().block(x, y, z);
  }

  @Override
  public boolean hasBlockEntity(int x, int y, int z) {
    return problem.world().hasBlockEntity(x, y, z);
  }
}
