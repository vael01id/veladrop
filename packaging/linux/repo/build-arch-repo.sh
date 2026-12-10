#!/usr/bin/env bash
set -euo pipefail

# Build an Arch Linux Pacman repository (metadata + optional PGP signatures,
# zero binary bloat in Git) for Cloudflare Pages (`usevela.pages.dev/linux/$arch`),
# with 302 redirects in `_redirects` pointing `.pkg.tar.zst` downloads to GitHub Releases.
#
# Usage:
#   build-arch-repo.sh <pkg_dir> <public_dir> <tag> [github_repo] [gpg_key_id] [gpg_passphrase]

if [[ $# -lt 3 ]]; then
  echo "Usage: $0 <pkg_dir> <public_dir> <tag> [github_repo] [gpg_key_id] [gpg_passphrase]" >&2
  exit 1
fi

PKG_DIR="$1"
PUBLIC_DIR="$2"
TAG="$3"
GITHUB_REPO="${4:-vael01id/veladrop}"
GPG_KEY_ID="${5:-}"
GPG_PASS="${6:-}"
REPO_NAME="veladrop"

if [[ ! -d "$PKG_DIR" ]]; then
  echo "Package directory not found: $PKG_DIR" >&2
  exit 1
fi

mkdir -p "$PUBLIC_DIR"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

GPG_ARGS=()
if [[ -n "$GPG_KEY_ID" ]]; then
  GPG_ARGS=(--batch --yes --pinentry-mode loopback -u "$GPG_KEY_ID")
  if [[ -n "$GPG_PASS" ]]; then
    GPG_ARGS+=(--passphrase "$GPG_PASS")
  fi
fi

REDIRECT_LINES=()
FOUND_ANY=0

for ARCH in x86_64 aarch64; do
  shopt -s nullglob
  PKGS=("${PKG_DIR}"/veladrop-bin-*-"${ARCH}".pkg.tar.zst)
  shopt -u nullglob

  if [[ ${#PKGS[@]} -eq 0 ]]; then
    continue
  fi
  FOUND_ANY=1

  ARCH_WORK="${WORK_DIR}/${ARCH}"
  mkdir -p "$ARCH_WORK"
  cp -f "${PKGS[@]}" "${ARCH_WORK}/"

  # Sign packages BEFORE repo-add so %PGPSIG% is embedded in veladrop.db
  if [[ -n "$GPG_KEY_ID" ]]; then
    for PKG_FILE in "${ARCH_WORK}"/*.pkg.tar.zst; do
      gpg "${GPG_ARGS[@]}" --detach-sign --no-armor -o "${PKG_FILE}.sig" "$PKG_FILE"
    done
  fi

  if command -v repo-add >/dev/null 2>&1; then
    repo-add "${ARCH_WORK}/${REPO_NAME}.db.tar.gz" "${ARCH_WORK}"/*.pkg.tar.zst
  elif command -v docker >/dev/null 2>&1; then
    docker run --rm -v "${ARCH_WORK}:/repo" archlinux:latest \
      bash -c "repo-add /repo/${REPO_NAME}.db.tar.gz /repo/*.pkg.tar.zst"
  else
    echo "Neither repo-add nor docker is available to build Pacman DB." >&2
    exit 1
  fi

  if [[ -n "$GPG_KEY_ID" ]]; then
    gpg "${GPG_ARGS[@]}" --detach-sign --no-armor -o "${ARCH_WORK}/${REPO_NAME}.db.tar.gz.sig" "${ARCH_WORK}/${REPO_NAME}.db.tar.gz"
    gpg "${GPG_ARGS[@]}" --detach-sign --no-armor -o "${ARCH_WORK}/${REPO_NAME}.files.tar.gz.sig" "${ARCH_WORK}/${REPO_NAME}.files.tar.gz"
  fi

  ARCH_OUT="${PUBLIC_DIR}/linux/${ARCH}"
  mkdir -p "$ARCH_OUT"
  rm -f "${ARCH_OUT}/${REPO_NAME}.db" \
        "${ARCH_OUT}/${REPO_NAME}.db.sig" \
        "${ARCH_OUT}/${REPO_NAME}.db.tar.gz" \
        "${ARCH_OUT}/${REPO_NAME}.db.tar.gz.sig" \
        "${ARCH_OUT}/${REPO_NAME}.files" \
        "${ARCH_OUT}/${REPO_NAME}.files.sig" \
        "${ARCH_OUT}/${REPO_NAME}.files.tar.gz" \
        "${ARCH_OUT}/${REPO_NAME}.files.tar.gz.sig" \
        "${ARCH_OUT}"/*.pkg.tar.zst.sig

  cp -f "${ARCH_WORK}/${REPO_NAME}.db.tar.gz" "${ARCH_OUT}/${REPO_NAME}.db.tar.gz"
  cp -f "${ARCH_WORK}/${REPO_NAME}.db.tar.gz" "${ARCH_OUT}/${REPO_NAME}.db"
  cp -f "${ARCH_WORK}/${REPO_NAME}.files.tar.gz" "${ARCH_OUT}/${REPO_NAME}.files.tar.gz"
  cp -f "${ARCH_WORK}/${REPO_NAME}.files.tar.gz" "${ARCH_OUT}/${REPO_NAME}.files"

  if [[ -n "$GPG_KEY_ID" ]]; then
    cp -f "${ARCH_WORK}/${REPO_NAME}.db.tar.gz.sig" "${ARCH_OUT}/${REPO_NAME}.db.tar.gz.sig"
    cp -f "${ARCH_WORK}/${REPO_NAME}.db.tar.gz.sig" "${ARCH_OUT}/${REPO_NAME}.db.sig"
    cp -f "${ARCH_WORK}/${REPO_NAME}.files.tar.gz.sig" "${ARCH_OUT}/${REPO_NAME}.files.tar.gz.sig"
    cp -f "${ARCH_WORK}/${REPO_NAME}.files.tar.gz.sig" "${ARCH_OUT}/${REPO_NAME}.files.sig"
    cp -f "${ARCH_WORK}"/*.pkg.tar.zst.sig "${ARCH_OUT}/"
  fi

  for PKG_PATH in "${PKGS[@]}"; do
    PKG_BASE="$(basename "$PKG_PATH")"
    REDIRECT_LINES+=("/linux/${ARCH}/${PKG_BASE} https://github.com/${GITHUB_REPO}/releases/download/${TAG}/${PKG_BASE} 302")
  done
done

if [[ "$FOUND_ANY" -eq 0 ]]; then
  echo "No veladrop-bin-*-{x86_64,aarch64}.pkg.tar.zst packages found in $PKG_DIR" >&2
  exit 1
fi

if [[ -n "$GPG_KEY_ID" ]]; then
  mkdir -p "${PUBLIC_DIR}/linux"
  gpg --armor --export "$GPG_KEY_ID" > "${PUBLIC_DIR}/linux/veladrop.asc"
fi

REDIRECTS_FILE="${PUBLIC_DIR}/_redirects"
FILTERED_FILE="${WORK_DIR}/redirects.filtered"
if [[ -f "$REDIRECTS_FILE" ]]; then
  awk '
    /^# BEGIN VELADROP-ARCH$/ { skip=1; next }
    /^# END VELADROP-ARCH$/ { skip=0; next }
    !skip { print }
  ' "$REDIRECTS_FILE" > "$FILTERED_FILE"
else
  : > "$FILTERED_FILE"
fi

{
  cat "$FILTERED_FILE"
  echo "# BEGIN VELADROP-ARCH"
  for LINE in "${REDIRECT_LINES[@]}"; do
    echo "$LINE"
  done
  echo "# END VELADROP-ARCH"
} > "$REDIRECTS_FILE"

NOT_FOUND_FILE="${PUBLIC_DIR}/404.html"
if [[ ! -f "$NOT_FOUND_FILE" ]]; then
  cat > "$NOT_FOUND_FILE" <<'EOF'
<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>404 — Not Found · Vela</title>
  <style>
    :root { color-scheme: dark; }
    body {
      margin: 0;
      min-height: 100vh;
      display: grid;
      place-items: center;
      background: #070a10;
      color: #e2e8f0;
      font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
    }
    main { text-align: center; padding: 2rem; }
    h1 { font-size: 1.5rem; margin: 0 0 0.5rem; }
    p { color: #94a3b8; margin: 0 0 1rem; }
    a { color: #7dd3fc; text-decoration: none; }
  </style>
</head>
<body>
  <main>
    <h1>404 — Not Found</h1>
    <p>The requested resource does not exist.</p>
    <a href="/">Return to Vela</a>
  </main>
</body>
</html>
EOF
fi

echo "Built Arch Pacman metadata in ${PUBLIC_DIR}/linux and updated ${REDIRECTS_FILE}"
