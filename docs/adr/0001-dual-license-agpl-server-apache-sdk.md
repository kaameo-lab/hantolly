---
status: accepted
---

# Dual-license server modules under AGPL-3.0-only and SDK modules under Apache-2.0

Hantolly licenses server modules (`hantolly-ledger`, `hantolly-metering`, `hantolly-api`, `hantolly-proof`) under `AGPL-3.0-only` and client-embedded modules (`hantolly-api-model`, `hantolly-sdk`) under `Apache-2.0`, enforced centrally via `REUSE.toml` and Gradle's `verifyLicenseBoundary` task. Extracting wire DTOs into a separate `hantolly-api-model` module lets `hantolly-sdk` share types with `hantolly-api` without ever depending on an `AGPL-3.0-only` module.

## Considered Options

- **AGPL-3.0-only for everything**: Rejected because embedding an AGPL SDK inside a Tenant's application server triggers copyleft concerns during legal review.
- **Apache-2.0 for everything**: Rejected because published Apache-2.0 versions can never be relicensed and allow third parties to resell modified hosted versions without contributing changes back; relaxing AGPL-3.0 to Apache-2.0 later remains possible.

## Consequences

- `hantolly-api-model` and `hantolly-sdk` must never depend on any AGPL-3.0 module and compile to Java 17 bytecode for broad Tenant runtime compatibility, while server modules compile to Java 25.
