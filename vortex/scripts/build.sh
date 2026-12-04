#!/usr/bin/env bash
# Cross-compiles static Vortex binaries into dist/.
#
#   scripts/build.sh              all targets
#   scripts/build.sh linux/amd64  selected targets
#
# Binaries are pure Go (CGO_ENABLED=0), so they are statically linked and
# need nothing installed on the target. Windows additionally needs
# wintun.dll (https://www.wintun.net, amd64 build) next to vortex.exe.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/dist
VERSION=${VERSION:-$(git -C "$ROOT" describe --tags --always --dirty 2>/dev/null || echo dev)}
TARGETS=("$@")
[ ${#TARGETS[@]} -eq 0 ] && TARGETS=(linux/amd64 linux/arm64 windows/amd64 darwin/arm64)

mkdir -p "$OUT"
cd "$ROOT"
for t in "${TARGETS[@]}"; do
	os=${t%/*} arch=${t#*/}
	ext=""
	[ "$os" = windows ] && ext=.exe
	bin="$OUT/vortex-$os-$arch$ext"
	echo "building $bin ($VERSION)"
	CGO_ENABLED=0 GOOS=$os GOARCH=$arch go build -trimpath \
		-ldflags "-s -w -buildid= -X main.version=$VERSION" \
		-o "$bin" ./cmd/vortex
done
(cd "$OUT" && sha256sum vortex-* >SHA256SUMS)
echo
ls -l "$OUT"
