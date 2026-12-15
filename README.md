# Earthworks

Earthworks is an Assembly Engine extension for planning cut, fill and surface changes from a frozen terrain solution. The engine part never reads a live world. The `earthworks` component provides the `earthwork`, `landform`, `water_body` and `terrace_edge` kinds. Only `earthwork` emits forms. The authoring part provides the `earthwork` solver, the formation exchange API, and site defaults.

## Build and check

Use a Java 25 toolchain and the Gradle 9.8.1 wrapper. Compilation resolves
`org.assemblyengine:extension-api:0.5.22` and `authoring-api:0.2.3` from the Engine GitHub
Packages repository and `org.assemblyengine:studio-api:1.8.0` from the Studio GitHub Packages
repository. Set the Gradle properties `githubPackagesUsername` and `githubPackagesPassword`
to a GitHub username and a token with package-read access, for example in your user Gradle
properties or through `ORG_GRADLE_PROJECT_githubPackagesUsername` and
`ORG_GRADLE_PROJECT_githubPackagesPassword`. Do not put credentials in this checkout.

For offline or CI builds, `-PapiRepository=/absolute/path/to/maven` selects a single local
Maven repository containing all three API modules and their metadata. It replaces both GitHub
Packages repositories for these modules. Offline builds also need the other dependencies in Gradle's cache.
Set `AE_STUDIO_API` to the path of a local Studio API 1.8.0 jar to test an unpublished build.
The pad level picker uses the effective element and site settings supplied by that API.
It checks the level in the background and cancels the search when a drawing ends.

```sh
# Compiles and assembles without an Engine runtime or Studio checkout.
./gradlew assemble
# With a populated local Maven repository:
./gradlew --offline -PapiRepository=/absolute/path/to/maven assemble
```

Integration checks additionally need Python 3.10 or newer and the Engine runtime pinned in
`gradle/engine-runtime.json`. Set `AE_RUNTIME` to its installation if it is not at the default
home-relative path. Use the Studio commit named by `studioInstaller` in that file and run
`./gradlew :app:installEngine` from its checkout. When upgrading Engine, update both
commits and the physics pack fingerprint together so CI and local builds use the same inputs.

The fixture verifies the pinned revision, the required modules, the executables and every
recorded jar and launcher digest. Legacy installations have only a module inventory. The
fixture always checks the Vanilla 1.20.1 physics pack against `vanillaSha256`. It looks first
at `AE_VANILLA_PACK`, then inside the runtime at `packs/vanilla-1.20.1/vanilla-1.20.1.jar`.
With an older runtime it can use a verified copy in `build/packs/` or extract the pack from
the pinned commit in `AE_ENGINE_CLONE` (default `../assembly-engine`).

```sh
./gradlew build fixtureSite
```

The root build contains three Java 25 projects. Each keeps production classes under
`src/main/java` and its own tests under `src/test/java`.

| Project | Responsibility | Host API |
| --- | --- | --- |
| `engine/` | Validate the accepted payload and emit guarded forms | Extension |
| `authoring/` | Survey, solve and publish a proposed solution with its ground history | Authoring and Extension |
| `studio/` | Contribute drawing tools, Inspector controls, overlays and sections | Studio |

The host supplies the API classes. Tests can exercise another project without putting its
classes on the production classpath. The example road component in `tests/road/` exercises
the Engine and authoring contracts. It declares extension API 0.5.11 and authoring API
0.2.0 to test loading an older component in the current runtime.

Gradle compiles with the Java 25 toolchain. `build/libs/earthworks.jar` contains `component.json`,
the engine classes and the nested `META-INF/assembly/authoring.jar` and
`META-INF/assembly/studio.jar`, all as deterministic stored entries. The API jars are not bundled. Both `./gradlew build` and `./gradlew check` run `ae component add --file` in a fresh
offline site. This exercises the real engine-part allow-list, verifies the lock and installed
bytes, solves the example and checks a plan before publishing `build/fixture/`. The fixture also
checks that `studio.entry` names a class in the packaged Studio jar.
Installations are serialized and preserve the previous fixture if publication fails. After
an interruption, the next install recovers a displaced fixture before it starts the solver.
Copy this generated site elsewhere before making edits you want to keep.

`build/fixture` uses `fixture/example/grade.ae` and a synthetic stone-backed snapshot.
The fixture build runs the real solver and installs the solved file together with its saved
ground, so you can open the site, edit the pad and solve again. It checks that the result
plans without findings.

Run the runtime and publication checks alone with `./gradlew fixtureTests`.
Run the engine and authoring JUnit suites alone with `./gradlew :engine:test :authoring:test`.
With a compatible Studio distribution built by `./gradlew :installDist`, run
`./gradlew :studio:studioDiscoveryTest -PstudioCheckout=/absolute/path/to/assembly-studio`.
This optional test opens the offline fixture through Studio, checks its Solve action and saved
terrain overlay, and verifies unload and malformed entry handling. `:studio:captureStudio` runs
the test before capturing images.

The Studio test suite includes CLI integration tests that need `AE_RUNTIME`. `LowererTest`
checks emitted forms, payload versions, grade boundaries and corrupt or stale inputs.
`SolverTest` uses a fresh captured world per case. Its `SurveyAndGrade` suite checks
survey refusals, grading and soil selection; `FormationAndTerrace` checks formation bytes,
faces, bands and crests; `Basin` checks source footprints and containment; `History` checks
review, restoration and the independent store golden. `LineTest` checks that a `Line` gives
the Engine's path band for its corners, hole-free at a sharp corner, with an even width's extra
line on the right of the walk, and that channels, ridges and terrace edges take their cells
from it. `RadiusTest` checks that a curved channel, ridge, valley and terrace edge lay the cells
of the Engine's path for the same corners and radii, that a curved channel stays watertight,
and that a radius list of the wrong length, a negative entry, an entry past the path's bound or a
radius on an outline stops the solve at `radius`. `FormationTest` pins the formation wire format with hand-written bytes, and
`OpeningTest` checks that the solver fills around openings and that a channel crosses a road
only through an opening that holds it. Gradle writes individual case results under each
project's `build/reports/tests/test/`.

`check` also runs independent real `ae plan` processes against a synthetic flat snapshot,
comparing every output file. It solves and plans a curved channel through the real runtime and
compares its water with the band that the runtime's own extension API lays for the same corners
(`tests/PathBand.java`). It checks own, named (`fits` and `edges`), settings and payload
changes. Refused plans carry a blocking manifest, not necessarily a nonzero exit status.
Data-only elements declared with `ElementKind.dataOnly` receive no `AE5007 sets_no_cells` finding, so the flat fixture plans with no findings.
The `basinHistoryTest` task simulates later captures from the plan's writes. It checks a
change of lining before and after the new plan takes effect, exact restoration after removal,
and refusal to plan when the water level, bank or supporting ground has changed.
The fixture also asks `ae serve` for each kind's Inspector settings and for the site settings.
It checks the wording, units, defaults, groups, minimums, maximums, item names, choices,
coordinates and inherited values against the expected presentation data.
`fixture/data/solved/grade.solved` is an independently hand-specified golden file used by
the lowerer and composition tests, not the interactive site. `python3 tests/fixture.py golden`
reproduces it without using the production writer.
Sandbox checks are opt-in and never run by `check`.
Generated records and captures stay under `build/`. The water replay requires the pond and canal
records and archived sites from a prior water gate. The offline history check requires
`build/history-results/original-road/record.json`, containing the `initial_snapshot` and
`after_apply` snapshot digests, together with the matching `.ae/registry` and `.ae/snapshots`
files under that archive.

The optional `python3 tests/sandbox_gate.py` requires a separately provisioned, isolated sandbox profile. It checks two expected edits before apply, rolls back even if the post-apply comparison fails, then compares **all 98,304 cells** of the fetched chunk. Receipts and snapshots remain under `build/gate`. Preserve or move that directory before rerunning.

## Solve against captured ground

```sh
ae solve grade --component earthworks --solver earthwork --snapshot "$snapshot" --registry "$registry"
```

The job proposes a solved file and its companion ground history. Acceptance replaces those files together, without changing the design or touching the world. A refusal reports the reason and inclusive box and produces no file. The registered solver handles pads, formations and faces, repair, median smoothing, and fitted hill, ridge, bowl and valley elements. It independently checks the resulting columns before serializing their material layers. The v2 payload is necessary because v1 cannot represent layered fill or a wall's profile boundary.

In Studio, start **Area**, **Pad**, **Terrace**, **Landform**, **Water body**, **Smoothing area**,
**Keep area** or **Section** from the Earthworks tool rail and draw in the view. Press Enter to finish.
Drawn edits go straight to the editor with one undo step. The Earthworks inspector shows
whether the selected earthwork needs a solve. Choose **Solve** there or in the toolbar,
then review its proposed result. Press Esc to cancel drawing. Select an earthwork before drawing a pad, terrace, smoothing area or keep area. The Section tool compares intact and solved ground in Profile.

The optional hills checks in `tests/` require a separately provisioned, isolated sandbox and retained captures. Work boxes of different earthworks must be disjoint. The solver reports the shared cells and peer record path; donor boxes do not reserve work space.

### Publish a formation from another component

Declare `earthworks` in the component's `requires` so the authoring part can import
`earthworks.authoring.Formation`. The data-only `grade_markers` component publishes frozen
heights through a solved data-file member named `formation`.

```json
{
  "id": "grade_markers",
  "api": "0.5.22",
  "entry": "markers.MarkerKind",
  "requires": ["earthworks"],
  "exports": [],
  "authoring": {"api": "0.2.3", "entry": "markers.authoring.MarkerAuthor", "exports": []}
}
```

```java
package markers;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Declares marker geometry and the member that holds its reviewed heights.
public final class MarkerKind implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("grade_marker"),
            List.of(
                Member.required(new Name("stations"), Member.Type.POSITIONS),
                Member.solvedDataFile(new Name("formation")))));
  }
}
```

```java
package markers.authoring;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Publishes the stations as fixed top-solid heights for Earthworks.
public final class MarkerAuthor implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("publish"),
            List.of(new Name("grade_marker")),
            (problem, job) -> publish(problem.element())));
  }

  /// Pins each station with no reserved clearance above it.
  private static Solution publish(Element marker) {
    var formation = Formation.builder();
    for (var station : marker.positions(new Name("stations"))) {
      formation.column(
          Math.toIntExact(station.x()), Math.toIntExact(station.z()), Math.toIntExact(station.y()), 0);
    }
    var bytes = new ByteArrayOutputStream();
    try {
      formation.writeTo(bytes);
    } catch (IOException failure) {
      throw new UncheckedIOException("Could not encode marker heights", failure);
    }
    return new Solution(
        new Name("formation"),
        ByteBuffer.wrap(bytes.toByteArray()),
        "Frozen marker heights",
        List.of());
  }
}
```

Keep the engine and authoring classes in separate Java packages. Package `MarkerKind` in the
component jar and `MarkerAuthor` in its nested `META-INF/assembly/authoring.jar`. Install the
component with `ae component add --file grade_markers.jar` and include `grade_markers` in the site's
`uses`. Write `grade_marker marker { stations = [[7, -60, 7]] }` in `marker.ae`.

```sh
ae solve marker --component grade_markers --solver publish --snapshot "$snapshot" --registry "$registry"
```

Review and accept the solved-file proposal in the authoring client. Acceptance makes
`data/solved/marker.formation` available to Earthworks. Add `fits = [marker]` to an earthwork
whose area covers the station, then solve and accept the earthwork. With no accepted
formation, the earthwork solve stops at the `fits` row even if the marker has a pending proposal.
`planTest` runs this example alongside the legacy road in `tests/road`.

## Landscape work

Earthworks uses the `vanilla_1_20_1` physics pack to predict leaf-distance updates during
planning and rollback. To install both components in a site, set `AE_VANILLA_PACK` to the
matching jar and `EARTHWORKS_JAR` to the absolute path of `build/libs/earthworks.jar`.
Run the following command from the site directory.

```sh
ae component add --file "$AE_VANILLA_PACK" --file "$EARTHWORKS_JAR"
```

The v3 solver surveys built and unknown blocks before it writes a solution. Put hand-built structures and planted gardens in `keep`; solve a fitted formation before grading its terrain. Cuts and individual vegetation removals match natural IDs at plan time. Surface and soil come from a vote of complete untouched profiles around each changed patch, not whichever block happened to be nearest.

**Post-solve buildings:** all material runs and plant placements use `Form.GuardedSolid`. The guarded-fill probe in `tests/solid_guard.py` checks that new brickwork survives and unrelated natural cuts still plan. Guards compare block IDs, not ownership or block-state properties. Declare structures and planted gardens in `keep`.

`clear = changed` removes vegetation that obstructs the work. `clear = all` also removes it from otherwise unchanged land; it reports optional trees it could not take whole. `replant = match` samples nearby ground, including bare columns, and writes finished plants. Use `replant_from` to select a captured donor box and `replant_slope` to limit destination grade. `clear = all` suppresses matching unless explicitly overridden on the element.

**Re-solving previously graded land:** accept the proposed solution and saved
ground together. The saved ground keeps complete column runs, including vegetation, under
`data/stores/earthworks/`. A re-solve overlays saved originals at previously authored elevations
and explicitly restores discontinued edits. At other elevations it reads the current capture and
saves the exact original state when it first writes there. For a previous write it checks the
capture against the original, the accepted target, and the exact state validated during the
accepted solve. Accepting a proposal therefore preserves evidence of work already present in the capture.
Repeated solves against the same capture are deterministic. When a fresh capture shows the exact
original at an unclaimed cell, Earthworks releases it. For older saved ground, Earthworks checks
the paired solution's authored footprint before releasing a completed retirement.

The solver checks each retired write against the complete write footprint before publishing.
A restoration uses the original state including its properties, and only its own cell admits
the validated predecessor's block ID. Ordinary material runs and placements keep the usual fill
guard. The solver requires level 0 for an authored water source, and the Engine binds the solver's
saved solution to the captured evidence. That evidence includes the exact states of bank faces and
the cells that back the banks and bed, even where the solve leaves those blocks in place.
Planning against a capture with changed evidence requires another solve.

The solved payload (AEWS) uses v5 when it has restorations and needs no source guards. V5 extends
the v4 layout after the placements with a count and records of five big-endian integers in strict
`(x, z, y)` order. The last two integers are palette references to the witnessed predecessor and
exact original, in that order. A restoration whose original is air lowers to a guarded removal.

AEWS v6 carries a source guard where an authored write replaces a verified former source. It
inserts a count and records of four big-endian integers immediately after the v5 palette.
Each record contains `x, z, y` in strict coordinate order and a palette reference to the witnessed
level-0 water state. The guarded cell belongs to exactly one authored operation. Its guard takes
the place of the ordinary guard only at that cell. The v5 restoration section remains present.

Saved ground (AEGS) v5 keeps the v4 survey header and original runs. Each touched Y is followed by
the proposed target and witnessed state as two big-endian palette references. States enter the
palette on first use in column and then elevation order, with original runs before writes in
each column. AEGS v4 still suffices when the targets fit its ID-based layout and every witnessed
state equals the original. The readers continue to accept earlier supported versions.

If the ground file is missing, copy `data/stores/earthworks/<element>/ground.aeground` from the site
folder where the matching solve was accepted, or from a backup of that folder. Copy it to
the same path in the current site. If your current Studio checkpoint was saved after
accepting that solve, **Review changes** and **Restore checkpoint** can also restore the
checkpoint's files. The automatic checkpoint taken before accepting a solve does not
contain the new solve's saved ground.

Do not remove the solved file or remove the store to bypass a refusal. Without the matching file,
Earthworks cannot tell what was there before grading or restore ground that the new design
no longer touches.

The worker captures exact block states, block-entity presence and biome IDs for the selected snapshot. The intact store preserves exact states. Vegetation recognition still uses the pinned vanilla trait table, and new replanting selects finished plants by ID. Unregistered modded vegetation is not implicitly safe to replace.

## Design inputs

`areas`, `keep` and `repair` are lists of `{box}`. `pads` holds `{box,level}`; `smooth` holds `{box,radius}`. `fits` and `edges` are ordered lists of element names, written as bare words. `solved` is an optional Engine `SOLVED` member found at `data/solved/<element>.solved`, never a line in the design. A stale accepted solution blocks planning with `AE3005 stale`; the declared solver can still open it and its reviewed history for a new solve.

The `earthworks` settings are optional: `cut_slope` and `fill_slope` both default to `1/3`, `bench_every` to `0` (off), `bench_width` to `3`, `shore_hold` to `12`, `shore_blend` to `20`, `edge_smooth` to `8`, `clear` to `changed`, `replant` to `match` and `extra_natural` to an empty list of `{block = "namespace:id"}`. Unknown blocks are not natural. `max_change`, `replant_slope` and `replant_from` are per-earthwork. `shoreline = change` opts into changing the water's edge. The solved writer takes exact block states, including properties, for placed cells.

**Terraces:** `step` spaces levels in absolute top-solid Y, without stretching the hill to a new range. Use `shape = contour` to follow the prepared hill or `shape = axis` with `axis = x` or `z` for straight edges parallel to that axis. `min_width` tests each connected patch, not the surrounding terrain. A 4-block rise at `1/3` needs a 12-column run before the lower flat. Give the box room to reach daylight. Put steep ground you want left alone in `keep`. Today's stepped ground is the intact input when no accepted history is available.

Each terrace requires `box`, `step` and `min_width`. Supply the dimensions as positive whole
block counts. Omit `shape` for contour; supply `axis` only for `shape = axis`. Omit
`edge_smooth` to inherit the site width or set it to `0` to disable local smoothing. Omit
`edge_slope` to inherit the base grade or supply a positive exact number such as `1/3`.

```
terraces = [{ box = { min = [20,40,20] max = [100,100,80] }
              step = 4 min_width = 12 edge_slope = 1/3 }]
```

`edges = [west_edge]` names a `terrace_edge` with `points`, top-solid `level`, an optional `face` element and optional `radius`. Start and end the crest on the terrace boundary or its old contour. Coordinates use the x/z projection. When both endpoints share a column, the nearest crest must form a single closed loop. If that crest ends or branches, the solve stops and shows the matched column. Crossings, inconsistent pins and grades without a flat also stop the solve. A face marks the downhill side for a future wall.

Landforms accept `shape`, `points`, `height` and optional `width`, `floor`, and a ridge or valley optional `radius`.

Each fitted column can have one opening beneath its surface. Formations that share an opening must agree on both Y limits. If two openings differ, the solve points to the later fit and reports both ranges.

**Curves:** a channel, terrace edge, ridge or valley rounds its corners with `radius`, a list of whole blocks with one entry for each corner between the first and the last point, in order: `points = [[0,0,0], [20,0,0], [20,0,20], [40,0,20]] radius = [6, 0]` rounds the first corner with an arc of 6 and keeps the second sharp. Leave `radius` out to keep every corner sharp. The line is the Engine's walked path for those corners and radii, so a road, its bridge and a canal on the same corners agree cell for cell. A list of the wrong length or a `radius` on a lake, hill or bowl stops the solve at the member, and a negative radius or one above 33554432 stops it at that entry; nothing is trimmed, padded or clamped. Redrawing a line's points keeps its `radius`, so give it one entry per new inner corner.

**Water bodies:** fit a `water_body` to an earthwork by name. `lake` takes a simple x/z outline. `channel` takes a centre line and a positive full `width`. `level` is the Y of the top source block; the bed is at `level - depth`. `shore` defaults to clay. Survey a complete ring of banks inside `areas`: a gap is an error, not permission to raise a dam. A channel crosses a fitted road only through an opening in the road's formation that holds it; otherwise the solve stops.

The solver checks captured biome evidence for freezing risk and refuses bank gaps or excavations that would temporarily unseat falling terrain. It does not connect to existing water without evidence that the connection is safe. `tests/water_replay.py` exercises pond and canal plans without a server using records and captures produced by `tests/water_gate.py` under `build/`.
