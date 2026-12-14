# Earthworks

Earthworks is an Assembly Engine component. It plans terrain from reviewed, frozen solutions. Never write a world outside the Engine plan, apply and rollback path. Live checks use only an isolated sandbox.

Keep lowerers deterministic and inside the extension API bytecode allow-list. It governs engine main classes (including fixture engines), not tests or authoring. No clocks, random state, filesystem access, iteration in unspecified order, lambdas, own records or enums in the engine part. Where Java guidance calls for an unavailable feature, the loader contract wins. Keep solver and writer code out of the engine classpath. Define binary format changes before implementation and give each format change a version and a fixture.

Run `./gradlew build fixtureSite` with the repository's pinned Gradle 9.8.1 wrapper. Set `AE_RUNTIME` to the pinned distribution described in README. Do not use `clean` or stop the daemon. Use plain imperative commit subjects. No em dashes in source or documentation.

## Working

Work directly in this repository: make the change, run the checks it touches and show the result.
Use the published API artifacts for compilation. A Studio checkout is needed only for
optional host-side screenshot checks.

## Java

Write readable Java with clear domain names, explicit invariants and immutable values where
practical. These rules apply to tests and fixture components as well as production code.

* Keep the two production parts in their Gradle projects: `engine/src/main/java` depends
  only on the extension API; `authoring/src/main/java` also sees the authoring API.
  Place each part's tests in its `src/test/java`. The road fixture mirrors this layout.
  `check` must install the assembled component in an offline fixture with `ae component add`:
  a successful IDE compilation does not prove the engine bytecode is allowed.
* Use Java 25. Name each imported type explicitly. Keep declarations and statements on their
  own lines, and choose names that explain what the values mean in the terrain model.
* Organize a method into visible phases separated by blank lines. Extract a helper for a
  distinct operation, not just to shorten a method. Keep the successful path easy to follow.
* Use `///` markdown comments on types, public methods and non-trivial methods. Explain the
  rule in words. Overrides may inherit their contract.
* Use immutable values and collections where possible. Sort all persisted output in its
  specified order. Keep authoring records, lambdas and method references out of lowerers.
* Use JUnit on the current major (JUnit 6). Name each case for the behavior it protects,
  give it a fresh fixture and separate setup, action and assertions.
* Run `./gradlew spotlessApply` to format Java. `spotlessCheck` must pass as part of the build.
  Review changed Java for readability as well as formatting.

## Java checks

Use explicit imports, named domain types and operations with one clear responsibility. Keep parsing,
validation and state changes distinct. Document the invariant, failure mode or ordering that a reader
cannot infer from the code. Give changes a focused regression test.

Run `./gradlew spotlessApply`, review the diff and run `./gradlew check -PqualityBase=HEAD`
from the Gradle build root after staging new files. Spotless uses Google Java Format.
Checkstyle rejects wildcard imports, missing spaces after commas and deep nesting.
On changed Java files, split methods over 80 nonblank lines or cyclomatic complexity 15
at a meaningful domain boundary. The full report is in `build/reports/checkstyle/javaQuality.html`.

Explain decisions in the source tree. Keep internal notes, local paths and external task numbers
out of comments, examples and user messages. Do not commit credentials or personal data.
