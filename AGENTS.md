# Repository Guidance

This repository is Micronaut Scala: a Scala 3 compiler plugin that runs
Micronaut's `TypeElementVisitor` and bean-definition pipeline during `dotc`
compilation, plus the test harness that exercises it. Keep root guidance short
and update it when the build or module layout changes.

## Repository Shape

Sources and published artifacts are deliberately separated. The compiler
projects own the published, fully-crossed Maven coordinates; the two source
projects apply only the `base` plugin and publish nothing.

- `inject-scala/` — the plugin implementation. `src/main/scala/io/micronaut/scala/processing/`
  holds the dotty plugin driver and modular extractor (`MicronautScalaCompilerPlugin`,
  `PluginPhases`, `ExtractionContext`, `SymbolUtils`, `TypeExtractor`,
  `AnnotationExtractor`, `JavaClassFileBridge`, `MemberExtractor`, `ClassExtractor`);
  `src/main/java` holds the Micronaut Element API adapter, hierarchy/substitution
  helpers, and annotation pipeline under `io.micronaut.scala.processing.visitor`.
- `inject-scala-test/` — the test harness (`ScalaCompiler`, the Spock base spec,
  the always-on test visitors) and the Spock parity suites.
- `inject-scala-compiler/` — compiles the `inject-scala` source trees and
  publishes the primary Scala 3.9.0 LTS plugin.
- `inject-scala-compiler-lts/` and `inject-scala-compiler-latest/` — compile
  the same sources for Scala 3.3.9 and non-LTS 3.10.1, publishing separate
  `io.micronaut.scala:micronaut-inject-scala_<scalaVersion>` artifacts.
- `inject-scala-test-compiler/` — compiles the `inject-scala-test` source trees,
  publishes `micronaut-inject-scala-test_<scalaVersion>`, and **runs the test
  suite**.
- `runtime-scala/` — the application-side type converters and Micronaut Serialization
  codecs (`io.micronaut.scala.convert` and `io.micronaut.scala.serde`) and the validation
  value extractors (`io.micronaut.scala.validation`), published
  as `micronaut-runtime-scala`.
- `sbt-plugin/` — the sbt 2 plugin (`io.micronaut.scala.sbt`), published as
  `sbt-micronaut_sbt2_3`. It is compiled against the oldest supported sbt. Its specs in
  `src/test/groovy` run a real sbt on copies of the applications in `src/test/sbt`, with the
  plugin and the artifacts of this build taken from `build/repo`.
- `test-suite-scala/` (and sibling `test-suite-scala-data/`, `test-suite-scala-http/`, `test-suite-scala-openapi/`,
  `test-suite-scala-serde/`, `test-suite-scala-validation/`) — the guide's Scala examples and integration specs, sharing
  the `io.micronaut.build.internal.convention-scala-test-suite` convention plugin in
  `buildSrc`. `test-suite-scala/src/main/scala` is where `snippet::` in the guide resolves
  against directory name and `source=main`, and its examples are run by `src/test/groovy`.
  Its Gradle project name is `:test-suite-scala`, without the `micronaut-` prefix the other
  projects carry.
- `micronaut-scala-bom/` — the published platform.

The supported Scala compiler versions come from `gradle/libs.versions.toml`
(`scala3`, `scalaLts`, and `scalaLatest`) and are crossed into artifact IDs
because compiler-plugin APIs are not binary compatible across compiler releases.
Gradle project names stay version-free: Core enables `TYPESAFE_PROJECT_ACCESSORS` across the whole
composite, and it rejects project names containing a dot.

Micronaut Build's `useStandardizedProjectNames` prefixes every project with
`micronaut-`, so task paths are `:micronaut-inject-scala-compiler:jar`,
`:micronaut-inject-scala-test-compiler:test`, and so on — not the directory
names above.

## Building And Testing

The build requires **JDK 25**. Set `LANG=C.UTF-8` (or another UTF-8 locale) or
settings evaluation fails on a non-ASCII test resource inside micronaut-core.

```
export JAVA_HOME=/path/to/jdk-25
export LANG=C.UTF-8 LC_ALL=C.UTF-8
./gradlew :micronaut-inject-scala-test-compiler:test
```

The catalog pins a released Core (`micronaut` in `gradle/libs.versions.toml`),
resolved from Maven Central, so a plain `./gradlew` works. To develop against
unreleased Core changes, build Core from source as an included build instead:
`-PincludeMicronautCore=true` clones the Core `5.3.x` branch into `checkouts/`
via IncludeGit (slow the first time; override the branch with
`-PmicronautCoreBranch=<branch>`), and
`-Plocal.git.micronaut-core=/path/to/micronaut-core` uses a local checkout.

- `./gradlew check` for general validation.
- `./gradlew verifyCompilerArtifacts` for the packaging and publication guards.
- The parity suites run only against the primary variant. Each variant's
  `smokeTest` (part of `check`) compiles `inject-scala-test/src/smokeTest` with
  that variant's own compiler and plugin jar, then boots it with runtime-scala.
- `./gradlew :micronaut-sbt-plugin:functionalTest` (part of `check`) runs the sbt plugin in
  real builds on the oldest and latest supported sbt. `:micronaut-sbt-plugin:nativeTest`
  builds native executables; it needs GraalVM, and the GraalVM workflow runs it.
- `./gradlew publishGuide` (or `pG`) after guide or `toc.yml` changes;
  `./gradlew docs` when Javadoc output matters.

Guide examples live in `test-suite-scala/`, not in a `doc-examples/` module, and
the guide includes them with `snippet::` rather than pasting them. Adding one
means adding the source under `src/main/scala`, tagging the region, and covering
it in `GuideExamplesSpec` — a snippet that compiles but never runs only proves
the source parses. The test harness
runs `dotty.tools.dotc.Main` in-process. Docker is needed only by the
vulnerability-audit script and by the sbt plugin's specs that get a database from Test
Resources or build container images, which are skipped without it.

## Working On The Plugin

- The compiler plugin is named `micronaut-scala`, registered through
  `inject-scala/src/main/resources/plugin.properties`. Its options are therefore
  spelled `-P:micronaut-scala:<key>=<value>`.
- It inserts two phases: `micronaut-scala-type-visitors` (after `PostTyper`) and
  `micronaut-scala-bean-definitions` (before `Pickler`). Both are useful targets
  for `-Xprint` when troubleshooting.
- Add-on `TypeElementVisitor`s are discovered by `ServiceLoader` over the
  **compile classpath**, not an `annotationProcessor` configuration. This is a
  materially different model from javac/kapt.
- Runtime contributions in `runtime-scala/` include `ScalaCollectionConverterRegistrar`,
  `ScalaValueConverters`, `ScalaEnums`, and Micronaut Serialization support
  (`ScalaOptionSerde`, `ScalaIterableSerde`, `ScalaCollectionDeserializer`,
  `ScalaMapSerde`, `ScalaEnumSerde`).
- Tests drive `dotc` with `-Xplugin:<the built jar>` through two system
  properties (`micronaut.scala.plugin.jar`, `micronaut.scala.test.classpath`)
  that this repository's build sets.
- Behaviour claims about dotty must be checked against the compiler sources for
  the pinned release, not assumed:
  `org.scala-lang:scala3-compiler_3:<scala3>:sources`. Composite `FlagSet`s in
  particular need `isAllOf`, not `isOneOf`.

## Working On The sbt Plugin

- sbt 2 caches what a task returns, by the values it reads and not by the files those name.
  Wrap a task that writes files, starts something or reads a directory in `Def.uncached`, or
  mark its key `@transient`, and give it a test that runs it twice.
- Check claims about sbt against the sources of the pinned releases (`sbt-oldest` and
  `sbt-latest` in the catalog).

## Where the reasoning lives

The planning documents that drove the initial Scala 3 work were removed once it
was finished. What they concluded is now in the places it applies: compatibility
and packaging rules in `src/main/docs/guide`, parity coverage in the specs under
`inject-scala-test/src/test/groovy` (each names the Java, Groovy or Kotlin spec
it answers), and the reason for a given change in the commit that made it.

Anything a plan asserted is worth re-verifying against primary sources — the
Core source, the dotty source, a probe — rather than trusted from prose.

## Contributing Guidelines

- Before opening or updating a pull request, read `CONTRIBUTING.md` and follow
  every repo-specific requirement it names.
- Run the test task after every change; do not push a red build.
- When a fix changes observable behaviour, add or update a test that pins it,
  and say so in the commit message.

## Documentation

- User guide sources live in `src/main/docs/guide`, with navigation in
  `src/main/docs/guide/toc.yml`.
- Release-note behaviour is maintained through `.github/release.yml`,
  `.github/workflows/release.yml`, and the process in `MAINTAINING.md`.
