<!-- SPDX-FileCopyrightText: 2026 Jinsu Hong -->
<!-- SPDX-License-Identifier: AGPL-3.0-only -->

# Hantolly Repository Rules

## Commit Convention
- Write all commit messages in **English** using **Conventional Commits** with an explicit module scope: `<type>(<scope>): <imperative summary>`.
- Allowed types: `feat`, `fix`, `docs`, `build`, `refactor`, `test`, `perf`, `chore`.
- Use the Gradle module name as `<scope>` (e.g., `feat(hantolly-ledger)`, `fix(hantolly-api)`, `feat(hantolly-metering)`, `test(hantolly-proof)`, `feat(hantolly-sdk)`, `feat(hantolly-api-model)`), or `gradle` / `ci` for root build/CI changes.
- Split multi-module changes into atomic per-module commits instead of bundling unrelated modules into one commit.

## Toolchain & Dependencies
- Manage all plugin versions, Java/Kotlin/Spring Boot versions, and library coordinates exclusively in `gradle/libs.versions.toml`. Do not hardcode versions or duplicate coordinates in `build.gradle.kts`.
- Use the locally installed JDK 25 (`mise` / Gradle auto-detected JVM). Never install a new JDK.
- Keep server/AGPL modules on Java 25 bytecode and Apache-2.0 SDK modules (`hantolly-api-model`, `hantolly-sdk`) on Java 17 bytecode.

## Module & License Boundaries
- Apache-2.0 modules (`hantolly-api-model`, `hantolly-sdk`) must never depend on AGPL-3.0 modules.
- `hantolly-ledger` must remain unit-agnostic (no `credit`, `krw`, or `toss` domain terms) and free of Spring Web or JPA dependencies.
- Include `SPDX-FileCopyrightText: 2026 Jinsu Hong` and the matching `SPDX-License-Identifier` header (`Apache-2.0` or `AGPL-3.0-only`) in every `.kt`, `.kts`, `.sql`, and `gradle/libs.versions.toml` file.
- Run `./gradlew check` to verify compilation, tests, `verifyLicenseBoundary`, and `verifySpdxHeaders` before finishing changes.
