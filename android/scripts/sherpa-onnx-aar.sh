#!/usr/bin/env bash
# Puts the sherpa-onnx release AAR at android/build/sherpa-onnx/sherpa-onnx.aar.
#
# By default it downloads v2.0.4 from github.com/k2-fsa/sherpa-onnx and checks it against the
# SHA-256 pinned below. A mismatch fails before anything is moved into place.
#
#   SHERPA_ONNX_VERSION     the release to download (default 2.0.4)
#   SHERPA_ONNX_AAR_SHA256  the expected hash, for a version other than the pinned one
#
# Build output lands under android/build, which is git-ignored. Nothing is installed.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="${SHERPA_ONNX_VERSION:-2.0.4}"
pinned_version="2.0.4"
pinned_sha256="1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
out="$here/build/sherpa-onnx/sherpa-onnx.aar"

want="${SHERPA_ONNX_AAR_SHA256:-}"
if [ -z "$want" ] && [ "$version" = "$pinned_version" ]; then
  want="$pinned_sha256"
fi
if [ -z "$want" ]; then
  printf 'android/sherpa-onnx: no SHA-256 is pinned for sherpa-onnx %s. Set SHERPA_ONNX_AAR_SHA256.\n' "$version" >&2
  exit 1
fi

if [ -f "$out" ]; then
  existing="$(sha256sum "$out" | cut -d' ' -f1)"
  if [ "$existing" = "$want" ]; then
    printf 'android/sherpa-onnx: already present %s (sha256 %s)\n' "$out" "$existing"
    exit 0
  fi
fi

mkdir -p "$here/build/sherpa-onnx"
tmp="$(mktemp -d "$here/build/sherpa-onnx/dl.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

url="https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/sherpa-onnx-$version.aar"
curl --fail --silent --show-error --location --retry 3 --output "$tmp/sherpa-onnx.aar" "$url"
got="$(sha256sum "$tmp/sherpa-onnx.aar" | cut -d' ' -f1)"
if [ "$got" != "$want" ]; then
  printf 'android/sherpa-onnx: SHA-256 mismatch for %s\n  expected %s\n  got      %s\n' "$url" "$want" "$got" >&2
  exit 1
fi

mv -f "$tmp/sherpa-onnx.aar" "$out"
printf 'android/sherpa-onnx: downloaded %s (sha256 %s)\n' "$out" "$got"
