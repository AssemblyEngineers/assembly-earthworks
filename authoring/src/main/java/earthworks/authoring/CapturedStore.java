package earthworks.authoring;

import java.nio.ByteBuffer;
import java.util.Optional;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;

/// Pairs the terrain payload with this earthwork's captured, review-only history.
record CapturedStore(Problem problem) implements SolveHistory.StoreJob {
  static StoreName ground(Name element) {
    return new StoreName(Optional.of(element), "ground.aeground");
  }

  @Override
  public Optional<ByteBuffer> accepted() {
    return problem.storeFile(ground(problem.element().name()));
  }

  @Override
  public BlockState state(int x, int y, int z) {
    return problem.world().blockState(x, y, z);
  }

  @Override
  public boolean hasBlockEntity(int x, int y, int z) {
    return problem.world().hasBlockEntity(x, y, z);
  }
}
