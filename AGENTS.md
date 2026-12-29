# Notes for agents

- Build env: `nix develop` (flake.nix). On this NixOS machine run commands as
  `env -u LD_LIBRARY_PATH nix develop -c <cmd>`.
- Build: `nix develop -c ./gradlew assembleDebug` (development) or `assembleDev` (what
  `scripts/publish-apk.sh` publishes: the release build as the separate app
  `de.soerface.raumlicht.dev`, "Raumlicht Dev"; R8, not debuggable, public key). The Play app
  `de.soerface.raumlicht` is `release` / `bundleRelease`; never change its applicationId. After changes that
  touch serialization, reflection or new libraries, check the release build too (R8 keep rules
  in `app/proguard-rules.pro`).
- Unit tests: `nix develop -c ./gradlew testDebugUnitTest` (no WLED device needed)
- Redesign test app (issue #17, until the redesign is merged): build type `preview`
  (`de.soerface.raumlicht.preview`, "Raumlicht Vorschau"), built and published only by
  `.forgejo/workflows/test-redesign.yml` on `clanker/redesign-overview` as the pre-release
  `test-redesign` (approved by the owner); a push that changes `.forgejo/test-redesign.md` (the
  release text) starts it. Before merging, remove the workflow and that file.
- Dev release for the owner's phone: Forgejo CI (`.forgejo/workflows/dev-release.yml`) publishes
  every push to `main` (except docs-only) as the rolling release `latest` on code.soerface.de,
  asset `raumlicht-dev-latest.apk`. After a push, check that `latest` is at that commit; by hand
  (pushed `HEAD`): `scripts/publish-apk.sh`. Play bundle:
  `scripts/build-play-bundle.sh` (docs/play-release.md). Forgejo CI (`.forgejo/workflows/play.yml`)
  uploads every push to `main` (except docs-only) to Play's internal track and every tag `v*` to
  closed testing: don't push tags, and never run the promote / rollout modes (production), unless
  the owner asks. Upload script tests: `python3 scripts/test_play_upload.py`.
- Try it: emulator via `pixel start` / `pixel wait`, then
  `adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk` (or
  `.../release/app-release.apk`) and
  `adb -s emulator-5554 shell am start -n de.soerface.raumlicht/.MainActivity`; `pixel stop` after.
- Work on `main`, commit and push small steps; the owner follows along from another machine.
- Versions are in `gradle/libs.versions.toml`. compileSdk must match a platform in flake.nix
  (nixpkgs androidenv only has `android-37.0` so far; newer Compose 1.13 needs 37.1, hence BOM 2026.09.00).
- The debug keystore in `keystore/` is intentionally public and signs both build types; do not
  replace it (installs over existing builds depend on it).
