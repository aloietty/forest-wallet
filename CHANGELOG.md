# Changelog

Forest Wallet (`:app`) and Taproot Studio (`:studio`) version together; each
entry names the app(s) it changed. Versions before v1.19.0 / studio 0.3.0 are
summarized as a block.

## [Unreleased]

Repository-only changes (no app code changes):

- Project license set to **GPL-3.0-only** (SPDX: `GPL-3.0-only`).
- Added the Gradle wrapper (Gradle 8.9, pinned).
- New documentation: expanded SECURITY.md (private vulnerability reporting,
  responsible disclosure), docs/SECURITY-ARCHITECTURE.md (audit guide),
  docs/REPRODUCIBLE-BUILDS.md, docs/RELEASE-PROCESS.md,
  docs/DEPENDENCIES.md with CycloneDX SBOMs for both apps.
- Verified: full test suite green and clean-release rebuilds byte-identical
  for both apps on the pinned toolchain.

## [Wallet 1.23.23 + Studio 1.0.0] — see it, simulate it, template it, threshold it

- **Studio**: the policy page draws the condition tree — every leaf rendered
  with box-drawing characters; a full-screen **"Can you spend it?" simulator**
  (tick held keys, pick a date and coin age, live verdicts for every path);
  **new-policy templates** (Cold storage 2-of-3, Inheritance, Vault, Payment
  secret); and **FROST group keys as spendable conditions** — a "group key"
  option in the key picker, usable as a single-signature atom.
- **Wallet**: collaborative signing gains a **script-path mode** — paste the
  leaf script and control block from the studio's tap-tree inspector, run the
  FROST ceremony, and the aggregate signature lands as `[sig, script, control]`
  per BIP-342. Core-verified end to end (2-of-3 group signing a leaf).

## [Wallet 1.23.22]

- Regression fix: "Show a new address" was accidentally removed for all derived
  wallets in 1.23.18; restored everywhere except fixed-key wallets.

## [Wallet 1.23.21]

- The animated-QR format picker (Forest frames / BBQr / UR) laid its chips in
  one non-wrapping row; inside the narrow transaction-QR dialog the UR chip was
  squeezed empty. The shared picker now wraps two per row, fixing every QR
  dialog.

## [Wallet 1.23.20 + Studio 0.9.0]

- Studio seed projects exported the internal key with a `/*` wildcard, so
  wallets imported the policy as a whole address chain; the export now pins the
  single key (`/0/0`) the studio actually shows. Wallet side: a bare `tr(KEY)`
  descriptor with a fixed key imports as a single-address wallet, matching
  `tr(KEY,TREE)` behavior. Wildcard descriptors from other wallets are
  unaffected.

## [Wallet 1.23.19]

- Cosmetic: the fixed-key wallets' keys screen card title became a plain
  "Address".

## [Wallet 1.23.18]

- Fixed-key taproot wallets (studio descriptors, single-key imports) have
  exactly one address by design: the receive screen no longer offers "Show a
  new address" or an index label, and explains why; the keys screen shows a
  single address card.

## [Wallet 1.23.17 + Studio 0.8.9]

- Rename wallets (⋮ menu → Rename wallet) and policies (✎ next to the policy
  name).

## [Wallet 1.23.16 + Studio 0.8.7]

- The FROST group passphrase became **optional** (blank = shares stored and
  transported unencrypted, clearly marked). Fixed the silent failure of
  "Continue as participant 1" (step 1 now displays errors). "Restore hidden"
  transactions became a **picker** (restore some, keep the rest hidden). The
  studio's secrets card labels hash and preimage rows with their algorithm.

## [Studio 0.8.8]

- The FROST keygen ceremony **survives app closes**: state snapshotted into the
  project as you go (encrypted with the group passphrase like finished shares),
  resumable from an "Unfinished keygen found" card; finishing or discarding
  clears the snapshot. DKG-state serialization round-trip is core-tested.

## [Wallet 1.23.15 + Studio 0.8.6]

- Studio: keys in the key ring can be renamed; the add-condition chooser lists
  the four hashlock algorithms as separate buttons. Wallet: **Clear** empties
  the listed history on this device (reversible via "Restore hidden").

## [Wallet 1.23.14 + Studio 0.8.5]

- **MAX-button fee bug fixed**: a max spend reserved fee for a change output it
  never creates (1 sat/vB effectively paying ~1.14 on a ~300 vB tx, exactly
  what mempool.space showed). The send review now shows the **true effective
  rate** (fee ÷ vsize) with deviation flagging. Transaction detail: tap any
  input/output address or outpoint to copy it. Fifth theme: **Classic**
  (black surfaces, bitcoin-orange).

## [Studio 0.8.4]

- A proper **Settings screen** (gear in the header) hosting the palette picker
  and security/backup, uncluttering the project list.

## [Wallet 1.23.13 + Studio 0.8.3]

- **All four palettes** (Moonlit forest, Walnut & parchment, Spruce teal,
  Riverstone) with a picker in the wallet's Settings and the studio's home;
  instant switching, remembered per app; status/navigation bars follow the
  chosen palette.

## [Wallet 1.23.12 + Studio 0.8.2]

- Palette: **spruce teal** (muted teal primary, dried-grass secondary, green-
  tinted dark surfaces) across both apps, chosen from four rendered mock-ups.

## [Wallet 1.23.11 + Studio 0.8.1]

- Green-heavy UI retracted to the previous neutral + orange palette after
  feedback; the studio kept it as its first real theme (it had been on
  Compose's default purple).

## [Wallet 1.23.10] / [1.23.9 + Studio 0.8.0] / [1.23.8] / [1.23.7]

- The rebrand series: name **Forest wallet**; white evergreen logo on forest
  green, redrawn as a many-leafed tree with a plain trunk; the wallet UI
  themed forest-green (later retracted); the QR format label renamed **Forest
  frames** (wire format unchanged — old QRs still scan).

## [Studio 0.7.1]

- The condition editor's group-mode chips (ALL / ANY / k of) mutated the model
  without recomposing — the selection appeared stuck on "ANY of". Group
  changes now refresh immediately; k became a typed field everywhere.

## [Wallet 1.23.6 + Studio 0.7.0]

- FROST groups up to **100 participants**; the k-of-n condition editor's
  stale-state, duplicate-key and k-stepper bugs fixed; **all four hashlocks**
  (SHA-256, RIPEMD-160, HASH160, HASH-256) as secret conditions end to end.

## [Wallet 1.23.5]

- Private internal key import (fixed-path xprv or WIF) makes a studio policy's
  key path spendable from the wallet.

## [Wallet 1.23.4]

- Fee math and signing errors fixed for taproot tree wallets (P2TR change
  output sizing, zero-fee warning).

## [Wallet 1.23.3]

- Spending unconfirmed coins (chained RBF-safe), with warnings.

## [Wallet 1.23.2]

- Fixed-key taproot wallets scan, spend and show their keys (one address by
  design; script-path ready).

## [Wallet 1.23.1 + Studio 0.6.1]

- Spend **through tree conditions**: leaf spending with timelocks, hashlock
  preimages, and k-of-n scripts; the send flow offers the policy's spending
  paths and builds the right witness.

## [Studio 0.6.0]

- Tap-tree inspector: per-leaf scripts (ASM/hex), leaf hashes, merkle paths,
  control blocks, reveal costs, and a JSON export.

## [Wallet 1.22.2 + Studio 0.5.0]

- Studio security: app lock, encrypted project backups; the wallet gained
  Electrum server support and wallet-file encryption.

## [Wallet 1.22.0 + Studio 0.4.0]

- **FROST multi-device signing**, end to end: threshold key generation across
  devices (shares encrypted under a group passphrase, Feldman commitments),
  PSBT signing requests, nonce/partial rounds with per-partial verification,
  one aggregate Schnorr signature on-chain indistinguishable from single-key.

## [Wallet 1.21.0]

- Honest fee preview (per-address-type output sizing, no OP_RETURN double
  count); the FROST core landed (DKG, two-round signing, tweak integration).

## [Wallet 1.20.0]

- Address types shown on the send screen (destination, source, review).

## [Wallet 1.19.0]

- Taproot policy import: `tr(KEY,{TREE})` descriptors, merkle-root tweak in
  signing (BIP-371), spending conditions shown in wallet detail.

## Earlier (wallet 1.0–1.18, studio 0.1–0.3)

- The wallet grew from first principles: hand-written BIP-32/39/44/49/84/86,
  BIP-143/174, four address types, multisig (BIP-48/67), descriptors, watch-only
  wallets, coin control, RBF, CPFP, offline mode, encrypted backups, animated
  QR (BBQr + UR + own frames), Electrum and Esplora connections, message
  signing, the raw builder, the decoder and the app lock. The studio arrived as
  the offline policy designer with the key ring, the eight canonical leaf
  types, free-form condition trees, and watch-only/private descriptor export.
