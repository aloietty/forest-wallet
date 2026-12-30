# Dependencies and license inventory

Forest Wallet deliberately keeps its dependency footprint small: the Bitcoin
stack itself (derivation, scripting, signing, PSBT, FROST, serialization) is
project code, and third-party libraries are used only for platform plumbing.
Every dependency version is pinned exactly — no dynamic `+` versions anywhere.

**Project license: GPL-3.0-only** (see the root [LICENSE](../LICENSE)). The
dependencies below keep **their own licenses**; the GPL does not extend to
them. All runtime dependencies use MIT or Apache-2.0 licenses, which are
GPL-3.0-compatible.

## Direct dependencies

| Artifact | Version | License | Purpose | Security-sensitive |
|---|---|---|---|---|
| `org.bouncycastle:bcprov-jdk18on` | 1.78.1 | MIT-style Bouncy Castle Licence | Low-level crypto primitives only: secp256k1 point math, RIPEMD-160, HMAC-SHA-512, PBKDF2, deterministic ECDSA (message signing) | **Yes** — crypto math |
| `com.squareup.okhttp3:okhttp` | 4.12.0 | Apache-2.0 | HTTP(S) client for Esplora servers; TLS stack for Electrum connections | **Yes** — network, TLS validation |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | 1.7.3 | Apache-2.0 | JSON parsing (Esplora/Electrum responses, project files) | Yes — parses untrusted server data |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` / `-android` | 1.9.0 | Apache-2.0 | Async/structured concurrency | No |
| `com.google.zxing:core` | 3.5.3 | Apache-2.0 | QR encode/decode | Yes — parses camera/QR input |
| `com.journeyapps:zxing-android-embedded` | 4.3.0 | Apache-2.0 | Camera QR scanning UI (uses the pinned ZXing core above) | Yes — camera input |
| `androidx.compose` BOM + Material 3 | BOM 2024.10.01 | Apache-2.0 | Compose UI toolkit (both apps) | No |
| `androidx.activity:activity-compose` | 1.9.3 | Apache-2.0 | Compose activity integration | No |
| `androidx.core:core-ktx` | 1.15.0 | Apache-2.0 | Core KTX utilities | No |
| `androidx.lifecycle` (runtime-compose, viewmodel-compose) | 2.8.7 | Apache-2.0 | Lifecycle-aware state | No |
| `androidx.navigation:navigation-compose` | 2.8.4 | Apache-2.0 | In-app navigation (wallet) | No |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.0.21 | Apache-2.0 | Kotlin runtime (ships inside the APK) | No |
| `junit:junit` | 4.13.2 | EPL-1.0 | Unit tests only — **not distributed, not in any APK** | No |

Transitive versions are resolved by the pinned versions above and are pinned
in turn by them (e.g. OkHttp 4.12.0 → Okio 3.x). The full resolved graph per
app is captured in the SBOM files below.

## Software Bill of Materials (SBOM)

CycloneDX 1.5 format, generated from the Gradle-resolved release runtime
classpath:

- [`docs/sbom/forest-wallet-1.23.23-cyclonedx.json`](sbom/forest-wallet-1.23.23-cyclonedx.json) — Forest Wallet (`:app` + `:core`)
- [`docs/sbom/taproot-studio-1.0.2-cyclonedx.json`](sbom/taproot-studio-1.0.2-cyclonedx.json) — Taproot Studio (`:studio` + `:core`)

Regeneration (informational — requires the pinned toolchain):

```bash
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :studio:dependencies --configuration releaseRuntimeClasspath
```

## License compatibility notes

- **Apache-2.0 and MIT are one-way compatible with GPL-3.0**: this project
  may link and redistribute them; they do not become GPL. Their notices and
  licenses remain their own.
- **JUnit 4 is EPL-1.0, which is GPL-incompatible.** It is a test-scope-only
  dependency: it is not compiled into either APK and not distributed, so it
  does not affect the license of the distributed binaries. It is kept out of
  all runtime configurations.
- **BouncyCastle's license is MIT-style** (with a slightly different notice
  text than the canonical MIT); it is GPL-3.0-compatible.
- **Apache-2.0 §4 notice retention**: since the APKs distribute Apache-2.0
  binaries, redistributors must retain the applicable notices. A future
  in-app open-source-licenses screen is the intended fix for polished
  compliance; for now this file and the SBOM serve as the notice inventory.
- **No vendored or bundled third-party source code** exists in this
  repository. All third-party code arrives via Maven coordinates. The logo
  (`docs/images/logo.png`) is project-made.

## Known concerns

- None of the listed versions has a known published CVE affecting this
  project's usage as of the release date, but **no automated vulnerability
  scanning (e.g. Dependabot, OWASP dependency-check) is configured yet**.
  Enabling Dependabot on the GitHub repository is recommended after
  publication.
- BouncyCastle 1.78.1 and OkHttp 4.12.0 are the crypto/network edges of the
  app; they should be watched most closely for advisories and upgraded
  deliberately.
