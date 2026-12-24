# Google Play release

Raumlicht (`de.soerface.raumlicht`) goes to Google Play as an Android App Bundle (AAB) signed
with an **upload key**. Google Play re-signs the app for users with the **app signing key** it
keeps (Play App Signing); the upload key only proves to Play that a bundle comes from us, and a
lost upload key can be reset through Play support.

The builds on our Forgejo release (`scripts/publish-apk.sh`) stay signed with the public key in
`keystore/` and are a separate install source: an APK from Forgejo and the app from Play do not
install over each other (different signatures). Use one or the other on a phone, and move
between them with **Export backup** / **Import backup**.

## The upload key (once)

Create it on a trusted machine and keep it out of the repository, with a backup (e.g. a password
manager):

```sh
keytool -genkeypair -v -keystore ~/keys/raumlicht-upload.jks -alias upload \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Raumlicht upload"
```

## Configure it

Either environment variables:

```sh
export RAUMLICHT_UPLOAD_KEYSTORE=~/keys/raumlicht-upload.jks   # absolute, or relative to the repo
export RAUMLICHT_UPLOAD_PASSWORD=…        # keystore password
export RAUMLICHT_UPLOAD_KEY_ALIAS=upload
export RAUMLICHT_UPLOAD_KEY_PASSWORD=…    # key password (with PKCS12 the same as the keystore's)
```

or the same names as keys in `upload-key.properties` in the repo root (gitignored, never commit
it):

```properties
RAUMLICHT_UPLOAD_KEYSTORE=/home/me/keys/raumlicht-upload.jks
RAUMLICHT_UPLOAD_PASSWORD=…
RAUMLICHT_UPLOAD_KEY_ALIAS=upload
RAUMLICHT_UPLOAD_KEY_PASSWORD=…
```

Environment variables win over the file. With an upload key configured, `bundleRelease` and
`assembleRelease` are signed with it; without one, release builds fall back to the public debug
key (as the Forgejo APKs are). `scripts/publish-apk.sh` always uses the debug key
(`-Praumlicht.debugSigning=true`), so a configured upload key never ends up in a Forgejo APK.

## Build the bundle

```sh
scripts/build-play-bundle.sh
```

It runs in the nix dev shell, refuses to build without an upload key, from a shallow clone or
with uncommitted changes, builds `bundleRelease` with `-Praumlicht.requireUploadKey=true`, checks
that the bundle is not signed with the debug key and copies it to
`build/play/raumlicht-<versionName>.aab`. Upload that file in the Play Console.

## Versions

`versionCode` is the number of commits on `HEAD` (`git rev-list --count HEAD`), `versionName` is
`0.1.<versionCode>-<sha>`. Play needs every upload to have a higher `versionCode` than the last
one: build from `main` (linear history, never rewritten) with full history. The count kept
growing across the rename to Raumlicht (the last `de.soerface.ledstrip` build was 95).

## Checklist for the first upload

- Play Console: create the app "Raumlicht", default language, app (not game), free.
- Play App Signing: keep "Google generates and protects the app signing key".
- Store listing: short and full description ("… for WLED"), icon 512×512, feature graphic
  1024×500, phone screenshots.
- App content: privacy policy URL (camera and microphone are used on the phone only, nothing is
  sent anywhere except DDP/HTTP to the user's own WLED devices), data safety form (no data
  collected or shared), content rating questionnaire, target audience, ads: none.
- Permissions: foreground service types `mediaPlayback` and `microphone` need a declaration
  (with a short video) of why the app plays in the background.
- New personal developer accounts must run a closed test with at least 12 testers for 14 days
  before production access.
