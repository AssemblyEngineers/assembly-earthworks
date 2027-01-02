# Earthworks reference

Earthworks is an Assembly Engine extension for planning cut, fill and surface changes from
a reviewed terrain solution. The authoring solver works from a stored capture. The engine
part lowers the saved solution to guarded forms. Only `earthwork` emits forms.
`landform`, `water_body` and `terrace_edge` supply geometry to the solver.

- **Builders** can start with [Design inputs](#design-inputs).
- **Extension developers** can [build and check](#build-and-check) the component,
  [depend on its packages](#depend-on-earthworks) or
  [publish a formation](#publish-a-formation-from-another-component).
- **Maintainers** can trace [saved-ground replay](#re-solve-from-saved-ground) and
  [format and recovery rules](#saved-formats-and-recovery).

## Build and check

### Assemble Earthworks

Start with Git and a Java 25 JDK. You can assemble Earthworks with this checkout alone.
The Gradle 9.8.1 wrapper resolves these `org.assemblyengine` modules from GitHub Packages.

| Package repository | Modules |
| --- | --- |
| Assembly Engine | `extension-api:0.5.34`, `authoring-api:0.2.21` |
| Assembly Studio | `studio-api:2.0.0`, `studio-testkit:2.0.0` (tests only) |

Set `githubPackagesUsername` and `githubPackagesPassword` in your user Gradle properties, or
set `ORG_GRADLE_PROJECT_githubPackagesUsername` and `ORG_GRADLE_PROJECT_githubPackagesPassword`.
Use a GitHub username and a token with read access to the packages. The [CI workflow](../.github/workflows/verify.yml)
assembles Earthworks from published APIs before provisioning the pinned Engine for integration checks.

```sh
git clone https://github.com/AssemblyEngineers/assembly-earthworks.git
cd assembly-earthworks
java -version
./gradlew assemble
```

If you already have the API jars and Maven metadata in a local Maven repository,
`-PapiRepository=/absolute/path/to/maven` uses that repository for the API modules.
Add `--offline` once the Gradle distribution, toolchain and remaining dependencies are
available locally.

The three production projects keep their source and tests in `src/main/java` and
`src/test/java` respectively.

| Project | Responsibility | Compile-time host API |
| --- | --- | --- |
| `engine/` | Validate a saved payload and emit guarded forms | Extension |
| `authoring/` | Survey and propose a solution with its saved ground | Authoring and Extension |
| `studio/` | Contribute drawing tools, Inspector controls, overlays and sections | Studio |

Compiling the main source of the three projects also runs
[NullAway](https://github.com/uber/NullAway). Values in the Earthworks packages and the Engine APIs
are non-null unless marked with JSpecify's `@Nullable`, and the build fails where null can reach
one that isn't marked. The Studio API isn't held to this, and tests aren't checked.

The host supplies the APIs. `build/libs/earthworks.jar` contains the engine classes,
[`component.json`](../component.json), and the nested `META-INF/assembly/authoring.jar`
and `META-INF/assembly/studio.jar` in reproducible order.

The Studio tests use `FakeStudioContext`, `StudioModuleChecks` and `TokenLint` from the
published testkit to exercise failed startup, contribution cleanup and design token use.
Set `AE_STUDIO_API` to the path of a compatible local Studio API jar to compile and test
against that jar. With the override set, Gradle excludes the testkit's transitive
`studio-api` so the tests and testkit share the local classes. Gradle still resolves
`studio-testkit:2.0.0` from the selected Maven repository.

### Offline integration checks

The fixture needs Python 3.10 or newer, a runnable pinned Engine and the Maven API
dependencies from the build. If you already have the pinned runtime, set `AE_RUNTIME`
to its absolute path or leave it unset to use the home-relative `path` in
[`gradle/engine-runtime.json`](../gradle/engine-runtime.json).

To provision the runtime, run the following from the Earthworks root. The Studio
checkout runs the installer without opening the desktop app. The revision check
ensures that the installer will build the same Engine commit the fixture expects.

```sh
engine_revision=$(python3 -c 'import json; print(json.load(open("gradle/engine-runtime.json"))["revision"])')
studio_revision=$(python3 -c 'import json; print(json.load(open("gradle/engine-runtime.json"))["studioInstaller"])')
sources="$PWD/build/integration"
runtimes="$sources/runtimes"
mkdir -p "$sources" &&
git clone --no-checkout https://github.com/AssemblyEngineers/assembly-engine.git "$sources/assembly-engine" &&
git clone --no-checkout https://github.com/AssemblyEngineers/assembly-studio.git "$sources/assembly-studio" &&
git -C "$sources/assembly-engine" checkout --detach "$engine_revision" &&
git -C "$sources/assembly-studio" checkout --detach "$studio_revision" &&
(
  cd "$sources/assembly-studio" &&
  test "$(cat tools/engine-runtime/runtime-revision)" = "$engine_revision" &&
  ./gradlew :app:installEngine \
    -PengineCheckout="$sources/assembly-engine" -PengineRuntimes="$runtimes"
) && export AE_RUNTIME="$runtimes/$engine_revision"
```

For existing source checkouts, fetch updates and use their absolute paths in the
checkout and installer commands. A failed revision check means that the selected
Studio installer builds a different Engine revision than the fixture expects.

The fixture checks the runtime revision, module inventory, executables and any recorded
jar or launcher digests. It verifies the Vanilla 1.20.1 physics pack against
`vanillaSha256`. Set `AE_VANILLA_PACK` to a matching jar if the runtime lacks
`packs/vanilla-1.20.1/vanilla-1.20.1.jar`. An explicit `AE_ENGINE_CLONE` can also
supply the pack from the pinned commit for an older runtime.

Run the fixture and its plan checks from the Earthworks root.

```sh
./gradlew fixtureSite planTest
```

Both `build` and `check` run `fixtureSite`, `planTest` and `publicationTest`. The fixture
installs the assembled component with `ae component add --file` to exercise the engine loader's
allow-list, checks the lock, installed bytes and packaged Studio entry, then solves and
plans [`grade.ae`](../fixture/example/grade.ae) against a synthetic stone-backed snapshot.
Successful installation publishes the world with its saved solution and ground in
`build/fixture/`. Failed publication preserves the previous fixture, and the next
install recovers an interrupted publication. Copy the world to keep edits across builds.
The world has one assembly, `bay`, whose designs and `data` are in `build/fixture/bay/`.

The individual checks can run on their own.

| Command | Coverage |
| --- | --- |
| `./gradlew fixtureTests` | Python tests for runtime selection, fixture publication, acceptance and session framing |
| `./gradlew :engine:test :authoring:test` | Payloads, forms, grading, formations, openings, water and saved history without an installed runtime |
| `./gradlew :roadAuthoring:test` | The [exports a dependent's solver uses](#check-radii-stop-and-read-settings), called from the road fixture without an installed runtime |
| `./gradlew publicationTest` | [Stages the packages](#publish-a-release) and compares their jars with the assembled ones byte for byte, without an installed runtime |
| `./gradlew :studio:test` | Headless Studio tests, including the pad picker against `fixtureSite` |
| `./gradlew planTest` | Runs the formation and road examples, loads the road fixture at earlier API patches, solves the road fixture's structure for its settings and stops, compares its clearance with an earthwork over the same box, compares plan outputs including a ridge with different written Y values, and checks Inspector presentation through `ae serve` |
| `./gradlew basinHistoryTest plantingHistoryTest wetContactTest overlapTest` | Synthetic captures for water retirement, planting replay, dry excavations and intersecting work areas |
| `./gradlew oldSiteTest` | [Converts](#convert-a-site-first) copies of sites made before worlds, then compares the plan, an unchanged repeat, a rollback and the next solve with what the old `ae` did |
| `./gradlew buildingsTest` | Applies plans to a scripted sync mod, then plans an earthwork again with a cabin or a road [standing on its ground](#build-on-an-earthworks-ground) |
| `./gradlew restorationSchemaTest retainedValleyTest` | Exact restoration across registry schemas and guarded removal of former plantings in a retained valley |

`planTest` also compares a curved channel with the Engine's path band and checks stale
inputs. Inspect the plan manifest for a blocking refusal even when `ae plan` exits
successfully. Gradle writes JUnit reports under each project's `build/reports/tests/test/`.
The fixture install compares the checked-in [golden solved file](../fixture/bay/data/solved/grade.solved)
with hand-specified bytes. `python3 tests/fixture.py golden` regenerates that file.

For optional desktop verification, build a compatible Studio distribution with
`./gradlew :installDist` in a Studio checkout. Set `AE_STUDIO_API` to the `studio-api` jar in
that checkout's `build/install/assembly-studio/lib`, since Studio's host uses a newer API than
the module does. Then run
`./gradlew :studio:studioDiscoveryTest -PstudioCheckout=/absolute/path/to/assembly-studio`
here. It checks locked module discovery, the Solve action, the saved overlay, unload and
malformed entry handling. `:studio:captureStudio` runs discovery before capturing images.

Sandbox checks are opt-in. [The sandbox gate](../tests/sandbox_gate.py) uses a separately
provisioned isolated profile, checks the two expected edits, then attempts rollback even
if the post-apply comparison fails. It compares all 98,304 cells of the fetched chunk
after rollback. Preserve `build/gate/` before rerunning. [Water replay](../tests/water_replay.py)
uses the pond and canal records and archived worlds from [the water gate](../tests/water_gate.py).
The offline mode of [the history gate](../tests/history_gate.py) needs the archived
`build/history-results/original-road/record.json` and the matching registry, initial
snapshot and after-apply snapshot. `planTest` runs its `combined` case that way over made-up
ground, and the `built-since` case of [the landscape gate](../tests/landscape_gate.py) up to the
earthwork's own apply, so that neither needs a sandbox to fail.

A hills sandbox that is new has to be generated and still before either case runs live. A capture
stops at a chunk that was never generated, and lava that is still running underground counts as a
change after the rollback. Force load the case's area and wait a minute.

### Run the gates with a folder of your own

The gates and the scripts around them look for their servers under `~/.config/assembly-run`.
[One module](../tests/sandbox_servers.py) holds that folder and the servers' names and ports,
and these environment variables change them.

| Variable | Meaning | Without it |
| --- | --- | --- |
| `EARTHWORKS_SERVERS` | Folder that holds the profiles and the server folders | `~/.config/assembly-run` |
| `EARTHWORKS_SERVER_OFFSET` | Number added to every port and put into every name | Usual names and ports |
| `EARTHWORKS_FLAT_SERVER` | Flat server that a new hills server is copied from, with the usual flat names and ports | `earthworks-flat` in the folder |

Another folder needs an offset, because a server with the usual names would take over the usual
containers and volume. With offset 100 the hills server is `earthworks-100-hills`, on game port
25676 and mod port 28856. The flat one is `earthworks-100-flat`, on 25674 and 28854. Each has a
second container whose name ends in `-sync`. Give each folder its own offset, since Docker tells
servers apart by name alone.

[The hills start script](../tests/start_hills.py) copies the flat server's `compose.yaml`,
`seed` and `forwarder`, so the new server runs the sync mod in the flat server's `seed/mods`.

```sh
export EARTHWORKS_SERVERS=/path/to/servers
export EARTHWORKS_SERVER_OFFSET=100
export EARTHWORKS_FLAT_SERVER="$HOME/.config/assembly-run/earthworks-flat"
python3 tests/start_hills.py
python3 tests/hills_gate.py
```

The start script replaces no file except the forwarder's classes and, on a server it set up
earlier, its own address class in `SyncForward.java`. If the server's folder is there without its
`servers.json`, it writes the profile again from the server's own settings. If the profile names
another checkout or key, it says so and changes nothing. The gates only read profiles. The
sandbox gate reads `servers.json` at the top of the folder, which no script writes.

## Packages

Earthworks publishes two artifacts in the `org.assemblyengine` group to
`https://maven.pkg.github.com/assemblyengineers/assembly-earthworks`. They share the
version set in [`build.gradle`](../build.gradle).

| Artifact | Contents | Use |
| --- | --- | --- |
| `earthworks-authoring` | The authoring jar, with sources and Javadoc jars | Compile a solver that uses `earthworks.authoring` |
| `earthworks` | The component jar, `build/libs/earthworks.jar` | Install Earthworks in a world |

### Publish a release

GitHub Packages accepts each version once, so set a new `releaseVersion` in `build.gradle` and
merge it to `main` first. With the [pinned runtime](#offline-integration-checks) selected,
run the full check on the commit you will release.

```sh
./gradlew build
```

Then run the [Publish API workflow](../.github/workflows/publish-api.yml) on `main` from the
repository's Actions page. It has no Engine runtime, so it stops unless Verify has passed
on the same commit. It then runs the checks that need only the published APIs, stages both
packages, compares the staged jars with the assembled ones byte for byte and publishes
them.

If one package uploads and the other fails, choose Re-run failed jobs on the same run, which
keeps both packages on one commit. The rerun uploads the missing package and still ends
in failure, because GitHub Packages refuses the one it already has. Check that both packages
list the version.

To stage the packages without publishing them, run the following. The result is a Maven
repository in `build/api-repository/`.

```sh
./gradlew publishAllPublicationsToStagingRepository
```

### Depend on Earthworks

Reading from GitHub Packages needs `githubPackagesUsername` and `githubPackagesPassword`,
set as described in [Assemble Earthworks](#assemble-earthworks). The token needs read
access to the Earthworks and Engine packages.

```groovy
repositories {
    ['assembly-engine': ['extension-api', 'authoring-api'],
     'assembly-earthworks': ['earthworks', 'earthworks-authoring']].each { repository, modules ->
        exclusiveContent {
            forRepository {
                maven {
                    url = uri("https://maven.pkg.github.com/assemblyengineers/$repository")
                    credentials {
                        username = providers.gradleProperty('githubPackagesUsername').orNull
                        password = providers.gradleProperty('githubPackagesPassword').orNull
                    }
                }
            }
            filter { modules.each { includeModule('org.assemblyengine', it) } }
        }
    }
}

// The component jar a fixture world installs: configurations.earthworksComponent.singleFile
configurations {
    earthworksComponent { transitive = false }
}

dependencies {
    compileOnly('org.assemblyengine:earthworks-authoring:0.1.9') { transitive = false }
    compileOnly('org.assemblyengine:extension-api:0.5.34') { transitive = false }
    compileOnly('org.assemblyengine:authoring-api:0.2.21') { transitive = false }
    earthworksComponent 'org.assemblyengine:earthworks:0.1.9'
}
```

Declare the Engine API levels your `component.json` names and keep the dependencies
nontransitive. The `earthworks-authoring` POM lists the levels Earthworks compiled
against, and a transitive dependency would raise yours to them. Add `"earthworks"` to the
descriptor's `requires`.

To build against unreleased Earthworks, stage it as above and take the two Earthworks
modules from `build/api-repository/`. That directory holds no Engine APIs. A build whose
`-PapiRepository` names one directory for every API needs the `earthworks` and
`earthworks-authoring` directories from `org/assemblyengine/` copied into it.

### Check radii, stop and read settings

A dependent's solver can use the same radius check, stops and settings as Earthworks.
These exports are new in 0.1.1.

- [`CornerRadii.read`](../authoring/src/main/java/earthworks/authoring/CornerRadii.java) reads
  the `radius` member of a line and returns one radius for each point. Declare the member in
  your engine part as an optional list of integers with `new Name("radius")`, and label it
  **Corner radii**, the name the stop uses. The engine part cannot see this class, so only your
  authoring part can use `CornerRadii.MEMBER`. A list of the wrong length, or an entry below
  `0` or above `CornerRadii.MAX_RADIUS`, raises a `Refusal` that names the member. The read
  does not know the lengths of the line's legs: `new Line(points, radii)` throws
  `IllegalArgumentException` for an arc that does not fit them.
- [`Refusal`](../authoring/src/main/java/earthworks/authoring/Refusal.java) holds a reason, an
  inclusive box and, after `at`, the member to change. Catch it in your solver and return
  `stopped()` as the outcome.
- [`SiteDefaults.read(problem)`](../authoring/src/main/java/earthworks/authoring/SiteDefaults.java)
  reads the assembly's `earthworks` settings, including the clear and replant policy, for an
  element of any component. The `read(element)` overload works for Earthworks' own kinds
  alone, because an element resolves a setting against its own component.

```java
try {
  var radii = CornerRadii.read(element, points.size(), "Path points", problem.bounds());
  var clearing = SiteDefaults.read(problem).clearPolicy();
  return propose(layLine(points, radii), clearing);
} catch (Refusal refused) {
  return refused.stopped();
}
```

Here `propose` stands for your own solver, and `layLine` for a method that turns the
exception of a line that cannot be laid into a `Refusal`. The road fixture's
[structure](../tests/road/authoring/src/main/java/fixture/road/authoring/Structure.java) has
both.

### Keep the ground under a dependent's structure

A structure that builds blocks can give back what it covered when it moves, and leave alone
what a builder made. [`GroundHistory`](../authoring/src/main/java/earthworks/authoring/GroundHistory.java)
tracks that ground with the code and store format that earthworks use, in a file of the
dependent's own store. These exports are new in 0.1.1.

Open one history per solve with the problem, your solved data-file member, your store file
and the block IDs you replace beyond natural ground. Tell it every cell you will write,
call `finish` once, put the result in your payload and return the encoded store with it.

```java
try {
  var store = new StoreName(Optional.of(element.name()), "ground.aeground");
  var history = GroundHistory.open(problem, SOLVED, store, List.of("minecraft:moss_block"));
  for (var block : design) {
    history.write(block.at(), block.state());
  }
  var payload = encode(design, history.finish());
  return new Solution(
      SOLVED, payload, summary, List.of(), List.of(history.encode(payload)));
} catch (Refusal refused) {
  return refused.stopped();
}
```

Here `design` and `encode` stand for your own solver and payload format.

A cell may be written when all of the following hold. Otherwise `write` raises a `Refusal`
with the cell as its box and your solved member as its subject.

- The cell is inside the assembly's bounds, which component messages call the Site bounds, and
  outside every protection.
- The captured block is natural, or is an earlier write of this structure that still matches
  the accepted record. Natural means the built-in rock and soil, the assembly's `extra_natural`
  blocks and the IDs you passed to `open`. A write of air also takes air. Any other write
  also takes air and vanilla vegetation, which includes logs and leaves that a builder
  placed. A cell that already holds exactly its target is accepted too, since the plan
  changes nothing there.
- The block can be restored from its block state. A captured block that holds data is always
  refused, and so is a vanilla target that can hold data.

A target may leave out properties, which then take the registry's defaults. The plan and the
game change some properties of a standing block, and a block still matches its record when only
those changed. They are the ways a block joins its neighbors, the snow on it, a leaf's distance
from a log, redstone power, and whether a door or gate is open. A rail that was laid another
way does not match.

`finish` stops when the structure would place only one block of a door or another two-block
block, or would cover only one block of a standing plant. When the structure uncovers one block
of a plant and still covers the other, the cell becomes air, and the plant comes back once both
are uncovered.

The history owes that cell its half of the plant, and its
[claim](#claim-the-cells-a-structure-holds) says so. An earthwork may fill the cell. Your next
solve leaves the ground there, and a write of yours over it still has the plant as the original.
Natural here means what it means for a write, so dirt or stone that somebody places in the cell by
hand is no longer noticed. Any other block there stops the solve while you still cover the other
half, as it does at a cell you write: `This block changed since the Saved solution was accepted.`
That includes what an earthwork can put there besides ground, which is the water of a water body
and the plants and trees of replanting. Roll back the plan that put it there. A second structure
that you draw into the empty cell stops the earthwork that fits both, with `Two formations in
Landforms to fit claim this block with different originals`. Move it out of the cell.

Once ground fills the cell, a second structure that you draw there is still built, and the next
solve of the first one stops with `This block changed since the Saved solution was accepted.`
Moving the second structure away does not clear that on its own: move it, break its block by hand
and put the fill's block back in its place. Do not leave the cell empty, which stops the second
structure and the earthwork too. A structure that only clears a filled cell, such as the headroom
of a passage, can end in the conflict over different originals, and moving it out does not clear
that on its own either. Move it out, put the ground block back by hand, then solve the structures
and the earthwork. The plant is then lost.

A door is no plant: its uncovered half stays a write of air, and ground there stops the solve.

Where ground fills the cell and everything lets go, the plant comes back whole, unless an
earthwork saved air for one half. It does that where another block stands in the other cell and no
claim names the plant there, as when somebody's dirt fills the freed cell before the earthwork
first writes at the half that is left. The plant is then lost and the ground stays. It is lost as
well where the earthwork had already written in one of its two cells before the plant grew there.
Solve a structure before the earthwork that fits it. `ae solve` and Studio can solve the earthwork
alone, and it then reads the structure's old claims: it may stop at a plant half as unsupported,
which solving the structure clears. Once the structure has let the plant go, it can also put back
one half alone, and each plan then leaves the earthwork out with `lone_half` (`AE5001`), while it
still applies what the structures change. Set both halves of the plant back where it stood, by hand,
then solve the structure and the earthwork.

A leaf is not put back while nothing would hold it, as after the tree under it was felled: the
game would let it decay, and the Engine refuses a plan that writes it. Snow or a plant on it,
and a vine or glow lichen that holds on to nothing else, wait with it. The plan leaves those
cells empty, their claims [owe them](#claim-the-cells-a-structure-holds) the saved blocks and
the history keeps those. The first solve
that finds a log, wood or stem within six steps through leaves puts the leaf back, whether that
block stands in the world, is put back by the same solve or is written by the structure. An
empty cell stays in the history until then. Any other block that comes into it is left alone,
natural ground included, and a write of yours over that block makes it the cell's original.
Half of a two-block plant that is owed with no half covered waits the same way, except that a
write over natural ground keeps the plant as the original.

Such a block goes back all the same where air in its place would strand something that stands
now: a leaf that the structure's log there holds, a vine or glow lichen that clings to the
structure's block, or a plant or snow that stands on it or hangs from it. The Engine refuses a
plan that strands one. It may refuse the leaf that goes back too, unless another element of the
assembly puts a log back in the same plan.

A plant, snow or vine that waited comes back only onto a block that it stood on. Where another
block has taken the cell of the leaf under it, such as another structure's, it stays owed until
the leaf is back. Once you accept a solve that plans it back, it is no longer owed,
[whether or not you apply that plan](#changes-that-stay-refused).

The same applies to a plant, snow or vine whose ground is taken again after the structure gave it
back, as when a road is made narrower and the earthwork cuts the ground it gave back and the plant
on it in one plan. The next solve of the structure leaves the cell empty and owes it the plant,
which comes back once the block it stood on is there, or another soil where it stood on soil. Air is never read as leave to put the
ground back.

Where a leaf would replace a block of the structure, no captured block holds it and the capture
misses one that could, `finish` stops at the missing block, since the Engine counts it as no
log. Capture that block and solve again.

A dropped design gets the leaf back with its tree where the earthwork that felled the tree has
the leaf in its own saved ground. Where a leaf, vine or snow is owed when an earthwork first
covers its cell, the earthwork [saves air for it](#claim-the-cells-a-structure-holds). Unless
you move the earthwork off the cell before the structure lets go, the cell stays empty, and what
the structure puts back on or beyond it can then [stay refused](#changes-that-stay-refused).
Over a tree that somebody else felled, the cell stays empty.

Each solve sees only what it removes itself. Where the log is still under another element's
block when a leaf is judged, as when both are dropped in one round, the leaf stays air. Apply
the plan, solve again, and it comes back. It does not where the structure wrote a log
of its own into a cell that the earthwork had felled: the structure saved air there, so it sees
no log to come.

A solver cannot ask which values a property takes, or whether a modded block can hold data. A
target that is wrong in either way passes the solve and the plan refuses it. The Engine then
refuses the next solve for the same reason, so put back the solution and the store that you had
before that solve.

`finish` returns what your lowerer needs. Each written cell has one source guard, which names
the block the solve captured there. Emit the write as a `Form.GuardedSolid` over that block ID
alone, or a `Form.Removal` for air, so your engine part holds no list of natural blocks. Each
restoration names a cell the new design no longer writes. Put its `original` over its
`predecessor` the same way. A cell that already shows its original is released instead.

The store binds to your payload by digest and to the height of the assembly's bounds. Keep the two
together: a solve that finds only one of them, or two that do not match, stops unless the
payload [is damaged](#when-your-payload-cannot-be-read). Every solve
must write the whole structure, since a tracked cell that it leaves out is restored. If both
files are deleted while the structure stands, the original ground is lost: the next solve takes
the structure's own blocks for it, or stops at one that is not at its target.

`originalBlock` reads the block at a cell from before the structure wrote there, for a
solver that surveys under its own work. The solution goes stale when such a block
changes. `cutAllows`, `fillAllows`, `verifyPermission`, `verifyPredecessor` and
`requireGuard` run the separate checks without claiming a cell. The history does not
check that the blocks left in place stay supported.

The road fixture's [pier](../tests/road/authoring/src/main/java/fixture/road/authoring/Pier.java)
and its [lowerer](../tests/road/engine/src/main/java/fixture/road/PierLowerer.java) do this, and
`planTest` moves the pier in the real runtime.

#### Changes that stay refused

Some changes where trees stand end in a blocked plan, a refused solve or a plan that warns of
snow or a vine in the air, and solving again does not clear them. Do not apply a plan with such a
warning (`AE4091`): the plan is not blocked, though nothing holds the block. Go back to where the
change started:
[roll back](#move-or-remove-a-built-structure) any plan of it that you applied, and put back
every solved file and store from then. Then make the change in smaller steps, solving and
applying after each.

- Two structures let go of one tree in the same round. A vine or snow needs one of the leaves,
  while that leaf, or the one that holds it, waits for a log that only the other structure's
  solve puts back. The plan is blocked (`AE4161` or `AE4090`), or it puts the vine or snow over
  air and warns of it (`AE4091`). Change one structure and then the other. Where that order fails
  too, take them the other way round.
- An earthwork covered a cell while a structure owed it a leaf, vine or snow, and the structure
  then lets go. The earthwork keeps the cell empty, so what the structure puts back on or
  beyond it, another leaf as much as snow or a vine, has nothing to hold it (`SUPPORT: Engine
  stranded`, a blocked plan, or `AE4091` for snow or a vine). Move the earthwork off the cell
  first, then the structure. Where that is refused too, also roll back the plan that covered the
  cell.
- A leaf goes back at another distance from a log than the earthwork saved for it, after a
  tree beside it was felled or a log that a structure wrote has gone. The earthwork's solve
  says that the block changed since the solution was accepted. Move the earthwork off the leaf
  first, then change the structures one at a time, and where that order is refused, the other
  way round.
- A tree is felled, or its leaves decay, while a solved change is still waiting to be applied.
  The next solve says that a block changed. Where the change put owed snow back, later solves
  succeed instead and each plan puts the snow over air and warns of it (`AE4091`). For both, put
  back the solved files and stores from before the solve whose plan you never applied, and solve
  again.

#### When your payload cannot be read

Earthworks cannot tell what your payload holds, so your component has to judge it. Make your
lowerer refuse a payload of another type or version, or with an incomplete or wrong checksum,
with `new LoweringRefusal("stale_solution")`. The Engine runs no solver while a lowerer
refuses in other words. In your solver, open the history with `open`, except for a payload that
is incomplete or has a wrong checksum. Its digest means nothing, so open that history with
`openWithoutDigestCheck`, which takes the arguments of `open`.

```java
boolean damaged = element.has(SOLVED) && !checksumPasses(element.dataFile(SOLVED));
var history =
    damaged
        ? GroundHistory.openWithoutDigestCheck(problem, SOLVED, store, replaceable)
        : GroundHistory.open(problem, SOLVED, store, replaceable);
```

Here `checksumPasses` stands for your own check that the payload is all there and that its
checksum is right. A complete payload of a type or version that you do not know, as after a
downgrade, goes to `open`: the store beside it holds its digest, and a pair that does not match
must stop.

`openWithoutDigestCheck` loads the store without comparing the digest. It still stops when only
one of the two files exists, when the store is damaged or from a later version of Earthworks,
and at a block that does not fit its record, with the
[messages that an earthwork gets](#when-a-saved-file-cannot-be-read). Do not call it to get past
another stop of `open`. Nothing shows that the store came from the same solve as a damaged
payload, and a cell that an older store does not list is taken as never written. Whatever your
solver would have read from a payload that it cannot read counts as absent, so do not remove a
block that only the payload could show to be yours.

### Claim the cells a structure holds

A pier, wall or lining that an earthwork lists in `fits` builds blocks inside that
earthwork's ground. For the earthwork to be solved again once they stand, the structure's
formation has to claim them. A claim names a run of cells in one column, the block each cell
held before the structure was built, and whether the structure holds the cells, is giving
them back or owes them that block. Cells are given back when the structure has moved or shrunk
and no longer writes them, while its blocks still stand there. A cell is owed when the
structure has let it go and the plan leaves air there, while the structure still means to put
the block back, as for a leaf that nothing would hold, or for one half of a plant whose other
half it covers. Claims are new in 0.1.1.

The earthwork that fits the formation treats them as follows.

- It surveys a claimed cell as its original block, and an owed one as air. Half of a two-block
  plant such as tall grass is the exception, which it surveys as the plant even where it is owed.
  Where its own saved ground already has an original for the cell it uses that one, since the
  structure may have been solved over the earthwork's fill.
- It plans an owed cell as one given back that held air, or that held the half of a plant, and
  where it starts to track the cell it saves that too. So a leaf, a vine or snow that is owed when
  the earthwork first covers its cell is not put back while the earthwork still tracks the cell,
  also where a log would hold the leaf. The claim releases nothing that the saved ground already
  has. A claimed half that no longer stands in its cell is saved as air where the other cell does
  not have the matching half ([why](#keep-the-ground-under-a-dependents-structure)).
- At a cell being given back whose block it has in its own saved ground, and where that block
  is a leaf that decays without a log, a vine, glow lichen, a plant or snow, it keeps its record
  until the capture shows the block or no structure claims the cell, and neither writes nor
  restores the cell. A structure can come to owe such a block before its plan has run, and the
  earthwork then puts it back.
- It keeps its ordinary writes at held cells. Where the structure's blocks win them, the plan
  skips the earthwork's guarded writes once those blocks stand and reports `AE5008`.
- It lays no soil right under a held cell that the structure puts a block in. In the three cells
  below it, natural ground that the earthwork would not remove keeps its block, as far up as only
  ground lies between. The structure bears on that ground and finds the same when it is solved
  again. Sand, red sand and gravel are not kept where the cell below is opened, is a spill or
  holds no solid ground, since they would fall: the profile is laid there as anywhere else. Where
  soil that the earthwork laid earlier stands there in place of the first ground, the earthwork
  lays the soil of its new profile, not its earlier soil.
- A held cell that the structure only clears, keeps open or spills from bears on nothing, so the
  profile is laid under it as anywhere else. A cell that one formation clears and another holds
  is not cleared. Cells given back or owed bear on nothing either.
- A cell that the structure gives back or owes, under a held cell that bears on it, gets its
  first ground again. The structure's old block still stands there, so the earthwork writes the
  ground itself, and the next solve plans nothing there. This applies where the earthwork has the
  cell's first ground on record.
- At a cell being given back it guards its write against the block that stands there, even air
  or the block it writes, so the same plan replaces it with the earthwork's ground and the
  structure's restoration does not take the cell.
- It does not restore its own saved ground over a held cell, apart from the air that clears old
  water from a [spill](#let-water-leave-through-a-spill). At a cell being given back whose
  claim names another original than the saved one, it restores the saved one even where the
  cell already shows it, so that the structure's restoration does not take its place. Where the
  claim names the saved original, the structure's restoration puts that block back, so the
  earthwork plans none and drops the cell from its saved ground.
- Nor does it restore a part of a plant that could not stand while another part is in a held
  cell. Either half of a two-block plant such as tall grass waits for the other. In a column
  plant, what stands above a held cell of bamboo, cactus or sugar cane waits, and so does
  what hangs below a held cell of cave vines. A big dripleaf waits both ways, since its
  stems need the leaf above them and its leaf needs the stems below. A waiting cell becomes
  air and keeps its saved original, so the plant comes back whole once the structure goes.
  Nothing waits for a structure that is given back in the same solve. Only the plant itself
  is judged, so a plant whose soil or ceiling is in a held cell is put back against the
  structure's block. Where sugar cane, cactus or bamboo stood in the wall of a pond above
  the structure's cell, the air that waits there is a hole at the water, and the solve does
  not report it.
- A block that the support check would strand in a held cell, or directly on one, does not stop
  the solve. The structure's block will be there, and the plan checks support again with it.
- It stops at a claimed cell whose block stores data, unless the cell is outside every Area
  or inside a Keep box, and at a built block that nothing claims.

Suppose you accept a solve that restores a cell being given back, then remove the fit before
applying the plan. If the cell already shows its saved original, the next solve writes nothing
there and drops the cell from the saved ground. If it does not, and still holds the block that
the accepted solve saw there, the next solve restores it. The next solve does not restore a cell
that the accepted one had left to the structure's restoration. Without its claim a block still
standing there is read like any other, so a built one stops the solve.

A structure's blocks win only as `STRUCTURE` or `ENVELOPE` parts that are not air. A
`STRUCTURE` part is one of a role of class `BODY`, `SURFACE`, `OVERLAY`, `EDGE` or `FIXTURE`.
Firm earth outranks air in the plan, so the earthwork fills a cell that the structure holds
as air. A cell that the structure keeps clear needs [`keepOpen`](#keep-cells-open-for-a-passage-or-a-channel),
an `opening` or clearance in its formation, since a claim alone does not keep earth out of it.

A claim needs no column in the formation. In a column that no area covers, a claim has no
effect on a cell unless the earthwork's saved ground writes that cell. Properties that a
claim's original leaves out take the registry's defaults. Two claims that hold or give back one
cell must then name the same original, and a cell claimed both ways is held. In one formation
a claim that owes the cell names that original too, and the cell is held if either claim holds
it, or else owed. A claim of another formation that holds or gives back the cell counts instead
of one that owes it, whatever block that one names. Where the owed claim is half of a two-block
plant, the other must name that half too, or the earthwork stops as at two different originals.
Where two formations owe a cell different blocks, it is owed air.

A structure that keeps its ground in `GroundHistory` declares every claim at once, after
`finish`. Its formation solver opens the history, tells it the same cells as the solver that
places the blocks, removals that it notes included, and adds the claims to the formation that
it publishes. It returns no payload or store from that history.

```java
var history = GroundHistory.open(problem, SOLVED, store, List.of());
for (var block : design) {
  history.write(block.at(), block.state());
}
history.finish();
var formation = Formation.builder().column(x, z, topY, clearAbove);
history.addClaimsTo(formation);
```

A structure with another record of the ground calls `Formation.Builder.hold` for the cells
where it puts a block, `clear` for the cells that it holds as air, `giveBack` for the cells it
vacates and `owe` for those that it leaves empty while it owes them a block. `addClaimsTo` uses
`clear` for every write of air. A structure that publishes the claims of another formation again
has to carry `Claim.cleared` over, or its cleared cells are held like any other.

Restorations must be yielding. A cell given back is written twice in one plan: your
restoration puts the original there and the earthwork puts its ground. Emit each restoration
as an earth part with `Firmness.YIELDING`, since two firm earth parts with different blocks
conflict (`AE3004`). Only a part of an `EARTH` role has a firmness, so a structure whose
blocks are `BODY` parts needs an `EARTH` role for its restorations. The road fixture's
abutment does this in its
[lowerer](../tests/road/engine/src/main/java/fixture/road/PierLowerer.java) and its
[formation solver](../tests/road/authoring/src/main/java/fixture/road/authoring/Road.java).

Solve and accept the structure's blocks and formation, then the earthwork, then plan. After
the structure is built, the earthwork's solution is the same except for the Engine's
fingerprint of the fitted structure, which changes when the structure is solved against a new
capture.

### Seal the cells that hold water back

A quay, dam or headwall can stand in the bank or the bed of a
[water body](#water-bodies). Its formation says which of its cells hold the water, and an
earthwork that fits it counts them as bank and bed, whether they are built or still planned.
Sealing is new in 0.1.1.

```java
formation.hold(x, z, fromY, toY, original).seal(x, z, fromY, toY);
```

A sealed cell has to be held. `hold` and `seal` may come in either order, and
`GroundHistory.addClaimsTo` declares the holds of a structure that keeps its ground there.
It seals nothing, so call `seal` for the cells whose blocks hold water.

Earthworks cannot see the structure's blocks and does not check them. The structure's author
owes that every sealed cell gets a block that

- fills its whole cell,
- lets no water through it or into it,
- does not fall, and
- is not washed away, melted or changed by the water beside it.

Stone bricks qualify. Slabs, stairs, fences, waterlogged blocks, sand, gravel and concrete
powder do not. The blocks also have to be in the world when the water is, so place them in
the plan that places the water or in an earlier one. Without them nothing holds the water in.

A sealed cell counts only inside the earthwork's `areas`, and these are the places where it
counts.

- Beside the water, from the block above the bed to the water level. A bank ring may be made
  of ground, sealed cells or both.
- In the two cells under the water, for a dam or quay footing. A footing may stand higher
  than the ground, and then it needs sealed cells all the way down to the ground, since
  Earthworks fills no void under one. The earthwork writes the shore material into the
  sealed cells from the ground up to the bed, as it writes any held cell, and the
  structure's blocks win there.
- Under the sand or gravel of a bank, which may rest on it.

Water crosses only the faces of a cell, so a ring needs no corner cells, and a cell that is
diagonal to a gap does not close it. The rules for existing water read a sealed cell's
original block like any other, so a structure does not hide water that was there before it.

The solve stops at a sealed cell that a formation also keeps empty, in an opening or in the
clearance above a column, and at one where the water body would put water. An earthwork that
cuts or fills a sealed cell writes it as it writes any held cell, and the structure's blocks
win there. An earthwork otherwise stops rather than fill part of an existing cave, but it
writes a sealed cell in one, since the structure fills that cell.

If the structure accepts a formation without a sealed cell, the earthwork has to be solved
again. A held cell that is not sealed counts as its original block, so that solve stops only
where the original would not hold the water. Where a structure was cut into a whole bank, the
originals are ground, and the solve passes with or without its seals. A structure that puts a
fence, a slab or the like in a bank of water has to leave ground or a sealed cell behind it.

### Let water leave through a spill

The crest of a weir, or a lock gate that stands open, is a place where water is meant to leave a
[water body](#water-bodies). The structure's formation marks those cells as a spill. Spills are
new in 0.1.1.

```java
formation.hold(x, z, fromY, toY, original).spill(x, z, fromY, toY);
```

A spill cell has to be held, as a sealed cell does. A cell cannot be both sealed and a spill, and
the solve stops where one formation seals a cell that another marks as a spill.

The earthwork that fits the formation treats a spill cell as follows.

- Inside its `areas`, a source of a water body may stand beside it. Outside them it lets no
  water through, like any other gap.
- It counts it as neither bank nor bed. A spill in the bed or under it stops the solve, and so
  does one where the water body would put a source.
- It counts nothing as resting on it. Sand or gravel directly over a spill stops the solve, and
  so does a block that the support check finds standing on one. Where a shore is sand or gravel,
  the earthwork does not line the cell over a spill, and the ground there has to hold by itself.
- It never fills it. It writes no soil, shore or plant there, and a fill that would reach it
  stops the solve. It still cuts the cell where its grading does.
- It takes old water out, and leaves the water that the game would make again. The game makes a
  source of a cell that has sources on two of its four sides and a source or a solid block under
  it, so a gate one column wide between two pools on one level fills by itself. The earthwork
  treats such a cell as a dry one. It judges this from what stands once it is applied: the water
  of every body, natural water and any other source that it leaves. Seagrass, kelp, a bubble
  column and a waterlogged block hold a source too. A block under the cell
  counts as solid unless it is air, a fluid, a vine or a plant that water washes away, and a
  sealed cell counts before it is built. A spill under the cell counts as open, whatever stands
  in it now.
- Any other source in a spill is old water. It goes where this solve writes the cell, and where
  the saved ground has air for it. Where the saved ground has a block for it and the solve writes
  nothing there, the source stays, and the structure's author has to take it out. Water also
  stays where the earthwork may not write, under a Keep box, in a protection or outside its
  `areas`, and stops nothing there. A held cell that is not a spill keeps its source.
- It does not follow the water past the cell and checks nothing there.

The summary names each spill that a body's water stands beside, once for each body and formation,
as in `Water leaves canal at a spill of weir, at 5 64 4.`

The earthwork solves again while the water runs, as below an open lock gate or a weir. Flowing
water, which is any water that is no source, in a cell that the earthwork left empty counts as the
earthwork's own result when its path leads back to a spill. So does such water in a cell that was
empty when the last solve you accepted read it, whether or not you have applied that solve's plan.
A path goes from a cell to the water above it, or to water beside it that stands higher in its
cell, where a source and falling water fill a whole one. It may pass through cells that the
earthwork did not write, as far as the capture holds them. The spills are those of the structures
in this earthwork's `fits`.

The solve reads such a cell as air. It writes nothing there unless the new design does, in which
case the plan replaces the water, and a design that drops the cell puts the first ground back over
it. A plan also takes the water from a cell that a structure is giving back. The Engine checks
every cell again when it writes, so a plan over water that is still moving can be refused.
Stopping the water before you solve and plan avoids that.

A source in such a cell stops the solve, and so does flowing water that no path leads from to a
spill. Seagrass, kelp, a bubble column and a waterlogged block hold a source, so a path ends at one
that is not in a spill cell. This is new in 0.1.3.

The structure's author owes that

- every spill cell is left open,
- the water that leaves is contained, and
- every cell inside the earthwork's `areas` that the water reaches and that the earthwork does
  not empty itself is held and marked as a spill, as the spill cells are. So is a cell where the
  game makes a source of that water. An earthwork reads a claimed cell as its original block.
  Without the claim, water flowing there can stop the next solve. Without the spill mark, a
  source that forms there stays after the water changes.

`GroundHistory` does not accept water in a cell that it wrote, whatever feeds it. A structure
that digs a spill and keeps that ground there cannot be solved again while water flows through
it.

To take a weir or a lock away, take the water out first.

1. Remove the water bodies from `fits` and keep the structure with its claims. Solve, accept and
   apply the earthwork, and let the water over the spills run out.
2. Remove the structure, then solve and apply the earthwork again.

Removing both at once stops the solve at the water that is still in the claimed cells.

### Keep cells open for a passage or a channel

A tunnel's passage and an aqueduct's trough must hold no ground, whatever the earthwork over or
beside them builds. The structure's formation marks those cells as kept open.

```java
formation.hold(x, z, fromY, toY, original).keepOpen(x, z, fromY, toY);
```

A kept cell has to be held, as a sealed cell does. It needs no column, so the structure states no
height to use this, and one column takes any number of runs. A cell cannot be both sealed and kept
open, in one formation or across two. A cell that is both kept open and a spill is a spill.

The earthwork that fits the formation treats a kept cell as follows.

- It puts nothing into it, neither fill nor the soil it lays under its surface, and it does not
  clear it, not even for a cut or an opening. The structure writes its own air or water there.
- Its surface must not be in a kept cell, or lie directly on one. A block that the structure holds
  between the two is enough, such as a tunnel's lining. The solve stops otherwise, names the
  structure and the cell, and asks you to change the height or move the structure. A passage may
  come out through ground that stays as surveyed, inside an Area too. Where a structure gives such a
  column a height, as a face does, the passage may lie directly under the surface but may not take
  it. A surface below all the kept cells needs nothing.
- Sand or gravel may not end up directly over a kept cell, and no block that the support check
  finds standing on one. Where the structure has a block in the cell above, that block goes there. A
  cell above that it only clears is no such block.
- It counts the cell as neither bank nor bed, and never puts water in it. Water that would touch it
  stops the solve, as at any gap in a bank. A [spill](#let-water-leave-through-a-spill) lets water
  leave, and a kept cell does not.

A kept cell is held, so [its fitted height gives way](#two-structures-at-one-column) to a higher
one as for any other block. It bears on nothing itself, so
[the ground below it](#claim-the-cells-a-structure-holds) takes the soil profile, unless the
structure holds a block within three cells above that ground, such as the lining over a low passage.

Soil that the earthwork laid in a cell before it was kept open is left to the structure's plan to
clear. The earthwork keeps the original ground on record and puts nothing back while the claim
stands. When the structure goes, it gives its cells back as for any
[move or removal](#move-or-remove-a-built-structure), and the earthwork lays its own ground there
or restores the original.

The structure's author owes that every kept cell gets the air or the water that the design says it
holds, and that the structure's blocks around the cells hold back what they have to.
`GroundHistory.addClaimsTo` keeps no cell open, so call `keepOpen` for those. Clearing a cell
with `clear` does not keep earth out of it. A claim has no effect
outside the `areas`, except at a cell that the earthwork's saved ground writes.

A formation that keeps a cell open or clears one has file version 4, so an older Earthworks refuses
it. Where a kept cell lies in an earthwork's cut or fill, the earthwork's solution has [payload
version 9](#saved-formats-and-recovery). The road fixture's
[tunnel](../tests/road/authoring/src/main/java/fixture/road/authoring/Road.java) marks its passage
this way, and `planTest` builds, moves and removes it in the real runtime.

### Move or remove a built structure

After a plan, solve the structure and the earthwork again as before. `GroundHistory.open`
judges each cell that the accepted solution only gave back by the block there:

- At the block the accepted solve saw, it is given back again, as after a plan applied in
  part or not at all.
- At its original, or other air or natural ground, it leaves the history.
- At any other block, its record waits for a later solve. A write there is that of a new
  cell, so dropping the cell again puts that block back.

A cell left empty for a
[leaf that nothing would hold](#keep-the-ground-under-a-dependents-structure) is the
exception. It stays while it shows air, and natural ground makes it wait like any other
block. So is a cell left empty for one half of a two-block plant, except that
[some blocks there stop the solve](#keep-the-ground-under-a-dependents-structure).

So an old block that changes before you apply, such as copper that oxidizes, is not
removed, though an earthwork that fits the structure stops at it as at any unclaimed built
block. A hole that a player digs there stays unless an earthwork fills it. Another
structure's natural block there reads as ground, and its log is taken as the original if
this one draws over it, so either can outlast both structures. Apply only a plan made
after the last solve you accepted, since an older plan's blocks can stay for good in cells
that the newer solution gives back.

A changed block at a cell the accepted solution writes still stops the solve. A write of the
original over the structure's own block, such as dirt over bricks, is judged as a cell given
back.

Earthworks 0.1.1 recorded the air for one half of a plant as a write. Where ground fills such a
cell before you have solved the structure again with 0.1.2, the solve still stops.
Roll back the plan that put the ground there, then solve the structure before you apply it
again.

Where the ground put on a vacated cell is the block the structure had there, air included,
the structure keeps giving the cell back, and puts its original there if the earthwork
later stops covering it, even fill since removed. A moved structure has no way out. For a
removed one, take it out of `fits` and delete its element, solved files and store once
every stage of the removal plan is applied. Rolling that plan back then needs those files,
even if it is the newest.

Otherwise `ae rollback` of the newest plan needs nothing more if you have accepted no
solve since. After a later solve, also put back every solved file and store from when you
made that plan. With the newer files, old blocks stay for good at cells the history has
let go and can stay at cells that wait, and a solve can stop at a block the plan had
changed in a cell the newer solution writes.

### Clear trees and plants for a dependent's structure

A structure that needs room can take the vegetation in it by the rules that an earthwork
follows in an [opening](#landscape-work).
[`VegetationClearing.plan`](../authoring/src/main/java/earthworks/authoring/VegetationClearing.java)
takes the problem and the cells that have to be free of vegetation. It returns each block to
remove with the state that the solve captured there. These exports are new in 0.1.1.

```java
try {
  var clears = VegetationClearing.plan(problem, room);
  var payload = encode(clears);
  return new Solution(SOLVED, payload, summary, List.of());
} catch (Refusal refused) {
  return refused.at(new StopSubject(element.name(), ROOM)).stopped();
}
```

Here `encode` stands for your own payload format, and `ROOM` for the member that holds the
room. In your lowerer, emit each clear as a `Form.Removal` of its cell over its captured
block ID, so that a block that changed after the solve is left alone.

- A tree is the logs of one kind that touch face to face, with the leaves and vines nearest to
  them. A tree with a log, leaf or vine in one of your cells is felled, so some of its blocks
  lie outside your cells. A tree whose crown only hangs above or beside them stays.
- A tree also takes in logs that touch it only over an edge or a corner, where
  [its kind grows on a slant](#trunks-that-grow-on-a-slant).
- Leaves that a standing tree holds up stay. The solve stops if one of them is in your cells,
  and names it and the trunk that holds it, unless you
  [ask for the crown to be cut](#cut-the-crowns-of-standing-trees).
- A plant in your cells goes whole: both halves of a two-block plant, or the whole column of
  bamboo, cactus, sugar cane, cave vines or a big dripleaf with its stem.
- Every other block in your cells is left to you. That includes the blocks that the assembly counts
  as natural ground, plants that `extra_natural` lists among them.
- Only the vegetation of Minecraft 1.20.1 is known. A modded tree or plant is left to you like
  any other block.

The solve stops, with a `Refusal` at the block concerned, when some vegetation in your cells
cannot be taken:

- its tree reaches past the Site bounds or more than 36 columns from your cells, has more than
  2500 blocks, or has a block more than 24 columns from the cells of yours that it stands in
- its tree stands against a block that can hold data
- it is a leaf or vine whose trunk is not there
- felling would leave leaves that stay with no log: a vine joins them to a tree that stays, or
  what held them up did so through leaves that are felled. The stop is at such a leaf. A leaf
  marked persistent stops nothing
- it or its tree has a block in a protection
- a block to take holds water, or can be waterlogged and has water, lava, ice, kelp or
  seagrass against it
- one of your cells is outside the Site bounds

Water stops nothing else. A log, or a plant that cannot hold water, is taken where water
touches it, and the water can then flow into its cell. If that matters to your structure, look
for water and lava beside and above each removal in `problem.world()`. Reading the block there
with `blockState` makes it an input of your solve.

Built logs and leaves are read as trees, a cabin or a hedge included. A log wall in your
cells is felled like a trunk, and a hedge that touches a tree is felled with it. A world shields
what others built with a `protection`, and the solve then stops there instead. A structure that
has built logs, leaves or vines of its own passes a test for them as a third argument. A cell
for which the test answers true is read as air. The check for a last log still counts your
blocks, so a leaf that one of them holds stops nothing. Where you take that block away too,
`Problem.stranded` names the leaf. With a
[ground history](#keep-the-ground-under-a-dependents-structure), a block of vegetation is yours
where the captured block differs from the original:

```java
Predicate<Position> own =
    at -> {
      String now = capturedBlock(problem, at);
      return NaturalGround.vegetation().contains(now) && !history.originalBlock(at).equals(now);
    };
var clears = VegetationClearing.plan(problem, room, own);
```

Here `capturedBlock` stands for a call to `problem.world().block` at the cell. `originalBlock`
makes each cell that it reads an input of the solve, so ask it about vegetation alone. A log
that you placed where a log stood reads as the tree's.

The export does not check support. Snow on a felled crown, or a plant that hangs under it,
would be left on nothing, and the Engine then refuses the plan. Ask `Problem.stranded` about
your whole edit. Add the plants that it names, those in `VanillaTraits.foliage()`, to your
cells and plan the clearing again. Stop on anything else: a log, leaf or vine added to your
cells fells the tree that it belongs to, and then what that tree held up is stranded in turn.
[Where you cut crowns](#cut-the-crowns-of-standing-trees), add the leaves and vines that it
names too, since adding one then fells nothing. A persistent leaf still stops the solve there,
since `CUT` does not remove one from your cells.
The road fixture's
[clearance](../tests/road/authoring/src/main/java/fixture/road/authoring/Clearance.java) does this
for its removals.

A structure that also places blocks leaves out the clears at the cells it writes, since its
write replaces what stands there. `GroundHistory` knows nothing of the clears until you tell
it:

- Call `history.noteRemoval(clear.cell())` for each clear before `finish`. The history can put
  back a leaf in the same solve that your clearing takes the log which held it. Told of the
  clear, it gives that cell air. Not told, it puts the leaf back and the Engine refuses the
  plan. The call records nothing else, and the history does not restore a cleared block.
- Moving your structure does not bring a felled tree back. Where you wrote a block over a log
  or leaf, the history puts that one block back. A leaf that
  [nothing would hold](#keep-the-ground-under-a-dependents-structure) waits.
- The block that the history puts back can land in a cell that has to stay clear. On every
  solve, where `originalBlock` at such a cell is vegetation and differs from the captured block,
  write air there through the history. That holds while your block stands in the cell, and
  after the air has been applied.
- A write over one half of a two-block plant stops at `finish`, although the clearing takes the
  other half. To allow it, pass the plant's ID to `open` and write air at the other half.

#### Trunks that grow on a slant

The game grows the trunks or branches of acacia, dark oak, jungle, mangrove and oak trees in
steps that can touch over an edge or a corner alone. Earthworks and `VegetationClearing`
follow those steps, so a tree that stands by itself is felled whole from its foot or from a
limb, with the exceptions below.

Logs of one of these kinds that touch face to face make a group. A group with a log on
something solid, ice included, stands by itself, so two trunks that stand corner to corner stay
two trees. A mangrove's log also stands where roots are below it, straight or at a slant, since
the game can start the trunk over air. Any other group is a limb. It joins the standing group
that leads to it by steps that go up or stay level, where all of this holds:

- No block that someone built touches the limb face to face, and neither does a log of another
  kind, rock or soil. Leaves, vines and plants do not count, nor do cocoa pods, bee nests,
  mushroom blocks, moss blocks and mangrove roots, which grow by trees.
- A leaf of its kind that is not marked persistent is beside the limb, or beside a limb further
  along.
- The standing group looks like a trunk: what it rests on spans at most two columns each way,
  or it is a mangrove on its roots, and no built block and no log of another kind touches it.
  The walls of a log cabin and the frame of a log house rest on more.
- No other standing group leads to the limb. Taking it could take a part of the neighbor.

Cherry branches run face to face, and birch and spruce trunks stand upright, so those kinds
are read by faces alone.

In a case of doubt a log stays. So parts of some trees are left standing: a limb that rests on
a hillside, or has rock, soil, a torch, a lantern or a fence against it; a limb with no leaf of
its own kind; and a limb that two trunks lead to, which is common in a dense wood. The rules
also take logs that you may not expect:

- A group that rests on nothing, over an edge or a corner from the trunk, with a grown leaf
  beside it and nothing against it that would hold it: logs that a player hung in a crown, or
  bare logs that lie on water, such as a raft or a landing stage. All of the group goes,
  however far it runs.
- A limb that an earlier felling left in the air, over a corner from a living tree of its kind,
  reads as that tree's, so clearing the limb fells the living tree.
- A stair of single logs, each one up and one over, with a grown leaf beside its top step, has
  the shape of a leaning trunk, so clearing one step takes all of it.
- In a dense wood, a limb of a neighbor that the neighbor's own trunk does not lead to.
- Whatever touches face to face goes together, as it did before. What is added against a tree
  that an earthwork has felled is the exception
  ([Re-solve from saved ground](#re-solve-from-saved-ground)).

An earthwork reads the state of a leaf beside each limb, also of a tree that it leaves
standing, so cutting such a leaf makes its solution stale.

#### Cut the crowns of standing trees

Where crowns touch, most rooms have a leaf in them that a tree outside holds up. To cut such
leaves out and leave their trees standing, pass `VegetationClearing.Crowns.CUT` as a fourth
argument. The third is your test for your own blocks, which is `_ -> false` for a structure
without any. `Crowns.KEEP` is what the other two methods do.

```java
var clears =
    VegetationClearing.plan(problem, room, _ -> false, VegetationClearing.Crowns.CUT);
```

With `CUT`, these rules change:

- Only a tree with a log in your cells is felled, whole as before. A tree with only leaves or
  vines there stays, and those leaves and vines are removed. The checks on a tree, such as its
  size and reach, are for the felled ones alone.
- A leaf that the removals leave with no log within six steps would decay in the game, so it
  goes too, outside your cells as well, with its captured state like any other. That includes
  the leaves that felling would leave with no log, where `KEEP` stops. Outside your cells, a
  leaf that no log held before stays, and so does a persistent one, which never decays.
- Vines go where felling takes them, with their tree, and from your cells. A vine of a tree
  that stays is left outside your cells even where the leaf that it hangs on is cut, as is a
  leaf that no log held before. So ask `Problem.stranded` about your whole edit, and add a
  leaf or vine that it names to your cells. A persistent leaf there stops the solve, since
  `CUT` does not remove one from your cells.

Such a cut has these limits:

- Each leaf that it strands is at most six steps from another removed block, and removing it
  strands no further leaf. A cut therefore ends at most six columns past the 24 of felling.
- The solve still stops at a leaf or vine that may not be removed: one in a protection,
  outside the Site bounds, holding or touching water, with no trunk found, or persistent in
  your cells. A persistent leaf of a felled tree goes with it, as before, unless a standing
  tree holds it.
- It stops where the ground capture misses a block that could be such a leaf, or the log that
  holds one.
- Where a standing tree holds the leaves of a stop, the reason names their position and that
  of its trunk, at the lowest log. Of several trunks it names the one the fewest leaf steps
  away, and then the first by X, then Z, then Y.
- A cut does not look for blocks that can hold data beside the leaves, as felling does. A
  block that would be left on nothing is for `Problem.stranded` to name.

The tree that stays keeps a hole. The game does not grow the leaves back, and `GroundHistory`
keeps no record of the cut, so moving or removing your structure, or solving again without
`CUT`, leaves the hole there. To close it, run `ae rollback` on the plan that removed the
leaves, which takes back the rest of that plan too. After a later solve, first put back the
solved files and stores from when you made that plan.

#### When an earthwork wants the same tree

An earthwork of the same assembly and your structure can both take one tree. Neither solver knows
what the other removes.

- Solved while the tree stands, the two plan together, and the removals of one block count once.
- After that plan is applied, both solutions are stale. Run `ae solve --assembly <name> --stale`,
  which solves both. Your clearing returns nothing for a tree that is gone.
- The earthwork keeps what it cleared in its saved ground, and puts it back once it no longer
  needs the space, into your cells too. Your solution is not stale for that if it cleared
  nothing there, so solve your structure again after such a plan.
- A tree that only your structure removed, before the earthwork was ever solved, is in no
  saved ground. The earthwork cannot put it back.
- An earthwork with `replant = match` can plant into your room, and your removals do not take
  that out. The Engine ranks them below the earthwork's firm earth and drops them without a
  finding, apart from `AE5007` where your element then writes nothing at all. Keep that
  earthwork out of the room with `replant = none`, or with a formation in its `fits` whose
  columns and clearance cover the room. Such a formation also fits the ground to its columns'
  heights.

The plan can block where the two fell different trees whose leaves hold each other up. Each
solve keeps the leaves that the other's tree supports, and together they leave those leaves
with no log, which the Engine reports as `AE4161` and `AE4090`. Solve and apply the earthwork
first, then solve your structure. Where that earthwork replants, keep it out of the room as
above.

#### What makes your solve stale

`plan` records as inputs of your solve the blocks that it returns, the cells that bound a column
plant that it takes and, for every block other than air that touches a tree that it reads,
whether that block holds data. A chest that takes the place of such a block makes your solve
stale, and one placed into the air beside a tree does not. A persistent leaf that the clearing
leaves with no log is an input too, its stored distance included, and with `Crowns.CUT` so is
every other leaf near the removals that no log holds afterwards. So is a leaf that shows a limb
of a [slanting trunk](#trunks-that-grow-on-a-slant) to have grown. Most other cells that it reads
are not recorded. A tree that grows into your room later, or water that arrives beside a leaf,
leaves your solution as it was until you solve it again.

### Ask what counts as natural ground

[`NaturalGround`](../authoring/src/main/java/earthworks/authoring/NaturalGround.java) is the
definition of natural ground that Earthworks uses, so that a footing or bore rule needs no
table of its own. `NaturalGround.read(problem).kindOf(state)` gives one of four kinds.

| Kind | Blocks |
| --- | --- |
| `ROCK` | The built-in rock and ore, and any other block that the assembly's `extra_natural` lists |
| `SOIL` | Grass block, the dirts, podzol, mycelium, gravel, the sands, clay and mud |
| `VEGETATION` | Vanilla logs, leaves, vines and plants |
| `NONE` | Everything else, such as air, water and built blocks |

Add your own rules on top. A footing that soil and paving cannot bear asks for `ROCK` and
checks its own list. A block of kind `ROCK` that `NaturalGround.rock()` does not hold is one
that `extra_natural` added.

`NaturalGround.rock()`, `soil()` and `vegetation()` give the built-in tables, and
[`VanillaTraits`](../authoring/src/main/java/earthworks/authoring/VanillaTraits.java) gives the
logs, leaves, plants, waterloggable blocks, block entities and the default properties of
terrain. The trees that an earthwork plants are made of `logs()` and `leaves()`. The tables hold
full IDs, such as `minecraft:stone`, in alphabetical order, and need no solve, so a dependent's
tests can read them. They are those of Minecraft 1.20.1, which `VanillaTraits.gameVersion()`
returns. The plants also list `minecraft:short_grass`, the name that later versions give
`minecraft:grass`.

### Compatibility

The public API is the exported package `earthworks.authoring`. Below 1.0, a patch release
only adds to it and a minor release may break it. A break is any of the following.

- Removing a public type or member, or changing its signature.
- Narrowing what a public method accepts.
- Changing the bytes a public writer produces for the same input.

A change to solver results or to package-private code does not break the API. The release
notes record it.

### Check the installed version

The version in your compile coordinate is the minimum your component needs. State it in your
`component.json` beside `requires`, and `ae` refuses a world that locks an older Earthworks
before any extension code runs.

```json
"requires": ["earthworks"],
"minimumVersions": {"earthworks": "0.1.9"}
```

`ae` reads the installed version from `Implementation-Version` in the component's
`META-INF/MANIFEST.MF`. To look it up yourself, take the component's digest from `world.lock`,
which locates the jar. Run this from the world's folder.

```sh
digest=$(python3 -c 'import json; print(json.load(open("world.lock"))["components"]["earthworks"][7:])')
unzip -p ".ae-world/components/$digest.jar" META-INF/MANIFEST.MF
```

One command replaces the locked Earthworks with a newer one.

```sh
"$AE_RUNTIME/ae" component add --replace --file earthworks.jar
```

Below 1.0, a component compiled against 0.1.0 should accept a 0.1 patch at or above it
and refuse other minor versions. `minimumVersions` sets only the lower limit.

## Convert a site first

`ae` works with worlds from 0.6.0 on. In a site made for `ae` 0.5, which has a `site.ae` beside its
designs, it refuses every other command. Convert the site before you follow the rest of this
reference.

Before you convert, use the `ae` and Studio that you used for the site to finish or recover
any pending operation, and close both. If the site still has an
[old-format store](#old-format-saved-ground) at `.ae/stores/earthworks`, deal with it now.
Then back up the folder and run the preview from it. Replace `bay` with the name you want for
the assembly, here and in the commands below.

```sh
"$AE_RUNTIME/ae" world convert --assembly bay --preview
```

The preview writes nothing. It lists what will move and ends with the command that confirms
it, which has this form.

```sh
"$AE_RUNTIME/ae" world convert --assembly bay --confirm "sha256:$fingerprint"
```

Conversion changes no block. The designs and `data/` move into `bay/`, `ae.lock` becomes
`world.lock` and the receipts move to `.ae-world/history/entries/`.
`ae world undo-conversion --preview` shows how to go back, which works until the world's
files first change.

## Solve against captured ground

A world has `world.ae` and `world.lock` at the top and a folder for each assembly, which
holds its `assembly.ae`, its designs and its `data/`. Paths such as `data/solved/` in this
reference are in the assembly's folder. `ae solve` and `ae plan` work on one assembly, named
with `--assembly`, even when the world has only one.

Run the following from the world's folder with `AE_RUNTIME` set to the Engine installation
and `snapshot` and `registry` set to the IDs of the world's stored captures. The design
`grade` is in the assembly `bay`.

```sh
"$AE_RUNTIME/ae" solve --assembly bay grade --component earthworks --solver earthwork \
  --snapshot "$snapshot" --registry "$registry"
```

The job proposes a saved solution and its companion saved ground. Acceptance replaces
the pair and leaves the design and world as they were. A refusal reports the reason and
an inclusive box. The solver checks the resulting columns and material layers against
the pads, fitted formations, landforms, terraces, water and grade constraints.

A new earthwork is out of date until you solve it and accept the proposal. Until then `ae plan`
stops with `needs_solve` and reports `AE3005` with cause `absent` for it, so no part of the
assembly can be planned. `ae solve --assembly <name> --stale` picks it up with everything else
that is out of date and saves the results as one review set. `ae solve --assembly <name>
<element>` solves it alone, also while other elements are out of date.

Any earthwork that stops refuses the whole set, and the others get no proposal. Fix what its stop
names and run the set again, or take a new earthwork's design out of the assembly until the others are
solved. An earthwork that fits an element with no saved formation, which the set does not solve,
stops in this way, so solve that element and accept it first.

In Studio, select a tool from the Earthworks tool rail and draw in the view. Press
Enter to finish in one undo step or Esc to cancel. In the command palette, choose
**Landform line** for a ridge or valley and **Water body channel** for a channel.
When redrawing with **Corner radii**, draw one inner corner per entry or remove the
list before redrawing and set the new radii afterward. A landform or water body drawn
while an earthwork is selected is added to that earthwork's `fits` in the same undo
step, and the Inspector says so when Studio can't add it. Select an earthwork before
drawing a pad, terrace, smoothing area or keep area. **Section** compares intact and
solved ground in Profile. The Inspector shows whether the selected earthwork needs a
solve. Choose **Solve** there or in the toolbar. Studio shows what will run and waits for you
to start it, unless you turned that preview off. Then review the proposal.

Within one earthwork, a cell covered by several areas is reported against the first
covering box in declaration order. Work boxes of different earthworks must be
disjoint. The solver reports shared cells and the peer's member path. Donor boxes
can overlap another earthwork's work area.

### Publish a formation from another component

Run `./gradlew planTest` with the pinned runtime to compile, package, install, solve and
plan this example in a temporary copy of the offline fixture. The pinned Engine loads
the resulting jar and checks that the fit needs an accepted formation and that the plan
raises `[7, -60, 7]`.

The data-only `grade_markers` component publishes one fixed top-solid Y per station
through a solved data-file member named `formation`.

- [Component descriptor](../fixtures/grade-markers/component.json) selects the published API
  versions and requires `earthworks` for its exported authoring package.
- [MarkerKind.java](../fixtures/grade-markers/engine/src/main/java/markers/MarkerKind.java)
  declares the XYZ stations and the solved member.
- [MarkerAuthor.java](../fixtures/grade-markers/authoring/src/main/java/markers/authoring/MarkerAuthor.java)
  proposes the formation with zero clearance above each station.

Compile `MarkerKind` against `org.assemblyengine:extension-api:0.5.34`. Compile
`MarkerAuthor` against that same jar, `org.assemblyengine:authoring-api:0.2.21` and
`org.assemblyengine:earthworks-authoring:0.1.0`. `planTest` compiles it against the version
this checkout builds instead. It takes that jar from the
[staging repository](#publish-a-release) and refuses it unless it matches the authoring
jar inside the installed component. In Gradle, use nontransitive `compileOnly`
dependencies so the engine and authoring parts each compile against the declared API
versions. Package the descriptor as `component.json` alongside `markers/MarkerKind.class`
in the component jar.
Put `markers/authoring/MarkerAuthor.class` in its nested
`META-INF/assembly/authoring.jar`. The solver uses
`Formation.builder().column(x, z, topY, clearAbove)` and writes the bytes with
`Formation.Builder.writeTo(OutputStream)`. Return those bytes as a `Solution` so the
host can review and accept them.

To try it with your own component jar, install it in a fresh world backed by the fixture's
flat stone-backed capture. The world should already have Earthworks and its physics pack
in the lock. Add `grade_markers` to `uses` in `world.ae`, then write
`grade_marker marker { stations = [[7, -60, 7]] }` in `bay/marker.ae`.

```sh
"$AE_RUNTIME/ae" component add --file grade_markers.jar
"$AE_RUNTIME/ae" solve --assembly bay marker --component grade_markers --solver publish \
  --snapshot "$snapshot" --registry "$registry"
```

Review and accept the proposal through the authoring host. Earthworks reads the resulting
`data/solved/marker.formation` when it resolves `fits = [marker]`. To reproduce the
fixture grade, put the following in `bay/grade.ae`, then solve and accept `grade` using
the same captures.

```
earthwork grade {
  areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
  cut_slope = 1
  fill_slope = 1
  replant = none
  fits = [marker]
}
```

An unaccepted or unreadable formation stops the earthwork solve at the corresponding
`fits` row. The [fixture check](../tests/fixture.py) exercises both cases and loads the
[road fixture](../tests/road/). It also installs a copy of that fixture declared at extension API
0.5.11 and authoring API 0.2.0, because the pinned Engine loads a component that declares an
earlier patch of either API. The road fixture also holds the structure that
[checks radii, stops and reads settings](#check-radii-stop-and-read-settings).

### Two structures at one column

A structure in `fits` states the height that the ground has to have in each of its columns, and
two of them can disagree. The usual case is a footing that passes under the edge of a road: the
road asks for the ground under its deck, and the wall, which only passes below, for the ground
that it found there.

One height then counts, the one that keeps the buried structure covered. A structure's height for
a column counts as not given when all of the following hold.

- It holds blocks in that column, and all of them are below the height that the other one states.
- The other one could not give way in turn: it holds a block at or above the first one's height,
  holds none there, or asks for clear blocks.
- It asks for no clear blocks above its own height there.
- Neither one has an opening, a sealing cell or a spill in the column. A
  [cell kept open](#keep-cells-open-for-a-passage-or-a-channel) does not count here.

The faces it asked for in that column are dropped with the height. The order of `fits`, the
names of the structures and whether they are built make no difference.

In every other case the solve stops, names both structures and marks the column, for example
`The fitted height Y 0 of side conflicts with the fitted height Y -1 of street. See fitted surface
row 40 of side and row 7 of street under Landforms to fit.` Move one of the structures, or change
its height, so that one of them lies below the ground that the other asks for.

A structure is solved against the ground that stands when you solve it. Where an earthwork laid
soil before the structure came, that soil stays for as long as the earthwork's profile there does
not change, so the order in which you add two structures can change the soil that is buried under
them.

### Fit a structure longer than its earthworks

A bridge or a tunnel may work the ground only near its ends. Give each end its own earthwork,
with `areas` around the ground that it shapes, and name the structure in the `fits` of both.
Nothing has to cover the middle. As for any two earthworks, their work boxes must be disjoint.

An earthwork reads the whole formation and uses what is in the columns of its areas, a column on
the edge of an area included. A row or an opening in any other column has no effect: it pins no
ground, and nothing checks it against the ground. A claim there has no effect either, except at
a cell that the earthwork's [saved ground writes](#claim-the-cells-a-structure-holds). A
formation file that cannot be read stops the solve wherever its rows are.

A fit stops the solve only when nothing of its structure takes effect: no row is inside the
areas, and no cell that the structure holds or gives back counts for this earthwork. With such a
cell and no row inside, the solve goes on and reports every row as outside. That is how an
earthwork around a pier solves, and one whose end of a built structure has been given up.

A row inside the areas is judged as in any other earthwork. The outer columns of the areas keep
their intact height, so the edge of an area can cross the structure only where the formation has
no row, or has a row at the height of the ground. A span that publishes no rows is such a place,
and so is a deck where it meets the bank.

The solve report names each fit that has rows outside the areas, by its place in `fits`, with
the number of those rows and the box that holds their top cells.

```text
Fit 1, road: 27 of 42 rows are outside the Areas, from 6 -61 7 to 14 -55 9.
```

| Message says | What it means and what to do |
| --- | --- |
| outside the Areas, from | The solve did not stop. Those rows have no effect on this earthwork. Check that each end that you expect to be shaped is in the areas of an earthwork. |
| Extend Areas to take in part of the formation | No row of this fit is inside the areas, and no claim of it takes effect. Extend them, or take the structure out of `fits`. |
| would move ground at the edge of Area | A row on an outer column of the areas is not at the height of the ground there. Move that edge to where the formation has no row or meets the ground, or extend the area over more of the structure. |

Each solution holds the digest of the whole structure, its design and its formation. A change
anywhere along it, such as at the far end, makes both earthworks stale. Run
`ae solve --assembly <name> --stale` and accept the review set. On the same captured ground, an earthwork whose own rows, openings and
claims did not change proposes the same terrain edits.

To split one long earthwork that has already written ground, that ground has to go back first.
One of the two new earthworks is the old one, under its old name. All that it wrote outside its
new area has to be restored, what lies in the other end's area included, and while the structure
is in its `fits` the rows hold that ground where it is. An area over the middle does not help:
the solve stops with "No Area covers the terrain change" or at the edge of that area.

1. If the structure's design has blocks, design it without them, then solve, plan and apply, so
   that none stand.
2. Take the structure out of `fits`, then solve, plan and apply. The first ground comes back.
3. Narrow the old earthwork to its end, add the other one, put the structure in both `fits` and
   solve both. Plan and apply.
4. Give the structure its blocks again.

Keep the blocks out of the design until step 3 is accepted. With a block in the design, the old
earthwork keeps its record of the ground there. The split still solves, and the solve that later
removes the block can stop with "The work would leave ... without support".

If the blocks have to stay standing, a split works when the structure can publish rows for one
end alone and none of its blocks past that end stands where the earthwork filled or cut. Publish
those rows, then solve, plan and apply the old earthwork. Narrow it to that end, add the other
one, publish all the rows again, solve both, plan and apply. Otherwise keep one earthwork.

### Build on an earthwork's ground

A building of the same design can stand in an earthwork's areas: a cabin of `cells` elements on a
pad, or a road or bridge that the earthwork does not name in `fits`. The solve asks the Engine
what stood in a possible building cell before the design built. With an answer for another
element's block, the building holds the cell. The survey reads the answer there, and the solve
leaves the block alone, a block with data included.

The Engine answers from its record of applied plans, so a building is known once the plan that
placed it has run and the Engine has the receipt for it.

After building on a pad with `cells`, capture again and solve the earthwork once more.
The first plan that builds the pad and the building together can lay grass or mycelium
under the building. The game turns covered grass and mycelium into dirt by itself, and
from Engine `bea7cefe` on, `ae rollback` accepts that. The next plan writes dirt only
where the game has yet to turn the covered surface, and undoing that plan first restores
the surface it replaced. Natural grass that no plan wrote stays dirt until it grows back.

| What the cell holds | What the solve does |
| --- | --- |
| A block the design built where there was natural ground or air | Reads that ground or air, and leaves the block |
| A block the design built over somebody's block | Reads somebody's block, and stops as if it still stood there |
| A block the design built where this earthwork had dug or filled | Keeps reading the ground that the earthwork saved, so it can still give that back |
| A block of this earthwork's own from a later plan than its saved ground, after an older pair was restored | Stops, since the block changed since the solution was accepted |
| A block of an element that has since left the design | The same as for one that is still in it, since removing an element removes no blocks |
| A block the Engine has no answer for: placed by somebody else, adopted, placed again after a gap in the record, or applied without a receipt | Reads natural ground and trees as usual. A built or unknown block stops the survey |

The earthwork never digs a building out or buries it. A solve stops where it would change the
ground in a cell that a building holds, or in the block right under one: "The work would change the
ground where ... stands" or "under ...". The message names the element where the Engine can. It
cannot for `cells` elements or for an element that has left the design, and then says "another
element of this design". To change the ground there, take the building away first: roll back the
plans that built it, or break its blocks in the world, put back the ground that they replaced (the
grass or dirt of the pad, where a floor was set into it) and capture again.
Removing it from the design alone leaves its blocks standing. The same goes for the old blocks of a
`cells` element whose box has moved.

One case does not stop. Where an earthwork was accepted and never built, and its files were set
aside while a building went up on its work, the next solve takes the work under the building for
done. It leaves the building's cells alone and says nothing. A plan includes every accepted
earthwork, so the ordinary order of work does not lead there.

The solve asks about blocks that would stop the survey and about unexpected blocks in cells that
the earthwork wrote. It also asks about stone, dirt, calcite, logs and leaves above the saved
surface where the ground was open. On a level pad or in a column with a roof or floor, the
survey can ask even if the earthwork wrote nothing there. A floor laid in a cut can match the
original stone. Where another cleared cell shows the cut ran, the solve leaves a gap in the
clearing form for a floor that the Engine knows about. The floor stays even if its declaration
has gone. A block without a receipt that matches the original, stone, soil or grass alike, stays too
while the cut keeps its level: nothing tells it apart from such a floor. To remove it,
break it in the world.
Before filling that cut or changing its footing, the solve checks who built it.
If a changed pad would replace that block and the Engine has no record of it, the solve stops.
That includes a slope that reaches the block after the pad shrinks. The solver also checks for
posts and walls that such a slope would take outside the new footprint.
Move the block or put it into the design. A cut that was accepted but never applied can look the
same. Under a fitted surface, the solve still takes such a block for original ground, as in the
sequence of fitted structures and unapplied cuts in `ClaimSequenceTest`.
If a floor puts the original block back in the only cleared cell of its column, removing the floor's
declaration can let the cut clear it again, because nothing else in that column shows the cut ran.

A stone wall, a log post on a raised pad or a stone chimney on a plank floor can stay while you
solve again and change the roof. A tree that grew there or stone that
somebody placed without a receipt can still stop the solve with "A non-ground block
(minecraft:oak_log) sits directly above the changed surface" or "The terrain change would fill
part of an existing cave".
Cells outside the areas, in a Keep area, under a fitted surface or
[claimed](#claim-the-cells-a-structure-holds) are not asked about. A bee nest is read as part of its
tree.

Each cell asked about becomes part of what the solved file depends on, even without an answer.
The file grew by about 5 KB for a cabin of 112 blocks, and by about 90 to 125 KB for a road 200
blocks long and 7 wide; the saved ground did not grow. The solve is out of date when one of those blocks changes.

Applying a plan that changes blocks an earthwork has read can leave that earthwork out of date, as
when a road is built across its areas. `ae solve --assembly <name> --stale` then
settles it without writing anything.

## Landscape work

Earthworks requires the `vanilla_1_20_1` physics pack. To make a world to work in, run this
in an empty folder, with a name, dimension and bounds of your own.

```sh
"$AE_RUNTIME/ae" world create my_world --assembly bay --dimension minecraft:overworld \
  --min 0,-64,0 --max 15,8,15
```

To install into a world, set `AE_VANILLA_PACK` to the matching jar and `EARTHWORKS_JAR` to
the absolute path of `build/libs/earthworks.jar`. Run this from the world's folder, then add
`uses = ["earthworks"]` to the block in `world.ae` unless it is there.

```sh
"$AE_RUNTIME/ae" component add --file "$AE_VANILLA_PACK" --file "$EARTHWORKS_JAR"
```

Put hand-built structures and planted gardens in `keep`. A structure whose formation the
earthwork fits can [claim its cells](#claim-the-cells-a-structure-holds) instead. Cuts and vegetation removals
use block ID allowlists. Material runs and plant placements use `Form.GuardedSolid`,
whose guard also compares block IDs. The [guarded-fill probe](../tests/solid_guard.py)
checks that new brickwork survives while an unrelated natural cut still plans. Surface
and fill materials come from a vote among complete untouched soil profiles around
each changed patch.

`clear = changed` removes vegetation that obstructs the work. `clear = all` also clears
otherwise unchanged land and reports optional trees it could not take whole.
`replant = match` samples nearby plants and bare ground. Use `replant_from` to select
a captured donor box and `replant_slope` to limit destination grade. With `clear = all`,
set `replant = match` on the element to enable matching. Vegetation recognition uses
the pinned vanilla traits. Keep unrecognized vegetation in `keep` to protect it.

A fitted formation decides which vegetation goes by the intact ground of each of its columns:
the highest natural block there, which is rock, soil or one of the assembly's `extra_natural`
blocks, as the saved ground holds it. Logs, leaves and plants are not natural. A log set flush
into the surface therefore counts as standing on the ground below it, and a formation at its
height is raised there. Logs of one kind that touch face to face are one tree, so such a floor
of oak logs is felled whole, past the formation's columns too. An acacia or another tree that
[grows on a slant](#trunks-that-grow-on-a-slant) is felled whole in the same way.

At and below the lower of a fitted column's top and its intact ground, the earthwork removes no
vegetation outside an opening. A log or leaf there keeps its tree from being felled: the tree
stays, or the solve stops where the tree has to go or the work needs that cell. In a cut,
vegetation buried in the ground between the top and the intact ground stops the solve.

Where the top is above the intact ground (a raised column) or below it (a cut), every plant
such as grass, a flower or a sapling that stands above the intact ground is removed, at any
height. In a raised column, fill takes the cells up to the top. A tree is felled whole if one
of its logs or leaves stands directly on the intact ground, or lies between the lower of the
two heights and the top of the formation's clearance. Leaves higher up that belong to another
tree stay. Where the top is at the intact ground, only the clearance is cleared: a plant or
tree that reaches into it goes, and what is wholly above it stays, so with no clearance the
grass on that ground stays. `clear = all` adds nothing in a fitted column: it clears no plant
there and no tree rooted there. It can still clear a tree rooted elsewhere whose crown hangs
over the formation.

An opening also clears what grows in its own cells, above and below the intact ground and
whatever `clear` says. Every plant there is removed, and a tree with a log or leaf there is
felled whole. A log on its own is a tree of one block, so it goes too. A plant with a cell
in the opening goes whole, with the cells that stand outside the opening: both halves of a
two-block plant such as tall grass, and the whole column of bamboo, cactus, sugar cane, cave
vines or a big dripleaf with its stem. The solve stops where one of those outside cells
cannot lose the plant, and names it: a cell outside the Areas, in a Keep area or a
protection, claimed by a structure, holding or touching water, or recorded in the saved
ground as another block. A claim does not stop it where the opening has already cleared that
cell, or fill has since covered the plant, so a structure may keep such a cell, unless its
claim says that it found the plant there. A plant that `extra_natural` lists counts as
ground and is not taken whole.

Leaves and vines whose trunk the survey did not capture are never removed by themselves, and
one in the space that has to be cleared stops the solve. Leaves that a standing trunk still
supports stay too, and stop the solve where the fill or an opening would take one. So does a
tree that has to go and cannot be taken whole. The stop at leaves that a standing trunk
supports ends with their position and that of the trunk, at its lowest log. In an opening, a
Keep area or protection over a plant stops the solve, and so does a waterlogged plant. Nothing
is replanted on a formation. Logs, leaves and plants that someone placed there without a claim
are treated in these same ways. A structure keeps its own through
[claims](#claim-the-cells-a-structure-holds).

Where a tree touches the edge of the capture, the solve treats a missing block against the
side of a log, leaf or vine as a possible continuation of the tree. It leaves the tree standing.
If the work needs to fell it, the stop names the side where you need to capture more chunks.
The shoreline survey can use a leaf's recorded dry state where a neighboring chunk is missing.
Checks for water against an excavation still need the blocks that touch it.

### Re-solve from saved ground

Earthworks 0.1.4 and earlier read a [slanting trunk](#trunks-that-grow-on-a-slant) as
separate trees, and could fell its foot and leave the rest in the air. Their saved files still
read. An earthwork that solves such an element again takes the limbs that join the trunk now,
and stops where the whole tree cannot be taken. A structure that clears with
`VegetationClearing` reads the world as it stands: what hangs over a foot that is already gone
has no trunk to join, and goes only as far as the cells to clear reach it. A solve can also
plant something other than before, since a donor tree of these kinds is now copied with its
limbs.

A tree with limbs on a slant that an earthwork has felled stays felled while any of it is in the
way, so a wall, a post or a frame put up beside it does not put it back. That holds for logs of
the tree's own kind set face to face against its felled trunk or limbs too. They are no part of
that tree, so they stay where only another part of it is in the way. Where they are in the way,
or the place of a felled log that they touch is, they go with it. The history then holds them as
it holds the tree, and cannot tell the two apart, so a later solve can read a post or a pillar
among them as the trunk, or a wall against the limb as part of the limb, and put the felled trunk
and the other limbs back.

A tree without such limbs, an upright oak among them, is read with what stands against it. A post
of its own kind set face to face against the place of its felled trunk goes while any of the tree
is in the way, such as one leaf of its crown.

A log that you set exactly where a felled log was looks the same as before the plan ran, or as
after a rollback, and is read as that log. Where the part of the tree that is in the way is then
reached through it, as through a whole trunk filled again, or through one log on a spruce post in
a limb's place, it is cleared again. Otherwise it stays, and felled logs beside it can come back:
a post in the lower part of a trunk can bring back a limb that touches it. Logs of the tree's
kind that run through such a place are not cleared for that, but they are not told apart from the
felled tree either. Where only another limb is in the way, the trunk then comes back, and a bare
post or pillar there, at most two logs wide each way, can read as that trunk and go with the limb
on a later solve. A fence, a plank or any other built block against it keeps it from being read
so. A log that a structure holds is the structure's, and brings nothing back.

A block that you set into a cell that the earthwork emptied stops the next solve, as with every
tree that it fells. That holds for the crown and the limbs of a slanting tree too.

Keep `data/solved/<element>.solved` paired with
`data/stores/earthworks/<element>/ground.aeground`. The ground file binds to the solved
payload by digest and records the assembly's vertical range. It retains original column runs
including vegetation, the survey used for grading, and a write footprint with a target,
captured witness and optional applied-state prediction at each tracked elevation.
For the intact survey, Earthworks uses saved originals only at tracked elevations
and reads current captured ground elsewhere.
When a new write first reaches an elevation, it saves the exact state from the current
capture, even if the column already has retained runs.

At a previous write the solver checks the capture against the original, the recorded
witness and the expected applied state. Older writes without a prediction use the
accepted target and legacy replay rules. This lets you re-solve while
earlier work is still present, and preserves the evidence if you accept a new solution
before its plan takes effect. An independent change outside those states stops the solve.
Re-solving the same design with the same inputs is deterministic.

A solved payload that is [incomplete or has a wrong checksum](#when-a-saved-file-cannot-be-read)
is the one case in which the ground is used without the digest comparison.

When a new design leaves a tracked cell unwritten, Earthworks releases it if the capture
already shows its exact original and no fitted structure claims the cell, or if a structure
that is giving the cell back claims that same original. Otherwise it proposes a restoration,
unless a structure holds the cell. Where a structure holds part of a plant that the cell's
original [cannot stand without](#claim-the-cells-a-structure-holds), it empties the cell
instead. A restoration must fit the current areas and protection rules and have no other
write at that cell. It stops over water that flows, unless
[a spill feeds it](#let-water-leave-through-a-spill) in a cell that the earthwork left or found
empty. Its guard then names a water source, which the lowerer takes for any water. The solver
refuses a captured block entity or an original known to hold block entity data. Its exact original state is the
target, including properties. If that state is air, the lowerer emits a guarded removal. The
restoration guard admits the verified predecessor's block ID at that cell alone. The saved
ground retains the witness while restoration is pending. Once a later capture shows the
original and the cell is unclaimed, a re-solve releases the history. When both recorded
states already equal the original, the paired solution's authored footprint distinguishes an
active no-op from a completed restoration.

A new design can also remove a plant or ground that the saved ground holds from a cell that
now holds this earthwork's own fill or lining. That happens when a platform built over grass is
moved down into a cut, and when an opening goes through an embankment or a clay bed that the
earthwork built. The removal then takes the block that stands there, guarded by its ID at that
cell as a restoration is, and the saved original stays. That block has to be natural ground,
which is all that a fill or a lining puts there apart from water (rock, soil and the assembly's
`extra_natural` blocks), or a plant or part of a tree that this earthwork replanted there. Any
other block is never taken this way, even where the history has recorded it, as it can record a
structure's block that stood while its cell was given back. The solve stops and names it. The
check against the recorded states comes first, so a block that they do not hold stops the solve
too. A block that someone else put there in a recorded state cannot be told from the
earthwork's own and is removed with it, as it is replaced when one fill changes to another. That goes for the same dirt put back into a dirt
fill, and for the stone or clay of a structure that stood there while its cell was given back.
A removal at a claimed cell keeps the name the survey gave it, and a removal over water keeps
the exact source guard described under [Move or retire a channel](#move-or-retire-a-channel).

Snow falls on finished ground and plants grow on it. A plant or snow in a cell where the
saved ground recorded nothing has come since. Where the block under it is one that the
earthwork put there or that a structure holds, it is no part of the ground that the earthwork
replaced: the first ground there is empty, and a removed design does not bring the cover back.
Cover on the earthwork's block stays while the block does, and cover on a held block stays
too. It goes where the design changes or removes the block, needs the cover's cell, or clears
all vegetation there. Snow on a tree that the earthwork planted also goes, at the next solve.
While cover stays, the solve is the same as without it, apart from grass
under snow on the earthwork's own ground. The game marks that block `snowy`, and the solved
payload writes it that way. Otherwise the plan would write the block again, and the Engine
blocks a plan that changes the support of snow which it does not write.

Cover on natural ground is part of that ground, whether it was there when the saved ground
recorded the cell or came later. It is cleared like other vegetation where a design reaches
it, and comes back as any original does.

The saved ground goes on tracking a cell after the design has changed, until a solve finds
the cell released as described above. Weather and plants also release one, so that it is read
like ground that no design has touched. That takes a cell that no structure claims and that
holds something the saved ground does not account for, in one of these ways:

- It holds its first block without the `snowy` mark, since the snow has melted.
- It is empty where snow was, and the design gives the cell back or the earthwork has never
  seen it changed.
- It holds snow where nothing was, over first ground, and the design gives the cell back or the
  earthwork has never seen it changed.
- It holds a plant over first ground where nothing, another plant or snow was, and the design
  gives the cell back.

The block under a plant or snow is first ground where no structure claims it and it is what the
saved ground holds at its height, the `snowy` mark aside. A tall plant is released only with
both of its halves, and an empty upper half that the design gives back goes with a new plant in
the lower one. Where only one half was recorded, that one is released alone. So what has fallen
or grown on ground that a dropped or lowered design gave back is first ground, and a later
removal leaves it there. A plant put over first ground where a design still clears or fills the
cell stops the solve, since the design would remove it.

Nothing records that a plan ran. So an empty cell where a plant was keeps its record if the
design gives the cell back or the earthwork has never seen it changed, as does one where a
plant, log or leaf was last seen under snow. What was there first comes back when the design
lets go, also a flower that a player picked. The solve stops instead where its ground is
gone, or where the cell now lies in a Keep area or outside the Areas. An empty cell where a
given back log or leaf stood stops the solve unless snow was last seen there. Snow on first
ground where a plant or part of a tree was keeps the record, and the design removes the snow
or puts the plant there. A plant that comes to a cell given back takes the old one's place,
even before the plan that puts the old one back has run, but the upper part of a stack such
as sugar cane still comes back.

On the earthwork's own block, the next solve removes cover from a cell that the design leaves
empty or gives back, and writes that block again. A cell that was dug out of soil or rock keeps
stopping the solve on what appears in it, as does cover on a structure's block in a tracked
cell.

Logs and leaves, such as those of a tree grown from a sapling, are not cover, and nor is a
lily pad on water that the earthwork placed. A plant or snow on the surface of a cut into soil
or rock was never in open air, and stops the solve like any other change. So does a block that
someone else built on finished ground. One that the design built there is
[a building](#build-on-an-earthworks-ground), and stays.

The game turns covered grass and mycelium into dirt. From the first plan, an earthwork lays dirt
where it would lay or restore either directly beneath a structure's block. A cell that the structure
clears, keeps open or marks as a spill does not count. Natural grass that the earthwork would leave
alone stays out of the plan. The same rule applies to soil the earthwork lays in a cell the
structure gives back or owes. The saved ground still names the grass or mycelium, so it comes
back in the same solve that opens the cell, even if the structure keeps its claim there.

Where 0.1.6 built the ground, solve again before planning. The next plan replaces any grass or
mycelium the earthwork laid that still stands beneath a structure's block with dirt. Where the
game already turned it, the plan leaves the dirt in place.

Once the Engine knows a building's blocks from a receipt, the same rule applies directly
under each of them. Air, a plant or snow leaves the surface open. The saved grass or
mycelium comes back in the solve after you take the block away and capture again.

Elsewhere, dirt that the game made of grass the earthwork laid stops no solve. It stays while
something other than air, a plant or snow is on it or a structure's block bears on it, and the
grass is laid again once the cell is open. Where a later solve that was accepted and not applied
asks for something else in that cell, the dirt is taken only while the cell is still covered.

To remove former planting while keeping a valley, keep the cut in the design and
set `replant = none` before re-solving. Grass, flowers and trees that the earthwork
planted also go when a later design cuts deeper or opens the ground there. A plant
is the earthwork's own where the saved solution placed that block and it stands in
the state that the plan gave it. A guarded cut needs that placement, a matching saved
target and an exact capture of the former planting that differs from the original.
An accepted removal can carry that same witness across re-solves while it is pending.
A block of another kind or state there stops the solve.

### Move or retire a channel

Moving a channel or lowering its water level can leave former sources in cells that
the new design needs to cut, fill or clear. The solver can admit the former source
only where accepted history verifies the captured `minecraft:water` state with
`level=0`. An authored write that needs to replace that source can use a source
guard when its ordinary guard disallows water and the source differs from the saved
original. A cell abandoned by the new design follows the restoration rules above.
For example, removing a channel through a road opening can clear former sources
inside the opening and restore the exact original ground outside it. A flowing
replacement of a former source stops the solve.

Wet-contact and containment checks record exact observations with
`SnapshotWorld.blockState(int, int, int)`. These observations include the cells used
to check wet faces and lateral or underlying support for banks and beds, including
cells left in place. They come from the capture even where the intact survey used a
saved original. Engine preflight replays those observations against the selected
capture. A changed observation makes the solution stale. The forms still use
block ID guards.

### Check support and replay planting

For a bare non-air write on a current host, Earthworks uses
`Problem.defaultBlockState(String)` to get the complete default for the selected
registry. It records that state in saved ground and can use it as an exact replacement
in the support check. The payload retains the authored material so the planner
resolves a bare write against the registry. The Engine replays the recorded default
lookups before planning. A changed lookup result makes the solve stale, while a new
solve checks old writes against their saved evidence and uses the current registry
for new targets. An unavailable registry or a missing block on a host that supports the
lookup stops the solve. If a resolved empty property map would be ambiguous with a
legacy terrain or tree target whose replay adds properties, the solver stops as well.

On a legacy host without the lookup, unresolved writes keep their bare targets and
supply no replacement support. When replay needs properties for a legacy bare
target, it uses fixed vanilla rules.

When a final edit changes a captured non-air block, the solver checks support against
the captured world. It calls `Problem.stranded(List<Position>)` for removals alone or
`Problem.stranded(List<Position>, Map<Position, BlockState>)` with exact non-air
replacements. The overlay uses one final state per cell, including restorations
and placements that consume a cut. A non-air restoration uses the exact overlay query
even when restoring into air. If the selected registry cannot represent the saved
state, the solve stops before acceptance. Exact targets equal to the capture are omitted.
An unresolved target counts only as removal of the captured block. The Engine evaluates
the replacements together and can report an unsupported replacement itself. A host
without the needed overlay query stops the solve. The planner also checks new
construction whose writes start in air.

Replanting from a different donor can replace an accepted trunk with another species
while keeping the crown supported. For new leaf writes, including restorations,
Earthworks predicts the applied state using the captured ground and the final edits.
Nonpersistent leaves that need a new distance use the shortest face-connected leaf
path to a supporting log within six steps. Leaves already in place keep their captured
distance, and persistent leaf placements keep their target properties. On re-solve,
the saved prediction is checked exactly. For older writes without a prediction,
Earthworks derives legacy planting evidence from the paired bare tree placements and
their saved targets. The Engine's physics pack applies its leaf rules during planning
and rollback.

### Saved formats and recovery

AEWS is the payload inside the Engine solved file. Its v5 restoration section follows
the placements. Each record holds `(x, z, y)` and palette references for the exact
predecessor and original, in that order. AEWS v6 keeps the v5 restoration section and
inserts a source guard section just after the palette. Each record holds `(x, z, y)`
and one palette reference. AEWS v6 admits level-0 water. AEWS v7 keeps the same layout
and also admits an exact former planting state for one retained ground cut cell.
Both sections begin with a count and use big-endian integers in strict signed
`(x, z, y)` coordinate order. The solver verifies the exact predecessor against
accepted history. The lowerer uses its block ID to guard that cell's removal and
keeps the same cut extent and ordinary guards elsewhere.
Ordinary unguarded writes keep their existing layouts,
typically AEWS v3, v4 with openings or v5 with restorations. Water-only guards use v6.

AEWS v8 keeps the v7 layout and admits any predecessor in a source guard, air included, apart
from water that is not a source. Earthworks writes it for a write at a cell that a structure is
giving back, and for a cut that removes a plant other than a log or leaf that it replanted, such
as grass or a flower.

AEWS v9 is AEWS v8 with the gaps that a column keeps open. Each column holds, after its opening,
a count and that many `fromY`, `toY` pairs, from the bottom up and apart from one another. A gap
lies in the column's cut or fill, above the lower of its intact and target Y and no higher than
the higher of them, and never holds the target. No material run, exact edit or restoration enters
a gap, the cut passes over it, and fill may leave it. A Keep area that holds only cells of a gap
refuses nothing. Earthworks writes v9 only for a solve with such a gap, which takes a structure
that keeps cells open. [`tests/store/solved-v9.hex`](../tests/store/solved-v9.hex) is a v9 example,
with one column filled from Y 1 to 8 that keeps Y 3 to 4 and Y 6 open.

AEFM is the formation file that a structure publishes. Its integers are signed and
big-endian. It starts with the ASCII bytes `AEFM`, a version byte and a row count, and each
row holds `x`, `z`, the top Y, the clearance and the face mask. Version 2 adds an opening
count and, for each opening, `x`, `z`, `fromY` and `toY`. Version 3 keeps both sections,
where the opening count may be zero, and adds the claims. Version 4 has the layout of version 3
and two more kinds of claim, for cells that are kept open and for cells that are cleared.

1. A palette count and that many block states. A state is a block ID, a property count and
   each property's name and value in name order. A token is a length byte followed by 1 to
   255 characters from `a` to `z`, `0` to `9` and `_./:-`.
2. A claim count of at least one, and that many claims. Each holds `x`, `z`, `fromY`, `toY`
   and a palette index, then a byte that is 0 for held, 1 for given back, 2 for held and
   sealing, 3 for owed, 4 for held and a spill and, in version 4 alone, 5 for held and kept
   open and 6 for held and cleared. A reader refuses any other byte.

An earthwork takes an owed cell, byte 3, as air. Where the claim's state is half of a two-block
plant, which is a vanilla plant with `half` set to `lower` or `upper`, it takes the cell as that
state instead. Earthworks 0.1.1 takes such a claim as air like any other. The bytes of the file
are the same for both.

Claims are sorted by `(x, z, fromY)` and do not overlap, and touching runs with the same
state and holding are one claim. The palette holds each state once, in the order the claims
first use them. Nothing follows the last claim, so one set of claims has one encoding.
A version 4 file holds at least one claim with byte 5 or 6, and a formation without such a claim
is never written as version 4, so one set of claims still has one encoding.

`Formation.Builder` writes version 4 only for a formation that keeps a cell open or clears one,
version 3 only for another formation with a claim, and otherwise version 1 or 2 as before.
`Formation.decode` reads all four, and `Formation.read` refuses a file that holds openings or
claims.
[`tests/store/formation-v3.hex`](../tests/store/formation-v3.hex) is a version 3 example and
[`tests/store/formation-v4.hex`](../tests/store/formation-v4.hex) a version 4 example.

AEGS is the companion ground file and has its own version. A dependent's ground file from
`GroundHistory` uses the same layouts with no surveyed columns. AEGS v5 keeps the v4
survey and original runs. Each tracked Y has two big-endian palette references for
the intended target and exact captured witness. AEGS v6 adds a third reference for
the predicted applied state, with `-1` for writes without one. The palette follows first
use in column and elevation order, with original runs before writes in each column.
The writer uses AEGS v4 when target IDs and original states encode all the needed
evidence, and v5 when exact targets or witnesses suffice. The ground file pairs with
the AEWS payload by digest, independently of either version number.

Existing supported pairs can be opened directly after upgrading Earthworks. Before
accepting a solve that writes AEWS v7, v8 or v9, or AEGS v6, keep a backup of the matching
pair and update the Earthworks component used by Engine and Studio. An older component may
fail to plan an AEWS v7, v8 or v9 payload, or to re-solve and show the saved survey from AEGS
v6. To return to an older component, restore an accepted pair that it can read. An older
component cannot read a version 3 or 4 formation either.

The Engine saves what a solve read of the world in the solved file, and from authoring API
0.2.10 it writes that record in a shorter form. Files written before are read as before, so this
update needs no new solve. The payload does not change with the form. It does hold a digest of
each fitted element with its solved files, so where a fitted structure's solver reads the world,
solving that structure again writes its files in the shorter form and leaves the earthwork stale
until you solve it too. An older Engine finds a file in the shorter form invalid (`AE3005`) and
does not solve over it. To return to one, also install the Earthworks version from before the
update, since this one needs authoring API 0.2.21. Then restore from that time every solved file
that has the shorter form, a fitted structure's included, each with its saved ground, as
[below](#when-a-saved-file-cannot-be-read).

After the update to Engine `bea7cefe`, an earthwork that leaves out a member it could take
from a `settings` block is stale (`AE3005`) until you run `ae solve --stale` (in a world,
`ae solve --assembly <name> --stale`) and accept the result, which changes no block on unchanged
ground. Files solved there also record what the
solve inherited. An older Engine finds every such file invalid (`AE3005`) and leaves the
earthwork out of a plan, so keep a backup of the solved files from before the update. To return,
restore them as above, whichever form they had.

That no longer works once a rollback has taken back ground that the game had turned, such as
grass that became dirt under a build. An older Engine then refuses the whole site with `AE6008`
("a cell's expect is not the write of its cell"). The site is fine and needs the newer `ae`.
Don't delete the receipt or put back an older `receipts` folder, since the receipts say what
the world holds.

If either file is missing, recover the matching pair from the world or a backup of the
accepted solve. In Studio, **Review changes** and **Restore checkpoint** can recover them
from a checkpoint that includes the accepted pair. The automatic checkpoint before
acceptance contains the earlier files. Recovering the pair preserves the evidence
needed to restore ground the current design no longer touches.

A world also records, in `.ae-world/bindings/<assembly>.json`, which element each solved file
belongs to and which bytes it had. A restored pair can differ from that record, and a plan
then reports `AE3005` stale. Solve the element again: the solve reads the restored pair, and
accepting it updates the record.

### When a saved file cannot be read

The messages call `data/solved/<element>.solved` the Saved solution and
`data/stores/earthworks/<element>/ground.aeground` the Saved ground. A dependent's ground file
is in its own component's folder under `data/stores`. Do not delete either file unless a
message or this section says to.

Restore the pair that was accepted for the last applied plan. An older pair matches by digest,
so nothing stops it, but its ground does not list the cells that later plans wrote. If only an
older pair is left, roll back the plans applied since before you restore it, or the original
ground of those cells is lost.

The Saved solution is the Engine's job data followed by the earthwork's own payload, and the
job data is most of the file. Which `AE3005` finding a plan reports depends on where the damage
is.

`AE3005` with cause `invalid`, "The solved data for <element> is invalid.", means that the
Engine cannot read the file: its job data is damaged or from a later Engine, the file is empty,
or an unfinished merge left conflict markers in it. The Engine then refuses to solve any
element. Restore the pair accepted for the last applied plan, rolling back later plans first if
only an older pair is left. If there is no pair to restore, delete both files and solve again,
after which the blocks that stand there count as original ground.

`AE3005` with cause `stale`, "The solved data for <element> is stale.", is also what a design
edit or an applied plan gives. For a damaged file it means that the job data can be read and the
payload cannot: it has another file type or version, as after a downgrade, or it is incomplete
or has a wrong checksum. Solve the element again, alone with `ae solve --assembly <name>
<element>` or with everything else that is out of date. When two or more are stale, as after a downgrade, run
`ae solve --assembly <name> --stale`, which solves them as one review set.

That solve checks the blocks against the records of the Saved ground as usual. A payload of
another type or version with a right checksum was written whole, so the ground must still be the
one saved with it, and two files that do not match stop the solve. An incomplete payload or a
wrong checksum leaves nothing to compare, and the solve takes the ground on trust. When the
ground on disk was accepted for the last applied plan or later, solving again is the better
step, since that ground lists everything the plan wrote. When it is older, as after a checkout
or a merge, restore the pair of the last applied plan first. If only an older pair is left, roll
back the plans applied since, or the original ground of the cells that they wrote is lost.

The Saved solution also records which trees the earthwork planted and which older restorations
are finished. Without it a solve stops rather than guess:

- "The Saved solution cannot be read, so Earthworks cannot tell whether it planted this block."
  This follows the request for the pair of the last applied plan. It comes on a cut through a
  tree that only the Saved solution can show the earthwork planted, and on planting saved by a
  version that did not store its applied state. If there is no pair to restore, delete both
  files and solve again. The blocks that stand there then count as original ground.
- "This block changed since the Saved solution was accepted." This can also name a cell whose
  restoration had already finished and that other ground has taken since. Such a record can come
  from an older version, or from current files after a fitted structure gave cells back. Put the
  block that the message expects back, or restore the pair of the last applied plan, rolling
  back later plans first if only an older pair is left.

A plan that reports "Saved solution is damaged" has a file whose checksum is right and whose
content breaks the format. No solve runs until it is gone. Restore the pair accepted for the
last applied plan, rolling back later plans first if only an older pair is left. If there is no
good pair, delete the Saved solution and the Saved ground and solve again, after which the
blocks that stand there now count as original ground. A sentence that leaves no room for the
advice within 200 characters comes without it.

A solve stops with the following when it cannot use the Saved ground. Each message starts with
what to do.

| Message says | What happened and what to do |
| --- | --- |
| The Saved ground is missing, or The Saved solution is missing | Only one of the two files exists. Restore the pair of the last applied plan. Roll back later plans before you restore an older pair. |
| does not match solved file | The two were not saved together, because one was restored or merged without the other. Restore the pair accepted for the last applied plan. Roll back later plans before you restore an older pair. |
| The Saved ground is damaged | Restore the pair of the last applied plan, or an older pair after rolling back later plans. When there is no pair to restore, delete both and solve again. The blocks that stand there then count as original ground, so a later removal does not bring back what the earthwork first replaced. |
| Update Earthworks | A later version of Earthworks wrote the Saved ground. Update the component that Engine and Studio use, or restore an older pair after rolling back the plans applied since it was accepted. |
| height interval changed | The Y range of the assembly's bounds differs from the one saved. Put the bounds back. |

### Old-format saved ground

The old-format store at `.ae/stores/earthworks` is shared by all earthworks. A site can still
hold one. Deal with it before you [convert the site](#convert-a-site-first): the conversion
moves the folder under `.ae-world/studio/` without a warning, and the next solve takes the
ground as it then stands for the original. A world can also hold one in an assembly's folder,
at `bay/.ae/stores/earthworks`, and the paths below are then relative to that folder.

In Studio on a site, **Show folder** reveals the store and **Open receipt** opens the selected
earthwork's recorded apply receipt when available. Check every earthwork with legacy
ground in that folder. If a receipt is unavailable, establish whether that earthwork's
earlier changes are still present. Use the Engine receipts to roll back any remaining
legacy changes. Once all affected earthworks are clear, move `.ae/stores/earthworks`
to an unused backup location, then solve again. Keep any current
solutions and paired ground under `data/` in place.

## Design inputs

### Earthwork members and defaults

`areas`, `keep` and `repair` take lists of `{box}` records. `pads` takes
`{box, level}` and `smooth` takes `{box, radius}`. Write `fits` and `edges` as
ordered lists of bare element names. Engine loads the optional `solved` member from
`data/solved/<element>.solved`. A missing saved solution blocks planning with `AE3005 absent`,
and a stale one with `AE3005 stale`. The solver can still read the stale solution and its paired
ground for a new solve.

The assembly's `earthworks` settings default to `1/3` for `cut_slope` and `fill_slope`,
`0` (off) for `bench_every`, `3` for `bench_width` and `8` for `edge_smooth`.
The shore hold and blend distances default to `12` and `20` blocks. Clearing defaults
to `changed` and replanting to `match`. Use `extra_natural` to add
`{block = "namespace:id"}` entries to the built-in natural block IDs. That list starts
empty. Set `max_change`, `replant_slope` and `replant_from` on an earthwork.
`shoreline = change` allows grading at the water's edge.

### Grade profiles

The solver, the check on a saved solution and the Studio level picker apply one slope rule
along each row and column of the final surface. A run is a sequence of adjacent columns
joined by edges with the same grade ratio. Within a run, the rise between any two columns may
not exceed the grade times their distance, rounded up to a whole block.

- The destination column of an edge selects its grade: the `cut_slope` when that column ends
  below its intact top, otherwise the `fill_slope`.
- A terrace `edge_slope` applies instead when the terrace box covers both columns and neither
  column's intact top lies in a `keep` box.
- A face, a column the saved solution does not change, or two adjacent columns whose intact tops
  lie in `keep` boxes end the run. The saved solution lists only changed columns and columns
  with faces, so its check is never stricter than the solver's.
- A change of ratio ends the run at the column where it changes. A change of source with the same
  ratio does not: two terraces that both declare `1/3`, or a terrace and a base grade of `1/3`,
  form one run.

A refusal names the grade of the failing edge. Every AEWS version is read with this rule.
[`tests/grade/profile-runs.txt`](../tests/grade/profile-runs.txt) holds the cases that all three
checks must agree on.

### Pad level picker

Studio checks the pad and its connected slopes against the world's inclusive protection boxes.
A cut removes cells above the new top through the intact top. A fill writes cells above
the intact top through the new top. An unchanged column has no grade writes.

Moving a column can also replace soil at or below the lower of the two tops. The saved
survey records heights, so Studio leaves the level unchecked when those material changes
could reach a protection. Studio also leaves the level unchecked when the host cannot
supply the world's protections. Run **Solve** to check the exact writes.

### Terraces and crest lines

Each terrace requires a `box`, a positive whole-block `step` and a positive
whole-block `min_width`. The step spaces levels in absolute top-solid Y.
After the ramps are inset, `min_width` sets the minimum side length of the largest
square contained in each surviving connected flat. The default `shape = contour`
follows the prepared ground. Use `shape = axis` with `axis = x` or `z` for straight edges
parallel to that axis. A 4-block rise at `1/3` needs a 12-column run before the lower
flat. Give the box room for the slope to meet the surrounding ground. Use `keep` for
steep ground you want left alone. For an earthwork with no accepted history, the current
capture supplies the intact surface.

Omit `edge_smooth` to inherit the assembly's width or set it to `0` to disable local
smoothing. Omit `edge_slope` to inherit the base grade or supply a positive exact
number such as `1/3`.

```
terraces = [{ box = { min = [20,40,20] max = [100,100,80] }
              step = 4 min_width = 12 edge_slope = 1/3 }]
```

`edges = [west_edge]` names a `terrace_edge` with `points`, top-solid `level` and
optional `face` and `radius` members. Start and end the crest on the terrace boundary
or its old contour in the X/Z plane. When both endpoints share a column, the nearest
crest must form one closed loop. The solve stops at the matched column if that crest
ends or branches. Crossings, inconsistent pins and grades without a flat also stop
the solve. A face marks the downhill side for a future wall.

### Landforms, curves and openings

Landforms require `shape`, `points` and `height`. A ridge or valley can set
`width` and `radius`. A bowl can set a minimum Y with `floor`.

Both outlines and lines use the X/Z footprint of the points. Editors preserve each
point's written Y in the design. A Y-only edit makes the saved solve out of date
because the source changed. Solving again on the same captured ground produces the
same terrain edits.

For a channel, terrace edge, ridge or valley, give `radius` one whole-block value
per inner corner in point order. For example, use these members on a line.

```
points = [[0,0,0], [20,0,0], [20,0,20], [40,0,20]]
radius = [6, 0]
```

The first corner rounds with a radius of six blocks, and the second stays sharp.
Omit `radius` to keep every corner sharp. Earthworks uses the Engine's walked path,
so a fitted road and channel can align using the same points and radii. A list of
the wrong length or a `radius` on a lake, hill or bowl stops the solve at the member.
A value outside `0` through `33554432` stops it at that entry. Redrawing a line retains
the radius list. Update it if the number of inner corners changes.

Each fitted column can have one opening beneath its surface. Formations that share an
opening must agree on both Y limits. If two openings differ, the solve points to the
later fit and reports both ranges.

An opening can go into the design before or after the ground over it is built. It takes
natural ground at or below the intact ground, including ground that this earthwork has since
[rewritten](#re-solve-from-saved-ground), and it clears plants and trees as described under
[Landscape work](#landscape-work). Any other block there, such as planks or a fluid, stops the
solve, and so does water against a cell that it opens below the intact ground. A water source
of a channel that crosses the opening takes its cell as before.

### Water bodies

Name a `water_body` in the earthwork's `fits` list. A `lake` takes a simple X/Z
outline. A `channel` takes a center line and a positive full `width`. Set `level` to
the Y of the top source block. The bed sits at `level - depth`, and `shore` defaults
to clay. Include a complete ring of banks inside `areas`: captured ground, cells that a
fitted structure [seals](#seal-the-cells-that-hold-water-back), or both. A structure can also
leave a side open on purpose with a [spill](#let-water-leave-through-a-spill). A channel can
cross a fitted road only where an opening in the formation holds it. A lake can fit a
[structure that stands in it](#stand-a-structure-in-a-lake).

A two-block plant on the bed or on a bank, such as tall grass or lilac, is taken whole, and comes
back when the water body goes. The solve stops where its other half cannot be removed, such as
above `areas`.

Two bodies can stand on the two sides of one wall, at the same level or not, as at a lock gate or
a weir. They may share a column of bank only where structures seal or spill every cell of it that
is above either body's bed and no higher than that body's water. The other cells of the column may
stay ground, and where the linings of both bodies reach one, the body that comes first in `fits`
lines it. A bank of ground is never shared. Without a structure between them, two bodies need at
least two columns of ground.

The solver checks captured biome evidence for freezing risk. It refuses bank gaps,
excavations that would temporarily unseat falling terrain, and connections to
existing water whose safety it cannot establish.

#### Stand a structure in a lake

To give a lake a bridge, list both in the earthwork's `fits`, such as
`fits = [pond, crossing]`. The order does not matter. The lake reads the bridge's formation,
so solve and accept the bridge first. The same holds for any structure on piers.

The formation says where the structure stands. In each column of the lake where it has a row,
the row is the ground under it, and the formation has to [hold](#claim-the-cells-a-structure-holds)
a cell of that column: at the row or under it, as a footing does, or over it, as a leg, a cap or
a deck does. The lake then does the following.

- A cell that the structure holds gets no water, with or without a row in its column. The
  water around it stays, and the banks beside it have to hold as beside water. The clear space
  of a row may hold the lake's water.
- A row below the water raises the bed of its column to the row, and `shore` lines it there. A
  row at the bed changes nothing below. The sides of a raised bed have to hold the water beside
  it, so a hollow in that ground stops the solve as a gap in bank containment.
- A row at the water level or above it takes its column out of the water. The column is a
  bank like any other, so the lake keeps that ground.
- A column where the formation that has the row holds no cell stops the solve. So does a
  column with an opening, and a row below the bed or above the intact ground. The lake neither
  opens its bed for a structure nor builds ground up to one. The stop says which of these it
  found.

A road that claims its cells and has no opening is a structure like any other here. At the
water level or above, it crosses the lake as a causeway and divides the water. A road that dips
below the water is accepted too, and water stands on it there.

A structure reads the world and not the lake, so where its supports end depends on what was
there when it was solved. Solved over dry ground, a bridge stands on that ground, and the lake
keeps it under each pier, as a block of bank in the water where the ground reaches the water
level. For piers that go down to the bed, build the lake first, then add the bridge and solve
it over the water.

Build the lake first in a dry hollow that it is to fill, too. A structure solved in the dry
hollow writes its blocks dry, and the lake puts no water in a cell that the structure holds.
The plan of the unchanged design is then not empty after the build: a second solve and plan
waterlogs the walls. Where a footing covers the lower half of a tall plant, the structure holds
the upper half as air, so the first plan leaves a hole at that cell in the water. The game
fills it, and the structure's next solve can stop at the changed block.

A structure that fills cells in water has to write what belongs there itself, such as a
waterlogged wall. The earthwork's own write at a held cell is a cut, which does not replace
water, so the plan can report `AE5008` for it before the structure is built as well as after.

After the structure is built, the unchanged design solves again. A moved or removed support
gives its cells back, and the next solve of the lake fills them with water again, once the
structure is solved and accepted anew.

The bed can't be raised above the ground that a structure stands on. So a lake can't be made
shallower while a structure stands on its bed, and it can be raised only where the bed stays:
raise the water level and add as many blocks to the depth.

A solve also stops where it would take away water beside or under a waterlogged block that a
structure holds, such as a wall that stands in the water. Lowering a lake can do that, and so
can making it smaller or removing it. The block would keep its water and let it flow out. Take
the structure away first, change the lake, and then place the structure again. To take it
away, move it off the lake or roll back the plans that built it. Deleting its element leaves
its blocks. A cell that the structure [seals](#seal-the-cells-that-hold-water-back) holds
water back and stops nothing, and neither does a spill.

The stop sees only blocks that already stand, so change and build a lake before you add or move
a structure on it. A structure solved while the old water still stands can write waterlogged
walls, and the change then leaves them with open sides.
