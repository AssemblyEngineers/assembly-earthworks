package fixture.road.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import earthworks.authoring.CornerRadii;
import earthworks.authoring.Refusal;
import earthworks.authoring.SiteDefaults;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/// The Earthworks exports a dependent's solver uses, called from another module and package on an
/// element of the dependent's own kind.
final class DependentExportsTest {
  private static final Box SITE = new Box(new Position(0, -64, 0), new Position(15, 8, 15));
  private static final Name GATE = new Name("gate");

  /// A quarter turn with one corner between its ends.
  private static final List<Position> TURN =
      List.of(new Position(2, -61, 2), new Position(8, -61, 2), new Position(8, -61, 8));

  private final Map<String, Object> members = new HashMap<>(Map.of("points", TURN));
  private final Map<String, Object> settings =
      new HashMap<>(
          Map.of(
              "cut_slope", new Rational(1, 3),
              "fill_slope", new Rational(1, 3),
              "bench_every", 0L,
              "bench_width", 3L,
              "shore_hold", 12L,
              "shore_blend", 20L,
              "edge_smooth", 8L,
              "clear", 0,
              "replant", 0));
  private final Element element = fake(Element.class, this::readElement);
  private final Problem problem = fake(Problem.class, this::readProblem);

  private static <T> T fake(Class<T> type, BiFunction<String, Object[], Object> answers) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> answers.apply(method.getName(), arguments)));
  }

  /// Has no settings of Earthworks, since the Engine resolves an element's own setting reads
  /// against the component of its kind.
  private Object readElement(String method, Object[] arguments) {
    return switch (method) {
      case "name" -> GATE;
      case "has" -> members.containsKey(((Name) arguments[0]).text());
      case "positions", "integers" -> members.get(((Name) arguments[0]).text());
      default -> throw new AssertionError("Unexpected element read: " + method);
    };
  }

  private Object readProblem(String method, Object[] arguments) {
    return switch (method) {
      case "element" -> element;
      case "bounds" -> SITE;
      case "setting" -> {
        assertEquals(new Name("earthworks"), arguments[0]);
        yield setting(((Name) arguments[1]).text());
      }
      default -> throw new AssertionError("Unexpected problem read: " + method);
    };
  }

  private Setting setting(String name) {
    return fake(
        Setting.class,
        (method, arguments) ->
            switch (method) {
              case "numberOrDefault", "integerOrDefault", "choiceOrDefault" -> settings.get(name);
              case "has" -> settings.containsKey(name);
              case "count" -> entries(name).size();
              case "record" -> block((String) entries(name).get((int) arguments[0]));
              default -> throw new AssertionError("Unexpected setting read: " + method);
            });
  }

  private List<?> entries(String name) {
    return (List<?>) settings.get(name);
  }

  private static RecordValue block(String id) {
    return fake(RecordValue.class, (_, _) -> id);
  }

  private Outcome solve() {
    return new Structure().solve(problem, null);
  }

  private static Stop onlyStop(Outcome outcome) {
    var stopped = assertInstanceOf(Stopped.class, outcome);
    assertEquals(1, stopped.stops().size());
    var stop = stopped.stops().getFirst();
    assertEquals(stop.reason(), stopped.summary());
    return stop;
  }

  @Nested
  class SiteSettings {
    @Test
    void readsTheEarthworksGroupForAnElementOfAnotherComponent() {
      // Every value differs, so that a setting read under another's name shows.
      settings.put("cut_slope", new Rational(1, 2));
      settings.put("fill_slope", new Rational(1, 4));
      settings.put("bench_every", 5L);
      settings.put("bench_width", 6L);
      settings.put("shore_hold", 7L);
      settings.put("shore_blend", 8L);
      settings.put("edge_smooth", 9L);
      settings.put("clear", 1);
      settings.put("replant", 1);
      settings.put("extra_natural", List.of("minecraft:moss_block"));

      var expected =
          new SiteDefaults(
              new Rational(1, 2),
              new Rational(1, 4),
              5,
              6,
              7,
              8,
              9,
              SiteDefaults.ClearPolicy.ALL,
              SiteDefaults.ReplantPolicy.NONE,
              List.of("minecraft:moss_block"));
      assertEquals(expected, SiteDefaults.read(problem));
    }

    @Test
    void structureSolvesUnderTheSitesVegetationPolicy() {
      settings.put("clear", 1);

      var solution = assertInstanceOf(Solution.class, solve());

      assertEquals("Structure laid with clear = all and replant = match.", solution.summary());
    }
  }

  @Nested
  class Radii {
    @Test
    void givesEachPointItsRadiusWithSharpEnds() {
      members.put("radius", List.of(3L));

      var radii = CornerRadii.read(element, TURN.size(), "Structure points", SITE);

      assertEquals(List.of(0L, 3L, 0L), radii);
    }

    @Test
    void entryPastTheBoundStopsTheDependentsSolveAtThatEntry() {
      members.put(CornerRadii.MEMBER.text(), List.of(CornerRadii.MAX_RADIUS + 1));

      var stop = onlyStop(solve());

      assertEquals(
          "Corner radius 1 for gate is 33554433 blocks, above the 33554432 blocks a line can be"
              + " rounded by.",
          stop.reason());
      assertEquals(SITE, stop.box());
      assertEquals(Optional.of(new StopSubject(GATE, CornerRadii.MEMBER, 0)), stop.subject());
    }
  }

  @Nested
  class Lines {
    @Test
    void radiusTooLargeForItsLegsStopsAtTheRadii() {
      members.put("radius", List.of(7L));

      var stop = onlyStop(solve());

      assertEquals("The structure's corner radii do not fit its line.", stop.reason());
      assertEquals(Optional.of(new StopSubject(GATE, CornerRadii.MEMBER)), stop.subject());
    }

    @Test
    void pointsThatCannotBeLaidSharpStopAtThePoints() {
      members.put("points", List.of(new Position(2, -61, 2), new Position(2, -50, 2)));

      var stop = onlyStop(solve());

      assertEquals("The structure's points cannot be laid as a line.", stop.reason());
      assertEquals(Optional.of(new StopSubject(GATE, new Name("points"))), stop.subject());
    }
  }

  @Nested
  class Stops {
    @Test
    void crossingLineStopsAtTheCellWhereItCrosses() {
      members.put(
          "points",
          List.of(
              new Position(2, -61, 4),
              new Position(10, -61, 4),
              new Position(10, -61, 9),
              new Position(6, -61, 9),
              new Position(6, -61, 1)));

      var stop = onlyStop(solve());

      var crossing = new Position(6, -61, 4);
      assertEquals("The structure's line crosses itself.", stop.reason());
      assertEquals(new Box(crossing, crossing), stop.box());
      assertEquals(Optional.of(new StopSubject(GATE, new Name("points"))), stop.subject());
    }

    @Test
    void refusalWithoutAnAddressStopsAtItsBoxAlone() {
      var refusal = assertThrows(Refusal.class, DependentExportsTest::refuseTheSite);

      var stop = onlyStop(refusal.stopped());

      assertEquals(new Stop("The site has no room.", SITE), stop);
    }

    @Test
    void refusalKeepsTheFirstMemberItNames() {
      var first = new StopSubject(GATE, new Name("points"), 1);
      var refusal = new Refusal("The second point is too close.", SITE);

      refusal.at(first).at(new StopSubject(GATE, new Name("points")));

      assertEquals(Optional.of(first), onlyStop(refusal.stopped()).subject());
    }
  }

  private static void refuseTheSite() {
    throw new Refusal("The site has no room.", SITE);
  }
}
