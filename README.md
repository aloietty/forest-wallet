# Forest Wallet

<p align="center">
  <img src="docs/images/logo.png" alt="Forest Wallet logo" width="96">
</p>

**A self-custody Bitcoin wallet and a taproot policy studio for Android — with the
Bitcoin stack written from scratch.**

Forest Wallet is a native Android project containing two apps built from one codebase:

| App | Module | What it is |
|---|---|---|
| **Forest Wallet** | `:app` | A full self-custody Bitcoin wallet: single-sig, multisig, watch-only, taproot, offline spending, PSBT air-gap flows |
| **Taproot Studio** | `:studio` | An offline policy designer: build taproot spending trees (k-of-n, timelocks, hashlocks, FROST group keys), then hand the descriptor to your wallet |

The defining trait of the project: **no third-party wallet libraries.** The entire
Bitcoin layer — BIP-32/39/44/49/67/84/86 key derivation, BIP-143/340/341/342
signature hashing, transaction & PSBT serialization, descriptors, taproot trees,
FROST threshold signatures — is implemented by hand on top of BouncyCastle's
low-level primitives, and verified against the official BIP test vectors.

---

## Contents

- [Features](#features)
- [Technology](#technology)
- [Requirements](#requirements)
- [Building from source](#building-from-source)
- [Running the tests](#running-the-tests)
- [Reproducibility and release verification](#reproducibility-and-release-verification)
- [Usage](#usage)
- [Project structure](#project-structure)
- [Dependencies and third-party licenses](#dependencies-and-third-party-licenses)
- [Security](#security)
- [Known limitations](#known-limitations)
- [Contributing](#contributing)
- [License](#license)
- [Documentation](#documentation)
- [Credits](#credits)

## Features

### Forest Wallet (the wallet)

- **Address types**: legacy P2PKH (BIP-44), nested SegWit P2SH (BIP-49), native
  SegWit P2WPKH (BIP-84), and taproot P2TR (BIP-86) — per wallet, full
  derivation, signing and PSBT support for each. Mainnet, testnet3 and testnet4.
- **Multisig**: m-of-n P2WSH (BIP-48, BIP-67 sorted keys) with descriptor
  import/export; several independent local keys can live on one device.
- **Import**: seed phrase (12–24 words), account or master extended keys
  (spending and watch-only, with address-type auto-detection), output
  descriptors (`pkh` / `sh(wpkh)` / `wpkh` / `tr` / `wsh sortedmulti`).
- **Taproot policies**: import `tr(KEY,{TREE})` descriptors from Taproot Studio
  (watch-only or spendable); spend through the key path or through script leaves
  (timelocks, hashlock preimages, k-of-n).
- **FROST collaborative keys**: a t-of-n group of devices creates one taproot key
  that no single device holds; threshold signing produces one ordinary Schnorr
  signature, on-chain indistinguishable from a single-key spend.
- **Send flow**: live fee rates (mempool.space) or custom sat/vB or exact fee;
  coin control; per-output UTXO assignment; OP_RETURN outputs; RBF toggle;
  locktimes (height or calendar date); BIP-68 relative timelocks; per-input
  sighash types; MAX-spendable estimation; saved drafts.
- **Review before signing**: every transaction (including multisig) is built
  unsigned and signed only after a full review screen.
- **RBF & CPFP**: replace an unconfirmed payment at a higher fee, cancel it to
  any address, or fee-bump a stuck incoming payment with a child transaction.
- **PSBT air-gap**: offline signer (scan / paste / file), contribute inputs and
  outputs to external PSBTs, per-input sighash selection.
- **Animated QR**: interoperable BBQr (Sparrow, Nunchuk, Coldcard) and UR/BC-UR
  (BlueWallet, Keystone) export and scanning for PSBTs and transactions.
- **Offline mode**: balance, history and UTXOs cached on every sync; spending
  can be built and signed fully offline — only broadcasting needs a connection.
- **Server connections, per wallet**: public Esplora (mempool.space /
  blockstream.info / custom URL), private Electrum server (TCP/TLS), or fully
  offline — chosen at creation so a new wallet never leaks addresses before you
  decide.
- **Security**: app lock (PIN/password), per-wallet passwords with per-action
  protection, optional AES-256-GCM wallet-file encryption, encrypted
  backup/restore of everything (wallets, labels, history of given-out
  addresses) in one password-protected file.
- **Tools**: transaction/PSBT decoder with broadcast, address inspector, fee
  simulator, message signing & verification, derivation explorer, keys browser
  with WIF reveal, UTXO freezing, history analysis and wallet health.

### Taproot Studio (the policy designer)

- **Zero permissions, fully offline** — not even internet.
- **Visual condition builder**: spending conditions as free-form trees — keys,
  k-of-n keys, unlock dates/heights, delays, and hashlock secrets (SHA-256,
  RIPEMD-160, HASH160, HASH-256) combined with ALL / ANY / at-least-k groups,
  nested arbitrarily. No raw scripts or hex editing exposed.
- **Templates**: cold storage (2-of-3), inheritance (2-of-3 + 6-month
  timelock), vault (hot key path + delayed cold key), payment secret (hashlock
  + refund).
- **Visual tree view** of every spending path, plus a technical tap-tree
  inspector (leaf hashes, merkle paths, control blocks, scripts).
- **"Can you spend it?" simulator**: tick the keys a spender holds, pick a date
  and coin age — every spending path gets a live verdict.
- **FROST wizard**: run threshold key generation across 2–100 devices with
  copy/paste texts, shares encrypted under a group passphrase (or plaintext for
  test groups); mid-ceremony state survives app closes and can be resumed.
- **Descriptor export**: watch-only or private variants, QR / copy / file.
  Standard combinations export as canonical miniscript descriptors (Sparrow /
  Core compatible); anything else compiles to tapscript inside the descriptor.

## Technology

- **Kotlin** 2.0, **Jetpack Compose** + Material 3 (both apps)
- **Gradle** 8.9 with the Gradle wrapper, AGP 8.7.3
- **BouncyCastle** for secp256k1 / hashing primitives only — all wallet logic
  is project code
- **OkHttp** for the Esplora and Electrum clients
- **ZXing** for QR rendering and camera scanning
- `:core` is a pure Kotlin/JVM library (zero Android dependencies) shared by
  both apps — the Bitcoin engine, unit-tested against official BIP vectors

## Requirements

- **To use the apps**: Android 8.0+ (API 26).
- **To build**: JDK 17+ (verified with OpenJDK 21), Android SDK (platform 35).
  The Gradle wrapper (`./gradlew`) downloads Gradle itself — no local Gradle
  install needed.

## Building from source

```bash
git clone <repository-url>
cd forest-wallet

# Point the build at your Android SDK (one of):
export ANDROID_HOME=/path/to/android-sdk
# or create local.properties with: sdk.dir=/path/to/android-sdk

./gradlew :app:assembleDebug     # Forest Wallet  -> app/build/outputs/apk/debug/
./gradlew :studio:assembleDebug  # Taproot Studio -> studio/build/outputs/apk/debug/
./gradlew :app:assembleRelease   # unsigned release APKs (reproducible —
                                 #   see docs/REPRODUCIBLE-BUILDS.md)
```

Both debug APKs are debug-signed; install them like any sideloaded APK
("install unknown apps" must be allowed for your file manager). Release APKs
are unsigned — the signing procedure is documented in
[docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md).

## Running the tests

```bash
./gradlew :core:test               # the Bitcoin engine, against BIP test vectors
./gradlew :studio:testDebugUnitTest
./gradlew :app:testDebugUnitTest
```

## Reproducibility and release verification

- **Reproducible builds: verified locally.** Two consecutive from-clean
  release builds with the pinned toolchain produce **byte-identical APKs**
  (matching SHA-256) for both apps. This was confirmed on one machine only —
  cross-machine reproducibility is expected but not yet confirmed by an
  independent builder. Exact procedure, toolchain versions, and hashes:
  [docs/REPRODUCIBLE-BUILDS.md](docs/REPRODUCIBLE-BUILDS.md).
- **No release has been signed yet.** No release signing key exists (by
  design, keys never enter the repository). When releases are published,
  they will carry a `SHA256SUMS` file and APK signatures users can verify
  with `sha256sum -c` and `apksigner verify`. Until then, treat any APK
  claiming to be a release of this project as an untrusted rebuild:
  [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md).
- **Dependency transparency**: a full CycloneDX SBOM of every resolved
  third-party component ships in the repo:
  [docs/DEPENDENCIES.md](docs/DEPENDENCIES.md).

## Usage

1. Install **Forest Wallet** and create a wallet — for a first try, pick
   **testnet4** and fund it from a public testnet faucet.
2. (Optional) Install **Taproot Studio**, design a policy (or start from a
   template), and export its descriptor.
3. In the wallet: **Import wallet → Descriptor**, scan the studio's QR. The
   policy's conditions and spending paths appear in the wallet; script-path
   spending offers timelock / preimage / k-of-n flows.
4. FROST: run the studio's collaborative-key wizard on t devices, import the
   descriptor, and coordinate signing requests from the wallet's PSBT screen.

A ground-up explanation of everything taproot involved — Schnorr, tweaks,
trees, tapscript — is in [TAPROOT-GUIDE.md](TAPROOT-GUIDE.md).

## Project structure

```
:core   pure Kotlin/JVM — the Bitcoin engine (no Android dependencies)
          crypto/      BIP-39, BIP-32, secp256k1, base58check, bech32/m, hashes
          script/      scriptPubKeys, multisig, address parse/encode
          transaction/ serialization, txid/wtxid, weight/vsize, BIP-143 sighash
          psbt/        BIP-174: sign, merge, finalize, extract
          taproot/     BIP-340/341/342, taptrees, descriptors, tapscript
          wallet/      accounts, address scan, coin selection & fees, repository
          explorer/    Esplora + Electrum clients
          crypto/      FROST threshold Schnorr (DKG, signing, transport)

:app    Forest Wallet — Compose UI, one-state-hub view model, screens for
        wallet list/detail, send, receive, PSBT, tools, settings

:studio Taproot Studio — Compose UI, offline project store, condition editor,
        FROST wizard/signing, tap-tree inspector, spend simulator
```

## Dependencies and third-party licenses

This project's own code is licensed **GPL-3.0-only** (SPDX:
`GPL-3.0-only`, see [LICENSE](LICENSE)). It depends on:

| Library | Version | License |
|---|---|---|
| BouncyCastle (`bcprov-jdk18on`) | 1.78.1 | MIT-style Bouncy Castle Licence |
| OkHttp | 4.12.0 | Apache 2.0 |
| kotlinx-serialization-json | 1.7.3 | Apache 2.0 |
| kotlinx-coroutines | 1.9.0 | Apache 2.0 |
| AndroidX / Compose / Material 3 | BOM 2024.10.01 | Apache 2.0 |
| ZXing core + Android embedded | 3.5.3 / 4.3.0 | Apache 2.0 |
| JUnit 4 (tests only) | 4.13.2 | EPL 1.0 |

All runtime dependencies use MIT or Apache-2.0 licenses, which are
GPL-3.0-compatible; they keep their own licenses and are not covered by this
project's GPL. JUnit is EPL-licensed but test-only — it is not distributed
in any APK. The full dependency inventory, license compatibility notes, and
CycloneDX SBOMs are in
[docs/DEPENDENCIES.md](docs/DEPENDENCIES.md).

## Security

- **Minimal permissions**: Forest Wallet requests `INTERNET` (chain data) and
  `CAMERA` (QR scanning) only. Taproot Studio requests **no permissions**.
- **Keys stay in app-private storage**; the recovery phrase and private keys are
  revealed only through explicit, warned actions, optionally behind a wallet
  password. Optional wallet-file encryption (AES-256-GCM, PBKDF2 120k
  iterations).
- **No telemetry, no accounts, no third-party servers beyond the chain-data
  server you choose** (public Esplora, your own Electrum server, or offline).
- Wallets made on a testnet do mainnet-unusable derivations by design.

See [SECURITY.md](SECURITY.md) for how to **privately report a
vulnerability** (GitHub's private vulnerability reporting — never a public
issue), responsible disclosure guidelines, and the full threat model. A
guide for independent security reviewers — the security-critical code map,
trust assumptions, and where an audit should focus — is in
[docs/SECURITY-ARCHITECTURE.md](docs/SECURITY-ARCHITECTURE.md).

**This project has not undergone an independent security audit.** The crypto
core is tested against official BIP test vectors, but no external review has
happened; use accordingly.

## Known limitations

- Wallet-file encryption is app-level, not hardware-backed (no Android
  Keystore involvement yet).
- FROST script-path spending currently requires manually pasting the leaf
  script and control block from the studio's tap-tree inspector.
- Descriptor import covers the descriptor forms listed above — not arbitrary
  miniscript.
- Fee-rate and address-type displays assume standard scripts; exotic tapscripts
  are estimated, not exact.
- Release builds are unsigned by default; there is no CI pipeline yet. The
  signing and checksum process is documented in
  [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) — no signing key exists
  so far.

## Contributing

Bug reports, fixes and well-scoped improvements are welcome — see
[CONTRIBUTING.md](CONTRIBUTING.md). For behavioral or cryptographic changes,
tests that reproduce the issue are required.

## License

Copyright (C) 2026 aloietty.

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, version 3 (GPL-3.0-only, SPDX: `GPL-3.0-only`). See
[LICENSE](LICENSE) for the complete license text.

Third-party dependencies keep their own licenses (see the table above);
nothing in this repository re-licenses them.

## Documentation

- [TAPROOT-GUIDE.md](TAPROOT-GUIDE.md) — taproot from the ground up, and where
  each piece lives in this codebase
- [CHANGELOG.md](CHANGELOG.md) — release history
- [SECURITY.md](SECURITY.md) — vulnerability reporting, disclosure policy,
  threat model
- [docs/SECURITY-ARCHITECTURE.md](docs/SECURITY-ARCHITECTURE.md) — audit guide:
  security-critical code map, assumptions, focus areas
- [docs/REPRODUCIBLE-BUILDS.md](docs/REPRODUCIBLE-BUILDS.md) — toolchain,
  procedure, verification status and hashes
- [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) — release signing and
  checksum verification
- [docs/DEPENDENCIES.md](docs/DEPENDENCIES.md) — dependency inventory, license
  compatibility, SBOMs

## Credits

Created by **aloietty**. Developed by aloietty with the assistance of AI tools.
