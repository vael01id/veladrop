#!/usr/bin/env bash
set -euo pipefail

# Build a GPG-signed APT repository from .deb files.
# Supports two modes:
#   1) Legacy gh-pages mode (no <tag>): copies .deb files into <site_root_dir>/apt/pool/...
#   2) Cloudflare Pages zero-bloat mode (<tag> given): stores ONLY dists/ + keys in
#      <site_root_dir>/apt and writes 302 redirects in <site_root_dir>/_redirects.
#
# Usage:
#   build-apt-repo.sh <deb_input_dir> <site_root_dir> <gpg_key_id> [gpg_passphrase] [tag] [github_repo]

if [[ $# -lt 3 ]]; then
  echo "Usage: $0 <deb_input_dir> <site_root_dir> <gpg_key_id> [gpg_passphrase] [tag] [github_repo]" >&2
  exit 1
fi

DEB_DIR="$1"
SITE_DIR="$2"
GPG_KEY_ID="$3"
GPG_PASS="${4:-}"
TAG="${5:-}"
GITHUB_REPO="${6:-vael01id/veladrop}"

shopt -s nullglob
DEBS=("${DEB_DIR}"/*.deb)
shopt -u nullglob
if [[ ${#DEBS[@]} -eq 0 ]]; then
  echo "No .deb files found in $DEB_DIR" >&2
  exit 1
fi

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

if [[ -n "$TAG" ]]; then
  APT_WORK="${WORK_DIR}/apt"
else
  APT_WORK="${SITE_DIR}/apt"
fi

POOL_DIR="${APT_WORK}/pool/main/v/veladrop"
mkdir -p "$POOL_DIR" \
  "${APT_WORK}/dists/stable/main/binary-amd64" \
  "${APT_WORK}/dists/stable/main/binary-arm64"

REDIRECT_LINES=()
for deb in "${DEBS[@]}"; do
  base="$(basename "$deb")"
  cp -f "$deb" "${POOL_DIR}/${base}"
  if [[ -n "$TAG" ]]; then
    REDIRECT_LINES+=("/apt/pool/main/v/veladrop/${base} https://github.com/${GITHUB_REPO}/releases/download/${TAG}/${base} 302")
  fi
done

generate_packages_python() {
  local apt_root="$1"
  python3 - "$apt_root" <<'PYEOF'
import email.utils
import gzip
import hashlib
import os
import subprocess
import sys

apt_root = sys.argv[1]
pool_rel_dir = "pool/main/v/veladrop"
pool_dir = os.path.join(apt_root, pool_rel_dir)

by_arch = {"amd64": [], "arm64": []}

for fname in sorted(os.listdir(pool_dir)):
    if not fname.endswith(".deb"):
        continue
    fpath = os.path.join(pool_dir, fname)
    # Extract control file cleanly from .deb (handles control.tar.{zst,xz,gz})
    names = subprocess.check_output(["ar", "t", fpath], text=True).splitlines()
    ctrl_member = next((n for n in names if n.startswith("control.tar")), None)
    if not ctrl_member:
        raise RuntimeError(f"No control.tar.* found in {fname}")
    p_ar = subprocess.Popen(["ar", "p", fpath, ctrl_member], stdout=subprocess.PIPE)
    ctrl_raw = subprocess.check_output(["bsdtar", "-xOf", "-", "./control"], stdin=p_ar.stdout).decode("utf-8")
    p_ar.wait()
    if p_ar.returncode != 0:
        raise RuntimeError(f"ar failed on {fname}")

    data = open(fpath, "rb").read()
    size = len(data)
    md5 = hashlib.md5(data).hexdigest()
    sha1 = hashlib.sha1(data).hexdigest()
    sha256 = hashlib.sha256(data).hexdigest()

    arch = None
    lines = [l for l in ctrl_raw.rstrip("\n").splitlines()]
    for l in lines:
        if l.startswith("Architecture:"):
            arch = l.split(":", 1)[1].strip()
            break
    if arch not in by_arch:
        continue

    entry = "\n".join(lines) + f"\nFilename: {pool_rel_dir}/{fname}\nSize: {size}\nMD5sum: {md5}\nSHA1: {sha1}\nSHA256: {sha256}\n\n"
    by_arch[arch].append(entry)

stable_dir = os.path.join(apt_root, "dists", "stable")
index_files = []
for arch, entries in by_arch.items():
    rel_pkg = f"main/binary-{arch}/Packages"
    rel_gz = f"main/binary-{arch}/Packages.gz"
    pkg_path = os.path.join(stable_dir, rel_pkg)
    gz_path = os.path.join(stable_dir, rel_gz)
    os.makedirs(os.path.dirname(pkg_path), exist_ok=True)
    content = "".join(entries).encode("utf-8")
    with open(pkg_path, "wb") as f:
        f.write(content)
    with gzip.GzipFile(gz_path, "wb", mtime=0) as gf:
        gf.write(content)
    index_files.extend([(rel_pkg, pkg_path), (rel_gz, gz_path)])

date_str = email.utils.formatdate(usegmt=True)
rel_lines = [
    "Origin: Vela",
    "Label: Vela",
    "Suite: stable",
    "Codename: stable",
    f"Date: {date_str}",
    "Architectures: amd64 arm64",
    "Components: main",
    "Description: Vela Linux APT Repository",
]

for label, fn in [("MD5Sum", hashlib.md5), ("SHA1", hashlib.sha1), ("SHA256", hashlib.sha256)]:
    rel_lines.append(f"{label}:")
    for rel_name, full_path in sorted(index_files):
        b = open(full_path, "rb").read()
        digest = fn(b).hexdigest()
        rel_lines.append(f" {digest} {len(b):16d} {rel_name}")

with open(os.path.join(stable_dir, "Release"), "w", encoding="utf-8") as f:
    f.write("\n".join(rel_lines) + "\n")
PYEOF
}

(
  cd "$APT_WORK"
  if command -v dpkg-scanpackages >/dev/null 2>&1 && command -v apt-ftparchive >/dev/null 2>&1; then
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
  else
    generate_packages_python "$APT_WORK"
  fi

  GPG_ARGS=(--batch --yes --pinentry-mode loopback -u "$GPG_KEY_ID")
  if [[ -n "$GPG_PASS" ]]; then
    GPG_ARGS+=(--passphrase "$GPG_PASS")
  fi

  rm -f dists/stable/Release.gpg dists/stable/InRelease
  gpg "${GPG_ARGS[@]}" -abs -o dists/stable/Release.gpg dists/stable/Release
  gpg "${GPG_ARGS[@]}" --clearsign -o dists/stable/InRelease dists/stable/Release

  gpg --export "$GPG_KEY_ID" > veladrop.gpg
  gpg --armor --export "$GPG_KEY_ID" > veladrop.asc
  if [[ -z "$TAG" ]]; then
    gpg --armor --export "$GPG_KEY_ID" > "${SITE_DIR}/gpg.key"
  fi
)

if [[ -n "$TAG" ]]; then
  APT_OUT="${SITE_DIR}/apt"
  rm -rf "${APT_OUT}/dists" "${APT_OUT}/pool"
  mkdir -p "$APT_OUT"
  cp -a "${APT_WORK}/dists" "${APT_OUT}/dists"
  cp -f "${APT_WORK}/veladrop.gpg" "${APT_OUT}/veladrop.gpg"
  cp -f "${APT_WORK}/veladrop.asc" "${APT_OUT}/veladrop.asc"

  REDIRECTS_FILE="${SITE_DIR}/_redirects"
  FILTERED_FILE="${WORK_DIR}/redirects.filtered"
  if [[ -f "$REDIRECTS_FILE" ]]; then
    awk '
      /^# BEGIN VELADROP-APT$/ { skip=1; next }
      /^# END VELADROP-APT$/ { skip=0; next }
      !skip { print }
    ' "$REDIRECTS_FILE" > "$FILTERED_FILE"
  else
    : > "$FILTERED_FILE"
  fi

  {
    cat "$FILTERED_FILE"
    echo "# BEGIN VELADROP-APT"
    for LINE in "${REDIRECT_LINES[@]}"; do
      echo "$LINE"
    done
    echo "# END VELADROP-APT"
  } > "$REDIRECTS_FILE"

  echo "Built signed zero-bloat APT repository in $APT_OUT and updated $REDIRECTS_FILE"
else
  echo "Built signed APT repository in ${SITE_DIR}/apt"
fi
