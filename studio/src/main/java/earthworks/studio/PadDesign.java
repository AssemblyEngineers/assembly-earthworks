package earthworks.studio;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// The pad and terrain features from the effective design text. The accepted survey may be older.
record PadDesign(
    List<SurveyBox> areas,
    List<Pad> pads,
    List<SurveyBox> keeps,
    List<Terrace> terraces,
    List<String> edges,
    List<String> fits,
    List<String> otherFits,
    boolean shaped,
    boolean changeShore,
    long maxChange) {
  /// A complete set of grade scalars from the host's retained binding, including defaults.
  record Settings(
      Slope cut, Slope fill, int benchEvery, int benchWidth, int shoreHold, int shoreBlend) {
    static Settings read(Map<String, String> bound, boolean changeShore) {
      int shoreHold = nonnegativeInt(bound, "shore_hold");
      return new Settings(
          Slope.read(require(bound, "cut_slope")),
          Slope.read(require(bound, "fill_slope")),
          nonnegativeInt(bound, "bench_every"),
          nonnegativeInt(bound, "bench_width"),
          changeShore ? -1 : shoreHold,
          nonnegativeInt(bound, "shore_blend"));
    }

    private static String require(Map<String, String> values, String name) {
      String value = values.get(name);
      if (value == null) throw new IllegalArgumentException("Missing grade setting " + name);
      return value;
    }

    private static int nonnegativeInt(Map<String, String> values, String name) {
      int value = Integer.parseInt(require(values, name));
      if (value < 0) throw new IllegalArgumentException("Negative grade setting " + name);
      return value;
    }
  }

  /// Reads geometry independently of when the host can supply its retained grade binding.
  static Optional<PadDesign> read(
      List<DesignFile.Block> fileBlocks,
      DesignFile.Block block,
      List<SurveyBox> areas,
      List<SurveyBox> keeps,
      List<String> fits) {
    try {
      var values = block.body().values();
      var pads = items(values.get("pads")).stream().map(Pad::read).toList();
      var terraces = items(values.get("terraces")).stream().map(Terrace::read).toList();
      var edges = items(values.get("edges")).stream().map(DesignFile.Value::word).toList();
      boolean shaped =
          !fits.isEmpty()
              || !items(values.get("repair")).isEmpty()
              || !items(values.get("smooth")).isEmpty();
      var limit = values.get("max_change");
      long maxChange = limit == null ? Long.MAX_VALUE : Long.parseLong(limit.scalar());
      if (maxChange < 0) return Optional.empty();
      return Optional.of(
          new PadDesign(
              areas,
              pads,
              keeps,
              terraces,
              edges,
              fits,
              nonlocalFits(fileBlocks, fits),
              shaped,
              changesShore(values.get("shoreline")),
              maxChange));
    } catch (IllegalArgumentException unreadable) {
      return Optional.empty();
    }
  }

  private static boolean changesShore(DesignFile.@Nullable Value value) {
    if (value == null) return false;
    return switch (value.word()) {
      case "hold" -> false;
      case "change" -> true;
      default -> throw new IllegalArgumentException("Unknown shoreline choice.");
    };
  }

  /// A same-file landform can be related to the survey. Other fits may introduce pins or faces.
  private static List<String> nonlocalFits(List<DesignFile.Block> fileBlocks, List<String> fits) {
    return fits.stream()
        .filter(name ->
            fileBlocks.stream()
                .noneMatch(block -> block.name().equals(name) && block.kind().equals("landform")))
        .toList();
  }

  private static List<DesignFile.Value> items(DesignFile.@Nullable Value value) {
    return value == null ? List.of() : value.items();
  }

  /// An exact positive slope, `rise` blocks for every `run` columns.
  record Slope(BigInteger rise, BigInteger run) {
    Slope {
      if (rise.signum() <= 0 || run.signum() <= 0)
        throw new IllegalArgumentException("A slope needs positive rise and run.");
      var divisor = rise.gcd(run);
      rise = rise.divide(divisor);
      run = run.divide(divisor);
    }

    static Slope read(String text) {
      int slash = text.indexOf('/');
      if (slash >= 0) {
        return new Slope(
            BigInteger.valueOf(Long.parseLong(text.substring(0, slash))),
            BigInteger.valueOf(Long.parseLong(text.substring(slash + 1))));
      }
      var number = new BigDecimal(text).stripTrailingZeros();
      if (number.scale() < -18 || number.scale() > 18)
        throw new IllegalArgumentException("The slope exceeds the supported ratio.");
      if (number.scale() < 0) return new Slope(number.toBigIntegerExact(), BigInteger.ONE);
      return new Slope(number.unscaledValue(), BigInteger.TEN.pow(number.scale()));
    }

    boolean steeperThanOne() {
      return rise.compareTo(run) > 0;
    }

    /// Compares a signed rise to the exact grade. A difference of two int heights times a positive
    /// int denominator fits in a long, as does the product for the horizontal run.
    int compareRise(long height, int columns) {
      if (rise.bitLength() <= 31 && run.bitLength() <= 31)
        return Long.compare(height * run.longValue(), columns * rise.longValue());
      return run.multiply(BigInteger.valueOf(height))
          .compareTo(rise.multiply(BigInteger.valueOf(columns)));
    }
  }

  record Pad(SurveyBox box, long level) {
    static Pad read(DesignFile.Value value) {
      return new Pad(SurveyBox.from(value), Long.parseLong(value.member("level").scalar()));
    }
  }

  record Terrace(SurveyBox box, boolean overridesSlope) {
    static Terrace read(DesignFile.Value value) {
      if (value instanceof DesignFile.Fields fields)
        return new Terrace(SurveyBox.from(value), fields.values().containsKey("edge_slope"));
      throw new IllegalArgumentException("Expected a terrace record.");
    }
  }
}
