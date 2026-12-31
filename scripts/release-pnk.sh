#!/usr/bin/env bash
set -euo pipefail

if [ $# -ne 1 ]; then
  echo "Usage: ./scripts/release-pnk.sh <X.Y.Z>   (example: ./scripts/release-pnk.sh 0.1.38)"
  exit 1
fi

VER="${1#v}"
if [[ ! "$VER" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "ERROR: Version must be X.Y.Z (got '$VER')."
  exit 1
fi

TAG="v${VER}-beta-pnk"
PATCH="${VER##*.}"

cd "$(dirname "$0")/.."

if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  echo "ERROR: Tag $TAG already exists."
  exit 1
fi

DIRTY="$(git status --porcelain --untracked-files=no | grep -vE 'RELEASE_NOTES\.md$' || true)"
if [ -n "$DIRTY" ]; then
  echo "ERROR: Commit or stash other modified files before releasing:"
  echo "$DIRTY"
  exit 1
fi

TOP_HEADING="$(grep -m1 '^### ' RELEASE_NOTES.md || true)"
if [[ "$TOP_HEADING" != *"$TAG"* ]]; then
  echo "ERROR: Top heading of RELEASE_NOTES.md ('$TOP_HEADING') does not match '$TAG'."
  echo "Prepend a '### ShellKit PNK (\`$TAG\`) — What's New' section to RELEASE_NOTES.md first."
  exit 1
fi

TOP_NOTES="$(awk '/^### /{c++} c==1' RELEASE_NOTES.md)"
if echo "$TOP_NOTES" | grep -iqE '\bshellkit\s+full\b|\bfull\s+flavor\b'; then
  echo "ERROR: Top RELEASE_NOTES.md section mentions Full flavor in a PNK release note. Clean it up first."
  exit 1
fi

python3 - "$VER" "$PATCH" << 'PY'
import re, sys
ver, patch = sys.argv[1], sys.argv[2]
p = "app/build.gradle.kts"
s = open(p, encoding="utf-8").read()
s2 = re.sub(r'versionCode\s*=\s*\d+\s*\+\s*ciRunNumber', f'versionCode = {patch} + ciRunNumber', s, count=1)
s2 = re.sub(r'versionName\s*=\s*ciTagVersion\s*\?:\s*"[^"]+"', f'versionName = ciTagVersion ?: "{ver}-beta"', s2, count=1)
assert s2 != s, "Failed to update app/build.gradle.kts"
open(p, "w", encoding="utf-8", newline="\n").write(s2)
PY

git add RELEASE_NOTES.md app/build.gradle.kts
git commit -m "release: bump ShellKit PNK beta to $TAG"
git tag -a "$TAG" -m "ShellKit PNK $TAG"
git push origin main "$TAG"

echo "Released $TAG (single workflow triggered)."
