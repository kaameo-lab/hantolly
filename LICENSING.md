# Licensing

Hantolly uses two open-source licenses in this repository so application servers can embed the SDK without copyleft obligations while the ledger server stays protected under AGPL-3.0.

## Default License: AGPL-3.0-only

Unless stated otherwise below, everything in this repository is licensed under the **GNU Affero General Public License v3.0 only (`AGPL-3.0-only`)**. Full text: [`LICENSES/AGPL-3.0-only.txt`](LICENSES/AGPL-3.0-only.txt) and root [`LICENSE`](LICENSE).

This covers:
- `hantolly-ledger/`
- `hantolly-metering/`
- `hantolly-api/`
- `hantolly-proof/`

## Apache-2.0 Modules

The following modules are licensed under the **Apache License 2.0 (`Apache-2.0`)**. Full text: [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt) and per-module `LICENSE` files.

- `hantolly-api-model/`
- `hantolly-sdk/`
- `sdk-typescript/`
- `examples/`

## Dependency Boundary & REUSE Metadata

Apache-2.0 modules **must never** depend on AGPL-3.0 modules. File-to-license mappings are declared centrally in [`REUSE.toml`](REUSE.toml) (REUSE 3.3 specification), and both the dependency boundary and license files are verified automatically by CI (`./gradlew verifyLicenseBoundary verifyReuseMetadata`).
