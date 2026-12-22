# LED Strip Android App

Android app for [WLED](https://kno.wled.ge/) LED strips. Goal: point the phone camera at the strip,
let the app light LEDs one by one to learn where each LED is in the picture, and then control the
strip through an on-screen map in its real physical shape (tap to toggle LEDs, later shape-aware
effects).

Current state: connect to a WLED device by host/IP (or to the built-in **demo device**, a
simulated 150-LED strip, no hardware needed), show its name, LED count and version, switch it on
and off, and stream test patterns (off, dim white, rainbow, chase) to the LEDs.

LED output goes only through WLED's realtime **DDP** stream (UDP port 4048); the JSON API is used
for `/json/info` and power only. On Android 17+ the app asks for the local network permission.

## Download

The latest build of `main` is published as the rolling pre-release
[`latest`](https://code.soerface.de/soerface/ledstripapp/releases/tag/latest):
[ledstrip-latest.apk](https://code.soerface.de/soerface/ledstripapp/releases/download/latest/ledstrip-latest.apk).
The version shown at the bottom of the app (`0.1.<commit count>-<sha>`) tells which commit it is.

## Build

Everything comes from the Nix flake (JDK 21, Android SDK platform 37 and build-tools 37.0.0):

```sh
nix develop                       # dev shell; writes local.properties with sdk.dir
./gradlew assembleDebug           # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest       # JVM unit tests
```

or in one go: `nix develop -c ./gradlew assembleDebug`. On NixOS, if your shell exports an
`LD_LIBRARY_PATH`, prefix with `env -u LD_LIBRARY_PATH`.

Without Nix, any Android SDK with platform `android-37.0` and JDK 17+ works (Android Studio:
just open the project).

Versions: AGP 9.5 (built-in Kotlin), Kotlin 2.5, Gradle 9.9, Compose BOM 2026.09.00, minSdk 26,
compile/targetSdk 37. All dependency versions live in `gradle/libs.versions.toml`.

### Signing

Debug builds are signed with `keystore/debug.keystore` (passwords `android`, alias
`androiddebugkey`). **This key is public** (it is in this repo); it only exists so that debug APKs
built on any machine install over each other. Never use it for a release.

`versionCode` is the number of commits on `HEAD`, `versionName` contains the short commit sha.

## Publish

```sh
scripts/publish-apk.sh
```

Builds the debug APK of the current (clean, pushed) `HEAD`, deletes the previous `latest`
release and tag on code.soerface.de, recreates them at `HEAD` and uploads the APK as
`ledstrip-<sha>.apk` and `ledstrip-latest.apk`. Needs a Forgejo token with write access to the
repo, from `$FORGEJO_TOKEN` or the file `$FORGEJO_TOKEN_FILE`
(default `/run/secrets/soerface_forgejo_token`).

## Project structure

```
flake.nix                      Nix dev shell (JDK, Android SDK)
gradle/libs.versions.toml      dependency versions
keystore/debug.keystore        public debug signing key
scripts/publish-apk.sh         build + upload to the "latest" release
app/src/main/java/de/soerface/ledstrip/
  MainActivity.kt              single activity, hosts Compose
  wled/                        WLED JSON API client, LedFrame/LedOutput, DDP encoder + DdpOutput
  wled/sim/                    simulated WLED device (DDP receiver, virtual 2D strip layouts)
  calibration/                 camera calibration (LED position mapping), to come
  data/                        persisted settings (DataStore)
  ui/                          Compose screens, navigation, theme; DeviceViewModel owns the device
  ui/test/                     LED test screen and patterns
app/src/test/                  JVM unit tests (WledClient, DDP bytes and timing, simulator incl.
                               DDP over loopback UDP, layouts, patterns)
```
