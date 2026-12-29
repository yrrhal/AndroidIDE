# AGENTS.md

Instructions for contributors and coding agents working in `AndroidIDE`.

## Local Verification Commands

Run these commands locally before opening or updating a pull request. They match the CI checks defined in `.github/workflows/build.yml`.

### Android Lint

- Run Android Lint across all Android modules (same command executed by the `run_lint` CI job):
  ```bash
  ./gradlew runLintInCI
  ```
- Run Android Lint on the main application module only:
  ```bash
  ./gradlew :core:app:lintDebug
  ```

### Unit Tests

- Run unit tests across all modules (same command executed by the `run_unit_tests` CI job):
  ```bash
  ./gradlew runTestsInCI
  ```
- Build and test the Tooling API implementation (same command executed by the `run_tooling_api_tests` CI job):
  ```bash
  ./gradlew :tooling:impl:build
  ```

## Android Lint Guardrails

- **Never regenerate `lint-baseline.xml` files to hide new lint errors.** Existing `lint-baseline.xml` files record legacy pre-existing violations only so new regressions are caught immediately. Fix any newly introduced lint errors in code instead of running `updateLintBaseline`.
- **Never set `abortOnError = false`** or disable additional Android Lint rules in `build.gradle.kts` or `AndroidModuleConf.kt` to make CI pass.
- Do not modify test fixture projects under `testing/resources/test-project/` when updating build or lint configurations.
