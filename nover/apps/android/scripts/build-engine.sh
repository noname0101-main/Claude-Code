#!/usr/bin/env bash
# Builds the NOVER engine (../../mobile, Go) into app/libs/nover-engine.aar
# with gomobile. The AAR is a build output and is not committed.
#
# Requirements: Go (see ../../go.mod), the Android SDK and NDK
# (sdkmanager "ndk;27.2.12479018"), and gomobile/gobind:
#   go install golang.org/x/mobile/cmd/gomobile@latest
#   go install golang.org/x/mobile/cmd/gobind@latest
#   gomobile init
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
app_root="$(cd "$here/.." && pwd)"
repo_root="$(cd "$app_root/../.." && pwd)"
out="$app_root/app/libs/nover-engine.aar"

: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
export ANDROID_HOME
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  # Newest side-by-side NDK.
  ndk="$(ls -1d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -n1 || true)"
  if [[ -z "$ndk" ]]; then
    echo "error: no Android NDK under $ANDROID_HOME/ndk; install one with" >&2
    echo "  sdkmanager \"ndk;27.2.12479018\"" >&2
    exit 1
  fi
  export ANDROID_NDK_HOME="$ndk"
fi

gopath_bin="$(go env GOPATH)/bin"
export PATH="$gopath_bin:$PATH"
if ! command -v gomobile >/dev/null || ! command -v gobind >/dev/null; then
  echo "error: gomobile/gobind not found; install them with" >&2
  echo "  go install golang.org/x/mobile/cmd/gomobile@latest" >&2
  echo "  go install golang.org/x/mobile/cmd/gobind@latest" >&2
  exit 1
fi

gomobile init
mkdir -p "$(dirname "$out")"
cd "$repo_root"
echo "building $out (NDK: $ANDROID_NDK_HOME)"
gomobile bind \
  -target=android/arm64,android/arm,android/amd64 \
  -androidapi 26 \
  -javapkg net.nover.engine \
  -trimpath \
  -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o "$out" \
  ./mobile
# max-page-size=16384: 16 KB aligned ELF segments, required on Android 15+
# devices with 16 KB pages (and by Google Play); NDK r27 still defaults to 4 KB.
# gomobile also writes a -sources.jar next to the AAR; it is not needed.
rm -f "${out%.aar}-sources.jar"
echo "ok: $out"
