#!/usr/bin/env bash
set -euo pipefail

# Build a GPG-signed APT repository from .deb files.
# Usage: build-apt-repo.sh <deb_input_dir> <site_root_dir> <gpg_key_id> [gpg_passphrase]

if [[ $# -lt 3 ]]; then
  echo "Usage: $0 <deb_input_dir> <site_root_dir> <gpg_key_id> [gpg_passphrase]" >&2
  exit 1
fi

DEB_DIR="$1"
SITE_DIR="$2"
GPG_KEY_ID="$3"
GPG_PASS="${4:-}"

APT_DIR="${SITE_DIR}/apt"
POOL_DIR="${APT_DIR}/pool/main/v/veladrop"
mkdir -p "$POOL_DIR" \
  "${APT_DIR}/dists/stable/main/binary-amd64" \
  "${APT_DIR}/dists/stable/main/binary-arm64"

shopt -s nullglob
DEBS=("${DEB_DIR}"/*.deb)
if [[ ${#DEBS[@]} -eq 0 ]]; then
  echo "No .deb files found in $DEB_DIR" >&2
  exit 1
fi

for deb in "${DEBS[@]}"; do
  cp -f "$deb" "${POOL_DIR}/"
done

(
  cd "$APT_DIR"
  dpkg-scanpackages --arch amd64 pool/ > dists/stable/main/binary-amd64/Packages
  gzip -9c dists/stable/main/binary-amd64/Packages > dists/stable/main/binary-amd64/Packages.gz

  dpkg-scanpackages --arch arm64 pool/ > dists/stable/main/binary-arm64/Packages
  gzip -9c dists/stable/main/binary-arm64/Packages > dists/stable/main/binary-arm64/Packages.gz

  apt-ftparchive \
    -o APT::FTPArchive::Release::Origin="Vela" \
    -o APT::FTPArchive::Release::Label="Vela" \
    -o APT::FTPArchive::Release::Suite="stable" \
    -o APT::FTPArchive::Release::Codename="stable" \
    -o APT::FTPArchive::Release::Architectures="amd64 arm64" \
    -o APT::FTPArchive::Release::Components="main" \
    -o APT::FTPArchive::Release::Description="Vela Linux APT Repository" \
    release dists/stable > dists/stable/Release

  GPG_ARGS=(--batch --yes --pinentry-mode loopback -u "$GPG_KEY_ID")
  if [[ -n "$GPG_PASS" ]]; then
    GPG_ARGS+=(--passphrase "$GPG_PASS")
  fi

  rm -f dists/stable/Release.gpg dists/stable/InRelease
  gpg "${GPG_ARGS[@]}" -abs -o dists/stable/Release.gpg dists/stable/Release
  gpg "${GPG_ARGS[@]}" --clearsign -o dists/stable/InRelease dists/stable/Release

  gpg --export "$GPG_KEY_ID" > veladrop.gpg
  gpg --armor --export "$GPG_KEY_ID" > "${SITE_DIR}/gpg.key"
)

echo "Built signed APT repository in $APT_DIR"
