#!/usr/bin/env bash
set -euo pipefail

# Vela — Arch Linux Pacman repository setup & installer
# Configures [veladrop] (https://usevela.pages.dev/linux/$arch) and installs veladrop-bin.

REPO_URL='https://usevela.pages.dev/linux/$arch'
PACMAN_CONF="${PACMAN_CONF:-/etc/pacman.conf}"

if ! command -v pacman >/dev/null 2>&1; then
  echo "Error: pacman not found. This installer is for Arch Linux / Arch-based distros." >&2
  exit 1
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

if grep -qE '^[[:space:]]*\[veladrop\][[:space:]]*$' "$PACMAN_CONF"; then
  if grep -qF 'https://usevela.pages.dev/arch/$arch' "$PACMAN_CONF"; then
    echo "Updating [veladrop] repository URL in ${PACMAN_CONF}..."
    run_root sed -i 's|https://usevela\.pages\.dev/arch/\$arch|https://usevela.pages.dev/linux/$arch|g' "$PACMAN_CONF"
  else
    echo "[veladrop] repository is already configured in ${PACMAN_CONF}."
  fi
else
  echo "Adding [veladrop] repository to ${PACMAN_CONF}..."
  printf '\n[veladrop]\nSigLevel = Optional TrustAll\nServer = %s\n' "$REPO_URL" | run_root tee -a "$PACMAN_CONF" >/dev/null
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
