#!/usr/bin/env bash
# Builds the Claude Dev computer installer (installer/) for each desktop platform
# into the app's assets, where "Make installer" copies them from.
set -euo pipefail
out=app/src/main/assets/installer
rm -rf "$out"; mkdir -p "$out"
cd installer
go vet ./...
build() { CGO_ENABLED=0 GOOS=$1 GOARCH=$2 go build -trimpath -ldflags "-s -w" -o "../$out/$3" .; echo "built $3 ($(stat -c %s "../$out/$3") bytes)"; }
build windows amd64 claude-dev-installer-windows-x64.exe
build darwin arm64 claude-dev-installer-macos-arm64
build darwin amd64 claude-dev-installer-macos-intel
build linux amd64 claude-dev-installer-linux-x64
