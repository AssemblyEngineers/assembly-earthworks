package earthworks.authoring;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// A design or survey failure paired with the terrain that caused it.
///
/// A solver throws one where it finds the fault and returns [#stopped()] in place of a solution
/// when it catches it, so a stop reads the same from Earthworks and from a dependent's solver.
public final class Refusal extends RuntimeException {
  private static final long serialVersionUID = 1L;
  final transient Box box;
  private transient @Nullable StopSubject subject;

  /// A refusal that names no member yet.
  ///
  /// @param reason why the solve stops, in words for the builder
  /// @param box the blocks concerned, both corners included
  public Refusal(String reason, Box box) {
    super(reason);
    this.box = box;
  }

  /// Names the member to change. The first address given stays, so a caller further from the fault
  /// cannot replace a more specific one.
  ///
  /// @param address the element and member, with the entry and field when one is at fault
  /// @return this refusal
  public Refusal at(StopSubject address) {
    if (subject == null) subject = address;
    return this;
  }

  Refusal at(Optional<StopSubject> address) {
    address.ifPresent(this::at);
    return this;
  }

  /// Preserves the location when a caller supplies more specific builder wording.
  Refusal withReason(String reason) {
    var rewritten = new Refusal(reason, box);
    rewritten.subject = subject;
    return rewritten;
  }

  /// The message, which the constructor took as the reason.
  private String reason() {
    return Objects.requireNonNull(getMessage());
  }

  Stop stop() {
    return new Stop(reason(), box, Optional.ofNullable(subject));
  }

  /// The outcome of a solve that ends on this refusal: its reason, with one stop at its box and at
  /// the member it names, if any.
  ///
  /// @return the stopped outcome
  public Stopped stopped() {
    return new Stopped(reason(), List.of(stop()));
  }
}
