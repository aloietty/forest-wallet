# Security architecture — audit guide

This document maps Forest Wallet's security-critical code for independent
security reviewers: what to look at, what the design assumes, and where
mistakes would cost users money. It describes the code as shipped; it is not
a claim that the code is correct.

**Audit status: this project has not undergone an independent security audit.**

## Trust model

| Trust boundary | Stance |
|---|---|
| User's device | Trusted while locked-in-use; physical compromise of an unlocked device defeats app-level protections |
| Chain-data server (Esplora / Electrum) | **Untrusted** for correctness; balances/history/UTXOs are server-provided, addresses are derived locally |
| Scanned/pasted PSBTs, descriptors, QR payloads | **Untrusted input**, parsed before any signing decision |
| FROST co-signers / ceremony messages | Semi-trusted: threshold assumption holds only if fewer than t shares are compromised; transport is manual copy/paste |
| Android platform & other apps | Standard app sandbox; no hardware key storage used |

Design stance: build the transaction **unsigned**, show it on a full review
screen, and sign only after explicit confirmation. Everything the user is
asked to trust is meant to be visible on that screen.

## Security-critical code map

All paths relative to the repository root. `:core` is pure Kotlin/JVM and
shared by both apps — it is where nearly all value-at-risk lives.

| Path | Role | Why it is security-critical |
|---|---|---|
| `core/src/main/.../crypto/` (Bip39, Bip32, Schnorr) | Seed → key derivation, BIP-340 Schnorr | A bug here loses or leaks keys |
| `core/src/main/.../crypto/Frost.kt` | FROST DKG + threshold signing | Nonce handling errors reveal the group key |
| `core/src/main/.../util/WalletCrypto.kt` | AES-256-GCM wallet-file encryption, PBKDF2 120k | Protects wallet files and backups at rest |
| `core/src/main/.../psbt/Psbt.kt` | BIP-174 parse/sign/merge/finalize | Parses **untrusted** PSBTs; builds the final transaction |
| `core/src/main/.../transaction/` | Serialization, txid, weight/fee, BIP-143/341 sighashes | Wrong sighash = signature for the wrong transaction |
| `core/src/main/.../script/` + `taproot/` | Script types, tap trees, BIP-371, tapscript spending | Script/leaf mix-ups redirect funds |
| `core/src/main/.../wallet/` | Accounts, address scan, coin selection & fee estimation | Fee bugs silently overpay |
| `core/src/main/.../explorer/` | Esplora (OkHttp) + Electrum (TCP/TLS) clients | Ingests untrusted server data |
| `studio/.../PolicyCompiler.kt`, `PolicyBuilder` | Policy → script/descriptor compilation | Studio-authored scripts are spent by the wallet |
| `studio/.../FrostFlow.kt` | FROST ceremony state machine | Share material on the studio side |
| `app/.../MainViewModel.kt`, `SignPsbtScreen.kt` | Signing orchestration, review-before-sign UI | The last line of defense |

## Randomness

Entropy comes from `java.security.SecureRandom` (Bip39 mnemonic generation,
BIP-32 key generation, Schnorr nonces, FROST DKG polynomials and nonces,
wallet-file AES IVs). BouncyCastle's `HMacDSAKCalculator` (deterministic,
RFC-6979-style) is used for ECDSA message signing. Reviewers should check
nonce generation in `Schnorr.kt` and `Frost.kt` first: nonce reuse or bias
in either is a direct key-recovery bug.

## Design decisions worth knowing

- **Bitcoin stack written from scratch** on top of BouncyCastle primitives
  (EC point math, RIPEMD-160, HMAC-SHA-512, PBKDF2) — no third-party
  wallet library. The trade: a small, reviewable surface, but no
  battle-tested implementation underneath.
- **`allowBackup=false`** in both apps: Android cloud/adb backup will not
  carry wallet files off the device.
- **Permissions minimized**: the wallet takes `INTERNET` + `CAMERA` only;
  the studio takes none.
- **Testnet/mainnet separation is structural**: testnet wallets derive
  mainnet-unusable keys by design, so cross-network confusion cannot spend
  mainnet coins.
- **No telemetry, no accounts, no analytics** — the only network peer is the
  chain-data server the user picks per wallet, chosen at creation so a new
  wallet leaks no addresses before the user decides.
- **Fixed-key taproot (BIP-86-style) wallets show a single address** by
  design; there is no address-index UI to misuse.
- **Review-then-sign**: every transaction, including multisig and PSBT
  flows, is rendered on a full review screen before any signature is
  produced.

## Where an audit should focus

Ordered by value-at-risk:

1. **FROST nonce handling and DKG math** (`Frost.kt`, `FrostFlow.kt`,
   `FrostSession`): bias, reuse, missing commitment checks.
2. **Sighash correctness** (`SighashAndTransaction`, BIP-143/341): a
   mismatch signs a different transaction than reviewed.
3. **PSBT parser robustness** (`Psbt.kt`): crafted field lengths, partial
   witnesses, integer overflows, merge conflicts — all reachable from
   scanned QR codes.
4. **Fee and coin selection** (`wallet/`): dust, overpayment, RBF/CPFP fee
   math, MAX-spendable estimation.
5. **Wallet-file crypto** (`WalletCrypto.kt`): AEAD nonce management,
   PBKDF2 parameters, key caching in memory.
6. **Descriptor & policy compilation** (`TrDescriptors`, `PolicyCompiler`):
   mis-compiled scripts spend to wrong keys; descriptor checksum handling.
7. **Untrusted server data** (`explorer/`): TLS validation, response
   parsing (kotlinx-serialization of server-controlled JSON), and how
   server-provided UTXOs/addresses reach the review screen.
8. **Side channels**: logging of sensitive values, clipboard lifetime,
   screen contents visible in recents.

## Test coverage as shipped

- `:core` — 217 unit tests across 20 classes, including official BIP test
  vectors (BIP-32/39, BIP-340/341 vectors, bech32) and a FROST script-path
  2-of-3 leaf-signing end-to-end test.
- `:studio` — 40 unit tests (policy builder/compiler, FROST flow, seed/key
  generation, tap-tree inspector, security tests).
- `:app` — no separate unit-test source set (its logic lives in `:core`).

Passing tests are necessary, not sufficient: they were written alongside the
code and share its assumptions. Independent review of the above areas is the
missing piece — see SECURITY.md for how to report findings.
