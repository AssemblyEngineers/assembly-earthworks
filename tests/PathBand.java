import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// Prints the cells of the Engine's walked path band for corners and radii, one `x z` per line.
///
/// Arguments: the lowest and highest offset of the band, then each corner as `x,z,radius`. The
/// fixture runs it with the pinned runtime's own extension API, so a channel's cells are compared
/// with the Engine's path and not with a copy of its rules.
void main(String[] arguments) {
  long from = Long.parseLong(arguments[0]);
  long to = Long.parseLong(arguments[1]);
  var corners = new ArrayList<Position>();
  var radii = new ArrayList<Long>();
  for (int i = 2; i < arguments.length; i++) {
    String[] corner = arguments[i].split(",");
    corners.add(new Position(Long.parseLong(corner[0]), 0, Long.parseLong(corner[1])));
    radii.add(Long.parseLong(corner[2]));
  }

  var band = new Path(corners, radii, Path.Laying.WALKED).band(from, to);

  for (var cell : band) {
    System.out.println(cell.at().x() + " " + cell.at().z());
  }
}
