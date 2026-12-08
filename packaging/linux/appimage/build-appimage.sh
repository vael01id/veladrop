#!/usr/bin/env bash
set -euo pipefail

# Build a portable AppImage from Pure Rust veladrop binary.
# Usage: build-appimage.sh <version> <arch: x86_64|aarch64> <binary_path> <output_dir> [appimagetool_bin]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <version> <x86_64|aarch64> <binary_path> <output_dir> [appimagetool_bin]" >&2
  exit 1
fi

VERSION="$1"
ARCH="$2"
BIN_PATH="$3"
OUT_DIR="$4"
APPIMAGETOOL="${5:-appimagetool}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

APPDIR="${WORK_DIR}/Vela.AppDir"
mkdir -p "${APPDIR}/usr/bin" \
  "${APPDIR}/usr/share/applications" \
  "${APPDIR}/usr/share/metainfo"

install -m755 "$BIN_PATH" "${APPDIR}/usr/bin/veladrop"
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.desktop" \
  "${APPDIR}/com.veladrop.desktop.desktop"
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.desktop" \
  "${APPDIR}/usr/share/applications/com.veladrop.desktop.desktop"
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.metainfo.xml" \
  "${APPDIR}/usr/share/metainfo/com.veladrop.desktop.metainfo.xml"
install -m644 "${REPO_ROOT}/assets/png/vela-icon-256.png" \
  "${APPDIR}/com.veladrop.desktop.png"

for sz in 16 24 32 48 64 128 256 512; do
  ICON_SRC="${REPO_ROOT}/assets/png/vela-icon-${sz}.png"
  if [[ -f "$ICON_SRC" ]]; then
    install -Dm644 "$ICON_SRC" \
      "${APPDIR}/usr/share/icons/hicolor/${sz}x${sz}/apps/com.veladrop.desktop.png"
  fi
done

cat > "${APPDIR}/AppRun" <<'EOF'
#!/usr/bin/env bash
HERE="$(dirname "$(readlink -f "$0")")"
export PATH="${HERE}/usr/bin:${PATH}"
exec "${HERE}/usr/bin/veladrop" "$@"
EOF
chmod 755 "${APPDIR}/AppRun"

mkdir -p "$OUT_DIR"
OUT_AI="${OUT_DIR}/Vela-${VERSION}-linux-${ARCH}.AppImage"
ARCH="$ARCH" "$APPIMAGETOOL" --appimage-extract-and-run "$APPDIR" "$OUT_AI" 2>/dev/null || \
  ARCH="$ARCH" "$APPIMAGETOOL" "$APPDIR" "$OUT_AI"

echo "Built AppImage: $OUT_AI"
