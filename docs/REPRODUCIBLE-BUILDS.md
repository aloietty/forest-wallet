# Reproducible builds

Goal: anyone can rebuild the release binaries from source and confirm they
match the published ones, so users do not have to trust a binary they cannot
verify.

## Verification status — read this first

**Verified:** two consecutive from-clean release builds on the same machine
with the toolchain below produced **byte-identical APKs** (identical
SHA-256) for both apps:

| Artifact | SHA-256 |
|---|---|
| `app-release-unsigned.apk` (Forest Wallet 1.23.23, versionCode 79) | `04f394c7bb70d69fdde3565ed7275636c7b52a2a2293bb2d3f45b03e08e0af03` |
| `studio-release-unsigned.apk` (Taproot Studio 1.0.2, versionCode 24) | `279497f57baa5d8f80d00f6b46d0a620f79762414e5d0fead3414d9748127f8e` |

**Not yet verified:** builds on a different machine, operating system, or
JDK vendor/build; and signed builds (no release signing key exists yet —
see [RELEASE-PROCESS.md](RELEASE-PROCESS.md)). Cross-machine reproducibility
is *expected* given the pinned toolchain but has not been confirmed by an
independent builder. If you rebuild and get a different hash, please open an
issue with your environment details.

## Pinned toolchain (as verified)

| Component | Version |
|---|---|
| JDK | OpenJDK 21.0.13 (any GPL-compatible JDK 21 build should match) |
| Gradle | 8.9 (pinned by `gradle/wrapper/gradle-wrapper.properties`) |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21 |
| Android SDK | Platform 35, Build-Tools 34.0.0 |
| Dependencies | all pinned to exact versions in the module `build.gradle.kts` files (Compose via BOM 2024.10.01); full resolved graph in the [SBOMs](DEPENDENCIES.md) |
| Host | Linux x86_64 |

Release builds are **not minified** (`isMinifyEnabled = false`), which keeps
R8 out of the path and the build simpler to reproduce. No build step embeds
wall-clock timestamps or the builder's path — AGP 8.7.3 writes normalized
zip entry timestamps, which is what makes the clean-rebuild test above pass.

## Build procedure

```bash
git clone <repository-url>
cd forest-wallet

export ANDROID_HOME=/path/to/android-sdk   # platform 35 + build-tools 34.0.0
export LC_ALL=C TZ=UTC LANG=C.UTF-8        # deterministic locale/timezone
# JDK 21 on PATH (java -version)

./gradlew clean :app:assembleRelease :studio:assembleRelease
```

Output:

- `app/build/outputs/apk/release/app-release-unsigned.apk`
- `studio/build/outputs/apk/release/studio-release-unsigned.apk`

## Verifying

```bash
sha256sum app/build/outputs/apk/release/app-release-unsigned.apk \
          studio/build/outputs/apk/release/studio-release-unsigned.apk
```

Compare against the table above. Notes:

- The published **signed** release APKs will naturally differ from these
  unsigned hashes (signing modifies the archive); release verification uses
  the published `SHA256SUMS` and `apksigner verify` instead — see
  [RELEASE-PROCESS.md](RELEASE-PROCESS.md).
- The Gradle build cache does not affect output bytes (cache entries are
  keyed by task inputs); leaving it on or off is fine.

## Known sources of nondeterminism (mitigated or absent)

- **No dynamic dependency versions** — every coordinate is exact; transitive
  versions are locked by the direct pins.
- **No build timestamps/host paths** in the output (verified by the
  byte-identical rebuild).
- **Locale/timezone** normalized via environment (above).
- **Signing** is deterministic for a given key (RSA + APK Signature Scheme
  v2/v3); it is applied after the deterministic unsigned build, as a
  separate step.
- The Gradle **daemon heap settings** in `gradle.properties` do not affect
  output bytes.
