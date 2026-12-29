# Google Play release

Raumlicht (`de.soerface.raumlicht`) goes to Google Play as an Android App Bundle (AAB) signed
with an **upload key**. Google Play re-signs the app for users with the **app signing key** it
keeps (Play App Signing); the upload key only proves to Play that a bundle comes from us, and a
lost upload key can be reset through Play support.

The APK on our Forgejo release (`scripts/publish-apk.sh`) is a separate app, **Raumlicht Dev**
(`de.soerface.raumlicht.dev`, build type `dev`, signed with its own private Raumlicht Dev key, see
README "Signing"; icon with a yellow DEV band). It installs next to the Play app with its own data; move rooms between
the two with **Export backup** / **Import backup**. See "Release flow" below.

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
- Store listing: texts in `docs/play/listing/` (de-DE, en-US), icon 512×512 and feature graphic
  1024×500 in `docs/play/graphics/`, phone screenshots (see `docs/play/console-answers.md`,
  "Graphics").
- App content: privacy policy URL (below), data safety, content rating, target audience, ads,
  app access: prepared answers in `docs/play/console-answers.md`.
- Permissions: foreground service types `connectedDevice` and `microphone` need a declaration
  with a short video (texts and shot list in `docs/play/console-answers.md`).
- New personal developer accounts must run a closed test with at least 12 testers for 14 days
  before production access (below).

## Privacy policy

`docs/privacy-policy.md` (German and English) and the same as a standalone page,
`docs/privacy-policy.html`, with developer name (Sören Wegener) and contact email
(support@soerface.de) filled in. Play needs a public URL that is not a PDF and not behind a
login; this repository is private, so the policy is hosted on the owner's website **soerface.de**
(repository `soerface/soerface.de` on GitHub; a pull request adds it there). **URL: TBD** (fill
in here once that is merged). When the policy changes, update both files here and the copy on
soerface.de.

Keep the URL stable: it is entered in the Play Console (App content > Privacy policy) and
changes there are reviewed.

## Release flow

| What | Where it goes | Who sees it |
|---|---|---|
| push to `main` (not docs-only), `.forgejo/workflows/dev-release.yml`; or `scripts/publish-apk.sh` by hand | Forgejo release `latest`: `raumlicht-dev-latest.apk`, copied to the GitHub release `latest` | anyone with the link; devices without Google, or Dev next to Play |
| push to `main` | Play **internal testing**, rolled out | internal testers (up to 100, instant, no review) |
| tag `v*` | Play **closed testing** (track `alpha`), rolled out | closed testers (opt-in link; Google reviews it) |
| "Google Play" workflow, mode `promote` | Play **production**, staged | everyone, after Google's review |

Production is only ever reached through the manual `promote`, and only after the owner's
explicit go-ahead for that version. Pushes and tags never touch production, the build mode of
the workflow offers only testing tracks, and `scripts/play-upload.py upload` refuses production.

### Raumlicht Dev (Forgejo)

`scripts/publish-apk.sh` builds `assembleDev` (the release build with `applicationIdSuffix
".dev"`, label "Raumlicht Dev", icon from `app/src/dev/res`) and replaces the rolling release
`latest` with `raumlicht-dev-latest.apk` and `raumlicht-dev-<sha>.apk`. It is for devices
without Google and for running the newest build next to the Play version; testers use Play.
In CI, `scripts/publish-apk-github.sh` then copies it to the public GitHub release `latest` as
`raumlicht-dev-latest.apk` (secret `GH_RELEASE_TOKEN`, README "Publish").
The Play bundle is not affected: `bundleRelease` is still `de.soerface.raumlicht` (never change
that, Play identifies the app by it).

### main -> internal testing (automatic)

Every push to `main` (`.forgejo/workflows/play.yml`) builds the bundle and uploads it to the
`internal` track as `completed`. Pushes that only change `docs/**` or `*.md` do not run it. A
newer push cancels a still running upload of an older one (an upload that is cancelled never
commits its edit, so nothing half-done reaches Play).

While the app is still a draft on Play (no release ever rolled out), Play only accepts draft
releases: then the upload falls back to `draft` with a warning in the log, and the release has
to be rolled out once in the Play Console (Test and release > Internal testing).

Release notes are generated: the commit subjects since the highest versionCode on any Play track
(the last upload), newest first, `• <subject>` per line, the same English text for en-US and
de-DE, cut cleanly at 500 characters (`• … and N more`). Preview them locally:

```sh
python3 scripts/play-upload.py notes --notes-from-git --since-code <last uploaded versionCode>
```

### tag -> closed testing (automatic)

A tag `v*` uploads its commit to the `alpha` track (closed testing) as `completed`. Its release
notes come from **`docs/play/release-notes/<lang>/<tag>.txt`**, for every language folder
(`de-DE`, `en-US`), at most 500 characters each. **If one is missing, the run fails** right at
the start, before the build: testers of a closed test should get real notes, not commit
subjects or stale text (fix: write the notes, commit, and tag the new commit).

Cutting a release, e.g. `v0.2.0`:

```sh
$EDITOR docs/play/release-notes/en-US/v0.2.0.txt docs/play/release-notes/de-DE/v0.2.0.txt
python3 scripts/play-upload.py notes --notes-dir docs/play/release-notes --notes-key v0.2.0  # check
git add docs/play/release-notes && git commit -m "Release notes for v0.2.0"
git push origin main
git tag v0.2.0 && git push origin v0.2.0
```

(Pushing only the notes is docs-only and does not trigger an internal upload.) The tag name is
free (`v` + anything); the app's `versionName` stays `0.1.<versionCode>-<sha>`. If Play has the
tagged commit's versionCode already (it went to internal before), the tag run reuses that
bundle and only adds it to closed testing. Tag commits on `main` in order: Play needs higher
versionCodes for newer releases.

### promote -> production (by hand, after the owner's go-ahead)

Actions > "Google Play" > Run workflow, **mode `promote`**: copies a release from
`source_track` (default `alpha`) to `target_track` (default `production`), **without
rebuilding**: the exact bundle the testers had, with its release notes.
- `version_code`: which release; empty = the current release on the source track.
- `user_fraction`: share of users for a **staged rollout**, default `0.2` (20 %); `1` = everyone
  at once. The previous production release stays for the others.

Then, while it is staged:
- mode **`rollout`** with a new `user_fraction` (e.g. `0.5`) widens it (or resumes a rollout
  halted in the Play Console),
- mode **`complete-rollout`** rolls it out to everyone.

Each production change goes through Google's review first (Play Console > Publishing overview);
with "Managed publishing" on, it waits for you to publish it there. To stop a bad rollout,
halt it in the Play Console (Test and release > Production > Halt rollout). The first production
release of the app may not allow a staged rollout (**verify in console**); then promote with
`user_fraction` `1`.

The same from a shell (needs the service account key; `--dry-run` prints the calls):

```sh
python3 scripts/play-upload.py promote --from-track alpha --to-track production --user-fraction 0.2
python3 scripts/play-upload.py rollout --track production --user-fraction 0.5
python3 scripts/play-upload.py complete --track production
```

### Manual builds

Mode **`build`** builds and uploads like a push, to a testing track of your choice (`internal`,
`alpha`, `beta`), with `status` (`completed`, or `draft` to roll it out in the console) and
`upload` (off: only build the signed bundle, kept as a workflow artifact for 30 days). Release
notes are generated from git as for `main`.

It only runs on `main` or a tag `v*`; on any other branch the job is skipped. A branch can have a
higher versionCode (commit count) than `main`, so after an upload from it Play would refuse the builds of
`main` until `main` catches up. Forgejo uses the workflow file of the branch the run is started on:
branches from before this check (2026-12-28) don't have it until they merge `main`.

### Versions and the CI checkout

`versionCode` is the commit count, so the checkout has the full history (`fetch-depth: 0`;
`scripts/build-play-bundle.sh` refuses a shallow clone). A versionCode is never uploaded twice
(Play refuses it); a re-run of the same commit reuses the bundle on Play.

Offline tests of the upload script: `python3 scripts/test_play_upload.py` (needs `openssl`).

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
   an email list of testers, share the opt-in link, then publish builds there (tags `v*`).
   The internal track does not count for this. The `alpha` track ("Closed testing" in the
   console) exists by default; set up its testers (Test and release > Testing > Closed testing >
   Manage track > Testers) before the first tag.
6. **Identity verification** of the developer account must be finished before the app can be
   published beyond internal testing (**verify in console**).
