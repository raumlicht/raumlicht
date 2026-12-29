# Third-party licences

What Raumlicht uses from others, checked on 2026-12-29 at `74f332e`. Not legal advice. Raumlicht's
own licence is **not decided yet** (issue #20); until there is a `LICENSE` file, all rights are
reserved.

**How it was checked:** the POM files on Google Maven, Maven Central and JitPack for every library
and its dependencies; licence files upstream; the contents of the OkHttp and CameraX packages. The
dependency list was worked out from the POMs, not by Gradle (which cannot run on the machine used),
so single versions may differ from the built app.

## In the app

| What | Licence | Source |
|---|---|---|
| AndroidX: Core, Activity, Lifecycle, Compose (UI, Material 3), Navigation, DataStore, CameraX, ProfileInstaller, and the AndroidX libraries they pull in | Apache-2.0 | [Google Maven](https://maven.google.com), [source](https://github.com/androidx/androidx) |
| … CameraX `camera-core` 1.7.0, parts of it | Apache-2.0 and BSD-3-Clause (according to its POM; the package only carries the Apache text) | Google Maven |
| … `datastore-preferences-external-protobuf` 1.3.0 (Protocol Buffers) | BSD-3-Clause | Google Maven |
| OkHttp 5.5.1, Okio 3.18.1 | Apache-2.0 | [square/okhttp](https://github.com/square/okhttp), [square/okio](https://github.com/square/okio) |
| … the Public Suffix List inside OkHttp (`assets/PublicSuffixDatabase.list`) | MPL-2.0 | [publicsuffix/list](https://github.com/publicsuffix/list) |
| Kotlin standard library, kotlinx.coroutines 1.11.0, kotlinx.serialization 1.13.0, atomicfu, JetBrains annotations | Apache-2.0 | [JetBrains/kotlin](https://github.com/JetBrains/kotlin), [Kotlin](https://github.com/Kotlin) |
| usb-serial-for-android 3.12.0 | MIT, © 2011-2013 Google Inc., © 2013 Mike Wakerly | [mik3y/usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android/blob/3.12.0/LICENSE.txt) (via JitPack) |
| Small dependencies of the above: Guava (`listenablefuture`, possibly more), Dagger, AutoValue annotations, `javax.inject`, `jakarta.inject`, JSpecify | Apache-2.0 | Maven Central |
| Icons in `ui/theme/RlIcons.kt` | Apache-2.0, see below | [google/material-design-icons](https://github.com/google/material-design-icons), [Pictogrammers MDI](https://pictogrammers.com/docs/general/license/) |

**Icons.** All 53 were drawn at 32×32 and compared with the published sets. 47 match a Google Material icon
(44 exactly, 3 with tiny differences). `Eraser` matches Pictogrammers' MDI, `Fill` is Google's
`format_color_fill` without its bar. `Cube`, `Labs`, `Blink` and `Strip` match nothing: simple
shapes, probably drawn for the app, **origin not verified**.

**Fonts.** None bundled; the app uses the phone's. **Audio.** None in the repository; the music tests
read recordings from a folder outside it.

## In the repository, not in the app

| What | Licence | Note |
|---|---|---|
| Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`) | Apache-2.0 | The jar's checksum is the official one of Gradle 8.14.x, while the properties file asks for Gradle 9.9.4. Works, but is worth updating (`./gradlew wrapper`) |
| `docs/play/graphics/feature-1024x500.png` | text set in Inter, OFL-1.1 ([rsms/inter](https://github.com/rsms/inter)) | The font itself is not included; the OFL does not cover images made with it |
| Launcher icons, `ic_playlist.xml`, other Play graphics | own | Drawn in the source files here |
| `app/src/test/resources/wled_info.json` | – | Sample reply of a WLED device, placeholder values |

## Only for building and testing

Not in the repository and not in the app: JUnit 4.13.2 (EPL-1.0), Hamcrest 1.3 (BSD), MockWebServer
and `kotlinx-coroutines-test` (Apache-2.0), Android Gradle plugin and Kotlin plugins, Nix packages,
the Android SDK (Google's own terms) and the CI's container image and actions. The licences of the
plugins, the image and the actions were not checked one by one.

## Code that follows other projects

No copied code was found by searching for copyright notices, links and mentions. That search cannot
prove there is none. Places that name a source:

- **WLED** is **EUPL-1.2 or later** ([LICENSE](https://github.com/wled/WLED/blob/v16.0.0/LICENSE)).
  The app talks to it over the network or USB and contains none of it. `usb/WledSerial.kt` and
  `export/GifLayout.kt` implement its protocol and behaviour in their own code.
- **To decide:** the test helper `FakeWledEsp.kt` (in `app/src/test`) follows the frame parser in
  WLED's `wled_serial.cpp` step by step, though rewritten in Kotlin. Much of that is dictated by the
  Adalight protocol. To rule out any EUPL question, rewrite that parser from the protocol
  description. It is not part of the app.
- `RealAudio.kt` (tests) uses Paul Kellet's pink noise filter coefficients and the filter formulas of
  Robert Bristow-Johnson's "Audio EQ Cookbook". Both are widely published; **no licence text verified**.
- FFT, GIF/LZW, colour quantizer, Umeyama and Levenberg-Marquardt are textbook methods without a
  named source.

## What this means for our licence

- **Excluded: GPL-2.0-only**, which does not go together with the Apache-2.0 libraries.
- **MIT, Apache-2.0 and GPL-3.0 all work** with everything in the app. The MPL-2.0 applies only to the
  suffix list itself.
- **Recommendation: Apache-2.0.** It is the licence of nearly everything we use, has clear patent
  terms and leaves others the most freedom. If changed versions should have to stay open,
  choose **GPL-3.0** instead. With Apache-2.0 or MIT, settle `FakeWledEsp.kt` first.
- Third-party files keep their own licence whichever we choose.

**Missing in the app today:** a screen with these licences. Apache-2.0, MIT and BSD ask for their
text or copyright notice to come with the distributed app, which already applies to the Play and Dev
builds, whatever happens with the mirror.
