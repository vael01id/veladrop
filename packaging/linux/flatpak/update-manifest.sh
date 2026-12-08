#!/usr/bin/env bash
set -euo pipefail

# Stamp version, release date, and tar.gz SHA256 checksums into the Flatpak manifest and metainfo.
# Usage: update-manifest.sh <version> <sha256_x86_64> <sha256_aarch64> [date_YYYY-MM-DD]

if [[ $# -lt 3 ]]; then
  echo "Usage: $0 <version> <sha256_x86_64> <sha256_aarch64> [date_YYYY-MM-DD]" >&2
  exit 1
fi

VERSION="$1"
SHA_X86_64="$2"
SHA_AARCH64="$3"
REL_DATE="${4:-$(date +%Y-%m-%d)}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MANIFEST="${SCRIPT_DIR}/io.github.vael01id.veladrop.yml"
METAINFO="${SCRIPT_DIR}/io.github.vael01id.veladrop.metainfo.xml"

python3 - "$MANIFEST" "$METAINFO" "$VERSION" "$SHA_X86_64" "$SHA_AARCH64" "$REL_DATE" <<'PY'
import pathlib, re, sys

manifest_path = pathlib.Path(sys.argv[1])
metainfo_path = pathlib.Path(sys.argv[2])
ver, sha_x64, sha_arm64, rel_date = sys.argv[3:7]

m = manifest_path.read_text(encoding='utf-8')
m = re.sub(
    r'(releases/download/v)[^/]+(/veladrop-)[^-]+(-linux-x86_64\.tar\.gz\s*\n\s*sha256:\s*)\S+',
    rf'\g<1>{ver}\g<2>{ver}\g<3>{sha_x64}',
    m,
)
m = re.sub(
    r'(releases/download/v)[^/]+(/veladrop-)[^-]+(-linux-aarch64\.tar\.gz\s*\n\s*sha256:\s*)\S+',
    rf'\g<1>{ver}\g<2>{ver}\g<3>{sha_arm64}',
    m,
)
manifest_path.write_text(m, encoding='utf-8')

xml = metainfo_path.read_text(encoding='utf-8')
xml = re.sub(
    r'<release version="[^"]+" date="[^"]+"',
    f'<release version="{ver}" date="{rel_date}"',
    xml,
    count=1,
)
metainfo_path.write_text(xml, encoding='utf-8')
PY

echo "Updated Flatpak manifest & metainfo for v${VERSION} (${REL_DATE})"
