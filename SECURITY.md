# Security policy

Forest Wallet is a self-custody Bitcoin wallet: its job is to keep private keys
under the user's control. Security reports are taken seriously and handled
with care. This document explains how to report a vulnerability, what happens
next, and where the wallet's security boundaries lie.

## Reporting a vulnerability

**Do not open a public issue for anything security-sensitive.**

Report privately through GitHub's built-in private vulnerability reporting:

1. Open the repository on GitHub.
2. Go to the **Security** tab → **Report a vulnerability** (private advisory).
3. Fill in the report using the template below.

If private vulnerability reporting has not been enabled on the repository yet,
or you cannot use it, contact the repository owner through the contact channel
listed on their GitHub profile. **No dedicated security email address exists at
this time** — treat any email address claiming to be an official security
contact for this project as suspicious.

## What to include in a report

- The **app and exact version** (Forest Wallet or Taproot Studio, version and
  version code, visible in Settings → About).
- The **Android version and device model**.
- **Step-by-step reproduction** instructions, ideally minimal.
- Whether real funds or testnet funds were involved.
- For crypto bugs: the relevant transaction, PSBT, descriptor, or test vector
  (redact private keys, mnemonics, and FROST shares first).
- Your assessment of impact (e.g. "private key can be recovered when …").
- Whether you intend to publish the finding, and when.

Please **do not** include live mainnet private keys, seed phrases, or wallet
passwords in a report — a redacted reproduction is enough.

## Responsible disclosure

- Report privately first; give the project the chance to fix the issue before
  public disclosure.
- Coordinated disclosure: after a fix ships, public discussion and credit are
  welcome. If you have a preferred disclosure date, say so; a reasonable
  window will be respected. No fixed response or fix timelines are promised —
  this is a small project — but reports will not sit unacknowledged.
- Safe harbor: good-faith research that respects user privacy and does not
  degrade service for others will not be pursued legally.
- Testing against wallets that hold real mainnet funds is at your own risk;
  prefer a dedicated test device with testnet wallets.

## How reports are handled

1. **Acknowledgment** of receipt via the private reporting thread.
2. **Triage**: reproduction, impact assessment, classification
   (critical / high / medium / low).
3. **Fix and tests**: the fix lands with a regression test.
4. **Release and disclosure**: a patched release is published, the advisory is
   coordinated with the reporter, and credits are given unless anonymity is
   requested.

No response-time guarantees are made at this stage.

## Security issues specific to Bitcoin wallets

The following classes of bugs are in scope and particularly wanted:

- **Key exposure**: private keys, seed phrases, or FROST shares recoverable
  from device storage, backups, logs, or crash dumps.
- **Signing bugs**: nonce reuse or bias in Schnorr/ECDSA/FROST signing,
  incorrect sighashes (BIP-143/341), malleable transaction construction,
  signature forgery, fingerprinting of key path vs script path.
- **PSBT handling**: parser confusion on malformed PSBTs, incorrect merging,
  fee inflation or output substitution between review screen and signature.
- **Address handling**: derivation or checksum errors that send funds to
  wrong addresses; clipboard/QR content substitution.
- **Backup/restore**: wallet-file encryption weaknesses (AES-256-GCM,
  PBKDF2 120k), nonce reuse, downgrade or restore-confusion attacks.
- **Randomness**: weak or predictable randomness from `SecureRandom` usage.
- **Untrusted server data**: poisoning from Esplora/Electrum servers
  (censorship, fake balances/UTXOs, address substitution) — the wallet
  should never sign based on server data without local review.
- **Supply chain**: malicious or compromised third-party dependencies.
- **Denial of service**: crafted QR payloads, descriptors, or PSBTs that
  crash the app at signing time.

## Scope

**In scope**: anything in this repository that affects key generation and
storage, transaction construction and signing, FROST ceremonies, backup
encryption, descriptor and PSBT parsing, or the security of the data shown to
the user for verification.

**Out of scope**: the user's chosen third-party chain-data servers, the
security of the user's device or Android platform, attacks requiring physical
possession of an unlocked device, and social engineering.

## Known security limitations

- **No independent security audit has been performed.** The crypto core is
  tested against official BIP test vectors, but it has not been reviewed by
  an external security firm.
- Wallet-file encryption is **app-level only** (AES-256-GCM with
  PBKDF2-derived keys) — no Android Keystore / hardware backing yet.
- FROST shares of groups created **without** a group passphrase are stored
  unencrypted by design and are marked so in the UI.
- FROST ceremony messages travel by copy/paste between devices; the transport
  is user-mediated (no authenticated channel).
- Chain data (balances, history, UTXOs) comes from user-chosen servers and is
  not independently verified against full-node consensus.
- Debug APKs circulating outside this repository are debug-signed; users
  should verify signatures and checksums of any binary they did not build
  themselves (see [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md)).

For the security architecture, trust assumptions, and the areas that most
deserve audit attention, see
[docs/SECURITY-ARCHITECTURE.md](docs/SECURITY-ARCHITECTURE.md).
