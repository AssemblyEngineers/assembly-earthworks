package earthworks.authoring;

import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.space.BlockState;

/// What [SolveHistory] needs to know about a site beyond its own records. Earthworks answers from
/// its survey ([Ground]) and a dependent from [GroundHistory], so that both track ground with the
/// same code.
interface HistoryRules {
  /// The lowest Y of the original columns that history records.
  int minY();

  /// The highest Y of the original columns that history records.
  int maxY();

  /// Refuses a cell that this solve may neither write nor restore.
  void verifyPermission(int x, int y, int z);

  /// Whether the block is ground that any write may replace.
  boolean isNatural(String block);

  /// Whether an earlier write, verified in this captured state, may be replaced by a write that the
  /// block rules alone would refuse.
  boolean guardsPredecessor(BlockState captured);

  /// Whether the captured state is a recorded one that only the game changed since, for a state
  /// that history does not recognize by itself. A recorded state is an original, a witness or the
  /// target of an accepted write.
  boolean isSettledForm(BlockState recorded, BlockState captured);

  /// What a stop calls the accepted work that left a block behind.
  String acceptedWork();

  /// The member that a stop on a tracked cell names.
  StopSubject solvedSubject();
}
