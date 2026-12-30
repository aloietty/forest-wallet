# Taproot, explained from the ground up

A companion to this repo's two apps (Forest Wallet + Taproot Studio). Everything
below is implemented somewhere in `:core` — the mapping table at the end shows
where.

---

## 0. The one-paragraph version

A taproot output locks coins to a single public key — the **output key** — that
is *tweaked* (mathematically blended) from an **internal key** you choose and
the hash of a secret **script tree**. Spending can happen two ways: the **key
path** (one plain Schnorr signature, indistinguishable from an ordinary
single-signature wallet — this is where FROST threshold signing hides), or the
**script path** (reveal one leaf of the tree plus a proof it was really in
there — all other branches stay hidden forever). Either way, while the coins
sit unspent, the blockchain sees nothing but a 32-byte key. That's the whole
trick; everything else is detail.

## 1. Schnorr signatures (BIP-340) — the foundation

Before taproot, Bitcoin used ECDSA. Taproot's key path uses **Schnorr**, and
the choice is about algebra, not fashion.

A Schnorr signature is `(R, s)` where, for private key `x` and public key
`P = x·G`:

```
R = k·G                     (k = the nonce, a fresh secret random number)
s = k + H(R‖P‖m)·x   (mod n)
```

Verification is one elegant equation:

```
s·G = R + H(R‖P‖m)·P
```

Properties that matter:

- **64 bytes** (R's x-coordinate + s), vs ~70–72 for DER-encoded ECDSA. No
  malleability, no length games.
- **Linear in the secret.** If three people hold shares of a key, their partial
  signatures literally add up to one valid signature. That's impossible with
  ECDSA, because ECDSA's `r = (k·G).x mod n` non-linearly mangles the nonce.
  Linearity is what makes **MuSig2** (n-of-n) and **FROST** (t-of-n) work:
  `P = P₁+P₂+P₃` is a normal-looking key, and cooperating signers produce a
  *single* signature under it. This repo's whole FROST feature is that sentence.
- **32-byte x-only public keys.** Taproot drops the "even/odd" prefix byte
  entirely: a key is just its x-coordinate, with the convention that the point
  is the even-Y one. The secret holder compensates by negating `x` if their
  point is odd (`lift_x`). This shaves 1 byte and *caused real work in this
  repo* — FROST's odd-Y share negation and the `b` sign factor in the sign
  equation exist because of it.
- **Nonces are sacred.** Reuse `k` for two signatures and the private key falls
  out algebraically. This is why FROST signers commit to *two* nonces and the
  coordinator binds them (`ρ` binding factors) — a malicious coordinator can't
  grind nonce choices into leaked key material.
- **Batch verification.** Many signatures verify faster together.

## 2. The output: internal key + tweak = output key (BIP-341)

A taproot output's script is just:

```
OP_1 <32-byte output key Q>        (hex: 5120 …)
```

and its address is the bech32m encoding of `Q` (`bc1p…` on mainnet — the `p`
is the witness version 1; bech32m, BIP-350, fixes a bech32 quirk).

`Q` is where the cleverness lives:

```
t  = TaggedHash("TapTweak", internal_key ‖ merkle_root)   (root omitted if no scripts)
Q  = P + t·G                    (P = internal key)
```

So `Q` is a public key that *commits*, hash-wise, to two things at once:
**who** holds the key path (`P`) and **what scripts** are allowed instead
(merkle root). The tweak `t` is like a private key the tree "knows": to sign
the key path you need `x + t`, which you can only compute if you know the
internal secret *and* the exact tree — you can't sign for a key tweaked by a
different tree.

Two consequences worth internalizing:

- **Internal key vs output key**: never sign with `P`; the chain only ever
  checks `Q`. Every key-path signature (including FROST aggregates) is a
  signature under `Q`, and the challenge hash commits to `Q`.
- **Same key, different trees, no linking**: reuse `P` in two projects with
  different trees and you get two unrelated-looking `Q`s. The tweak is a
  one-way blend.

Why bother mixing the tree into the *key* instead of just hashing them
separately? Because then a key-path signature alone — 64 bytes, no tree, no
proof — suffices to prove you had the right to spend under that tree's
commitment. The tree rides along in the tweak, silently.

## 3. Spending path A: the key path

Witness: `[sig]`. That's all. One BIP-340 signature under `Q`, sighash
default.

```
tx input:  prev P2TR output
witness:   <64-byte Schnorr signature under Q>
```

To the world, this spend is *identical* whether:

- it's a plain single-sig wallet (BIP-86),
- it's a 2-of-3 FROST group (this repo's headline feature),
- it's three friends using MuSig2,
- it's a Lightning cooperative close,
- or there was a 500-branch script tree attached that everyone chose not to use.

Nobody can tell. That's the privacy pitch: *cooperation is invisible;
complexity costs nothing until you need it.*

The signer needs the tweaked secret `x + t` (mod n) — `Taproot.tweakedSecretKey`
in this repo — or, in FROST's case, the *group's* effective secret must equal
the tweaked key's secret, which is why FROST signing adds `b·c·t` (the tweak
term) into the aggregate.

## 4. Spending path B: the script path (MAST)

The other side of the tree. Build a binary **merkle tree** whose leaves are
scripts ("tapleaves"):

```
                 root (fed into the tweak)
                /    \
            hash     hash             ← TapBranch(lesser ‖ greater)
            /  \      /  \
      leaf₁  leaf₂  leaf₃  …          ← TapLeaf(version ‖ script)
   "2-of-3      "after     "SHA-256
    keys"        2027"      secret"
```

To spend via a leaf you reveal:

```
witness:   <stack args for the script> <the script> <control block>
```

The **control block** = 1 header byte (leaf version + parity of P) + `P` +
one hash per tree level (the merkle path). The verifier recomputes the leaf
hash, folds it with the path to get the root, recomputes `Q = P + t·G`, checks
it equals the output's key — then runs the script.

What stays hidden: every other leaf's *content*. Their hashes (as path
siblings) appear, but not what they say. A vault with 40 emergency branches
reveals the one branch used; the other 39 remain opaque. Cost of a tree of
1000 leaves: ~10 hashes in the path — logarithmic. This is **MAST**
(Merklized Alternative Script Trees), a decades-old idea that taproot finally
shipped.

## 5. Tapscript (BIP-342) — the language of the leaves

Leaf scripts look like legacy Bitcoin Script but run under new rules:

- **Schnorr CHECKSIG**, keys pushed as **32-byte x-only**.
- **`OP_CHECKSIGADD`** replaces `OP_CHECKMULTISIG` (which wasted a dummy
  stack item and verified in quadratic time). `multi_a(2, A, B, C)` compiles
  to `A CS B CSA C CSA <2> NUMEQUAL` — count the valid sigs, compare.
- **Sigops budget = 50 + witness size in bytes, each executed signature
  opcode −50**: a script pays for the signatures it demands, no free lunch —
  and a normal 64/65-byte signature always brings its own ≥50 bytes of
  witness, so honest scripts never hit the budget.
- **The 10,000-byte script size and 201-opcode limits are GONE** in tapscript
  (consensus): scripts are bounded only by block weight.
- **Stack elements stay ≤ 520 bytes by consensus**, but default relay policy
  caps each *witness data item* at **80 bytes** (script and control block
  exempt). Schnorr keys/sigs are 32/65 bytes; hash preimages are why it's not
  zero. (This repo pins hashlock preimages at 32 bytes with an explicit `SIZE`
  check — anti-malleability, matching the miniscript convention for `sha256()`
  fragments.)
- **`OP_SUCCESSx` opcodes** and the **annex** byte: reserved soft-fork
  escape hatches, so future upgrades won't need a new address type.
- **SIGHASH_DEFAULT** behaves like ALL; the sighash itself (BIP-341) commits
  to *all* spent amounts and scriptPubKeys and (by default) all outputs —
  hardware-wallet blind-signing attacks from the segwit era don't carry over.

Everything Studio's policy designer builds — k-of-n keys, `after`/`older`
timelocks, SHA-256 secrets, nested ALL/ANY/threshold groups — compiles into
exactly this tapscript, and standard combinations also export as canonical
miniscript that Sparrow/Core will parse identically.

## 6. Descriptors — how wallets talk about all this

`tr(KEY, {TREE})` (BIP-386) is the portable notation for a whole construction:

```
tr(02a1b2…, {pk(xpub…/1/*/<0;1>), multi_a(2, K1, K2, K3)})
 └─internal key └─ the tree, in brace notation
```

A descriptor fully regenerates addresses and scripts; it's checksummed
(BIP-380) against typos. Studio exports it, the wallet imports it (including
watch-only), and a raw-hex internal key (like a FROST group key) imports as a
fixed-address watch-only account.

**"Key ring" is not a protocol term** — it's Studio's name for the project's
pool of keys: seed-derived ring keys at `m/86'/coin'/0'/1/<index>` plus
imported xprv/xpub/hex keys. Policy conditions pick keys out of the ring; the
seed's own wallet keys (BIP-86) sit at `m/86'/coin'/0'/0/*`.

## 7. FROST on top — threshold without a chain footprint

FROST (FROST2 in `Frost.kt`) is *not* a Bitcoin rule. The chain never knows it
exists. It is an off-chain protocol for a group to *share* one private key so
that:

- key generation (DKG) produces shares with no single device ever seeing the
  secret (Feldman commitments + proofs of possession in the DKG packages);
- any `t` of `n` can run two signing rounds (nonce exchange, then partial
  signatures) and add them into **one** 64-byte signature under the group key;
- fewer than `t` learn nothing that lets them sign — no key reconstruction,
  no "the sum walked out the door" scenario.

Then the group key becomes the taproot **internal key**, the tweak hides
whatever script tree (if any) behind it, and the spend is a bare key-path
signature. 2-of-3 multisig used to cost ~3 signatures and a visible
`CHECKMULTISIG` script on chain; FROST-2-of-3 costs one signature and looks
like a grandma's single-sig wallet. That contrast *is* taproot's promise,
realized.

## 8. So what can taproot do? (the honest list)

**Yes, natively:**

| Capability | How |
|---|---|
| Cheapest possible single-sig | key path, ~57.5 vB inputs, BIP-86 wallets |
| Invisible multiparty (n-of-n, t-of-n) | key aggregation (MuSig2/FROST) under one key |
| Hidden fallback scripts | tweak + MAST; only the used leaf is ever revealed |
| Efficient many-branch policies | merkle proofs are logarithmic |
| Cleaner multisig script (when visible) | `CHECKSIGADD`/`multi_a`, linear sigop cost |
| Stronger sighash (amounts committed) | BIP-341 sighash |
| Faster chain verification | batch Schnorr |
| Room to grow without new address types | annex, `OP_SUCCESSx`, leaf versions |

**No — and this is the boundary of "all taproot can do":**

- **No covenants / introspection.** A script cannot read amounts, addresses or
  scripts of the transaction it creates, so it can't enforce "whatever leaves
  here must go back to a vault" — real vaults need more than taproot.
- **No loops, no state, no recursion.** Still a one-shot stack machine with
  bounded execution.
- **No cross-input signature aggregation** (designed for, never enabled).
- **No ANYPREVOUT** — the sighash flag eltoo/LN-Symmetry needs; not active.
- **No 64-bit arithmetic, no TXHASH, no OP_CAT, no CTV** — each has live
  proposals; none activated. Taproot's soft-fork hooks exist precisely so
  these can land later.
- **Script path still leaks**: the used leaf, its position, and the internal
  key are revealed on spend (key path reveals nothing).
- **Not quantum-anything.** Same secp256k1, just a nicer signature on it.

Roughly: *taproot made spending private when everyone cooperates, cheap when
the policy is simple, and honest about cost when it isn't. It did not make
Script Turing-complete, and it did not remove the need for trust — it removed
the need to expose structure.*

## 9. Where each concept lives in this repo

| Concept | Code |
|---|---|
| Schnorr sign/verify, tagged hashes | `core/…/crypto/Schnorr.kt` |
| x-only keys, lift_x, negation | `core/…/crypto/Ecc.kt` |
| tweak `t`, output key `Q`, tweaked secret | `core/…/crypto/Taproot.kt` |
| leaf/branch hashing, merkle paths, control blocks | `core/…/taproot/Taptrees.kt` |
| `tr(KEY,TREE)` descriptors | `core/…/taproot/TrDescriptors.kt` |
| bech32m addresses (`bc1p…`) | `core/…/crypto/Bech32.kt` |
| BIP-341 sighash (key + script path) | `core/…/transaction` + `PsbtSigner` |
| tapleaf compilation (multi_a, timelocks, hashlocks) | `studio/…/PolicyCompiler.kt` |
| key ring (seed keys, imports, NUMS) | `studio/…/PolicyBuilder.kt`, `Model.kt` |
| FROST DKG + threshold signing | `core/…/crypto/Frost.kt`, `FrostSession.kt`, `studio/…/FrostFlow.kt` |
| fixed-key watch-only accounts (`tr(HEX)` import) | `core/…/wallet/Accounts.kt`, `Descriptors.kt` |
| P2TR input sizing (58 vB) | `TxSizes` in `core/…/wallet/SendService.kt` |
