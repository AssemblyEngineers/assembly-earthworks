package earthworks.authoring;

import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.optionalBoxes;

import earthworks.authoring.SolvedWriter.Cell;
import earthworks.authoring.SolvedWriter.Layered;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Prepares terrain from an intact survey and emits a solution only after independent checks.
final class EarthworkSolver implements Solver {
  private static final int SURVEY_COMPLETE = 1;
  private static final int RULES_COMPLETE = 2;
  private static final int GRADING_COMPLETE = 3;
  private static final int CHECKS_COMPLETE = 4;
  private static final int TOTAL_PHASES = 5;

  private final WaterBodies.@Nullable Biomes biomes;

  EarthworkSolver() {
    this.biomes = null;
  }

  EarthworkSolver(WaterBodies.Biomes biomes) {
    this.biomes = biomes;
  }

  @Override
  public Outcome solve(Problem problem, Job job) {
    return solve(problem, job, new CapturedStore(problem));
  }

  /// Returns a checked payload and, on a store-backed worker, an intact-ground proposal.
  Outcome solve(Problem problem, Job job, SolveHistory.StoreJob store) {
    Element element = problem.element();
    try {
      // The history and the survey both need to know what the fitted structures claim.
      var fits = FitReader.readAll(problem);
      var declared = fits.stream().flatMap(fit -> fit.claims().stream()).toList();
      var history = SolveHistory.openForSolve(problem, store, declared);
      var capturedWorld = problem.world();
      var claims = new SurveyClaims(fits, history.writtenCells());
      var beforeStructures = claims.over(capturedWorld);
      var ground =
          new Ground(
              problem,
              job,
              (x, y, z) -> history.originalBlock(x, y, z, beforeStructures),
              claims,
              buildings(problem, history, fits));
      job.progress(SURVEY_COMPLETE, TOTAL_PHASES);

      var rules = new Grade(ground, element);
      var fitted = applyFittedFormations(fits, ground, rules);
      requireSealsOutsideClearSpace(fits, ground, rules);
      int[] candidate = prepareSurface(problem, element, ground, rules, fitted.geometry());
      var check = new TerrainCheck(ground, rules);
      job.progress(RULES_COMPLETE, TOTAL_PHASES);

      int[] target = rules.clamp(candidate);
      history.protectCutFloors(problem, rules, target);
      job.progress(GRADING_COMPLETE, TOTAL_PHASES);

      var rows = Materials.choose(ground, target, rules);
      var landscape = new Landscape(ground, rules, target);
      landscape.plan(
          element,
          rows,
          cell -> history.originalState(ground, cell),
          cell -> history.groundUnderCover(ground, cell),
          history.felledLogs(ground));
      var edits = TerrainEdits.capture(ground, rules, rows, landscape);
      var placements = edits.placementsForFreeze();
      WaterBodies.Biomes surfaceClimate =
          biomes == null ? (x, y, z) -> WaterBodies.climate(capturedWorld, x, y, z) : biomes;

      SolveHistory.HistoryEdits historyEdits;
      try {
        historyEdits =
            history.recordWritesAndPlanRestorations(
                ground, rows, edits.vegetation().clears(), edits.openingClears(), placements);
      } catch (Refusal refused) {
        // An invalid terrain edit keeps its terrain diagnostic even when it cannot enter history.
        verify(check, landscape, edits, surfaceClimate);
        throw refused;
      }
      // Keep the Engine's stranded-cell diagnosis ahead of the terrain replay's wet-face stop.
      new KeptBuildings(problem, rules, history, historyEdits.restorations()).require();
      history.checkSupport(problem, claims, historyEdits.restorations());
      // The history holds the grass of the design, while the rows that are checked and written
      // keep dirt under a structure and where the game turned covered grass.
      var laid = edits.withRows(history.keepingDirt(ground, rows));
      var footprint = verify(check, landscape, laid, surfaceClimate);
      check.verifyRestorations(footprint, historyEdits.restorations(), historyEdits.heldBack());
      var written = new RefilledSpills.Written(rows, historyEdits.clears(), placements);
      new KeptWater(ground, history, rules.water, written, historyEdits).require();
      job.progress(CHECKS_COMPLETE, TOTAL_PHASES);

      history.recordSurvey(ground, candidate, rules.terracePins);
      var reports = new ArrayList<>(fitted.outsideReports());
      if (rules.water != null) {
        reports.addAll(rules.water.spillReports());
      }
      var bytes = new ByteArrayOutputStream();
      SolvedWriter.layered(
          bytes,
          element,
          landscape.keepingSnowMarks(laid.rows()),
          historyEdits.clears(),
          placements,
          historyEdits.restorations(),
          historyEdits.sourceGuards());
      var frozen = ByteBuffer.wrap(bytes.toByteArray());
      return freeze(element, ground, edits, history, job, frozen, reports);
    } catch (Refusal refused) {
      return refused.stopped();
    } catch (IOException impossible) {
      throw new UncheckedIOException(
          "Unable to encode the in-memory solution and history for earthwork "
              + element.name().text(),
          impossible);
    }
  }

  /// Checks the terrain edits, and names the tree where a leaf that it holds up is in the way.
  private static TerrainCheck.WriteFootprint verify(
      TerrainCheck check, Landscape landscape, TerrainEdits edits, WaterBodies.Biomes biomes) {
    try {
      return check.verify(edits, biomes);
    } catch (Refusal refused) {
      throw landscape.namingHolder(refused);
    }
  }

  /// What is left of the fits once their formations are installed: the geometry still to shape, and
  /// what the solve report says of each formation with rows outside the Areas, in fit order.
  private record Fitted(List<FitReader> geometry, List<String> outsideReports) {}

  /// Only above every fitted surface can an otherwise unexplained block belong to a building.
  private static Ground.Buildings buildings(
      Problem problem, SolveHistory history, List<FitReader.Saved> fits) {
    var fittedTops = fittedTops(fits);
    return new Ground.Buildings() {
      @Override
      public @Nullable IntactGround previous() {
        return history.previousGround();
      }

      @Override
      public Map<Cell, BlockState> find(HistoryRules survey, List<Cell> cells) {
        return history.findBuilt(problem, survey, aboveFitted(cells, fittedTops));
      }
    };
  }

  /// The highest fitted surface that the formations of the fits state for each column, keyed as
  /// [Ground#key] packs it. A block at or under it needs no explaining. A formation that cannot be
  /// used states none here, and stops the solve where it is read.
  private static Map<Long, Integer> fittedTops(List<FitReader.Saved> fits) {
    var givingWay = RowsGivingWay.among(fits);
    var tops = new HashMap<Long, Integer>();
    for (var saved : fits) {
      var formation = saved.formation();
      if (formation.isEmpty()) {
        continue;
      }
      for (var row : formation.get().rows()) {
        if (!givingWay.contains(saved.fit().row(), row.x(), row.z())) {
          tops.merge(Ground.key(row.x(), row.z()), row.topY(), Math::max);
        }
      }
    }
    return tops;
  }

  private static List<Cell> aboveFitted(List<Cell> cells, Map<Long, Integer> fittedTops) {
    var above = new ArrayList<Cell>();
    for (var cell : cells) {
      var top = fittedTops.get(Ground.key(cell.x(), cell.z()));
      if (top == null || cell.y() > top) {
        above.add(cell);
      }
    }
    return above;
  }

  /// Installs formation pins in fit order before shaping the rest of the fitted geometry. A
  /// formation with nothing that takes effect here, no row inside the Areas and no claim, stops the
  /// solve at its fit. One with no rows at all has none to be outside and never stops.
  ///
  /// An opening needs no test of its own: a formation file holds none without a row in its column,
  /// so an opening inside the Areas has a row inside too.
  private static Fitted applyFittedFormations(
      List<FitReader.Saved> fits, Ground ground, Grade rules) {
    var geometry = new ArrayList<FitReader>();
    var outsideReports = new ArrayList<String>();
    var givingWay = RowsGivingWay.among(fits);
    for (var saved : fits) {
      var fit = saved.fit();
      var formation = saved.require();
      if (formation.isEmpty()) {
        geometry.add(fit);
        continue;
      }
      var decoded = formation.get();
      var subject = fit.subject(ground);
      var source = Optional.of(new Grade.Source(fit.row(), fit.element().name(), givingWay));
      var outside = rules.formation(source, decoded.rows(), decoded.openings(), subject);
      rules.markUnheldRows(decoded, fit.element().name());
      if (outside.isEmpty()) {
        continue;
      }
      var name = fit.element().name();
      if (outside.get().isWholeFormation() && !ground.claims.takesEffect(fit.row())) {
        throw outside.get().refusal(name, subject);
      }
      outsideReports.add(outside.get().report(fit.row(), name));
    }
    return new Fitted(geometry, outsideReports);
  }

  /// Stops at a sealing cell that a formation also keeps clear, in an opening or in the clearance
  /// above a column, whether or not this earthwork has water. Every formation is installed by now,
  /// so one may contradict another.
  private static void requireSealsOutsideClearSpace(
      List<FitReader.Saved> fits, Ground ground, Grade rules) {
    for (var saved : fits) {
      for (var claim : saved.claims()) {
        int column = ground.at(claim.x(), claim.z());
        if (column < 0 || !claim.sealing()) {
          continue;
        }
        int toY = Math.min(claim.toY(), ground.maxY);
        for (int y = Math.max(claim.fromY(), ground.minY); y <= toY; y++) {
          if (ground.sealed(column, y)) {
            rules.requireSolidSeal(column, y, saved.fit().subject(ground));
          }
        }
      }
    }
  }

  /// Repairs and smooths intact ground, shapes the land, then pins basin beds to that candidate.
  private static int[] prepareSurface(
      Problem problem,
      Element element,
      Ground ground,
      Grade rules,
      List<FitReader> nonFormationFits) {
    int[] repaired =
        Surface.repair(
            ground, element.name().text(), optionalBoxes(element, "repair"), ground.intactTopY);
    int[] candidate = Surface.smooth(ground, element, repaired).clone();
    var waterBodies = new ArrayList<FitReader.Water>();
    for (var fit : nonFormationFits) {
      var water = fit.water();
      if (water.isPresent()) {
        waterBodies.add(water.get());
      } else {
        fit.requireLandform(ground);
        Surface.landform(ground, fit.element(), fit.row(), candidate, rules);
      }
    }

    Terraces.apply(problem, element, ground, rules, candidate);
    // Basin banks pin the shaped candidate. Wait for terraces so those pins can preserve it.
    if (!waterBodies.isEmpty()) {
      rules.water = new WaterBodies(ground);
      for (var body : waterBodies) {
        rules.water.add(body.fit().element(), body.level(), rules, candidate);
      }
    }
    return candidate;
  }

  /// Pairs the checked payload with its proposed history for review. The Engine sets no length on a
  /// summary, so it names every fit that has rows outside the Areas and every spill that water
  /// uses.
  private static Solution freeze(
      Element element,
      Ground ground,
      TerrainEdits edits,
      SolveHistory history,
      Job job,
      ByteBuffer payload,
      List<String> reports)
      throws IOException {
    long cutVolume = 0;
    long fillVolume = 0;
    for (var row : edits.rows()) {
      cutVolume += cutCells(row);
      fillVolume += fillCells(row);
    }
    job.progress(TOTAL_PHASES, TOTAL_PHASES);

    String summary =
        "Independent terrain checks passed for "
            + ground.columnCount
            + " columns; cut "
            + cutVolume
            + ", fill "
            + fillVolume
            + ", vegetation removed "
            + edits.vegetation().displaced().size()
            + ", planted "
            + edits.vegetation().plantings().size()
            + ", retained trees "
            + edits.vegetation().stops().size()
            + ".";
    for (String report : reports) {
      summary += " " + report;
    }
    var storeFile =
        new StoreFile(CapturedStore.ground(element.name()), history.encodeProposal(payload));
    return new Solution(
        name("solved"), payload, summary, edits.vegetation().stops(), List.of(storeFile));
  }

  /// Counts the cells that a row cuts, apart from those kept open.
  private static long cutCells(Layered row) {
    long depth = (long) row.intactY() - row.targetY();
    if (depth <= 0) {
      return 0;
    }
    return depth - row.keptOpen().stream().mapToLong(gap -> gap.high() - gap.low() + 1L).sum();
  }

  /// Counts the rise above intact ground, excluding the parts occupied by the opening and kept
  /// open.
  private static long fillCells(Layered row) {
    long rise = (long) row.targetY() - row.intactY();
    if (rise <= 0) {
      return 0;
    }
    for (var gap : row.keptOpen()) {
      rise -= gap.high() - gap.low() + 1L;
    }
    if (!row.hasOpening()) {
      return rise;
    }
    long first = Math.max((long) row.intactY() + 1, row.openingFromY());
    long last = Math.min(row.targetY(), row.openingToY());
    for (long y = first; y <= last; y++) {
      if (!row.keepsOpen(y)) {
        rise--;
      }
    }
    return rise;
  }
}
