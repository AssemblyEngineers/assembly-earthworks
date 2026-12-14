package earthworks.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Optional;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Verifies that fit dispatch addresses the authored row even after consuming a formation.
final class FitDispatchTest {
  @Test
  void anUnrelatedDepthMemberStopsAtItsFitRow() throws IOException {
    var world = new CapturedWorld();
    var marker = world.registerFormation("marker", Formation.builder().column(5, 5, 5, 0));
    var sample = world.registerDepthSample();
    world.fitFormations(marker, sample);

    var stopped = assertInstanceOf(Stopped.class, world.solve());

    assertEquals(1, stopped.stops().size());
    var stop = stopped.stops().getFirst();
    assertEquals(
        Optional.of(new StopSubject(new Name("grade"), new Name("fits"), 1)), stop.subject());
    assertTrue(stop.reason().contains("sample"), stop::reason);
  }
}
