#!/usr/bin/env bash
set -euo pipefail

# Vela — Debian/Ubuntu APT repository setup & GPG-verified installer
# Verifies & trusts the Vela signing key, configures /etc/apt/sources.list.d/veladrop.list,
# and installs veladrop from https://usevela.pages.dev/apt.

EXPECTED_FPR="10135DB148B06CB7379941480D86D8BDD53DF8B4"
KEY_URL="https://usevela.pages.dev/apt/veladrop.asc"
KEYRING_PATH="${KEYRING_PATH:-/usr/share/keyrings/veladrop.gpg}"
LIST_PATH="${LIST_PATH:-/etc/apt/sources.list.d/veladrop.list}"
REPO_LINE="deb [signed-by=${KEYRING_PATH}] https://usevela.pages.dev/apt stable main"

for cmd in curl gpg; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Error: '$cmd' is required." >&2
    exit 1
  fi
done

if [[ "${SKIP_INSTALL:-0}" != "1" ]]; then
  for cmd in apt-get dpkg; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
      echo "Error: '$cmd' not found. This installer is for Debian / Ubuntu / APT-based distros." >&2
      exit 1
    fi
  done
  ARCH="$(dpkg --print-architecture)"
else
  case "$(uname -m)" in
    x86_64) ARCH="amd64" ;;
    aarch64|arm64) ARCH="arm64" ;;
    *) ARCH="$(uname -m)" ;;
  esac
fi

if [[ "$ARCH" != "amd64" && "$ARCH" != "arm64" ]]; then
  echo "Error: unsupported architecture '$ARCH' (expected amd64 or arm64)." >&2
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
TMP_GPG="$(mktemp)"
trap 'rm -f "$TMP_KEY" "$TMP_GPG"' EXIT

echo "Downloading and verifying Vela signing key (${EXPECTED_FPR})..."
curl -fsSL "$KEY_URL" -o "$TMP_KEY"
if ! gpg --with-colons --import-options show-only --import "$TMP_KEY" \
  | awk -F: -v fpr="$EXPECTED_FPR" '$1=="fpr" && $10==fpr {found=1} END{exit !found}'; then
  echo "Error: GPG key fingerprint verification failed! Expected $EXPECTED_FPR." >&2
  exit 1
fi

gpg --batch --yes --dearmor -o "$TMP_GPG" "$TMP_KEY"
run_root mkdir -p "$(dirname "$KEYRING_PATH")" "$(dirname "$LIST_PATH")"
run_root install -m 644 "$TMP_GPG" "$KEYRING_PATH"
printf '%s\n' "$REPO_LINE" | run_root tee "$LIST_PATH" >/dev/null

if [[ "${SKIP_INSTALL:-0}" == "1" ]]; then
  exit 0
fi

echo "Updating APT package index and installing veladrop..."
run_root apt-get update
if [[ -t 0 ]]; then
  run_root apt-get install -y veladrop
elif [[ -r /dev/tty ]]; then
  run_root apt-get install -y veladrop </dev/tty
else
  run_root apt-get install -y veladrop
fi

echo ""
echo "Done! Start Vela with: veladrop --background"
echo "Future updates will arrive automatically with: sudo apt update && sudo apt upgrade"
