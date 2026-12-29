# Contributing

This document outlines how to propose a change to AndroidIDE. By contributing to this project, you
agree to abide by the terms specified in the [CODE OF CONDUCT](./CODE_OF_CONDUCT.md).

See also [AGENTS.md](./AGENTS.md) for the complete local development, formatting, and CI parity
command reference.

## Requirements

- **JDK 17** (`adopt` distribution, matching CI).
- **Gradle 8.8** via the repository wrapper (`./gradlew`, configured in
  `gradle/wrapper/gradle-wrapper.properties`).
- Android Studio (recommended for IDE development; optional for command-line builds).

No extra runtimes (such as Node.js or Python) are required for formatting or verification.

## Build and test the project

Open the project in Android Studio or build from the command line using the Gradle wrapper:

- Build the debug APK:

  ```bash
  ./gradlew :core:app:assembleDebug
  ```

- Run all unit tests (root subprojects and the `composite-builds/build-logic` desugaring plugin,
  matching CI):

  ```bash
  ./gradlew runTestsInCI --continue
  ```

  Or with the CI environment flag:

  ```bash
  ANDROIDIDE_TEST=true ./gradlew runTestsInCI --continue
  ```

- Run targeted desugaring plugin unit tests:

  ```bash
  ./gradlew -p composite-builds/build-logic :desugaring:test
  ```

- Run Tooling API tests:

  ```bash
  ANDROIDIDE_TEST=true TEST_TOOLING_API_IMPL=true ./gradlew :tooling:impl:build --continue
  ```

It is possible to build AndroidIDE in AndroidIDE itself, though Android Studio or a desktop
environment is recommended for full builds and test suites.

## Code formatting and Git hooks

Formatting is enforced automatically with Gradle Spotless (configured in `build.gradle.kts`) and
`.editorconfig`:

- **Indentation**: 2 spaces, UTF-8 encoding, trimmed trailing whitespace, final newline.
- **Java (`*.java`)**: `google-java-format` (`GoogleStyle`).
- **Kotlin & Gradle Kotlin DSL (`*.kt`, `*.kts`)**: `ktfmt` (`Google (internal)` style).
- **XML (`*.xml`)**: 2-space indentation, trimmed trailing whitespace, final newline.

Install the tracked Git pre-commit hook once after cloning:

```bash
./gradlew installGitHooks
```

This configures `core.hooksPath` to `scripts/git-hooks` so `git commit` runs
`./gradlew spotlessCheck` automatically.

Check formatting locally (matches the `check_formatting` CI job):

```bash
./gradlew spotlessCheck
```

Auto-format modified files:

```bash
./gradlew spotlessApply
```

## Propose a change

Active development happens on the `dev` branch. Before proposing a large change, please open an
issue to discuss it with the maintainers.

To contribute to this project:

1. Fork the repository and clone your fork locally.
2. Create a new branch from `dev`.
3. Install the Git pre-commit hook with `./gradlew installGitHooks`.
4. Make your changes and add or update tests as appropriate.
5. Verify formatting and unit tests locally:
   - `./gradlew spotlessCheck`
   - `./gradlew runTestsInCI --continue`
6. Push your branch and open a pull request targeting `dev` with a clear title and description.

## Issues & Pull requests

Use the issue templates whenever possible. Provide a proper title and a clear description of the
issue or pull request. For bug reports, provide a step-by-step procedure to reproduce the issue.
Always put crash logs and build outputs in `code blocks`.

## Contact us

If you want to discuss anything about the project, open an issue on
[GitHub](https://github.com/yrrhal/AndroidIDE/issues) or join the
[Telegram group](https://t.me/androidide_discussions).
