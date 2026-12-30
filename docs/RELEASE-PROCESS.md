# Release process — signing and integrity verification

How release binaries are built, signed, and verifiable. **Status: this is
process documentation. No release key exists yet and no release has been
signed — do not assume otherwise.** When the first signed release happens,
update this file with the real key fingerprint and the published checksums.

## 1. Build the release binaries

Follow [REPRODUCIBLE-BUILDS.md](REPRODUCIBLE-BUILDS.md) for the toolchain.
The short version:

```bash
./gradlew :app:assembleRelease :studio:assembleRelease
```

This produces unsigned APKs:

- `app/build/outputs/apk/release/app-release-unsigned.apk`
- `studio/build/outputs/apk/release/studio-release-unsigned.apk`

## 2. Generate a signing key (once)

```bash
keytool -genkeypair -v \
  -keystore forest-wallet-release.keystore \
  -alias release -keyalg RSA -keysize 4096 -validity 10000
```

Rules for the key:

- **The keystore never enters the repository** (`*.keystore` / `*.jks` are
  gitignored — this is enforced by `.gitignore`). Keep it offline, backed up
  in two physically separate safe locations.
- The signing key's certificate fingerprint is the identity of the release
  channel; losing it breaks update continuity, leaking it lets anyone
  impersonate releases.
- Do not reuse the debug keystore for releases.

## 3. Sign

```bash
# Android build-tools' apksigner (v2/v3 signature schemes are default):
$ANDROID_HOME/build-tools/<version>/apksigner sign \
  --ks forest-wallet-release.keystore --ks-key-alias release \
  --out ForestWallet-v<version>-release.apk \
  app-release-unsigned.apk

apksigner verify --print-certs ForestWallet-v<version>-release.apk
```

## 4. Publish checksums

For every published binary, generate and publish a `SHA256SUMS` file next to
it (e.g. attached to the same GitHub Release):

```bash
sha256sum ForestWallet-v<version>-release.apk TaprootStudio-v<version>-release.apk > SHA256SUMS
```

The checksums file should be generated in a clean environment from the exact
files being uploaded, and ideally the release is also tagged with a signed
git tag: `git tag -s v<version> -m "Release <version>"`.

## 5. How users verify

**Checksum:**

```bash
sha256sum -c SHA256SUMS
```

**Signature** (Android build-tools required):

```bash
apksigner verify --print-certs ForestWallet-v<version>-release.apk
```

Compare the printed SHA-256 certificate fingerprint against the fingerprint
published in this document / the repository's Security notes. Since Android
enforces signature consistency across updates, a mismatched fingerprint also
refuses to install as an update — but verify **before** trusting a first
install.

**No binaries are currently published or signed.** Until this section is
updated with a real fingerprint, any "release" APK of this project found
anywhere should be treated as untrusted third-party rebuild.

## What is deliberately not done

- No upload automation (no CI publish pipeline exists).
- No checksums are pre-committed in this repository for binaries; they are
  generated at release time from the uploaded artifacts.
- Private keys of any kind never enter version control.
