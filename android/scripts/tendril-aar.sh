#!/usr/bin/env bash
# Puts Tendril's Kotlin binding at android/build/tendril/tendril-android.aar.
#
# By default it downloads the public release asset tendril-android-$TENDRIL_VERSION.aar from
# github.com/agync/tendril, anonymously, and checks it against the SHA-256 pinned below. A
# mismatch fails before anything is copied into place.
#
# With TENDRIL_DIR set to a Tendril git checkout it builds the binding from source instead
# (the JNI shim and the Rust engine, arm64 only), for a Tendril that is not released yet.
#
#   TENDRIL_VERSION     the release to download (default 0.3.0)
#   TENDRIL_AAR_SHA256  the expected hash, for a version other than the pinned one
#   TENDRIL_DIR         a Tendril git checkout; builds from source instead of downloading
#   TENDRIL_REF         the commit or tag to build from TENDRIL_DIR (default v0.3.0)
#
# Build output lands under android/build, which is git-ignored. Nothing is installed.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="${TENDRIL_VERSION:-0.3.0}"
pinned_version="0.3.0"
pinned_sha256="ff2b93c4e57d3e4a355b1f52dc3802a8c60da5f8c9812a953888728c40f0dee7"
out="$here/build/tendril/tendril-android.aar"
dir="${TENDRIL_DIR:-}"

if [ -z "$dir" ]; then
  want="${TENDRIL_AAR_SHA256:-}"
  if [ -z "$want" ] && [ "$version" = "$pinned_version" ]; then
    want="$pinned_sha256"
  fi
  if [ -z "$want" ]; then
    printf 'android/tendril: no SHA-256 is pinned for Tendril %s. Set TENDRIL_AAR_SHA256 (from the release SHA256SUMS) or TENDRIL_DIR.\n' "$version" >&2
    exit 1
  fi
  mkdir -p "$here/build/tendril"
  tmp="$(mktemp -d "$here/build/tendril/dl.XXXXXX")"
  trap 'rm -rf "$tmp"' EXIT
  url="https://github.com/agync/tendril/releases/download/v$version/tendril-android-$version.aar"
  curl --fail --silent --show-error --location --retry 3 --output "$tmp/tendril-android.aar" "$url"
  got="$(sha256sum "$tmp/tendril-android.aar" | cut -d' ' -f1)"
  if [ "$got" != "$want" ]; then
    printf 'android/tendril: SHA-256 mismatch for %s\n  expected %s\n  got      %s\n' "$url" "$want" "$got" >&2
    exit 1
  fi
  mv -f "$tmp/tendril-android.aar" "$out"
  printf 'android/tendril: downloaded %s (sha256 %s)\n' "$out" "$got"
  exit 0
fi

ref="${TENDRIL_REF:-v0.3.0}"
if [ ! -d "$dir/.git" ]; then
  printf 'android/tendril: TENDRIL_DIR is not a Tendril git checkout: %s\n' "$dir" >&2
  exit 1
fi
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
ndk="${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -n 1)}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
clang="$(ls "$bin"/aarch64-linux-android*-clang 2>/dev/null | sort -V | awk -F'aarch64-linux-android|-clang' '$2 >= 26 {print $0; exit}')"
if [ -z "$clang" ] || [ ! -x "$clang" ]; then
  printf 'android/tendril: no Android NDK with an aarch64 clang for API 26 or later under %s. Install an NDK (sdkmanager "ndk;27.1.12297006").\n' "$sdk" >&2
  exit 1
fi
if ! rustup target list --installed 2>/dev/null | grep -qx aarch64-linux-android; then
  printf 'android/tendril: the Rust target aarch64-linux-android is missing. Run: rustup target add aarch64-linux-android\n' >&2
  exit 1
fi

src="$here/build/tendril-src"
rm -rf "$src"
mkdir -p "$src" "$here/build/tendril"
git -C "$dir" archive "$ref" | tar -x -C "$src"

(
  cd "$src"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$clang"
  export CC_aarch64_linux_android="$clang"
  export AR_aarch64_linux_android="$bin/llvm-ar"
  cargo build --release --target aarch64-linux-android -p tendril-ffi --lib -j 6
)

"$here/scripts/gradle.sh" -p "$src/bindings/kotlin" assembleRelease -PtendrilVersion="$version"
cp "$src"/bindings/kotlin/build/outputs/aar/*-release.aar "$out"
printf 'android/tendril: built %s from %s\n' "$out" "$ref"
