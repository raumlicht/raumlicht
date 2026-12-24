# Play Console: prepared answers

Answers for the "App content" forms and the store listing of Raumlicht (`de.soerface.raumlicht`),
checked against the merged release manifest and the code as of 0.1.99 (December 2026). The forms
change now and then: where a question here does not match the console, answer in the same spirit
and update this file. Items marked **(verify)** are assumptions to check in the console.

## Facts the answers rest on

- No account, no login, no server of our own, no ads SDK, no analytics/crash reporting SDK.
  Libraries: AndroidX (Compose, CameraX, DataStore, Navigation, ProfileInstaller), OkHttp,
  kotlinx serialization/coroutines. None of them sends data anywhere by itself.
- Network traffic goes only to the user's WLED devices on the local network: mDNS browse
  (`_wled._tcp`), HTTP `GET /json/info` / `/json/nodes` (finder sweep of the own /24, status),
  HTTP JSON for power, and the DDP realtime stream (UDP 4048). Hosts are what the finder found or
  what the user typed. No request goes to the internet.
- Camera: only on the calibration screens (2D, 3D walk, "Which strip is where?"); frames are
  analysed on the phone, one calibration photo per map is stored in the app's private files.
- Microphone: only while "React to music" is on and an effect plays (also in the background,
  then the foreground service has the `microphone` type). Analysed in memory, never recorded,
  stored or sent.
- Stored on the phone only: rooms (device names, IPs, MAC addresses), maps, photos, paintings,
  paths, presets, playlists, colours, settings. Leaves the phone only through **Export backup…**
  (a ZIP where the user saves it with the system file picker) and Android's own backup
  (`android:allowBackup="true"`): Android may include the app's files in the user's Google
  backup and device-to-device transfer, **without** the calibration photos (`files/photos/`)
  and the import leftovers (`before-import/`, `import-staging/`), excluded by
  `res/xml/data_extraction_rules.xml` (Android 12+) and `res/xml/full_backup_content.xml`
  (older). Rooms, maps, paintings, paths, presets, colours and settings (small JSON) are kept.
- Merged release manifest permissions: `INTERNET`, `ACCESS_NETWORK_STATE`,
  `ACCESS_LOCAL_NETWORK`, `CHANGE_NETWORK_STATE`, `CAMERA`, `WAKE_LOCK`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`,
  `RECORD_AUDIO`, and `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (added by AndroidX, signature
  level). One service with `foregroundServiceType="connectedDevice|microphone"`
  (`playlist/PlaybackService`). `uses-feature camera required=false`. No location, storage, media,
  contacts, phone or accessibility permissions.

## Privacy policy

URL of the hosted `docs/privacy-policy.html` on soerface.de (**URL TBD**, see
docs/play-release.md, "Privacy policy"). Developer: Sören Wegener, contact support@soerface.de. Needed
because the app uses camera and microphone, even though nothing is collected.

## Ads

"Does your app contain ads?" **No.**

## App access

"All functionality is available without special access" is not quite true (the core needs WLED
hardware), so choose **"All or some functionality is restricted"** and add instructions:

> Name: Demo rooms (no hardware needed)
>
> Raumlicht controls LED strips running WLED on the local network; no login or account exists.
> Without WLED hardware, use the built-in demo rooms: on the start screen, under "No strip at
> hand?", tap "Demo: 1 strip", "Demo: 2 strips" or "3D room". They simulate WLED strips and the
> camera inside the app. Try: calibration ("Recalibrate" on the map screen; the simulated camera
> captures the strip), painting on the map, the Effects tab (presets, the "▶ Playlist" button), and "React to
> music" with the "Demo beat 124 BPM" (no microphone needed). The 3D room comes with a ready-made
> 3D map (2D | 3D switch above the map). Playback continues in the background with a
> notification (Stop / Hold / Next).

(Alternatively "All functionality is available without special access" with the same text in the
description; the restricted option is the honest one, **verify** which one the reviewers expect.)

## Content rating (IARC questionnaire)

- Email: support@soerface.de.
- Category: **"All other app types"** (utility/tool; not a game, not social, not a browser).
- Violence, fear, sexuality, nudity, crude humour, profanity, drugs/alcohol/tobacco, gambling,
  simulated gambling: **No** to everything.
- Users can interact or exchange content with each other: **No.**
- Shares the user's current physical location with other users: **No.**
- Allows users to purchase digital goods: **No.**
- Unrestricted internet access / web browser / search engine: **No.**
- Is the app primarily a news or educational product: **No.**
- Expected result: lowest rating everywhere (USK 0 / PEGI 3 / Everyone).

## Target audience and content

- Target age groups: **18 and over** (optionally also 16-17). Not under 13: the app is a tool for
  owners of WLED hardware, and choosing children's age groups pulls in the Families policy.
- "Could your store listing unintentionally appeal to children?" **No** (no cartoon characters,
  plain screenshots of the app and LED strips).

## News app, COVID-19, government app, financial features, health

All **No** / not applicable.

## Data safety

"Collected" in Play's sense means sent off the device to the developer or a third party. Local
network traffic between the user's phone and the user's own WLED devices, data processed only on
the device, and backups the user makes themselves are not collection.

- Does your app collect or share any of the required user data types? **No.**
- (The form then skips the per-type questions; security practices: "Is all of the user data
  collected by your app encrypted in transit?" is not asked when nothing is collected.)
- Account creation: **My app does not allow users to create an account.**
- Data deletion URL: not required without accounts (**verify**); the privacy policy explains how
  to delete the app's data (clear storage / uninstall).
- Independent security review: No.

Notes for the reviewer if questioned:
- Camera: photos are processed and kept on the device only (Play: "data processed only on the
  device is not collected").
- Microphone: audio is processed ephemerally in memory only.
- Android backup (`allowBackup=true`) is handled by Android under the user's backup settings, not
  by the app (**verify** that Play still treats this as not collected). The calibration photos
  are excluded from it and from device-to-device transfer (`dataExtractionRules` /
  `fullBackupContent`), so only small JSON (rooms, maps, presets, settings) goes there.

## Permissions and declarations

### Foreground service types (Policy > App content > Foreground service permissions)

Android 14+ apps must declare each FGS type with a description and a video link. Both types are
started from the app in the foreground (`PlaybackService` via `MainActivity` / the view model
when the user starts an effect or turns on "React to music"), never from the background. The
microphone type is only added while "React to music" listens to the real microphone (not the demo
beat) and the permission is granted; if Android refuses it (app in the background), the service
continues as `connectedDevice` alone and adds the microphone when the app comes back.

**`FOREGROUND_SERVICE_CONNECTED_DEVICE`** — task category to pick: "Connected device" /
"Interacting with external devices over a network" (**verify** the wording). The manifest also
has `CHANGE_NETWORK_STATE`, the prerequisite permission Android 14+ requires for this type (a
normal permission; the app does not change network settings).

> Raumlicht controls the user's LED strips: WLED controllers (ESP32/ESP8266) on the local Wi-Fi
> network. While an effect, a painted scene or a playlist plays, the app renders the light and
> streams it continuously to these external devices (DDP over UDP, ~50 frames per second); the
> controllers have no effect of their own while they receive the stream. The user starts this
> in the app and expects the light to keep running when the screen turns off or they switch
> apps. The service shows an ongoing notification with Stop (and Hold / Next for playlists),
> stops when the user taps Stop, and hands the strips back to WLED. Without the service the
> strips freeze or go dark as soon as the screen turns off.

**`FOREGROUND_SERVICE_MICROPHONE`** — task category: "Microphone / audio capture while the user
is not in the app" (**verify** wording).

> With "React to music" switched on by the user, the light effects follow the beat of the music
> in the room, heard through the microphone. The user turns this on in the app (in the
> foreground, with the microphone permission). When the screen turns off during a party, the
> effects should keep following the music, so the service also has the microphone type while
> the switch is on. The audio is analysed live on the device (beat, bass, highs) and discarded;
> nothing is recorded, stored or sent. The notification shows the light is playing; switching
> "React to music" off or tapping Stop releases the microphone.

### Video for the FGS declaration (record on a phone)

One short screen recording (30-60 s, unlisted YouTube link or Google Drive link with
"anyone with the link"), ideally with a second camera/phone filming the LED strip, or a demo
room if no strip is filmed. Shot list:

1. Start screen > open a room with a real WLED strip (the connected device; show the strip
   with the second camera; a demo room does not show an external device).
2. Effects tab > pick a preset or tap "▶ Playlist". The real strip animates, streamed from the
   phone.
3. Switch on "React to music"; grant the microphone permission (the dialog says nothing is
   recorded). The red "Mic · … BPM" dot shows; play music, the light follows the beat.
4. Press the power button / go to the home screen. Show the strip keeps animating (second
   camera: the phone keeps streaming to the controller) and pull down the notification shade:
   "Raumlicht: <preset>" with Stop / Hold / Next.
5. Tap Next (the effect changes), then Stop: the notification disappears, the strip goes back
   to WLED's own effect, the microphone indicator in the status bar goes off.

A single video can serve both types (steps 1-2, 4-5 connected device, steps 3-5 microphone);
the console may ask for one link per type: use the same link twice.

### Other permissions

- `CAMERA`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`: runtime permissions, no Play declaration
  form; asked in context (calibration, "React to music", first playlist start).
- `ACCESS_LOCAL_NETWORK` (Android 17): runtime permission asked before the finder / connecting;
  **verify** whether the console asks for a declaration for it (it did not as of writing).
- `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `WAKE_LOCK`, `FOREGROUND_SERVICE`:
  normal permissions, no declaration.
- Not used: location, background location, all-files access, media/photo permissions,
  `QUERY_ALL_PACKAGES`, accessibility, exact alarms, SMS/call log.

## Store listing

Texts: `docs/play/listing/<lang>/{title,short_description,full_description}.txt` (de-DE
default, en-US). Release notes: `docs/play/release-notes/<lang>/default.txt` (or
`<versionCode>.txt`), uploaded by CI.

- App category: **Tools** (alternative: Lifestyle / House & Home). Tags: smart home, lighting.
- Contact details: email support@soerface.de (required, shown publicly), website optional
  (soerface.de).
- The app's UI is English only for now; the German listing says so.

### Graphics

| Asset | Required | Size / format | Status |
|---|---|---|---|
| App icon | yes | 512×512 PNG, 32-bit, ≤1 MB | **ready**: `docs/play/graphics/icon-512.png` (the launcher's adaptive icon, a wavy strip with five LEDs, full square: Play applies the mask; source `icon.svg`) |
| Feature graphic | yes | 1024×500 PNG/JPEG, no alpha | **ready**: `docs/play/graphics/feature-1024x500.png` (24-bit PNG, no alpha: "Raumlicht", "LED-Streifen im Raum · für WLED", a glowing rainbow strip; source `feature.svg` from `gen_feature.py`, rendered with resvg and the Inter font) |
| Phone screenshots | 2-8 | 16:9 or 9:16, 320-3840 px per side (e.g. 1080×1920 / 1080×2424) | **missing in the repo**; can be taken in the emulator with the demo rooms (map with photo, 3D view, effects panel, path editor, playlist, calibration check, finder) — real strip photos look better |
| 7" / 10" tablet screenshots | only for tablet promotion | | optional |
| Promo video | no | YouTube URL | optional (the FGS video is separate) |

Suggested screenshots (with a caption bar in German): 1. map of a real room with glowing LEDs,
2. calibration "Check" with the coloured LED order, 3. 3D view of the tree, 4. effects panel with
presets, 5. path editor, 6. "React to music" with BPM, 7. rooms list / finder.
