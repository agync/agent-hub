#!/usr/bin/env bash
# Builds dkaraush/tinyasr as a static library for arm64-v8a at:
#   android/build/tinyasr/arm64-v8a/libtinyasr.a
#   android/build/tinyasr/include/tinyasr.h
#
# By default it fetches the pinned commit from github.com/dkaraush/tinyasr into a temporary
# directory under android/build/tinyasr/. With TINYASR_DIR set to a local git checkout it
# archives TINYASR_REF from that checkout instead.
#
#   TINYASR_REPO    git URL to fetch from when TINYASR_DIR is unset
#   TINYASR_COMMIT  the commit to build (default pinned SHA)
#   TINYASR_DIR     a tinyasr git checkout; builds from it instead of fetching
#   TINYASR_REF     the commit or tag to archive from TINYASR_DIR (default pinned SHA)
#   CARGO_JOBS      parallel cargo jobs (default 4)
#
# Build output lands under android/build, which is git-ignored. Nothing is installed.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
pinned_commit="82df8aaa266baacd80f54f80459028dd24e55b31"
repo="${TINYASR_REPO:-https://github.com/dkaraush/tinyasr.git}"
dir="${TINYASR_DIR:-}"
jobs="${CARGO_JOBS:-4}"

sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
ndk="${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)}"
if [ -z "$ndk" ] || [ ! -d "$ndk" ]; then
  printf 'android/tinyasr: no Android NDK found under %s. Install an NDK or set ANDROID_NDK_HOME.\n' "$sdk" >&2
  exit 1
fi
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
clang="$(ls "$bin"/aarch64-linux-android*-clang 2>/dev/null | sort -V | awk -F'aarch64-linux-android|-clang' '$2 >= 26 {print $0; exit}' || true)"
if [ -z "$clang" ] || [ ! -x "$clang" ]; then
  printf 'android/tinyasr: no aarch64 clang for API 26 or later under %s.\n' "$bin" >&2
  exit 1
fi
if ! rustup target list --installed 2>/dev/null | grep -qx aarch64-linux-android; then
  printf 'android/tinyasr: the Rust target aarch64-linux-android is missing. Run: rustup target add aarch64-linux-android\n' >&2
  exit 1
fi

out_root="$here/build/tinyasr"
out_lib_dir="$out_root/arm64-v8a"
out_inc_dir="$out_root/include"
mkdir -p "$out_root" "$out_lib_dir" "$out_inc_dir"

tmp="$(mktemp -d "$out_root/src.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

if [ -n "$dir" ]; then
  ref="${TINYASR_REF:-$pinned_commit}"
  if [ ! -e "$dir/.git" ]; then
    printf 'android/tinyasr: TINYASR_DIR is not a git checkout: %s\n' "$dir" >&2
    exit 1
  fi
  git -C "$dir" archive "$ref" | tar -x -C "$tmp"
else
  ref="${TINYASR_COMMIT:-$pinned_commit}"
  git -C "$tmp" init --quiet
  git -C "$tmp" remote add origin "$repo"
  git -C "$tmp" fetch --quiet --depth 1 origin "$ref"
  git -C "$tmp" checkout --quiet --detach FETCH_HEAD
fi

target_dir="$out_root/target"
(
  cd "$tmp"
  export CARGO_TARGET_DIR="$target_dir"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$clang"
  export CC_aarch64_linux_android="$clang"
  export AR_aarch64_linux_android="$bin/llvm-ar"
  cargo build --release --target aarch64-linux-android --features c-api -j "$jobs"
)

built_lib="$target_dir/aarch64-linux-android/release/libtinyasr.a"
if [ ! -f "$built_lib" ]; then
  printf 'android/tinyasr: expected static library not found at %s\n' "$built_lib" >&2
  exit 1
fi
if [ ! -f "$tmp/include/tinyasr.h" ]; then
  printf 'android/tinyasr: expected header not found at %s/include/tinyasr.h\n' "$tmp" >&2
  exit 1
fi

cp -f "$built_lib" "$out_lib_dir/libtinyasr.a.tmp"
mv -f "$out_lib_dir/libtinyasr.a.tmp" "$out_lib_dir/libtinyasr.a"
cp -f "$tmp/include/tinyasr.h" "$out_inc_dir/tinyasr.h.tmp"
mv -f "$out_inc_dir/tinyasr.h.tmp" "$out_inc_dir/tinyasr.h"
printf 'android/tinyasr: built %s from %s\n' "$out_lib_dir/libtinyasr.a" "$ref"
