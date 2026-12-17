import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/// Attributes JFR's sampled allocation weights by planning phase, not by the innermost JDK method.
final class AllocationProfile {
  private AllocationProfile() {}

  /// Prints weight in bytes and percentage; allocation pressure is not retained or resident size.
  public static void main(String[] args) throws IOException {
    var bytes = new HashMap<String, Long>();
    try (var recording = new RecordingFile(Path.of(args[0]))) {
      while (recording.hasMoreEvents()) {
        RecordedEvent event = recording.readEvent();
        if (event.getEventType().getName().equals("jdk.ObjectAllocationSample")) {
          bytes.merge(phase(event), event.getLong("weight"), Long::sum);
        }
      }
    }
    long total = bytes.values().stream().mapToLong(Long::longValue).sum();
    bytes.entrySet().stream()
        .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
        .forEach(entry ->
            System.out.printf(
                "%d\t%.3f%%\t%s%n",
                entry.getValue(), entry.getValue() * 100.0 / total, entry.getKey()));
  }

  /// The first matching frame from the allocating method outward determines the phase.
  private static String phase(RecordedEvent event) {
    if (event.getStackTrace() == null) return "unattributed";
    for (var frame : event.getStackTrace().getFrames()) {
      String name = frame.getMethod().getType().getName();
      if (name.startsWith("org.assemblyengine.engine.store.SnapshotFile")
          || name.startsWith("org.assemblyengine.engine.store.ManifestFile")
          || name.startsWith("org.assemblyengine.world.snapshot.SnapshotView")
          || name.startsWith("org.assemblyengine.engine.store.SnapshotStore"))
        return "tiled snapshot read / RLE indexing";
      if (name.startsWith("org.assemblyengine.engine.plan.element.SolvedData")
          || name.startsWith("org.assemblyengine.engine.plan.SolvedContext")
          || name.startsWith("org.assemblyengine.engine.solve.SolveInputs"))
        return "job envelope / observed-context replay";
      if (name.startsWith("earthworks.")) return "Earthworks lowering / forms";
      if (name.startsWith("org.assemblyengine.engine.plan.directory."))
        return "plan directory / manifest";
      if (name.startsWith("org.assemblyengine.engine.plan.lower.")
          || name.startsWith("org.assemblyengine.engine.plan.compose."))
        return "engine lowering / composition";
    }
    return "other / truncated stack";
  }
}
