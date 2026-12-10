#!/usr/bin/env bash
set -euo pipefail

# Vela — Arch Linux Pacman repository setup & GPG-verified installer
# Verifies & trusts the Vela signing key, configures [veladrop] with SigLevel = Required,
# and installs veladrop-bin from https://usevela.pages.dev/linux/$arch.

EXPECTED_FPR="10135DB148B06CB7379941480D86D8BDD53DF8B4"
KEY_URL="https://usevela.pages.dev/linux/veladrop.asc"
REPO_URL='https://usevela.pages.dev/linux/$arch'
PACMAN_CONF="${PACMAN_CONF:-/etc/pacman.conf}"

for cmd in curl gpg pacman pacman-key; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Error: '$cmd' is required. This installer is for Arch Linux / Arch-based distros." >&2
    exit 1
  fi
done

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

if [[ "${SKIP_KEYRING:-0}" != "1" ]]; then
  echo "Downloading and verifying Vela signing key (${EXPECTED_FPR})..."
  curl -fsSL "$KEY_URL" -o "$TMP_KEY"
  if ! gpg --with-colons --import-options show-only --import "$TMP_KEY" \
    | awk -F: -v fpr="$EXPECTED_FPR" '$1=="fpr" && $10==fpr {found=1} END{exit !found}'; then
    echo "Error: GPG key fingerprint verification failed! Expected $EXPECTED_FPR." >&2
    exit 1
  fi
  run_root pacman-key --add "$TMP_KEY"
  run_root pacman-key --lsign-key "$EXPECTED_FPR"
fi

if grep -qE '^[[:space:]]*\[veladrop\][[:space:]]*$' "$PACMAN_CONF"; then
  echo "Updating existing [veladrop] repository configuration in ${PACMAN_CONF}..."
  run_root sed -i -E \
    '/^[[:space:]]*\[veladrop\][[:space:]]*$/,/^[[:space:]]*\[[^]]+\][[:space:]]*$/{
      s|^[[:space:]]*SigLevel[[:space:]]*=.*|SigLevel = Required|
      s|https://usevela\.pages\.dev/arch/\$arch|https://usevela.pages.dev/linux/$arch|g
    }' "$PACMAN_CONF"
else
  echo "Adding [veladrop] repository (SigLevel = Required) to ${PACMAN_CONF}..."
  printf '\n[veladrop]\nSigLevel = Required\nServer = %s\n' "$REPO_URL" | run_root tee -a "$PACMAN_CONF" >/dev/null
fi

if [[ "${SKIP_INSTALL:-0}" == "1" ]]; then
  exit 0
fi

echo "Syncing Pacman databases and installing veladrop-bin..."
if [[ -t 0 ]]; then
  run_root pacman -Sy --needed veladrop-bin
elif [[ -r /dev/tty ]]; then
  run_root pacman -Sy --needed veladrop-bin </dev/tty
else
  run_root pacman -Sy --needed --noconfirm veladrop-bin
fi

echo ""
echo "Done! Start Vela with: veladrop --background"
echo "Future updates will arrive automatically with: sudo pacman -Syu"
