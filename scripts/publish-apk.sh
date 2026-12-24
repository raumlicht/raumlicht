#!/usr/bin/env bash
# Build the release APK (optimized, not debuggable, signed with the public key in keystore/,
# never with a configured Play upload key) and publish it as the rolling "latest" release on
# Forgejo, as raumlicht-latest.apk and raumlicht-<sha>.apk. For the move from the old app id it
# is also uploaded as ledstrip-latest.apk (same file), so old links keep working.
#
#   scripts/publish-apk.sh            # build + publish
#   SKIP_BUILD=1 scripts/publish-apk.sh   # publish the APK that is already built
#
# Token: $FORGEJO_TOKEN, or the file $FORGEJO_TOKEN_FILE
# (default /run/secrets/soerface_forgejo_token). It is never printed.
set -euo pipefail

API="${FORGEJO_API:-https://code.soerface.de/api/v1}"
REPO="${FORGEJO_REPO:-soerface/ledstripapp}"
TAG="latest"

cd "$(dirname "$0")/.."

# Run inside the nix dev shell (JDK, Android SDK, jq, curl).
if [[ -z "${IN_NIX_SHELL:-}" ]]; then
  exec env -u LD_LIBRARY_PATH nix develop -c "$0" "$@"
fi

if [[ -n "$(git status --porcelain --untracked-files=no)" ]]; then
  echo "error: working tree has uncommitted changes; commit first so the build matches a commit" >&2
  exit 1
fi
sha="$(git rev-parse HEAD)"
short="$(git rev-parse --short=8 HEAD)"
git fetch -q origin main
if ! git merge-base --is-ancestor "$sha" origin/main; then
  echo "error: HEAD $short is not pushed to origin/main; push first" >&2
  exit 1
fi

if [[ -z "${SKIP_BUILD:-}" ]]; then
  ./gradlew --console=plain -Praumlicht.debugSigning=true assembleRelease
fi
apk="app/build/outputs/apk/release/app-release.apk"
[[ -f "$apk" ]] || { echo "error: $apk not found" >&2; exit 1; }

version_name="$(jq -r '.elements[0].versionName' app/build/outputs/apk/release/output-metadata.json)"
if [[ "$version_name" != *"-$short" ]]; then
  echo "error: built APK is $version_name, expected a clean build of $short" >&2
  exit 1
fi

# Pass the token through a private header file, never on the command line.
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
chmod 700 "$tmp"
if [[ -n "${FORGEJO_TOKEN:-}" ]]; then
  printf 'Authorization: token %s\n' "$FORGEJO_TOKEN" > "$tmp/auth"
else
  printf 'Authorization: token %s\n' "$(cat "${FORGEJO_TOKEN_FILE:-/run/secrets/soerface_forgejo_token}")" > "$tmp/auth"
fi
api() { curl -sS --fail-with-body -H @"$tmp/auth" "$@"; }

# Drop the previous rolling release and its tag, then recreate both at HEAD.
if old_id="$(api "$API/repos/$REPO/releases/tags/$TAG" 2>/dev/null | jq -er .id)"; then
  api -X DELETE "$API/repos/$REPO/releases/$old_id" >/dev/null
fi
api -X DELETE "$API/repos/$REPO/tags/$TAG" >/dev/null 2>&1 || true

body="$(jq -n --arg tag "$TAG" --arg sha "$sha" --arg v "$version_name" --arg short "$short" '{
  tag_name: $tag,
  target_commitish: $sha,
  name: "Latest build (\($v))",
  body: "Raumlicht, rolling release build (R8 optimized, not debuggable) of commit \($short), version \($v).\n\nInstall `raumlicht-latest.apk` (or the identical `raumlicht-\($short).apk`; `ledstrip-latest.apk` is the same file under its old name). Signed with the public key in `keystore/` (the same as the debug builds), so it installs over any earlier Raumlicht build.\n\nComing from the old \"LED Strip\" app (de.soerface.ledstrip)? Raumlicht is a separate app: update it to its last build (release `ledstrip-final`), export a backup there (menu on the rooms screen), install Raumlicht, import it.",
  prerelease: true
}')"
release_id="$(api -X POST -H 'Content-Type: application/json' -d "$body" "$API/repos/$REPO/releases" | jq -er .id)"

for name in "raumlicht-$short.apk" "raumlicht-latest.apk" "ledstrip-latest.apk"; do
  api -X POST -F "attachment=@$apk;type=application/vnd.android.package-archive" \
    "$API/repos/$REPO/releases/$release_id/assets?name=$name" >/dev/null
done

web="${API%/api/v1}/$REPO"
echo "Published $version_name"
echo "  $web/releases/tag/$TAG"
echo "  $web/releases/download/$TAG/raumlicht-latest.apk"
echo "  $web/releases/download/$TAG/raumlicht-$short.apk"
echo "  $web/releases/download/$TAG/ledstrip-latest.apk (same file, old name)"
