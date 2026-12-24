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

It runs in the nix dev shell (without nix, or with `RAUMLICHT_NO_NIX=1`, it uses the JDK and
`ANDROID_HOME` it finds, as in CI), refuses to build without an upload key, from a shallow clone or
with uncommitted changes, builds `bundleRelease` with `-Praumlicht.requireUploadKey=true`, checks
that the bundle is not signed with the debug key and copies it to
`build/play/raumlicht-<versionName>.aab`. Upload that file in the Play Console.

## Versions

`versionCode` is the number of commits on `HEAD` (`git rev-list --count HEAD`), `versionName` is
`0.1.<versionCode>-<sha>`. Play needs every upload to have a higher `versionCode` than the last
one: build from `main` (linear history, never rewritten) with full history. The count kept
growing across the rename to Raumlicht (the last `de.soerface.ledstrip` build was 95).

## Checklist for the first upload

- Play Console: create the app "Raumlicht", default language German (de-DE), app (not game),
  free.
- Play App Signing: keep "Google generates and protects the app signing key".
- Store listing: texts in `docs/play/listing/` (de-DE, en-US), icon 512×512, feature graphic
  1024×500, phone screenshots (see `docs/play/console-answers.md`, "Graphics").
- App content: privacy policy URL (below), data safety, content rating, target audience, ads,
  app access: prepared answers in `docs/play/console-answers.md`.
- Permissions: foreground service types `mediaPlayback` and `microphone` need a declaration with
  a short video (shot list in `docs/play/console-answers.md`; also read its warning on
  `mediaPlayback` vs `connectedDevice`).
- New personal developer accounts must run a closed test with at least 12 testers for 14 days
  before production access (below).

## Privacy policy

`docs/privacy-policy.md` (German and English) and the same as a standalone page,
`docs/privacy-policy.html`. Before publishing replace `{{DEVELOPER_NAME}}` and
`{{CONTACT_EMAIL}}` in both (Play shows the contact email publicly anyway). Play needs a public
URL that is not a PDF and not behind a login; this repository is private, so host the HTML
somewhere public, for example:

- a static page on the owner's web space (e.g. `https://soerface.de/raumlicht/privacy`),
- a small **public** Forgejo repository (e.g. `soerface/raumlicht-site`) with Forgejo pages or a
  raw file link (a raw `.html` from Forgejo may be served as text/plain: check how it renders),
- GitHub Pages of a public repository with just this file,
- or a Google Sites page with the text pasted in.

Keep the URL stable: it is entered in the Play Console (App content > Privacy policy) and
changes there are reviewed.

## Publishing from Forgejo CI

`.forgejo/workflows/play.yml` builds the bundle with `scripts/build-play-bundle.sh` (in a
`node:22-trixie` container: it installs JDK 21 and the Android SDK, no nix) and uploads it with
`scripts/play-upload.py` (Python standard library + `openssl`; androidpublisher v3: edit,
bundle upload, track update, commit, all in one edit).

- **Tag push** `v*` (e.g. `git tag v0.1.120 && git push origin v0.1.120`): uploads to the
  `internal` track and rolls it out (`completed`). Change the defaults with the repository
  variables `PLAY_TAG_TRACK` / `PLAY_TAG_STATUS`.
- **By hand**: Actions > "Google Play" > Run workflow, with `track` (internal, alpha = closed
  testing, beta = open testing, production), `status` (completed = roll out now, draft = prepare
  it and roll out in the console) and `upload` (off: only build the signed bundle, kept as a
  workflow artifact for 30 days).
- Release notes: `docs/play/release-notes/<lang>/<versionCode>.txt`, else `default.txt`
  (max. 500 characters; update `default.txt` before a release).
- The tag only names the commit: `versionCode` is still the commit count, so tag commits on
  `main` in order. A build is never rebuilt with the same `versionCode` twice (Play refuses it).
- Locally: `scripts/play-upload.py build/play/raumlicht-<v>.aab --dry-run --version-code <n>
  --release-notes docs/play/release-notes` prints the planned calls;
  `python3 scripts/test_play_upload.py` runs the offline tests (needs `openssl`).

### Setup (once, owner)

1. **Runner.** Forgejo Actions are enabled on the repository, but it needs a runner with Docker:
   check Settings > Actions > Runners (repository, user or site level). If there is none,
   install `forgejo-runner` on a machine with Docker (at least 4 GB RAM free for Gradle,
   x86_64: the Android build tools from Maven are x86_64-only) and register it with a
   registration token from that settings page. The workflow uses `runs-on: docker` (the
   runner's default label); if the runner has another label, change that one line.
2. **Upload key** (see above) and its **repository secrets** (Settings > Actions > Secrets):
   - `PLAY_UPLOAD_KEYSTORE_B64`: the keystore as base64, `base64 -w0 ~/keys/raumlicht-upload.jks`
   - `PLAY_UPLOAD_KEYSTORE_PASSWORD`, `PLAY_UPLOAD_KEY_ALIAS` (`upload`), `PLAY_UPLOAD_KEY_PASSWORD`
   - `PLAY_SERVICE_ACCOUNT_JSON`: the whole JSON key file of the service account (step 4)
   The workflow stops with the list of missing secrets if one is not set.
3. **First upload by hand.** The Play API can only upload to an app that already has a bundle:
   create the app in the Play Console, build the bundle locally (`scripts/build-play-bundle.sh`
   with the same upload key) or with the workflow and `upload` off (download the artifact), and
   upload it in the console under Test and release > Testing > Internal testing > Create new
   release. That also enrols the upload key in Play App Signing. While the app is still a
   draft (never published to any track) the API only accepts releases with status `draft`:
   run the workflow with `status: draft` until the first release is out (**verify in console**).
4. **Service account for the API.**
   1. Google Cloud console (console.cloud.google.com): create a project (e.g. "raumlicht-play")
      or pick one; APIs & Services > Library > **Google Play Android Developer API** > Enable.
   2. IAM & Admin > Service accounts > Create (e.g. `forgejo-play`), no project roles needed.
      Keys > Add key > JSON: this file is `PLAY_SERVICE_ACCOUNT_JSON`. Keep it secret; delete
      the local copy once it is stored in Forgejo (and in the password manager if you like).
   3. Play Console > Users and permissions > Invite new users: the service account's email
      (`…@….iam.gserviceaccount.com`). App permissions: add Raumlicht with "Release apps to
      testing tracks", "Release to production, exclude devices, and use Play App Signing" (only
      if CI may publish to production) and "View app information". Account permissions: none.
      It can take up to a day until the permissions work (**verify**: often minutes).
   (Linking a Cloud project under Play Console > Setup > API access is no longer required for
   service accounts; if the console still shows that page, link the same project there.)
5. **Closed test before production** (new personal developer accounts, **verify in console**):
   at least **12 testers** opted in to a closed test (track `alpha` or a custom closed track) for
   **14 consecutive days** before you can apply for production access. Create a Google Group or
   an email list of testers, share the opt-in link, then publish builds there
   (`track: alpha`). The internal track does not count for this.
6. **Identity verification** of the developer account must be finished before the app can be
   published beyond internal testing (**verify in console**).
