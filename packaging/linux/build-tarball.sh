#!/usr/bin/env bash
set -euo pipefail

# Pack Pure Rust veladrop release tarball (.tar.gz)
# Usage: build-tarball.sh <version> <arch: x86_64|aarch64> <binary_path> <output_dir> [ui_binary_path]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <version> <x86_64|aarch64> <binary_path> <output_dir> [ui_binary_path]" >&2
  exit 1
fi

VERSION="$1"
ARCH="$2"
BIN_PATH="$3"
OUT_DIR="$4"
UI_BIN_PATH="${5:-$(dirname "$BIN_PATH")/veladrop-ui}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

STAGE="${WORK_DIR}/veladrop-${VERSION}-linux-${ARCH}"
mkdir -p "${STAGE}/icons"

install -m755 "$BIN_PATH" "${STAGE}/veladrop"
if [[ -f "$UI_BIN_PATH" ]]; then
  install -m755 "$UI_BIN_PATH" "${STAGE}/veladrop-ui"
fi
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.desktop" "${STAGE}/com.veladrop.desktop.desktop"
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.metainfo.xml" "${STAGE}/com.veladrop.desktop.metainfo.xml"
install -m644 "${REPO_ROOT}/LICENSE" "${STAGE}/LICENSE"

for sz in 16 24 32 48 64 128 256 512; do
  ICON_SRC="${REPO_ROOT}/assets/png/vela-icon-${sz}.png"
  if [[ -f "$ICON_SRC" ]]; then
    install -m644 "$ICON_SRC" "${STAGE}/icons/vela-icon-${sz}.png"
  fi
done

mkdir -p "$OUT_DIR"
OUT_TAR="${OUT_DIR}/veladrop-${VERSION}-linux-${ARCH}.tar.gz"
tar -C "$WORK_DIR" -czf "$OUT_TAR" "veladrop-${VERSION}-linux-${ARCH}"
echo "Built tarball: $OUT_TAR"
