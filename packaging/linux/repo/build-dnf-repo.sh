#!/usr/bin/env bash
set -euo pipefail

# Build a GPG-signed DNF/RPM repository from .rpm files.
# Usage: build-dnf-repo.sh <rpm_input_dir> <site_root_dir> <repo_base_url> <gpg_key_id> [gpg_passphrase]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <rpm_input_dir> <site_root_dir> <repo_base_url> <gpg_key_id> [gpg_passphrase]" >&2
  exit 1
fi

RPM_DIR="$1"
SITE_DIR="$2"
REPO_BASE_URL="${3%/}"
GPG_KEY_ID="$4"
GPG_PASS="${5:-}"

DNF_DIR="${SITE_DIR}/rpm"
mkdir -p "${DNF_DIR}/x86_64" "${DNF_DIR}/aarch64"

shopt -s nullglob
RPMS=("${RPM_DIR}"/*.rpm)
if [[ ${#RPMS[@]} -eq 0 ]]; then
  echo "No .rpm files found in $RPM_DIR" >&2
  exit 1
fi

for rpm in "${RPMS[@]}"; do
  base="$(basename "$rpm")"
  case "$base" in
    *aarch64*.rpm|*arm64*.rpm)
      cp -f "$rpm" "${DNF_DIR}/aarch64/${base}"
      ;;
    *)
      cp -f "$rpm" "${DNF_DIR}/x86_64/${base}"
      ;;
  esac
done

sign_rpm() {
  local target_rpm="$1"
  if command -v rpmsign >/dev/null 2>&1; then
    if [[ -n "$GPG_PASS" ]] && command -v expect >/dev/null 2>&1; then
      expect -c "
        spawn rpmsign --addsign --define {_gpg_name\ ${GPG_KEY_ID}} \"${target_rpm}\"
        expect {
          \"Enter pass phrase:\" { send \"${GPG_PASS}\r\"; exp_continue }
          eof
        }
      " >/dev/null || true
    else
      rpmsign --addsign --define "_gpg_name ${GPG_KEY_ID}" "$target_rpm" >/dev/null 2>&1 || true
    fi
  fi
}

GPG_ARGS=(--batch --yes --pinentry-mode loopback -u "$GPG_KEY_ID")
if [[ -n "$GPG_PASS" ]]; then
  GPG_ARGS+=(--passphrase "$GPG_PASS")
fi

for arch_dir in "${DNF_DIR}/x86_64" "${DNF_DIR}/aarch64"; do
  arch_rpms=("${arch_dir}"/*.rpm)
  if [[ ${#arch_rpms[@]} -gt 0 ]]; then
    for r in "${arch_rpms[@]}"; do
      sign_rpm "$r"
    done
  fi
  createrepo_c --update "$arch_dir"
  rm -f "${arch_dir}/repodata/repomd.xml.asc"
  gpg "${GPG_ARGS[@]}" --detach-sign --armor -o "${arch_dir}/repodata/repomd.xml.asc" "${arch_dir}/repodata/repomd.xml"
done

gpg --armor --export "$GPG_KEY_ID" > "${SITE_DIR}/gpg.key"

cat > "${DNF_DIR}/veladrop.repo" <<EOF
[veladrop]
name=Vela Linux Repository
baseurl=${REPO_BASE_URL}/rpm/\$basearch
enabled=1
gpgcheck=1
repo_gpgcheck=1
gpgkey=${REPO_BASE_URL}/gpg.key
EOF

echo "Built signed DNF repository in $DNF_DIR"
