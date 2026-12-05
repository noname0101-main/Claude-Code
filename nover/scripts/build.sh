#!/usr/bin/env bash
# Cross-compiles static NOVER binaries into dist/.
#
#   scripts/build.sh              all targets
#   scripts/build.sh linux/amd64  selected targets
#
#   NOVER_API_BASE=https://api.example.com scripts/build.sh
#       builds noverd for production against that API. Without it noverd is
#       a development build and the apps show that they are in development
#       mode.
#
# Binaries are pure Go (CGO_ENABLED=0), so they are statically linked and
# need nothing installed on the target. On Windows, nover.exe and noverd.exe
# need wintun.dll (https://www.wintun.net, amd64 build) in the same folder.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/dist
VERSION=${VERSION:-$(git -C "$ROOT" describe --tags --always --dirty 2>/dev/null || echo dev)}
API_BASE=${NOVER_API_BASE:-}
TARGETS=("$@")
[ ${#TARGETS[@]} -eq 0 ] && TARGETS=(linux/amd64 linux/arm64 windows/amd64 darwin/arm64)

if [ -n "$API_BASE" ] && [[ "$API_BASE" != https://* ]]; then
	echo "NOVER_API_BASE must be an https:// URL" >&2
	exit 1
fi

mkdir -p "$OUT"
cd "$ROOT"
build() { # build OS ARCH PACKAGE NAME [extra ldflags]
	local os=$1 arch=$2 pkg=$3 name=$4 extra=${5:-}
	local ext=""
	[ "$os" = windows ] && ext=.exe
	local bin="$OUT/$name-$os-$arch$ext"
	echo "building $bin ($VERSION)"
	CGO_ENABLED=0 GOOS=$os GOARCH=$arch go build -trimpath \
		-ldflags "-s -w -buildid= -X main.version=$VERSION $extra" -o "$bin" "$pkg"
}
for t in "${TARGETS[@]}"; do
	os=${t%/*} arch=${t#*/}
	build "$os" "$arch" ./cmd/nover nover
	case $os in
	linux | windows)
		build "$os" "$arch" ./cmd/noverd noverd "${API_BASE:+-X main.apiBase=$API_BASE}"
		;;
	esac
	[ "$os" = linux ] && build "$os" "$arch" ./cmd/nover-api nover-api
done
(cd "$OUT" && sha256sum nover* >SHA256SUMS)
echo
ls -l "$OUT"
