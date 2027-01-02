# Earthworks

Earthworks is an Assembly Engine component. It plans terrain from reviewed, frozen solutions. Never write a world outside the Engine plan, apply and rollback path. Live checks use only an isolated sandbox.

Keep lowerers deterministic and inside the extension API bytecode allow-list. It governs engine main classes (including fixture engines), not tests or authoring. No clocks, random state, filesystem access, iteration in unspecified order, lambdas, own records or enums in the engine part. Where Java guidance calls for an unavailable feature, the loader contract wins. Keep solver and writer code out of the engine classpath. Define binary format changes before implementation and give each format change a version and a fixture.

Run the repository's pinned Gradle 9.8.1 wrapper from this checkout. Do not use `clean` or stop the daemon. Use plain imperative commit subjects. No em dashes in source or documentation.

## Working

Work directly in this repository: make the change, run the checks it touches and show the result.
Use the [published APIs to assemble](docs/reference.md#assemble-earthworks) with Java 25.
For `fixtureSite`, `planTest` and `check`, follow the
[offline integration setup](docs/reference.md#offline-integration-checks) to select or provision the
pinned Engine. A standalone fixture run needs both the installed runtime and the Maven APIs.

## Java

Write readable Java with clear domain names, explicit invariants and immutable values where
practical. These rules apply to tests and fixture components as well as production code.

* Keep the three production parts in their own Gradle projects. The engine uses the
  extension API, authoring also sees the authoring API, and Studio depends only on the
  Studio API. Put each project's tests in its `src/test/java`. The road fixture exercises
  the engine and authoring boundaries. Install the assembled component in an offline
  fixture during `check` so the real loader enforces its bytecode allow-list.
* Use Java 25. Name each imported type explicitly. Keep declarations and statements on their
  own lines, and choose names that explain what the values mean in the terrain model.
* Organize a method into visible phases separated by blank lines. Extract a helper for a
  distinct operation, not just to shorten a method. Keep the successful path easy to follow.
* Use `///` markdown comments on types, public methods and non-trivial methods. Explain the
  rule in words. Overrides may inherit their contract.
* `@Nullable` marks what can be null, and `@NotNull` isn't used. Everything else is non-null,
  and compiling main source checks it with NullAway.
* Use immutable values and collections where possible. Sort all persisted output in its
  specified order. Keep authoring records, lambdas and method references out of lowerers.
* Use JUnit on the current major (JUnit 6). Name each case for the behavior it protects,
  give it a fresh fixture and separate setup, action and assertions.
* Run `./gradlew spotlessApply` to format Java. `spotlessCheck` must pass as part of the build.
  Review changed Java for readability as well as formatting.

## Printing and logging

Product code never uses `System.out`, `System.err`, `IO.println`, `printStackTrace()` or
`Thread.dumpStack()`. The `strayPrinting` check refuses them in every `src/main`, also in the
components that only tests use. Test code is free to print. Report what a builder can act on as a
finding: an error when the result cannot be built, a warning when it can but may surprise. In the
Studio module, show a message where the builder is working. Say nothing about the rest. An extension
has no logger.

Findings and messages end up in reports and screenshots that people share. Never put a password, key or
token, the name of a user, the name or address of a server, or a path outside the world into one.

## Java checks

Use explicit imports, named domain types and operations with one clear responsibility. Keep parsing,
validation and state changes distinct. Document the invariant, failure mode or ordering that a reader
cannot infer from the code. Give changes a focused regression test.

Run `./gradlew spotlessApply` from the Gradle build root, inspect the diff and run the affected
tests. Run `./gradlew check` before publishing. Spotless uses Google Java Format. Checkstyle
checks imports, spacing, nesting, method length (80 nonblank lines) and cyclomatic complexity
(15) across the source tree. Split work at a boundary that has a clear name and invariant.
See `build/reports/checkstyle/javaQuality.html` for the full report.

Write comments, tests and examples that a reader can understand from this checkout alone.
Use portable paths and synthetic examples. Keep credentials and personal data out of commits.
