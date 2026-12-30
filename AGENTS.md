# Working in this repository

Several checkouts are often built at once on the same machine, and together they
can use up its CPU and memory.

- **Heavy commands:** prefix every Gradle build, Cargo build, test or Clippy run,
  and full `pnpm check`, `pnpm test` or `pnpm build` with `scripts/heavy`. It
  queues them across checkouts. Run it in the background when your shell has a
  timeout, because it may wait first. Wrap several steps as one command:
  `scripts/heavy bash -c 'cargo clippy && cargo test'`.
- **Android Rust libraries:** for an emulator on a PC, build only its type:
  `CONDUIT_ANDROID_ABIS=x86_64 nix develop .#android -c apps/mobile/scripts/build-rust-android.sh`.
- **While you iterate:** run only the affected package or test class. Run the full
  checks once, before you push.
- **Emulators:** shut down the ones you started when you finish.

The checks for each part are in [docs/development.md](docs/development.md) and
[docs/mobile-development.md](docs/mobile-development.md). Conventions for changes
and pull requests are in [CONTRIBUTING.md](CONTRIBUTING.md).
