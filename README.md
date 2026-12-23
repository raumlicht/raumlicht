# LED Strip Android App

Android app for [WLED](https://kno.wled.ge/) LED strips. Goal: point the phone camera at the strip,
let the app light LEDs one by one to learn where each LED is in the picture, and then control the
strip through an on-screen map in its real physical shape (tap to toggle LEDs, later shape-aware
effects).

Current state: connect to a WLED device by host/IP (or to the built-in **demo device**, a
simulated 150-LED strip, no hardware needed), show its name, LED count and version, switch it on
and off, stream test patterns (off, dim white, rainbow, chase), **calibrate** (the camera
watches the strip while the app blinks LED patterns, and the app learns where every LED is) and
**paint the strip by touch** on the resulting map.

LED output goes only through WLED's realtime **DDP** stream (UDP port 4048); the JSON API is used
for `/json/info` and power only. On Android 17+ the app asks for the local network permission.

## Calibration

Three steps: **Frame** (fit the strip inside the corner guides; a stability indicator shows if
the camera is steady), **Capture** (about 23 frames, ~6 s) and **Check** (the detected LEDs,
coloured by index from red to violet so you can see the order follows the strip; LEDs that were
not seen by the camera are estimated from their neighbours and drawn as hollow circles; at the
ends of the strip at most 3 LEDs are extrapolated, the rest stay at the last position; Retry or Save map).

How it works (`calibration/`, plain Kotlin, unit-tested on the JVM):

- Patterns at a low white level (128): all on, all off, then for each of the
  ceil(log2(N)) bits of the LED's **Gray code** the pattern and its inverse, then every 4th LED
  in 4 frames, then all on again. Gray code: neighbouring LEDs differ in one bit, so a pixel that
  sees two neighbours decodes to one of them, not to some unrelated LED.
- After each pattern: wait `settleMillis` (250 ms) and take the next camera frame captured after
  that (covers UDP, WLED and the camera pipeline).
- Camera frames: CameraX ImageAnalysis luma plane, rotated upright, downscaled to ≤ 640 px.
  Exposure is lowered (about -1.5 EV) while framing; focus, exposure and white balance are
  locked for the capture (best effort).
- Registration: every frame is registered (translation, normalized cross-correlation on an
  image pyramid) against the first all-on frame, first by content that must match (pattern +
  inverse vs. all-on + all-off), then per frame against a synthetic image of the LEDs it lights.
  Small hand shake is compensated; more than 4 % of the image (or a moved final frame) fails
  with "the camera moved".
- Decoding: per pixel, D = on - off and the sign of pattern - inverse for each bit (ambient
  light cancels). Pixels that are bright and decided in every bit (margin ≥ 0.3 of D) vote for
  their LED; each LED is the weighted centroid of its votes. Outliers are dropped with the strip
  prior (LEDs with nearby indices must be near each other relative to the median spacing).
  The every-4th-LED frames then refine each position from its isolated glow (fixes bloom between
  neighbours) and find LEDs the decoding missed; the rest are interpolated along the strip.
- Result: `LedMap` with normalized x/y per LED, a confidence and an `estimated` flag, stored as
  JSON in the app's files (`ledmaps/<host>.json`), with the reference photo as a small
  grayscale JPEG next to it (`ledmaps/<host>.jpg`).

`calibration/sim/VirtualCamera` renders what a camera would see of the simulated strip
(perspective, textured background with a window and a lamp, LED glow and bloom, noise,
occlusion, hand shake, latency). The unit tests run the whole pipeline against it, and in demo
mode the calibration screen uses it instead of the real camera.

## Map screen

Once a map is saved, the device's main screen is the map: every LED at its calibrated position
over the dimmed calibration photo (toggle "Photo"), drawn in its current colour with a glow;
off LEDs are dark grey, LEDs the camera did not see are rings. Two fingers zoom and pan ("Fit"
resets).

- Tools: **Brush** (drag; paints all LEDs within ~1.5 LED spacings of the finger), **Tap**
  (toggle the nearest LED), **Range** (tap the first and last LED: everything between them along
  the strip is filled) and **Light** (live touch: LEDs near the finger glow with a soft falloff
  and fade out over 0.5 s behind it; nothing is painted).
- Colours: warm white, amber, red, green, blue, violet, a custom hue (slider) and the eraser.
  **Brightness** scales what is sent (the slider is squared, so low levels are usable).
- **Fill all**, **Clear all**, **Recalibrate**. The overflow menu runs the test patterns (the map
  shows their live colours; "Stop" returns to the painting), hands the strip back to WLED,
  switches power, and opens the device & test screen.
- Every change is streamed over DDP (at most ~60 fps, with keep-alive). The painted state and the
  screen's settings are saved per device (`paint/<host>.json`) and sent again on the next connect (if anything is lit).

The logic is plain Kotlin in `map/` and unit-tested: `MapGeometry` (nearest LED, LEDs within a
radius or along a finger move, ranges), `Viewport` (map <-> screen with fit, letterboxing, zoom,
pan), `LightTrail` (fade), `MapPainter` (the tools, blending, brightness) and `PaintSession`
(streams the painter to the `LedOutput` and animates the trail). `DeviceViewModel` holds them.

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
  calibration/                 camera calibration: patterns, registration, decoder, LedMap
  calibration/sim/             virtual camera (tests and demo mode)
  data/                        persisted settings (DataStore), LED maps (JSON files)
  ui/                          Compose screens, navigation, theme; DeviceViewModel owns the device
  ui/test/                     LED test screen and patterns
  ui/calibration/              calibration screen, CameraX capture
  map/                         map painting logic: geometry, viewport, tools, light trail, streaming
  ui/map/                      map screen (touch painting) and the small LED map view
app/src/test/                  JVM unit tests (WledClient, DDP bytes and timing, simulator incl.
                               DDP over loopback UDP, layouts, patterns, calibration end to end
                               against the virtual camera)
```
