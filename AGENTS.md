# Repository Guidelines for Agents and Contributors

This file documents the local development, code formatting, Git hook, build, lint, and CI verification commands for AndroidIDE.

## Toolchain Requirements

- **JDK 17** (`actions/setup-java@v4`, `adopt`; see `CONTRIBUTING.md`)
- **Gradle 8.8** via the repository wrapper (`./gradlew`, configured in `gradle/wrapper/gradle-wrapper.properties`)

No extra runtimes (such as Node.js or Python) are required for formatting or verification.

## Code Formatting

Formatting is enforced with Gradle Spotless (configured in `build.gradle.kts` and `gradle/libs.versions.toml`) and `.editorconfig`:

- **Indentation**: 2 spaces, UTF-8 encoding, trimmed trailing whitespace, final newline
- **Java (`*.java`)**: `google-java-format` (`GoogleStyle`)
- **Kotlin & Gradle Kotlin DSL (`*.kt`, `*.kts`)**: `ktfmt` (`Google (internal)` style)
- **XML (`*.xml`)**: 2-space indentation, trimmed trailing whitespace, final newline

Spotless uses incremental Git ratcheting (`ratchetFrom` against `origin/dev` by default, or `origin/$GITHUB_BASE_REF` in pull requests) so only new and modified files are checked. Generated build directories (`**/build/**`) and vendored composite build sources (`composite-builds/build-deps/**`, `composite-builds/external/**`) are excluded. Non-Git and F-Droid builds automatically skip Git-dependent ratcheting and hook tasks.

## Git Pre-Commit Hook Setup

Install the tracked pre-commit hook (`scripts/git-hooks/pre-commit`) once after cloning:

```bash
./gradlew installGitHooks
```

This sets `git config core.hooksPath scripts/git-hooks` so `git commit` runs `./gradlew spotlessCheck` automatically and blocks unformatted changes until you run `./gradlew spotlessApply`.

## Build and Test Commands (CI Parity)

Run these commands from the repository root to match `.github/workflows/build.yml`:

### Code Formatting Checks
Check formatting in strict mode (matches the `check_formatting` CI job):

```bash
./gradlew spotlessCheck
```

Auto-format modified files:

```bash
./gradlew spotlessApply
```

### Android Lint
Run Android Lint across all Android modules (matches the `run_lint` CI job):

```bash
./gradlew runLintInCI
```

Run Android Lint on the main application module only:

```bash
./gradlew :core:app:lintDebug
```

### Full Unit Tests
Run all unit tests across root subprojects and the `composite-builds/build-logic` desugaring plugin (matches the `run_unit_tests` job in `.github/workflows/build.yml`):

```bash
ANDROIDIDE_TEST=true ./gradlew runTestsInCI --continue
```

Or without the CI environment flag:

```bash
./gradlew runTestsInCI --continue
```

- Root subprojects register `runTestsInCI` via `AndroidIDEPlugin` (`testDebugUnitTest` for Android modules, `test` for JVM modules).
- The root `build.gradle.kts` registers a root `:runTestsInCI` lifecycle task wired to `gradle.includedBuild("build-logic").task(":desugaring:test")`, so unqualified `./gradlew runTestsInCI --continue` executes both subproject unit tests and the composite-build desugaring unit tests.

### Targeted Desugaring Plugin Tests
To run only the JUnit4 unit tests in `composite-builds/build-logic/desugaring` (`InsnLexerTest`, `InsnParserTest`, `ReflectionUtilsTest`):

```bash
./gradlew -p composite-builds/build-logic :desugaring:test
```

### Tooling API Tests
Matches the `run_tooling_api_tests` job in `.github/workflows/build.yml`:

```bash
ANDROIDIDE_TEST=true TEST_TOOLING_API_IMPL=true ./gradlew :tooling:impl:build --continue
```

### APK Build
Matches the `build_apk` job in `.github/workflows/build.yml`:

```bash
./gradlew :core:app:assembleDebug
```

## Android Lint Guardrails

- **Never regenerate `lint-baseline.xml` files to hide new lint errors.** Existing `lint-baseline.xml` files record legacy pre-existing violations only so new regressions are caught immediately. Fix any newly introduced lint errors in code instead of running `updateLintBaseline`.
- **Never set `abortOnError = false`** or disable additional Android Lint rules in `build.gradle.kts` or `AndroidModuleConf.kt` to make CI pass.
- Do not modify test fixture projects under `testing/resources/test-project/` when updating build or lint configurations.

## Test and Lint Reports

- Unit test HTML reports are generated under `**/build/reports/tests/` (including `composite-builds/build-logic/desugaring/build/reports/tests/test/`).
- CI uploads all `**/build/reports/tests/` directories in the `test-results-unit-tests` artifact with `if: ${{ always() }}`.
- Android Lint HTML/XML reports are generated at `**/build/reports/lint-results*.html` and `**/build/reports/lint-results*.xml` and uploaded in the `lint-reports` artifact with `if: ${{ always() }}`.

## Project Structure Notes

- `composite-builds/build-logic` is included via `pluginManagement.includeBuild` in `settings.gradle.kts` as `build-logic`.
- `composite-builds/build-deps` and `composite-builds/build-deps-common` are included via `dependencyResolutionManagement.includeBuild`.
- CI runs on JDK 17 (`actions/setup-java@v4`, `adopt`) with Gradle 8.8 (`gradle/wrapper/gradle-wrapper.properties`).
