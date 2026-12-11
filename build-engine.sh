#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
source_dir="$(mktemp -d "${TMPDIR:-/tmp}/minio-engine.XXXXXXXX")"
trap 'rm -rf -- "$source_dir"' EXIT

upstream_commit=7aac2a2c5b7c882e68c1ce017d8256be2feea27f
git -C "$source_dir" init -q
git -C "$source_dir" fetch -q --depth 1 https://github.com/minio/minio.git "$upstream_commit"
git -C "$source_dir" checkout -q --detach "$upstream_commit"
git -C "$source_dir" apply "$root/patches/minio-android.patch"
cd "$source_dir"
GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -buildmode=pie \
    -ldflags='-s -w' -o "$root/minio-android-arm64" .
