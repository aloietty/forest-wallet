# Contributing

Thanks for considering a contribution.

## Ground rules

- **Do not commit secrets, real mnemonics, or mainnet private keys.** Test
  vectors and testnet material only.
- Contributions are accepted under the project's license, **GPL-3.0-only**
  (see [LICENSE](LICENSE) and the compatibility notes in
  [docs/DEPENDENCIES.md](docs/DEPENDENCIES.md)).
- This project handles real money. Changes to cryptography, signing, fee
  math, or serialization **must** come with tests — ideally a test that fails
  before the fix and passes after.
- Keep the two-app architecture: Bitcoin logic belongs in `:core` (pure
  Kotlin/JVM, no Android imports); UI belongs in `:app` or `:studio`.

## Workflow

1. Fork, create a branch named for the change (`fix/…`, `feature/…`).
2. Make the change, with tests.
3. Run the suite:

   ```bash
   ./gradlew :core:test :studio:testDebugUnitTest :app:testDebugUnitTest
   ```

4. Open a pull request describing **what** changed and **why**. For crypto
   changes, reference the BIP or test vectors involved.

## Code style

Standard Kotlin style (`kotlin.code.style=official`), 4-space indent, no
generated-code commits (build outputs are gitignored). Keep UI copy in plain
English, plain sentences — the project's tone.

## Reporting bugs

Open an issue with: the app and version, Android version, what you did, what
happened, what you expected. For anything security-sensitive, see
[SECURITY.md](SECURITY.md) instead of a public issue.
