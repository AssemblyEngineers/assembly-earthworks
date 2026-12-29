package earthworks.studio;

import java.util.LinkedHashSet;
import java.util.SequencedSet;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// Owns Earthworks handles on the EDT. Children are acquired after their parents so reverse release
/// order detaches callbacks before removing the contributions that supply them.
final class StudioLifetime implements Registration {
  private final SequencedSet<Lease> live = new LinkedHashSet<>();
  private boolean closed;

  boolean isOpen() {
    return !closed;
  }

  /// Early release removes the handle from this lifetime, including replaced overlays and reads.
  Registration own(Registration handle) {
    var lease = new Lease();
    lease.attach(handle);
    return lease;
  }

  /// The task stays owned during delivery because the callback may itself close the module.
  <T> Registration submit(
      Background background, Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
    var lease = new Lease();
    if (lease.retired) return lease;
    try {
      lease.attach(
          background.submit(
              work,
              result -> lease.deliver(success, result),
              error -> lease.deliver(failure, error)));
      return lease;
    } catch (RuntimeException | Error rejected) {
      lease.close();
      throw rejected;
    }
  }

  /// Keeps the original startup failure even if releasing an acquired handle also fails.
  void closeAfterFailure(Throwable failure) {
    try {
      close();
    } catch (RuntimeException | Error cleanup) {
      if (cleanup != failure) failure.addSuppressed(cleanup);
    }
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    Throwable failure = null;
    while (!live.isEmpty()) {
      try {
        live.getLast().close();
      } catch (RuntimeException | Error cleanup) {
        if (failure == null) failure = cleanup;
        else if (failure != cleanup) failure.addSuppressed(cleanup);
      }
    }
    if (failure instanceof RuntimeException exception) throw exception;
    if (failure instanceof Error error) throw error;
  }

  /// Acquisition can return a handle after a callback has already retired its lease.
  private final class Lease implements Registration {
    private @Nullable Registration handle;
    private boolean retired = closed;

    Lease() {
      if (!retired) live.add(this);
    }

    void attach(Registration acquired) {
      if (retired) acquired.close();
      else handle = acquired;
    }

    <T> void deliver(Consumer<T> callback, T value) {
      if (retired || closed) return;
      try {
        callback.accept(value);
      } finally {
        close();
      }
    }

    @Override
    public void close() {
      if (retired) return;
      retired = true;
      live.remove(this);
      var acquired = handle;
      handle = null;
      if (acquired != null) acquired.close();
    }
  }
}
