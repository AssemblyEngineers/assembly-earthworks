package earthworks.authoring;

import static earthworks.authoring.Ground.name;
import static earthworks.authoring.Ground.optionalBoxes;

import earthworks.authoring.Ground.Refusal;
import earthworks.authoring.SolvedWriter.Layered;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Prepares terrain from an intact survey and emits a solution only after independent checks.
final class EarthworkSolver implements Solver {
  private static final int SURVEY_COMPLETE = 1;
  private static final int RULES_COMPLETE = 2;
  private static final int GRADING_COMPLETE = 3;
  private static final int CHECKS_COMPLETE = 4;
  private static final int TOTAL_PHASES = 5;

  private static final Element[] NO_FITS = new Element[0];

  private final WaterBodies.Biomes biomes;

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
      var history = SolveHistory.openForSolve(problem, store);
      var capturedWorld = problem.world();
      var ground =
          new Ground(problem, job, (x, y, z) -> history.originalBlock(x, y, z, capturedWorld));
      job.progress(SURVEY_COMPLETE, TOTAL_PHASES);

      var rules = new Grade(ground, element);
      var nonFormationFits = applyFittedFormations(problem, element, ground, rules);
      int[] candidate = prepareSurface(problem, element, ground, rules, nonFormationFits);
      var check = new TerrainCheck(ground, rules);
      job.progress(RULES_COMPLETE, TOTAL_PHASES);

      int[] target = rules.clamp(candidate);
      job.progress(GRADING_COMPLETE, TOTAL_PHASES);

      var rows = Materials.choose(ground, target, rules);
      var landscape = new Landscape(ground, rules, target);
      landscape.plan(problem, element, rows);
      var edits = TerrainEdits.capture(ground, rules, rows, landscape);

      WaterBodies.Biomes surfaceClimate =
          biomes == null ? (x, y, z) -> WaterBodies.climate(capturedWorld, x, y, z) : biomes;
      var footprint = check.verify(edits, surfaceClimate);
      var clears = edits.clearsForFreeze();
      var placements = edits.placementsForFreeze();
      var historyEdits = history.recordWritesAndPlanRestorations(ground, rows, clears, placements);
      check.verifyRestorations(footprint, historyEdits.restorations());
      job.progress(CHECKS_COMPLETE, TOTAL_PHASES);

      history.recordSurvey(ground, candidate, rules.terracePins);
      var bytes = new ByteArrayOutputStream();
      SolvedWriter.layered(
          bytes,
          element,
          rows,
          clears,
          placements,
          historyEdits.restorations(),
          historyEdits.sourceGuards());
      return freeze(element, ground, edits, history, job, ByteBuffer.wrap(bytes.toByteArray()));
    } catch (Refusal refused) {
      return new Stopped(refused.getMessage(), List.of(refused.stop()));
    } catch (IOException impossible) {
      throw new UncheckedIOException(
          "Unable to encode the in-memory solution and history for earthwork "
              + element.name().text(),
          impossible);
    }
  }

  /// Installs formation pins and keeps other named fits at their original row indexes.
  private static Element[] applyFittedFormations(
      Problem problem, Element element, Ground ground, Grade rules) {
    var fits = name("fits");
    if (!element.has(fits)) {
      return NO_FITS;
    }

    var nonFormationFits = new Element[element.count(fits)];
    Name formation = name("formation");
    for (int i = 0; i < nonFormationFits.length; i++) {
      Element named = problem.named(element.element(fits, i));
      // The authoring API exposes neither the fit kind nor its schema. A declared formation
      // file may be absent, but a fit without that member must go to surface preparation.
      ByteBuffer file;
      try {
        file = named.dataFile(formation);
      } catch (IllegalArgumentException nonFormation) {
        nonFormationFits[i] = named;
        continue;
      } catch (IllegalStateException absent) {
        String road = named.name().text();
        throw new Refusal(
                "The road "
                    + road
                    + " in Landforms to fit has no saved levels. Details: missing formation for "
                    + road
                    + ".",
                ground.bounds)
            .at(new StopSubject(named.name(), formation));
      }
      Formation.Decoded decoded;
      try {
        decoded = Formation.decode(file);
      } catch (IllegalArgumentException invalidFile) {
        String road = named.name().text();
        throw new Refusal(
                "The saved levels for the road "
                    + road
                    + " in Landforms to fit cannot be read. Details: "
                    + road
                    + ".formation: "
                    + invalidFile.getMessage(),
                ground.bounds)
            .at(new StopSubject(named.name(), formation));
      }
      rules.formation(decoded.rows(), decoded.openings(), ground.subject("fits", i));
    }
    return nonFormationFits;
  }

  /// Repairs and smooths intact ground, shapes the land, then pins basin beds to that candidate.
  private static int[] prepareSurface(
      Problem problem, Element element, Ground ground, Grade rules, Element[] nonFormationFits) {
    int[] repaired =
        Surface.repair(
            ground, element.name().text(), optionalBoxes(element, "repair"), ground.intactTopY);
    int[] candidate = Surface.smooth(ground, element, repaired).clone();
    var waterBodies = new ArrayList<Element>();
    for (int row = 0; row < nonFormationFits.length; row++) {
      Element named = nonFormationFits[row];
      if (named == null) {
        continue;
      }
      if (isWaterBody(named)) {
        waterBodies.add(named);
      } else {
        Surface.landform(ground, named, row, candidate, rules);
      }
    }

    Terraces.apply(problem, element, ground, rules, candidate);
    // Basin banks pin the shaped candidate. Wait for terraces so those pins can preserve it.
    if (!waterBodies.isEmpty()) {
      rules.water = new WaterBodies(ground);
      for (var body : waterBodies) {
        rules.water.add(body, body.integer(name("level")), rules, candidate);
      }
    }
    return candidate;
  }

  /// Supplies kind discrimination on the pinned API: only water bodies declare integer depth.
  private static boolean isWaterBody(Element fit) {
    try {
      fit.integer(name("depth"));
      return true;
    } catch (IllegalArgumentException notWater) {
      return false;
    }
  }

  /// Pairs the checked payload with its proposed history for review.
  private static Solution freeze(
      Element element,
      Ground ground,
      TerrainEdits edits,
      SolveHistory history,
      Job job,
      ByteBuffer payload)
      throws IOException {
    long cutVolume = 0;
    long fillVolume = 0;
    for (var row : edits.rows()) {
      cutVolume += Math.max(0L, (long) row.intactY() - row.targetY());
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
    var storeFile =
        new StoreFile(CapturedStore.ground(element.name()), history.encodeProposal(payload));
    return new Solution(
        name("solved"), payload, summary, edits.vegetation().stops(), List.of(storeFile));
  }

  /// Counts the rise above intact ground, excluding only the part occupied by the opening.
  private static long fillCells(Layered row) {
    long rise = (long) row.targetY() - row.intactY();
    if (rise <= 0) {
      return 0;
    }
    if (!row.hasOpening()) {
      return rise;
    }
    long first = Math.max((long) row.intactY() + 1, row.openingFromY());
    long last = Math.min(row.targetY(), row.openingToY());
    return rise - Math.max(0L, last - first + 1);
  }
}
