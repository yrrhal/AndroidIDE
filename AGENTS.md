# Repository Guidelines for Agents and Contributors

## Build and Test Commands

### Full Unit Tests (CI Parity)
Run all unit tests across root subprojects and the `composite-builds/build-logic` desugaring plugin (matching the `run_unit_tests` job in `.github/workflows/build.yml`):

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
Matching the `run_tooling_api_tests` job in `.github/workflows/build.yml`:

```bash
ANDROIDIDE_TEST=true TEST_TOOLING_API_IMPL=true ./gradlew :tooling:impl:build --continue
```

### APK Build
```bash
./gradlew :core:app:assembleDebug
```

## Test Reports
- Unit test HTML reports are generated under `**/build/reports/tests/` (including `composite-builds/build-logic/desugaring/build/reports/tests/test/`).
- CI uploads all `**/build/reports/tests/` directories in the `test-results-unit-tests` artifact with `if: ${{ always() }}`.

## Project Structure Notes
- `composite-builds/build-logic` is included via `pluginManagement.includeBuild` in `settings.gradle.kts` as `build-logic`.
- `composite-builds/build-deps` and `composite-builds/build-deps-common` are included via `dependencyResolutionManagement.includeBuild`.
- CI runs on JDK 17 (`actions/setup-java@v4`, `adopt`) with Gradle 8.8 (`gradle/wrapper/gradle-wrapper.properties`).
