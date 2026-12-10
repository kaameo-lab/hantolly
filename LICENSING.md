# Licensing

Hantolly uses two open-source licenses in this repository so application servers can embed the SDK without copyleft obligations while the ledger server stays protected under AGPL-3.0.

## Default License: AGPL-3.0-only

Unless stated otherwise below, everything in this repository is licensed under the **GNU Affero General Public License v3.0 only (`AGPL-3.0-only`)**. Full text: [`LICENSES/AGPL-3.0-only.txt`](LICENSES/AGPL-3.0-only.txt) and root [`LICENSE`](LICENSE).

This covers:
- `hantolly-ledger/`
- `hantolly-metering/`
- `hantolly-api/`
- `hantolly-proof/`
- `benchmarks/`

## Apache-2.0 Modules

The following modules are licensed under the **Apache License 2.0 (`Apache-2.0`)**. Full text: [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt) and per-module `LICENSE` files.

- `hantolly-api-model/`
- `hantolly-sdk/`

## Dependency Boundary Rule

Apache-2.0 modules **must never** depend on AGPL-3.0 modules. This boundary and per-file `SPDX-License-Identifier` headers are enforced automatically by CI (`./gradlew verifyLicenseBoundary verifySpdxHeaders`).
