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
- `hantolly-schema` owns the Flyway migrations (`src/main/resources/db/migration`) and the jOOQ classes generated from them (ADR-0009). Add schema changes there as a new migration; never edit generated code, and expect Docker to be needed to compile it.
- Persistence uses jOOQ with the generated tables (`com.hantolly.schema.jooq.tables.references`). When reading a nullable value by name, pass `Long::class.javaObjectType` (not `Long::class.java`, which is the primitive and turns SQL NULL into 0).
- `hantolly-core` holds only framework-free value types shared by several modules; it must not depend on other modules or Spring.
- `hantolly-metering` must never depend on `hantolly-ledger` (the ledger is an optional module, ADR-0006). Put types both need in `hantolly-core`.
- License metadata is declared centrally in `REUSE.toml` (no per-file SPDX header comments needed). Keep `REUSE.toml` updated when adding new Apache-2.0 modules.
- Run `./gradlew check` to verify compilation, tests, `verifyLicenseBoundary`, and `verifyReuseMetadata` before finishing changes.

## Agent skills

### Issue tracker

Issues and specs are tracked in GitHub Issues on `kaameo-lab/hantolly` via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Default five canonical roles (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context layout (`docs/GLOSSARY.md` and `docs/adr/`). See `docs/agents/domain.md`.
