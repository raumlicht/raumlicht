# Notes for agents

- Build env: `nix develop` (flake.nix). On this NixOS machine run commands as
  `env -u LD_LIBRARY_PATH nix develop -c <cmd>`.
- Build: `nix develop -c ./gradlew assembleDebug` (development) or `assembleRelease` (what
  `scripts/publish-apk.sh` publishes: R8, not debuggable, same signing key). After changes that
  touch serialization, reflection or new libraries, check the release build too (R8 keep rules
  in `app/proguard-rules.pro`).
- Unit tests: `nix develop -c ./gradlew testDebugUnitTest` (no WLED device needed)
- Publish the current pushed `HEAD` for the owner's phone: `scripts/publish-apk.sh`
  (rolling release `latest` on code.soerface.de, asset `raumlicht-latest.apk`, also as
  `ledstrip-latest.apk` for old links). Play bundle: `scripts/build-play-bundle.sh` (docs/play-release.md); store
  releases go through Forgejo CI (`.forgejo/workflows/play.yml`, tag `v*` or manual run), never
  trigger it without the owner asking. Upload script tests: `python3 scripts/test_play_upload.py`.
- Try it: emulator via `pixel start` / `pixel wait`, then
  `adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk` (or
  `.../release/app-release.apk`) and
  `adb -s emulator-5554 shell am start -n de.soerface.raumlicht/.MainActivity`; `pixel stop` after.
- Work on `main`, commit and push small steps; the owner follows along from another machine.
- Versions are in `gradle/libs.versions.toml`. compileSdk must match a platform in flake.nix
  (nixpkgs androidenv only has `android-37.0` so far; newer Compose 1.13 needs 37.1, hence BOM 2026.09.00).
- The debug keystore in `keystore/` is intentionally public and signs both build types; do not
  replace it (installs over existing builds depend on it).
