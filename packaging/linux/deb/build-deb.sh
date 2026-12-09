#!/usr/bin/env bash
set -euo pipefail

# Build a Debian/Ubuntu .deb package for Pure Rust veladrop.
# Uses dpkg-deb if present, otherwise builds a standard POSIX ar .deb archive.
# Usage: build-deb.sh <version> <arch: amd64|arm64> <binary_path> <output_dir> [ui_binary_path]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <version> <amd64|arm64> <binary_path> <output_dir> [ui_binary_path]" >&2
  exit 1
fi

VERSION="$1"
DEB_ARCH="$2"
BIN_PATH="$3"
OUT_DIR="$4"
UI_BIN_PATH="${5:-$(dirname "$BIN_PATH")/veladrop-ui}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

PKG_ROOT="${WORK_DIR}/pkg"
mkdir -p "${PKG_ROOT}/DEBIAN" \
  "${PKG_ROOT}/usr/bin" \
  "${PKG_ROOT}/usr/share/applications" \
  "${PKG_ROOT}/usr/share/metainfo" \
  "${PKG_ROOT}/usr/share/doc/veladrop"

install -m755 "$BIN_PATH" "${PKG_ROOT}/usr/bin/veladrop"
if [[ -f "$UI_BIN_PATH" ]]; then
  mkdir -p "${PKG_ROOT}/usr/lib/veladrop"
  install -m755 "$UI_BIN_PATH" "${PKG_ROOT}/usr/lib/veladrop/veladrop-ui"
fi
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.desktop" \
  "${PKG_ROOT}/usr/share/applications/com.veladrop.desktop.desktop"
install -m644 "${REPO_ROOT}/packaging/linux/com.veladrop.desktop.metainfo.xml" \
  "${PKG_ROOT}/usr/share/metainfo/com.veladrop.desktop.metainfo.xml"
install -m644 "${REPO_ROOT}/LICENSE" "${PKG_ROOT}/usr/share/doc/veladrop/copyright"

for sz in 16 24 32 48 64 128 256 512; do
  ICON_SRC="${REPO_ROOT}/assets/png/vela-icon-${sz}.png"
  if [[ -f "$ICON_SRC" ]]; then
    install -Dm644 "$ICON_SRC" \
      "${PKG_ROOT}/usr/share/icons/hicolor/${sz}x${sz}/apps/com.veladrop.desktop.png"
  fi
done

INSTALLED_KB="$(du -sk "${PKG_ROOT}/usr" | awk '{print $1}')"

cat > "${PKG_ROOT}/DEBIAN/control" <<EOF
Package: veladrop
Version: ${VERSION}
Section: net
Priority: optional
Architecture: ${DEB_ARCH}
Installed-Size: ${INSTALLED_KB}
Depends: libgtk-3-0, libwebkit2gtk-4.1-0, libgtk-layer-shell0, libc6
Maintainer: Vela Contributors <vael01id@users.noreply.github.com>
Homepage: https://github.com/vael01id/veladrop
Description: Celestial P2P file and clipboard bridge for Linux and Android
 Vela is a native Wayland and X11 peer-to-peer file and clipboard bridge
 written in Rust and GTK4/libadwaita, compatible with Vela Android and Desktop.
EOF

cat > "${PKG_ROOT}/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
chmod 755 "${PKG_ROOT}/DEBIAN/postinst"

cat > "${PKG_ROOT}/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
chmod 755 "${PKG_ROOT}/DEBIAN/postrm"

mkdir -p "$OUT_DIR"
OUT_DEB="$(cd "$OUT_DIR" && pwd)/veladrop_${VERSION}_${DEB_ARCH}.deb"

if command -v dpkg-deb >/dev/null 2>&1; then
  dpkg-deb --root-owner-group --build "$PKG_ROOT" "$OUT_DEB"
else
  printf '2.0\n' > "${WORK_DIR}/debian-binary"
  (
    cd "${PKG_ROOT}/DEBIAN"
    tar --owner=0 --group=0 -czf "${WORK_DIR}/control.tar.gz" .
  )
  (
    cd "$PKG_ROOT"
    tar --owner=0 --group=0 --exclude='./DEBIAN' -cJf "${WORK_DIR}/data.tar.xz" ./usr
  )
  rm -f "$OUT_DEB"
  (
    cd "$WORK_DIR"
    ar rcs "$OUT_DEB" debian-binary control.tar.gz data.tar.xz
  )
fi

echo "Built Debian package: $OUT_DEB"
