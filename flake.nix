{
  description = "Conduit media operating system";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
    # Has the Rust standard library for Android, which nixpkgs does not.
    rust-overlay.url = "github:oxalica/rust-overlay";
    rust-overlay.inputs.nixpkgs.follows = "nixpkgs";
  };

  outputs = { self, nixpkgs, flake-utils, rust-overlay }:
    flake-utils.lib.eachDefaultSystem (system:
      let
        pkgs = import nixpkgs { inherit system; };
      in {
        devShells.default = pkgs.mkShell {
          packages = (with pkgs; [
            nodejs_22
            pnpm
            jdk17
            rustc
            cargo
            rustfmt
            clippy
            lld
            wasm-pack
            pkg-config
            openssl
            postgresql_17
          ]) ++ pkgs.lib.optionals pkgs.stdenv.isDarwin (with pkgs; [
            libiconv
          ]);

          shellHook = ''
            export RUST_BACKTRACE=1
          '';
        };

        # For apps/mobile/scripts/build-rust-android.sh and Gradle. The Android
        # SDK and NDK come from your own installation.
        devShells.android = pkgs.mkShell {
          packages = [
            ((rust-overlay.lib.mkRustBin { } pkgs).stable.latest.minimal.override {
              targets = [
                "aarch64-linux-android"
                "armv7-linux-androideabi"
                "x86_64-linux-android"
              ];
            })
            pkgs.cargo-ndk
            pkgs.jdk17
          ];
        };
      });
}
