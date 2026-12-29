# AGENTS.md

This file documents the local development, code formatting, Git hook, and CI verification commands for AndroidIDE.

## Toolchain Requirements

- **JDK 17** (see `CONTRIBUTING.md`)
- **Gradle 8.8** via the repository wrapper (`./gradlew`)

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

## Local Commands for CI Parity

Run these commands from the repository root to match `.github/workflows/build.yml`:

- **Check formatting (strict mode, matches `check_formatting` CI job)**:
  ```bash
  ./gradlew spotlessCheck
  ```

- **Auto-format modified files**:
  ```bash
  ./gradlew spotlessApply
  ```

- **Run unit tests (matches `run_unit_tests` CI job)**:
  ```bash
  ANDROIDIDE_TEST=true ./gradlew runTestsInCI --continue
  ```

- **Build and test Tooling API (matches `run_tooling_api_tests` CI job)**:
  ```bash
  ANDROIDIDE_TEST=true TEST_TOOLING_API_IMPL=true ./gradlew :tooling:impl:build --continue
  ```

- **Assemble debug APK (matches `build_apk` CI job)**:
  ```bash
  ./gradlew :core:app:assembleDebug
  ```
