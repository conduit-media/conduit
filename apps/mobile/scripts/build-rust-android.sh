#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
source "$repo_root/apps/mobile/scripts/p2p-build.sh"
out="$repo_root/apps/mobile/native/android/$conduit_p2p_mode"
export CARGO_TARGET_DIR="$repo_root/target/mobile/$conduit_p2p_mode"

# A device or emulator uses one of these. Set CONDUIT_ANDROID_ABIS to build only that one.
all_abis=(arm64-v8a armeabi-v7a x86_64)
read -ra abis <<< "${CONDUIT_ANDROID_ABIS:-${all_abis[*]}}"
targets=()
for abi in "${abis[@]}"; do
  [[ " ${all_abis[*]} " == *" $abi "* ]] || {
    echo "CONDUIT_ANDROID_ABIS must list any of: ${all_abis[*]}" >&2
    exit 1
  }
  targets+=(--target "$abi")
done

command -v cargo >/dev/null
command -v cargo-ndk >/dev/null || {
  echo "cargo-ndk is required: cargo install cargo-ndk --version 3.5.4 --locked" >&2
  exit 1
}

# Android 15+ devices may use 16 KB memory pages. NDK r28 aligns to that by
# default; setting it here keeps older NDKs producing compatible libraries.
page_size_flags="-C link-arg=-Wl,-z,max-page-size=16384"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="$page_size_flags"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS="$page_size_flags"
export CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="$page_size_flags"

mkdir -p "$out"
cargo ndk \
  --manifest-path "$repo_root/packages/mobile-bridge/Cargo.toml" \
  --platform 26 \
  "${targets[@]}" \
  --output-dir "$out" \
  build --release --locked --no-default-features "${conduit_p2p_features[@]}"

# Gradle packages every folder here, so drop libraries left by an earlier, wider build.
for abi in "${all_abis[@]}"; do
  [[ " ${abis[*]} " == *" $abi "* ]] || rm -rf "${out:?}/$abi"
done
