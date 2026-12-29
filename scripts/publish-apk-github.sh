#!/usr/bin/env bash
# Copy the Raumlicht Dev APK that scripts/publish-apk.sh just published on Forgejo to the public
# GitHub release "latest" (github.com/raumlicht/raumlicht), as raumlicht-dev-latest.apk, so the
# download link in the README never goes stale:
#   https://github.com/raumlicht/raumlicht/releases/download/latest/raumlicht-dev-latest.apk
#
# Forgejo CI runs it right after publish-apk.sh (.forgejo/workflows/dev-release.yml), with
# SKIP_BUILD semantics: it uploads the APK that is already built, and only if the Forgejo release
# "latest" is at HEAD (so an old run started again never overwrites a newer APK). It creates the
# GitHub release if it is missing, keeps it a prerelease (not a draft), sets its name and text and
# replaces the asset. It never creates or moves the tag: the Forgejo push mirror pushes "latest"
# to GitHub by itself (asynchronously), and the release is attached by tag name.
#
# Tokens (never printed):
#   GH_RELEASE_TOKEN  fine-grained GitHub token, raumlicht/raumlicht only, Contents: Read and write.
#                     Missing: skip with a warning (exit 0).
#   FORGEJO_TOKEN     or the file $FORGEJO_TOKEN_FILE (default /run/secrets/soerface_forgejo_token),
#                     to read the Forgejo tag "latest".
set -euo pipefail

GH_API="https://api.github.com"
GH_UPLOADS="https://uploads.github.com"
GH_REPO="${GH_REPO:-raumlicht/raumlicht}"
FORGEJO_API="${FORGEJO_API:-https://code.soerface.de/api/v1}"
FORGEJO_REPO="${FORGEJO_REPO:-raumlicht/raumlicht}"
TAG="latest"
ASSET="raumlicht-dev-latest.apk"

cd "$(dirname "$0")/.."

if [[ -z "${GH_RELEASE_TOKEN:-}" ]]; then
  echo "::warning::GH_RELEASE_TOKEN is not set (Settings > Actions > Secrets; README \"Publish\"). Not updating the GitHub release $TAG."
  exit 0
fi

sha="$(git rev-parse HEAD)"
short="$(git rev-parse --short=8 HEAD)"
apk="app/build/outputs/apk/dev/app-dev.apk"
meta="app/build/outputs/apk/dev/output-metadata.json"
[[ -f "$apk" ]] || { echo "error: $apk not found" >&2; exit 1; }
version_name="$(jq -r '.elements[0].versionName' "$meta")"
[[ "$(jq -r '.applicationId' "$meta")" == "de.soerface.raumlicht.dev" ]] \
  || { echo "error: $apk is not de.soerface.raumlicht.dev" >&2; exit 1; }
[[ "$version_name" == *"-$short" ]] \
  || { echo "error: built APK is $version_name, expected a clean build of $short" >&2; exit 1; }

# Same certificate check as publish-apk.sh (the expected certificate is defined there).
cert_expected="$(sed -n 's/^DEV_CERT_SHA256="\([0-9a-f]*\)"$/\1/p' scripts/publish-apk.sh)"
apksigner="$(command -v apksigner || true)"
if [[ -z "$apksigner" ]]; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  apksigner="$(ls -1 "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
fi
[[ -n "$apksigner" ]] || { echo "error: apksigner not found (Android SDK build-tools)" >&2; exit 1; }
certs="$("$apksigner" verify --print-certs "$apk" | sed -n 's/^.*[Ss]igner.* certificate SHA-256 digest: //p' | sort -u)"
if [[ -z "$cert_expected" || "$certs" != "$cert_expected" ]]; then
  echo "error: $apk is not signed with the Raumlicht Dev key (expected ${cert_expected:-?}, got: ${certs:-none})" >&2
  exit 1
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
chmod 700 "$tmp"
printf 'Authorization: Bearer %s\n' "$GH_RELEASE_TOKEN" > "$tmp/gh-auth"
if [[ -n "${FORGEJO_TOKEN:-}" ]]; then
  printf 'Authorization: token %s\n' "$FORGEJO_TOKEN" > "$tmp/fj-auth"
else
  printf 'Authorization: token %s\n' "$(cat "${FORGEJO_TOKEN_FILE:-/run/secrets/soerface_forgejo_token}")" > "$tmp/fj-auth"
fi
ghapi() {
  curl -sS --fail-with-body -H @"$tmp/gh-auth" -H 'Accept: application/vnd.github+json' \
    -H 'X-GitHub-Api-Version: 2022-11-28' "$@"
}

# Only the APK that Forgejo's "latest" has now.
published="$(curl -sS --fail-with-body -H @"$tmp/fj-auth" "$FORGEJO_API/repos/$FORGEJO_REPO/tags/$TAG" | jq -r '.commit.sha // empty')"
if [[ "$published" != "$sha" ]]; then
  echo "Forgejo release $TAG is at ${published:0:8}, not $short; not updating GitHub"
  exit 0
fi

body="$(jq -n --arg v "$version_name" --arg short "$short" --arg cert "$cert_expected" '{
  name: "Raumlicht Dev (\($v))",
  body: ("**Raumlicht Dev**, the development build of commit \($short), version \($v), rebuilt from `main` whenever it is published.\n\n"
    + "- Install `raumlicht-dev-latest.apk` (Android 8 or newer).\n"
    + "- It is a separate app, **Raumlicht Dev** (`de.soerface.raumlicht.dev`, icon with a yellow DEV band): it installs next to Raumlicht from Google Play, with its own rooms and settings. Move them between the two with **⋮ > Export backup… / Import backup…**.\n"
    + "- Release build (R8 optimized, not debuggable), signed with the Raumlicht Dev key (certificate SHA-256 `\($cert)`); updates install over earlier Raumlicht Dev builds signed with it.\n\n"
    + "The tag `latest` moves with every build; it may lag behind this APK for a few minutes."),
  prerelease: true,
  draft: false
}')"

if release="$(ghapi "$GH_API/repos/$GH_REPO/releases/tags/$TAG" 2>/dev/null)"; then
  release_id="$(jq -er .id <<<"$release")"
  ghapi -X PATCH -H 'Content-Type: application/json' -d "$body" "$GH_API/repos/$GH_REPO/releases/$release_id" >/dev/null
else
  # Missing: create it. If the tag is not on GitHub yet, GitHub creates it at $sha; the next
  # mirror push overwrites it anyway.
  release="$(ghapi -X POST -H 'Content-Type: application/json' \
    -d "$(jq --arg tag "$TAG" --arg sha "$sha" '. + {tag_name: $tag, target_commitish: $sha}' <<<"$body")" \
    "$GH_API/repos/$GH_REPO/releases")"
  release_id="$(jq -er .id <<<"$release")"
fi

# Upload under a temporary name first, then swap, so the download link is gone only for a moment.
tmp_name="raumlicht-dev-$short.apk.uploading"
for id in $(ghapi "$GH_API/repos/$GH_REPO/releases/$release_id/assets?per_page=100" \
    | jq -r --arg t "$tmp_name" '.[] | select(.name == $t) | .id'); do
  ghapi -X DELETE "$GH_API/repos/$GH_REPO/releases/assets/$id" >/dev/null
done
new_id="$(ghapi -X POST -H 'Content-Type: application/vnd.android.package-archive' --data-binary @"$apk" \
  "$GH_UPLOADS/repos/$GH_REPO/releases/$release_id/assets?name=$tmp_name" | jq -er .id)"
for id in $(ghapi "$GH_API/repos/$GH_REPO/releases/$release_id/assets?per_page=100" \
    | jq -r --arg n "$ASSET" '.[] | select(.name == $n) | .id'); do
  ghapi -X DELETE "$GH_API/repos/$GH_REPO/releases/assets/$id" >/dev/null
done
ghapi -X PATCH -H 'Content-Type: application/json' -d "$(jq -n --arg n "$ASSET" '{name: $n}')" \
  "$GH_API/repos/$GH_REPO/releases/assets/$new_id" >/dev/null

echo "Published $version_name on GitHub"
echo "  https://github.com/$GH_REPO/releases/tag/$TAG"
echo "  https://github.com/$GH_REPO/releases/download/$TAG/$ASSET"
