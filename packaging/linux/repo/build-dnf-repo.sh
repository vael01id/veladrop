#!/usr/bin/env bash
set -euo pipefail

# Build a GPG-signed DNF/RPM repository from .rpm files.
# Supports two modes:
#   1) Legacy gh-pages mode (no <tag>): copies .rpm files into <site_root_dir>/rpm/...
#   2) Cloudflare Pages zero-bloat mode (<tag> given): stores ONLY repodata/ + key + .repo
#      in <site_root_dir>/rpm and writes 302 redirects in <site_root_dir>/_redirects.
#
# Usage:
#   build-dnf-repo.sh <rpm_input_dir> <site_root_dir> <repo_base_url> <gpg_key_id> [gpg_passphrase] [tag] [github_repo]

if [[ $# -lt 4 ]]; then
  echo "Usage: $0 <rpm_input_dir> <site_root_dir> <repo_base_url> <gpg_key_id> [gpg_passphrase] [tag] [github_repo]" >&2
  exit 1
fi

RPM_DIR="$1"
SITE_DIR="$2"
REPO_BASE_URL="${3%/}"
GPG_KEY_ID="$4"
GPG_PASS="${5:-}"
TAG="${6:-}"
GITHUB_REPO="${7:-vael01id/veladrop}"

shopt -s nullglob
RPMS=("${RPM_DIR}"/*.rpm)
shopt -u nullglob
if [[ ${#RPMS[@]} -eq 0 ]]; then
  echo "No .rpm files found in $RPM_DIR" >&2
  exit 1
fi

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

if [[ -n "$TAG" ]]; then
  DNF_WORK="${WORK_DIR}/rpm"
else
  DNF_WORK="${SITE_DIR}/rpm"
fi

mkdir -p "${DNF_WORK}/x86_64" "${DNF_WORK}/aarch64"

REDIRECT_LINES=()
for rpm in "${RPMS[@]}"; do
  base="$(basename "$rpm")"
  case "$base" in
    *aarch64*.rpm|*arm64*.rpm)
      cp -f "$rpm" "${DNF_WORK}/aarch64/${base}"
      if [[ -n "$TAG" ]]; then
        REDIRECT_LINES+=("/rpm/aarch64/${base} https://github.com/${GITHUB_REPO}/releases/download/${TAG}/${base} 302")
      fi
      ;;
    *)
      cp -f "$rpm" "${DNF_WORK}/x86_64/${base}"
      if [[ -n "$TAG" ]]; then
        REDIRECT_LINES+=("/rpm/x86_64/${base} https://github.com/${GITHUB_REPO}/releases/download/${TAG}/${base} 302")
      fi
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

for arch_dir in "${DNF_WORK}/x86_64" "${DNF_WORK}/aarch64"; do
  shopt -s nullglob
  arch_rpms=("${arch_dir}"/*.rpm)
  shopt -u nullglob
  if [[ ${#arch_rpms[@]} -eq 0 ]]; then
    continue
  fi

  # Do NOT mutate .rpm files in redirect mode so primary.xml SHA-256 matches GitHub Releases
  if [[ -z "$TAG" ]]; then
    for r in "${arch_rpms[@]}"; do
      sign_rpm "$r"
    done
  fi

  if command -v createrepo_c >/dev/null 2>&1; then
    createrepo_c --update "$arch_dir"
  elif command -v docker >/dev/null 2>&1; then
    docker run --rm -v "${arch_dir}:/repo" fedora:41 \
      bash -c "dnf -y -q install createrepo_c >/dev/null && createrepo_c /repo && chown -R $(id -u):$(id -g) /repo/repodata"
  else
    echo "Neither createrepo_c nor docker is available to build DNF repodata." >&2
    exit 1
  fi

  rm -f "${arch_dir}/repodata/repomd.xml.asc"
  gpg "${GPG_ARGS[@]}" --detach-sign --armor -o "${arch_dir}/repodata/repomd.xml.asc" "${arch_dir}/repodata/repomd.xml"
done

if [[ -n "$TAG" ]]; then
  DNF_OUT="${SITE_DIR}/rpm"
  mkdir -p "${DNF_OUT}/x86_64" "${DNF_OUT}/aarch64"

  for arch in x86_64 aarch64; do
    rm -rf "${DNF_OUT}/${arch}/repodata" "${DNF_OUT}/${arch}"/*.rpm
    if [[ -d "${DNF_WORK}/${arch}/repodata" ]]; then
      cp -a "${DNF_WORK}/${arch}/repodata" "${DNF_OUT}/${arch}/repodata"
    fi
  done

  gpg --armor --export "$GPG_KEY_ID" > "${DNF_OUT}/veladrop.asc"

  cat > "${DNF_OUT}/veladrop.repo" <<EOF
[veladrop]
name=Vela Linux Repository
baseurl=${REPO_BASE_URL}/rpm/\$basearch
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=${REPO_BASE_URL}/rpm/veladrop.asc
EOF

  REDIRECTS_FILE="${SITE_DIR}/_redirects"
  FILTERED_FILE="${WORK_DIR}/redirects.filtered"
  if [[ -f "$REDIRECTS_FILE" ]]; then
    awk '
      /^# BEGIN VELADROP-RPM$/ { skip=1; next }
      /^# END VELADROP-RPM$/ { skip=0; next }
      !skip { print }
    ' "$REDIRECTS_FILE" > "$FILTERED_FILE"
  else
    : > "$FILTERED_FILE"
  fi

  {
    cat "$FILTERED_FILE"
    echo "# BEGIN VELADROP-RPM"
    for LINE in "${REDIRECT_LINES[@]}"; do
      echo "$LINE"
    done
    echo "# END VELADROP-RPM"
  } > "$REDIRECTS_FILE"

  echo "Built signed zero-bloat DNF repository in $DNF_OUT and updated $REDIRECTS_FILE"
else
  gpg --armor --export "$GPG_KEY_ID" > "${SITE_DIR}/gpg.key"

  cat > "${DNF_WORK}/veladrop.repo" <<EOF
[veladrop]
name=Vela Linux Repository
baseurl=${REPO_BASE_URL}/rpm/\$basearch
enabled=1
gpgcheck=1
repo_gpgcheck=1
gpgkey=${REPO_BASE_URL}/gpg.key
EOF

  echo "Built signed DNF repository in $DNF_WORK"
fi
