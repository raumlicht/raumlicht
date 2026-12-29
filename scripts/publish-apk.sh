#!/usr/bin/env bash
# Build "Raumlicht Dev" (build type dev: de.soerface.raumlicht.dev, the release build as a
# separate app with its own label, icon and data, installable next to the Google Play app;
# optimized, not debuggable, signed with the private Raumlicht Dev key, never with the public
# keystore/debug.keystore or the Play upload key) and publish it as the rolling "latest" release
# on Forgejo, as raumlicht-dev-latest.apk and raumlicht-dev-<sha>.apk. Recreating the release
# drops every other asset (the old raumlicht-latest.apk / ledstrip-latest.apk, which were
# de.soerface.raumlicht with the debug key).
#
#   scripts/publish-apk.sh            # build + publish
#   SKIP_BUILD=1 scripts/publish-apk.sh   # publish the APK that is already built
#
# Forgejo CI runs it for every push to main (.forgejo/workflows/dev-release.yml). It does nothing
# if "latest" is already at a newer commit of main.
#
# Dev key: RAUMLICHT_DEV_KEYSTORE (path), RAUMLICHT_DEV_STORE_PASSWORD, RAUMLICHT_DEV_KEY_ALIAS,
# RAUMLICHT_DEV_KEY_PASSWORD in the environment (README "Signing"); the build fails without them.
# The APK must be signed with exactly the certificate DEV_CERT_SHA256 below, or nothing is published.
#
# Token: $FORGEJO_TOKEN, or the file $FORGEJO_TOKEN_FILE
# (default /run/secrets/soerface_forgejo_token). It is never printed.
set -euo pipefail

API="${FORGEJO_API:-https://code.soerface.de/api/v1}"
REPO="${FORGEJO_REPO:-raumlicht/raumlicht}"
TAG="latest"
# SHA-256 of the Raumlicht Dev signing certificate (public; CN=Raumlicht Dev, since 2026-12-29).
# Retired, never to be published with again: 5d548db9…9e7c, the public keystore/debug.keystore.
DEV_CERT_SHA256="20a73b025c84ecb9574043d19fa7f4f72bd084eb7bb5d8d7c87ac8382e05281a"

cd "$(dirname "$0")/.."

# Run inside the nix dev shell (JDK, Android SDK, jq, curl). RAUMLICHT_NO_NIX=1 (Forgejo CI): use
# the tools that are already installed.
if [[ -z "${IN_NIX_SHELL:-}" && -z "${RAUMLICHT_NO_NIX:-}" ]]; then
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
  ./gradlew --console=plain -Praumlicht.debugSigning=true -Praumlicht.requireDevKey=true assembleDev
fi
apk="app/build/outputs/apk/dev/app-dev.apk"
[[ -f "$apk" ]] || { echo "error: $apk not found" >&2; exit 1; }

meta="app/build/outputs/apk/dev/output-metadata.json"
app_id="$(jq -r '.applicationId' "$meta")"
if [[ "$app_id" != "de.soerface.raumlicht.dev" ]]; then
  echo "error: built APK is $app_id, expected de.soerface.raumlicht.dev" >&2
  exit 1
fi
version_name="$(jq -r '.elements[0].versionName' "$meta")"
if [[ "$version_name" != *"-$short" ]]; then
  echo "error: built APK is $version_name, expected a clean build of $short" >&2
  exit 1
fi

# Signed with the Raumlicht Dev key, and only with it?
apksigner="$(command -v apksigner || true)"
if [[ -z "$apksigner" ]]; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  apksigner="$(ls -1 "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
fi
[[ -n "$apksigner" ]] || { echo "error: apksigner not found (Android SDK build-tools)" >&2; exit 1; }
# "Signer #1 certificate SHA-256 digest: …" or "V2 Signer: certificate SHA-256 digest: …",
# depending on the build-tools version; one line per signature scheme.
certs="$("$apksigner" verify --print-certs "$apk" | sed -n 's/^.*[Ss]igner.* certificate SHA-256 digest: //p' | sort -u)"
if [[ "$certs" != "$DEV_CERT_SHA256" ]]; then
  echo "error: $apk is not signed with the Raumlicht Dev key (expected certificate SHA-256 $DEV_CERT_SHA256, got: ${certs:-none})" >&2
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

# Never replace a newer build with an older one (e.g. an old CI run started again).
published="$(api "$API/repos/$REPO/tags/$TAG" 2>/dev/null | jq -r '.commit.sha // empty' || true)"
if [[ -n "$published" && "$published" != "$sha" ]] \
    && git merge-base --is-ancestor "$sha" "$published" 2>/dev/null; then
  echo "Release $TAG is already at the newer commit ${published:0:8}; not publishing $short"
  exit 0
fi

# Drop the previous rolling release and its tag, then recreate both at HEAD.
if old_id="$(api "$API/repos/$REPO/releases/tags/$TAG" 2>/dev/null | jq -er .id)"; then
  api -X DELETE "$API/repos/$REPO/releases/$old_id" >/dev/null
fi
api -X DELETE "$API/repos/$REPO/tags/$TAG" >/dev/null 2>&1 || true

body="$(jq -n --arg tag "$TAG" --arg sha "$sha" --arg v "$version_name" --arg short "$short" --arg cert "$DEV_CERT_SHA256" '{
  tag_name: $tag,
  target_commitish: $sha,
  name: "Raumlicht Dev (\($v))",
  body: ("**Raumlicht Dev**, the development build of commit \($short), version \($v), rebuilt from `main` whenever it is published.\n\n"
    + "**Testers: please use Google Play** (internal or closed testing). This APK is for devices without Google, and for running the newest build next to the Play version.\n\n"
    + "- Install `raumlicht-dev-latest.apk` (or the identical `raumlicht-dev-\($short).apk`).\n"
    + "- It is a separate app, **Raumlicht Dev** (`de.soerface.raumlicht.dev`, icon with a yellow DEV band): it installs next to Raumlicht from Google Play, with its own rooms and settings. Move them between the two with **⋮ > Export backup… / Import backup…**.\n"
    + "- Release build (R8 optimized, not debuggable), signed with the Raumlicht Dev key (certificate SHA-256 `\($cert)`); updates install over earlier Raumlicht Dev builds signed with it.\n"
    + "- Installed a Raumlicht Dev from before 2026-12-29 (signed with the old public key)? It does not update: **Export backup…** there, uninstall it, install this APK and **Import backup…**.\n\n"
    + "Coming from an older `raumlicht-latest.apk` (app \"Raumlicht\" from Forgejo)? Export a backup there, install Raumlicht from Google Play or this APK, import the backup, then uninstall the old one. From the old \"LED Strip\" app: see release `ledstrip-final`."),
  prerelease: true
}')"
release_id="$(api -X POST -H 'Content-Type: application/json' -d "$body" "$API/repos/$REPO/releases" | jq -er .id)"

for name in "raumlicht-dev-$short.apk" "raumlicht-dev-latest.apk"; do
  api -X POST -F "attachment=@$apk;type=application/vnd.android.package-archive" \
    "$API/repos/$REPO/releases/$release_id/assets?name=$name" >/dev/null
done

web="${API%/api/v1}/$REPO"
echo "Published $version_name"
echo "  $web/releases/tag/$TAG"
echo "  $web/releases/download/$TAG/raumlicht-dev-latest.apk"
echo "  $web/releases/download/$TAG/raumlicht-dev-$short.apk"
