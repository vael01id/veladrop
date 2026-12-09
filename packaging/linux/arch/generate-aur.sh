#!/usr/bin/env bash
set -euo pipefail

# Generate PKGBUILD and .SRCINFO from PKGBUILD.in for AUR veladrop-bin.
# Usage: generate-aur.sh <version> <sha256_x86_64> <sha256_aarch64> <output_dir>

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <version> <sha256_x86_64> <sha256_aarch64> <output_dir>" >&2
  exit 1
fi

VERSION="$1"
SHA_X86_64="$2"
SHA_AARCH64="$3"
OUT_DIR="$4"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "$OUT_DIR"

sed \
  -e "s|__PKGVER__|${VERSION}|g" \
  -e "s|__SHA256_X86_64__|${SHA_X86_64}|g" \
  -e "s|__SHA256_AARCH64__|${SHA_AARCH64}|g" \
  "${SCRIPT_DIR}/PKGBUILD.in" > "${OUT_DIR}/PKGBUILD"

cat > "${OUT_DIR}/.SRCINFO" <<EOF
pkgbase = veladrop-bin
	pkgdesc = Celestial P2P file & clipboard bridge for Linux and Android (Wayland + X11)
	pkgver = ${VERSION}
	pkgrel = 1
	url = https://github.com/vael01id/veladrop
	arch = x86_64
	arch = aarch64
	license = GPL-3.0-or-later
	depends = gtk3
	depends = webkit2gtk-4.1
	depends = gtk-layer-shell
	depends = libayatana-appindicator
	optdepends = wl-clipboard: Wayland clipboard sync
	optdepends = xclip: X11 clipboard sync
	optdepends = tailscale: zero-config P2P fallback outside local LAN
	provides = veladrop
	conflicts = veladrop
	source_x86_64 = veladrop-${VERSION}-linux-x86_64.tar.gz::https://github.com/vael01id/veladrop/releases/download/v${VERSION}/veladrop-${VERSION}-linux-x86_64.tar.gz
	sha256sums_x86_64 = ${SHA_X86_64}
	source_aarch64 = veladrop-${VERSION}-linux-aarch64.tar.gz::https://github.com/vael01id/veladrop/releases/download/v${VERSION}/veladrop-${VERSION}-linux-aarch64.tar.gz
	sha256sums_aarch64 = ${SHA_AARCH64}

pkgname = veladrop-bin
EOF

echo "Generated AUR PKGBUILD and .SRCINFO in $OUT_DIR"
