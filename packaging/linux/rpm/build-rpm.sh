#!/usr/bin/env bash
set -euo pipefail

# Build an RPM package for Fedora / RHEL / openSUSE.
# Usage: build-rpm.sh <version> <arch: x86_64|aarch64> <binary_path> <output_dir> [ui_binary_path]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <version> <x86_64|aarch64> <binary_path> <output_dir> [ui_binary_path]" >&2
  exit 1
fi

VERSION="$1"
RPM_ARCH="$2"
BIN_PATH="$(cd "$(dirname "$3")" && pwd)/$(basename "$3")"
OUT_DIR="$4"
UI_BIN_ARG="${5:-$(dirname "$BIN_PATH")/veladrop-ui}"
if [[ -f "$UI_BIN_ARG" ]]; then
  UI_BIN_PATH="$(cd "$(dirname "$UI_BIN_ARG")" && pwd)/$(basename "$UI_BIN_ARG")"
else
  UI_BIN_PATH=""
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

mkdir -p "${WORK_DIR}"/{BUILD,RPMS,SOURCES,SPECS,SRPMS}

rpmbuild -bb \
  --target "$RPM_ARCH" \
  --define "_topdir ${WORK_DIR}" \
  --define "_vela_version ${VERSION}" \
  --define "_vela_bin ${BIN_PATH}" \
  --define "_vela_ui_bin ${UI_BIN_PATH}" \
  --define "_vela_root ${REPO_ROOT}" \
  "${SCRIPT_DIR}/veladrop.spec"

mkdir -p "$OUT_DIR"
BUILT_RPM="$(find "${WORK_DIR}/RPMS" -name '*.rpm' | head -n 1)"
if [[ -z "$BUILT_RPM" ]]; then
  echo "rpmbuild produced no .rpm output" >&2
  exit 1
fi

OUT_RPM="${OUT_DIR}/veladrop-${VERSION}-1.${RPM_ARCH}.rpm"
cp -f "$BUILT_RPM" "$OUT_RPM"
echo "Built RPM package: $OUT_RPM"
