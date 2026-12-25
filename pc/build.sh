#!/bin/sh
# Builds MMR Messages for Windows. Needs Go 1.26 or newer.
set -e
cd "$(dirname "$0")"
go vet .
go test .
mkdir -p build
go build -trimpath -ldflags "-s -w -H windowsgui" -o "build/MMR Messages.exe" .
