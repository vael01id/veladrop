#!/usr/bin/env bash
set -euo pipefail

# Vela — Fedora / RHEL DNF repository setup & GPG-verified installer
# Verifies & imports the Vela signing key, writes /etc/yum.repos.d/veladrop.repo,
# and installs veladrop from https://usevela.pages.dev/rpm/$basearch.

EXPECTED_FPR="10135DB148B06CB7379941480D86D8BDD53DF8B4"
KEY_URL="https://usevela.pages.dev/rpm/veladrop.asc"
REPO_PATH="${REPO_PATH:-/etc/yum.repos.d/veladrop.repo}"

for cmd in curl gpg; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Error: '$cmd' is required." >&2
    exit 1
  fi
done

PKG_MGR=""
if [[ "${SKIP_INSTALL:-0}" != "1" ]]; then
  if ! command -v rpm >/dev/null 2>&1; then
    echo "Error: 'rpm' not found. This installer is for Fedora / RHEL / DNF-based distros." >&2
    exit 1
  fi
  if command -v dnf >/dev/null 2>&1; then
    PKG_MGR="dnf"
  elif command -v yum >/dev/null 2>&1; then
    PKG_MGR="yum"
  else
    echo "Error: 'dnf' or 'yum' not found. This installer is for Fedora / RHEL / DNF-based distros." >&2
    exit 1
  fi
fi

ARCH="$(uname -m)"
if [[ "$ARCH" != "x86_64" && "$ARCH" != "aarch64" ]]; then
  echo "Error: unsupported architecture '$ARCH' (expected x86_64 or aarch64)." >&2
  exit 1
fi

run_root() {
  if [[ "${EUID:-$(id -u)}" -eq 0 ]]; then
    "$@"
  elif command -v sudo >/dev/null 2>&1; then
    sudo "$@"
  elif command -v doas >/dev/null 2>&1; then
    doas "$@"
  elif command -v pkexec >/dev/null 2>&1; then
    pkexec "$@"
  else
    echo "Error: need root privileges (install sudo, doas, or run as root)." >&2
    exit 1
  fi
}

TMP_KEY="$(mktemp)"
trap 'rm -f "$TMP_KEY"' EXIT

echo "Downloading and verifying Vela signing key (${EXPECTED_FPR})..."
curl -fsSL "$KEY_URL" -o "$TMP_KEY"
if ! gpg --with-colons --import-options show-only --import "$TMP_KEY" \
  | awk -F: -v fpr="$EXPECTED_FPR" '$1=="fpr" && $10==fpr {found=1} END{exit !found}'; then
  echo "Error: GPG key fingerprint verification failed! Expected $EXPECTED_FPR." >&2
  exit 1
fi

if [[ "${SKIP_INSTALL:-0}" != "1" ]]; then
  run_root rpm --import "$TMP_KEY"
fi

run_root mkdir -p "$(dirname "$REPO_PATH")"
cat <<'EOF' | run_root tee "$REPO_PATH" >/dev/null
[veladrop]
name=Vela Linux Repository
baseurl=https://usevela.pages.dev/rpm/$basearch
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=https://usevela.pages.dev/rpm/veladrop.asc
EOF

if [[ "${SKIP_INSTALL:-0}" == "1" ]]; then
  exit 0
fi

echo "Installing veladrop via ${PKG_MGR}..."
run_root "$PKG_MGR" -y install veladrop

echo ""
echo "Done! Start Vela with: veladrop --background"
echo "Future updates will arrive automatically with: sudo ${PKG_MGR} upgrade"
