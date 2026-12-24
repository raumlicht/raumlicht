#!/usr/bin/env bash
# Build the Android App Bundle (AAB) for Google Play, signed with the upload key.
#
#   scripts/build-play-bundle.sh
#
# The upload key comes from the environment or from the gitignored upload-key.properties in the
# repo root (same names as keys, see docs/play-release.md):
#   RAUMLICHT_UPLOAD_KEYSTORE      path to the keystore (.jks / .keystore), absolute or repo-relative
#   RAUMLICHT_UPLOAD_PASSWORD      keystore password
#   RAUMLICHT_UPLOAD_KEY_ALIAS     alias of the upload key
#   RAUMLICHT_UPLOAD_KEY_PASSWORD  password of the key
# Without an upload key it stops (a bundle signed with the public debug key is useless for Play).
#
# Output: app/build/outputs/bundle/release/app-release.aab, copied to
# build/play/raumlicht-<versionName>.aab.
set -euo pipefail

cd "$(dirname "$0")/.."

# Run inside the nix dev shell (JDK, Android SDK) where nix is available. Without nix (the
# Forgejo CI container, .forgejo/workflows/play.yml) JDK 21 and ANDROID_HOME must be set up
# already; RAUMLICHT_NO_NIX=1 skips the nix dev shell on purpose.
if [[ -z "${IN_NIX_SHELL:-}" && -z "${RAUMLICHT_NO_NIX:-}" ]] && command -v nix >/dev/null; then
  exec env -u LD_LIBRARY_PATH nix develop -c "$0" "$@"
fi

die() { echo "error: $*" >&2; exit 1; }

command -v keytool >/dev/null || die "keytool not found: needs a JDK (nix develop, or JDK 21 on PATH)"
[[ -n "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" || -f local.properties ]] || die "no Android SDK: set ANDROID_HOME (or sdk.dir in local.properties)"

setting() {
  local name="$1" value="${!1:-}"
  if [[ -z "$value" && -f upload-key.properties ]]; then
    value="$(sed -n "s/^[[:space:]]*$name[[:space:]]*[=:][[:space:]]*//p" upload-key.properties | tail -n 1)"
  fi
  printf '%s' "$value"
}
keystore="$(setting RAUMLICHT_UPLOAD_KEYSTORE)"
[[ -n "$keystore" ]] || die "no upload key configured. Set RAUMLICHT_UPLOAD_KEYSTORE, RAUMLICHT_UPLOAD_PASSWORD,
  RAUMLICHT_UPLOAD_KEY_ALIAS and RAUMLICHT_UPLOAD_KEY_PASSWORD (environment or upload-key.properties),
  see docs/play-release.md"
for n in RAUMLICHT_UPLOAD_PASSWORD RAUMLICHT_UPLOAD_KEY_ALIAS RAUMLICHT_UPLOAD_KEY_PASSWORD; do
  [[ -n "$(setting "$n")" ]] || die "$n is not set (environment or upload-key.properties)"
done
[[ "$keystore" = /* ]] || keystore="$PWD/$keystore"
[[ -f "$keystore" ]] || die "upload keystore not found: $keystore"

# versionCode is the commit count of HEAD: it must be the full history, from a clean commit.
[[ "$(git rev-parse --is-shallow-repository)" == "false" ]] || die "shallow clone: versionCode (commit count) would be wrong; git fetch --unshallow"
[[ -z "$(git status --porcelain --untracked-files=no)" ]] || die "uncommitted changes; commit first so the bundle matches a commit"

./gradlew --console=plain -Praumlicht.requireUploadKey=true bundleRelease

aab="app/build/outputs/bundle/release/app-release.aab"
[[ -f "$aab" ]] || die "$aab not found"

# Must not be signed with the public debug key.
cert="$(keytool -printcert -jarfile "$aab")"
if grep -q "CN=Android Debug" <<<"$cert"; then
  die "$aab is signed with the debug key, not the upload key"
fi

count="$(git rev-list --count HEAD)"
short="$(git rev-parse --short=8 HEAD)"
version_name="0.1.$count-$short"
mkdir -p build/play
out="build/play/raumlicht-$version_name.aab"
cp "$aab" "$out"
# For CI: the bundle's path and version as step outputs.
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  { echo "aab=$out"; echo "version_code=$count"; echo "version_name=$version_name"; } >> "$GITHUB_OUTPUT"
fi
echo
echo "Bundle for Google Play: $out"
echo "  versionCode $count, versionName $version_name"
grep -m1 "SHA256:" <<<"$cert" | sed 's/^[[:space:]]*/  upload key certificate /'
echo "Upload it in the Play Console (Test and release > a track > Create new release)."
