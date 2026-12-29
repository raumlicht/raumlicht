# Raumlicht

Raumlicht erlaubt dir, deinen WLED Streifen "räumlich zu scannen" und darauf Effekte auszuführen.

- Sourcecode ist öffentlich unter https://github.com/raumlicht/raumlicht einsehbar
  - Issues kannst du aufmachen, aber wir entwickeln auf einer internen git Hosting Plattform
- Es gibt die App auf Google Play, aktuell via internes Testprogramm. Schreib uns, wenn du dort hinein möchtest: https://play.google.com/apps/testing/de.soerface.raumlicht
- Es wird sie demnächst noch auf Fdroid geben
- Du kannst den aktuellen Dev Build direkt hier auf GitHub herunterladen: https://github.com/raumlicht/raumlicht/releases/download/latest/raumlicht-dev-latest.apk

⚠️ Dieses Projekt ist komplett gevibecoded, unter Nutzung von Frontier-Modellen. Alles unterhalb der folgenden Linie wird komplett von LLMs maintained.

---

## What it does

- **Find your WLED devices** on the Wi-Fi, enter them by IP, or connect directly to a WLED's own
  access point. Group them into **rooms**; one room can hold several strips.
- **Calibrate with the camera**: the app blinks LED patterns while the camera watches and builds
  a map of all LEDs. Several viewpoints give a **3D map** of the room.
- **Paint by touch** on that map, and save your paintings.
- **Effects in space**: sweeps, ripples, rainbows, plasma, a lighthouse spin or a light along a
  path you draw. They follow where the LEDs really are, not the wiring order. Presets,
  playlists, and they keep running in the background.
- **React to music** through the microphone (beat, bass, highs; analysed on the phone, nothing is
  recorded or sent).
- **Save an animation on WLED** so it plays without the phone.
- **Demo rooms** with simulated strips: try everything without any hardware.

## Getting started

1. You need at least one LED strip with a [WLED](https://kno.wled.ge/) controller (ESP32 or
   ESP8266) on your Wi-Fi, or start with a demo room.
2. Install the [APK](https://github.com/raumlicht/raumlicht/releases/download/latest/raumlicht-dev-latest.apk) (see [Download](#download)). Android asks once to allow installing
   apps from your browser or file manager.
3. Open the app, create a room, add your WLED devices with the finder, and follow the calibration.

The sections below describe every feature in detail.

## Technical notes

LED output goes through WLED's realtime **DDP** stream (UDP port 4048), or as
**Adalight** over a **USB cable** (see "USB cable"); the JSON API is used for info and power only.
On Android 17+ the app asks for the local network permission.

**License:** [MIT](LICENSE). Third-party components keep their own licenses:
[docs/third-party-licenses.md](docs/third-party-licenses.md).

## Rooms and several strips

The start screen lists the **rooms** (setups such as "Living room"; the name is optional). A room
holds any number of WLED devices, each with an optional name; a device belongs to exactly one
room. Tap a room to open it: all its strips are used together, with **one map** for the whole
room, and painting, effects and test patterns span all strips. The chips above the map switch
between **All strips** and **one strip on its own** (its part of the room map, its own painting;
the other strips go back to WLED). If a strip does not answer, the room opens with the others
and says which one is missing ("Reconnect" tries again). If **none** answers, a room that has
been connected before (its LED counts are saved) still opens, **offline**: the map, painting,
effects (live on the 2D and 3D map), scenes, playlist and paths all work, and once a strip
answers again (the 4 s status poll) it takes over whatever runs, without a tap. Only a room
whose devices never answered cannot open.

- **Room screen** (room menu "Strips", or "Strips & room" in the map menu): every device with a
  status dot (green answers, red not reachable), LED count, RGB/RGBW, whether WLED shows our
  stream (live), its address and MAC; **Blink** flashes it three times (through the room's stream
  if the room is open, else with a short stream of its own) and hands it back; rename, move
  up/down, remove; add a device by host/IP or with the finder.
- **LED addressing**: the room's LEDs are numbered over its devices in list order (first strip
  0..n-1, then the second ...; `rooms/RoomAddressing`). The map, the 3D map and the painting store
  which devices they were made for, so reordering or removing a device keeps them; a new device
  (or one whose LED count changed) is calibrated on its own into the existing map (see below).
- **Output**: one DDP stream per device (`wled/RoomOutput`), each with its own keep-alive and
  sequence numbers, so an unreachable device does not hold up the others. The stream to a device
  that does not answer (status poll, or failing sends) backs off: only the current frame now and
  then, 1 s, 2 s, 4 s … up to 15 s apart, quietly; it resumes at once when the device answers
  again, and while no device of the room answers the Wi-Fi lock is not held. A send the phone
  itself refuses (`sendto failed: EPERM`, now and then on a working link: Android's firewall or
  a short rate limit, not a burst, frames go one datagram each at most every 16 ms) is retried
  4 ms later, and if that fails too the frame is sent again after the frame gap (up to 3 times)
  before backing off: during a calibration a lost frame would otherwise wait a second for the
  next try (the details count "retried"). RGBW strips
  (`/json/info` `leds.rgbw`) get DDP data type 0x1B with 4 bytes per LED: the white channel takes
  min(R, G, B), so white shows on the strip's white LEDs. Matrices are just LEDs.
- The devices are polled every 4 s while a room is open (status); during a calibration the
  stream check (`live`) covers every device that answered when the room was opened, and so it
  does on the map while painting, an effect or a test pattern streams (`wled/StreamLinkWatch`,
  polled every second): a device that stops answering for 3 s or leaves realtime mode shows
  "Lost connection to the strip – reconnecting…" with the reason and "Reconnect" above the map;
  the stream goes on, so the bar goes away by itself once the strip follows again.
  This banner and the one for strips that do not answer can be swiped away to save room; they
  stay away until what they report changes (the strip answers and drops out again, another strip
  drops out), and show again after an app restart (`ui/common/BannerDismissal`).
- **Calibration of a room** runs over all LEDs at once: one Gray-code sequence over the room's
  LED index, all strips in the picture. The decoder knows where each strip begins (no strip
  prior across a boundary: a hidden strip end is not pulled towards the next strip), and every
  frame is taken only once the **slowest device** has switched (each device has its own Wi-Fi
  path; the capture measures the spread, see "Devices: largest switch time spread" in Details).
  Simulated with three strips and Wi-Fi lags of 20-180 ms: 100 % of the LEDs found, none wrong,
  4.8 s (without waiting: 45 %, 21 wrong).
- **One strip again** (it moved, or it was added): the calibration screen offers "Whole room"
  or "Only <strip>" / "Add <strip>" when the room has a saved map. The whole room is captured
  as usual, and the other strips' LEDs that both pictures have place the new picture into the
  saved map (`calibration/MapMerge`: robust homography; a similarity with fewer than 10 such
  LEDs, then only approximate); only that strip's positions change. Keep part of another strip
  in the picture. If those LEDs don't agree (another strip moved too), it says so and offers to
  save the picture as the whole room's map instead.
- **Which strip is where?** (room screen, and in the finder): every device blinks a code of its
  own at the same time (all its LEDs at once: all-on, all-off, then ceil(log2(n + 1)) Gray-code
  frames, 4-6 frames for up to 7 devices, 2-3 s), captured like a calibration. The picture marks
  each device that was in view; per device "Rename" / "Open alone" (room) or "Add" (finder).
  Devices out of view are listed as not seen. (`calibration/DeviceIdentifier`.)
- In the single-strip view calibration is not offered.
- **Upgrade**: the device of the single-device app becomes the first room ("Room 1"); its map,
  photo, 3D map and painting keep their files (the room's storage key is the old host).

Rooms are stored in `rooms.json` (`data/RoomRepository`, `rooms/Rooms.kt`; the rules, e.g. one
room per device and identity by MAC, are pure functions in `RoomsEditor`, unit-tested).

## WLED finder

"Find devices" (start screen, or "Find WLED devices on the network" in a room) searches every
network the phone is on and lists every WLED it finds; only those you **Add** are saved (to the
room the finder was opened from, or a new one). Each entry has **Blink** to see which strip it
is, and shows the room it is already in. Sources, all at once:

- **mDNS**: WLED announces `_wled._tcp`; Android's `NsdManager` browses for 8 s and resolves each
  service (one at a time). On Android 14+ it also browses on each Wi-Fi, Ethernet and VPN
  network separately; before that only on the default network.
- **Sweep**: `GET /json/info` on the addresses of **every network** (`discovery/ScanPlan`):
  Wi-Fi, Ethernet (also USB), VPN (its own subnet and its routes up to a /16, not a default
  route), and the phone's **own hotspot / USB or Bluetooth tethering**, which ConnectivityManager
  does not list (found with `java.net.NetworkInterface`: `ap*`, `swlan*`, `wlan*`, `rndis*`,
  `ncm*`, `bt-pan` …). Android 15+ lists the own hotspot as a network with TRANSPORT_WIFI: it
  counts as hotspot if it has NET_CAPABILITY_LOCAL_NETWORK, or no default route while the Wi-Fi
  the phone is a client of has one (`ScanPlan.kindOf`). VPNs are recognised by TRANSPORT_VPN,
  and by interface name (`tun*`, `wg*`, `tailscale*` …) if ConnectivityManager does not list
  them (a VPN that excludes the app). A VPN with a single private address (/32, /31) whose /24 it routes (a route containing it, or
  its default route) gets that /24 swept around the address: a FRITZ!Box IPsec VPN gives the
  phone a /32 from its own LAN (`ScanPlan.singleAddressLans`).
  Two networks may use the same addresses (the Wi-Fi at home and the
  FRITZ!Box LAN behind the VPN, both 192.168.178.0/24): each is swept on its own, bound to its
  network, addresses are asked once per network, and found devices are kept apart (by MAC, else
  by network and address) and labelled with their network. Blinking and the room use the default
  routing, which reaches only one of them: a device the routing reaches through another network
  (a UDP socket connected to its address shows the source, `ScanPlan.routedElsewhere`) gets a
  warning in the finder. A network is its interface: another agent on the same interface
  (`getAllNetworks` may list a lingering one) is not swept twice, and an agent whose address
  is not on its interface any more is stale and skipped (`ScanPlan.live`).
  **Reach check** before each sweep (`ScanPlan.reach`): bound to its network if Android allows
  it, else the source address the default routing would use for an address there (a connected
  UDP socket) must be one of the network's own. A VPN that does not allow bypassing captures
  everything else, including the own hotspot's subnet (tested on Android 13 with a WireGuard
  full tunnel: `ip rule` 13000 sends all app uids into `tun0` before the hotspot's table at
  20000; binding the source address does not help, SO_BINDTODEVICE needs CAP_NET_RAW). Such a
  network is not swept and its row says "the VPN redirects the traffic". Blinking and streaming
  to a device there fail the same way while the VPN is up. A VPN with
  nothing to sweep (a /32 no route covers, a public or CGNAT address) is not left out but shown
  with its address and the hint to enter a range under "Search further", prefilled with its /24
  (`ScanPlan.vpnHints`). **Mobile data is never swept**: cellular networks and interfaces
  (`rmnet*`, `ccmni*`, clat's `v4-*` …) are left out, and a VPN only counts while a Wi-Fi or
  Ethernet network is connected. A Wi-Fi or Ethernet without IPv4 (IPv6-only, or IPv6-mostly
  per RFC 8925, where Android drops IPv4 and only has CLAT's 192.0.0.4 on `v4-*`) has nothing
  to sweep, and WLED (IPv4 only) cannot be reached through NAT64. The finder then says so, with
  USB, the phone's hotspot or another network as the way out, instead of "not connected"
  (`ScanPlan.localWithoutIpv4`). Each network is swept with its real prefix, nearest addresses
  first; automatically at most 1022 addresses per network (a /22; larger networks around the
  own address). Each network's sweep is bound to it (`Network.socketFactory`; the default
  routing if Android does not allow it, e.g. a VPN without bypass). The networks share 48
  probes at a time, one address of each in turn; 0.7 s connect and 1.5 s overall per address;
  a device counts if `brand` is "WLED". About 2-8 s for 253 addresses, ~20 s for 1022. The
  screen shows each network with its progress. Each network is a block: its row (range, progress, hints such as
  "the VPN redirects the traffic") and directly under it the devices found on it, sorted by name,
  then address, so they stay put while the sweep runs. Blocks in this order: Wi-Fi, Ethernet,
  hotspot, tethering, VPN, USB, typed-in ranges; a device found by mDNS or a node list goes
  under the network whose range holds its address (`ui/rooms/FinderBlocks`, unit-tested).
- **Search further** (after a search; open at once if nothing was found): the rest of a
  network that was swept only in part (up to 4094 addresses, a /20), and a **range of one's
  own**: `192.168.2.0/24`, `10.0.0.20-10.0.0.80` or `10.0.0.20-80`, at most 4096 addresses
  (`RangeInput`). Found devices stay, addresses already asked are not asked again. A range
  inside one of the networks goes through it; elsewhere through the default network if that is
  Wi-Fi / Ethernet, else bound to the Wi-Fi, and not at all if only mobile data could reach it
  (`ScanPlan.routeFor`; node-list addresses likewise, `ScanPlan.mayProbe`).
- **Node lists**: `/json/nodes` of every WLED found (other WLEDs it knows by UDP sync) are
  probed too (through the same network), so devices outside the swept ranges can show up.

Devices are identified by their **MAC** (`/json/info` `mac`): the same device under two
addresses is one entry, and a saved device that got a new IP by DHCP gets its stored address
updated after a scan. An address can still be typed in by hand. On Android 17+ the local
network permission is asked first. Logic in `discovery/WledFinder` (unit-tested with a fake
network) and `discovery/ScanPlan` (which networks and addresses, in which order; unit-tested),
Android parts (NSD, the networks and interfaces, binding) in `discovery/AndroidDiscovery`. A
device found on a network other than the default one is then reached (blink, stream) through
the normal routing, which covers hotspot, tethering, VPN routes and Wi-Fi, but not every special
case (e.g. a Wi-Fi without internet while mobile data is the default network; WLED's own access
point is handled, see below).

### Directly on a WLED's access point (WLED-AP)

A WLED without Wi-Fi (or that cannot reach it) opens its own access point: "WLED-AP" by default
(renamable), password "wled1234", the WLED at **4.3.2.1**, the phone gets 4.3.2.x/24. That network
has no internet, so Android does not route app traffic over it by default (the phone may stay on
mobile data or another Wi-Fi). 4.3.2.1 is also a public internet address: the app never sends
anything for 4.3.2.x through the default routing.

- **Finder, "Connect directly to a WLED (WLED-AP)"** (open at once if nothing was found). Android
  10+: name (empty: any AP whose name starts with "WLED"; a renamed one by its name, or its start
  followed by `*`), password (prefilled "wled1234", WPA2: 8-63 ASCII characters) or "open
  network". The app asks Android with a `WifiNetworkSpecifier` (exact SSID, or
  `PatternMatcher.PATTERN_PREFIX`) and `ConnectivityManager.requestNetwork`; Android shows its own
  dialog with the matching APs. Once connected, the search runs again: the AP is one of the
  networks (kind "WLED access point", `NetKind.WLED_AP`) and 4.3.2.1 is found there like any
  device (name, LED count; Blink, Add). Phones that cannot be on two Wi-Fis at once leave the home
  Wi-Fi meanwhile. Android 8/9: instructions to join the AP in the Wi-Fi settings (with a button
  to open them), then "Search again".
- **Joined in the system settings** (any Android): a Wi-Fi whose default gateway is 4.3.2.1 or on
  which the phone has a 4.3.2.x address is a WLED AP (`WledAp.isApLink`, `ScanPlan.kindOf`), also
  when Android keeps mobile data as the default network or the AP has no default route next to
  another Wi-Fi (it is not taken for the own hotspot). It is swept bound to it, gets no "reached
  through another network" warning (`ScanPlan.routedElsewhere`) and counts as local
  (`ScanPlan.defaultIsLocal`).
- **Routing**: a device on an AP (host in 4.3.2.0/24, or saved with an AP) gets a `NetworkRoute`
  (`discovery/ApRoute`): HTTP through an OkHttp client whose `SocketFactory` makes each socket on
  the AP's `Network` as it is then (`wled/RoutedSocketFactory`), DDP over a UDP socket bound with
  `Network.bindSocket` and made again when the network changes (`UdpPacketSender`). Without the
  AP, sockets fail with "not connected to the WLED access point" (shown as such, with a hint)
  instead of going out over mobile data. The process is never bound, so other devices and the
  normal Wi-Fi keep working. The same applies to Blink, the camera identify, the room setup's
  status, the open room and the finder's probes of 4.3.2.x that are not part of the AP's bound
  sweep (mDNS hits, node lists, a sweep Android does not let the app bind: `HttpWledProbe.withAp`).
  These clients use no proxy (one of the default network is not reachable on the AP).
- **Keeping it**: `discovery/WledApConnector` (one per process) holds the request while someone
  needs it: the finder (while it shows), the open room (also while it plays in the background),
  the room setup (its status polls), a Blink and the camera identify. After the last one lets go
  it stays 20 s (finder to room without a gap), then it is released. `onLost`: "connection
  lost", the strips go offline (the room's banner says they are on their own AP). The app does
  not rely on Android joining the AP again by itself: the next `connect` after `onLost` (the
  room's "Try again", the finder's "Connect") unregisters the request and asks anew (an `onLost`
  of an older network after the new one came is ignored). `onUnavailable` (not found, wrong
  password, dialog cancelled; Android does not tell them apart): said so, and the request is
  over. A request with a saved BSSID is not asked again by name by itself (after a cancel the
  dialog would show twice): the room's banner says that no AP with the saved BSSID was found and
  its "Try again" asks by name only (`Session.apBssidMissed`, `DeviceViewModel.retryAp`, until a
  strip there answered). The camera identify asks strips on an AP that are not verified on the
  current network again every 3 s, so they light up once the AP is back.
- **Remembered per device** (`RoomDevice.ap`: SSID, password, open, BSSID): from WLED's `/json/cfg`
  (`ap.ssid`, `ap.pskl` = 0: open), else what Android tells, else unknown (any "WLED…" AP, password
  "wled1234"). The password is the one of the request whose network is connected
  (`WledApConnector.connectedRequest`, `WledAp.credentials`), never what was typed for another
  request; for an AP joined in the settings it is not known, and the saved one stays. The app's
  backup ZIP leaves AP passwords out (`Backup.withoutApPasswords`; Android's own backup keeps
  `rooms.json` as it is): after an import the room asks with "wled1234", and the finder's
  password field connects with the right one and remembers it. **BSSID**: several WLEDs may open "WLED-AP" with the same password, and Android
  picks any of them. When a device confirmed its MAC on an AP whose BSSID Android tells
  (`WifiInfo` in the network's `NetworkCapabilities.transportInfo`; without the location permission,
  which the app does not have, it is redacted to `02:00:00:00:00:00` on most versions, and then
  nothing is stored: `WledAp.normalizeBssid`, `RoomsEditor.setApBssid`), that BSSID is saved and
  later requests for the device add `WifiNetworkSpecifier.Builder.setBssid` to the SSID. It is
  never compared with the MAC from `/json/info` (on an ESP32 the AP's BSSID differs from it); it is
  kept while the AP keeps its name. The app has no location permission and asks for none, and
  without it Android 12+ redacts the BSSID (the network callback has no
  `FLAG_INCLUDE_LOCATION_INFO` either), so this BSSID check currently only applies where Android
  reports the BSSID (on most phones: not at all); otherwise only the MAC check below tells WLEDs
  with the same AP name and password apart. Opening a room with such a device asks Android for that AP (by
  its exact SSID if known, so Android may connect without showing its dialog again) unless an AP
  is already connected, and waits up to 60 s. If another WLED answers on the AP that is connected
  (see below) and none of the room's strips there answered as itself, it asks Android for the
  room's AP anew (`connect(again = true)`; the first time with the saved BSSID unless the wrong
  WLED answered on exactly that one, then by name, `WledAp.requestAgain`) and asks the strips
  again, at most 3 times in a row (`WledAp.WrongApRetries`, per room, reset when the right device
  answers). After that it stops asking: the banner says that another device answers on the
  WLED-AP and that the app gave up, and its "Try again" resets the count and opens the room again
  (`DeviceViewModel.retryAp`). A device the finder later sees on a normal network gets its
  new address and forgets the AP (`RoomsEditor.applyDiscovered`). One saved with a normal address
  keeps it when the finder sees it on an AP (a WLED may have both; a search on its AP must not
  move it off the home network): the finder offers "Use via its access point" for it, which
  switches it to 4.3.2.1 and that AP. One AP at a time: a room with strips on two different APs
  reaches only one of them, and a phone with a single Wi-Fi radio leaves the home Wi-Fi (and the
  strips there) while on the AP.
- **Which WLED answers**: every WLED on its own AP is at 4.3.2.1, so a saved device reached there
  must report its MAC (`/json/info`, `Mac.match`, the same identity as everywhere else) before
  anything is sent to it (`wled/DeviceIdentity`): on opening the room, its status polls, Blink and
  the camera identify. If another WLED answers (the phone is on another WLED's AP) the strip counts
  as not reachable ("Another device answers on the WLED access point (Kitchen)"), no frames or
  power commands go out (the DDP sender's guard refuses) and its LED count / name are not saved
  (`RoomsEditor.updateFromInfo`; on a normal network another MAC at the saved address still
  updates the device, e.g. an ESP swapped at the same IP). Each new network is checked again: `ApRoute.generation()` is the
  network's handle plus its BSSID if known (`RouteGeneration`), so after `onLost`/`onAvailable`
  (a new `Network`) or a roam to another AP of the same name (same `Network`, new BSSID; only
  seen if Android tells the BSSID) nothing is sent until the device answered again there; the
  status poll (every 4 s) checks the MAC on every answer anyway. A device saved without a MAC
  takes the first one it reports, unless that MAC is another saved device's. In the finder the
  WLED at 4.3.2.1 is the saved device with its MAC (`RoomsData.savedAs`), not a new one.
- **Web page**: the finder's link to a WLED's web page at 4.3.2.x shows only while the phone's
  default network is that WLED AP (joined in the settings; the browser cannot use the app's own
  request, and on mobile data or another Wi-Fi 4.3.2.1 is an internet address:
  `WledAp.webUiReachable`, `WledApConnector.defaultApHandle`). Addresses typed with a scheme
  (`https://4.3.2.1`, `HTTP://4.3.2.1`) count as on the AP (`WledAp.isApHost` reads them like
  `WledClient.parseHost`).
- **Permissions**: `CHANGE_NETWORK_STATE` (normal, already declared) for `requestNetwork`. A
  `WifiNetworkSpecifier` needs neither location nor `NEARBY_WIFI_DEVICES` (Android scans and
  shows the dialog itself); without location Android does not tell the app the SSID it chose,
  which is why the name is asked from WLED. The request has to come from the foreground (it does:
  the finder, or opening a room).

## Calibration

Three steps: **Frame** (fit the strip inside the corner guides; a stability indicator shows if
the camera is steady), **Capture** (11 frames, about 2 s in the simulation; if the phone moves while a picture is
taken, the app says "Hold still…" and takes it again; if it keeps shaking, drifts more than about 6° or turns more than 5°, the
capture stops with a Retry button and says which) and **Check** (the detected LEDs,
coloured by index from red to violet so you can see the order follows the strip; LEDs that were
not seen by the camera are estimated from their neighbours and drawn as hollow circles; at the
ends of the strip at most 3 LEDs are extrapolated, the rest stay at the last position; Retry or Save map).
The camera is switched off as soon as the last picture is taken ("you can put the phone down");
the analysis runs over the captured photo.

How it works (`calibration/`, plain Kotlin, unit-tested on the JVM):

- Patterns at a low white level (128): all on, all off, then one frame per bit of the LED's
  **Gray code** (ceil(log2(N)), 8 for 150 LEDs), then all on again: 11 frames. Gray code:
  neighbouring LEDs differ in one bit, so a pixel that sees two neighbours decodes to one of
  them. A pixel's bit is decided against all-on and all-off: its levels in the bit frames, with
  0 (all-off) and all-on as anchors, are split at their largest gap (not simply at half of
  all-on: a flickering LED or bloom still lands on the right side). The bits are shown fine and
  coarse alternately (0, 7, 1, 6, 2, 5, 3, 4), so every pattern change shows within ~16 LEDs of
  any part of the strip (a partly visible strip, a 3D view from the side).
- Brightness: after all-on and all-off the app measures how many LED pixels clip. Above 15 % it
  halves the LED level (down to 32) and takes the two again; if they still clip it adds the
  sparse refinement frames (every 4th LED in 4 frames), above 35 % also each bit's inverse (the
  "robust" sequence of up to 0.1.47, 23 frames; `CalibrationConfig.robust()`). Measured in the
  simulation the sparse frames improve the mean error by only ~0.05-0.2 px unless the LEDs bloom,
  so the 2D sequence leaves them out. The 3D walk adds every 3rd LED in 3 frames (14 frames):
  in its dense views the LED centres are otherwise pulled by their neighbours' light (simulated
  reconstruction: reprojection 0.12 instead of 0.03 px, focal length ~2 % off). Fast against robust through the whole runner, all four
  layouts (`CaptureModeComparisonTest`; time = simulated capture, 30 fps camera, 75 ms latency):

  | condition | mode | found % (min) | mean err px | max err px | wrong | frames | time s |
  |---|---|---|---|---|---|---|---|
  | noise 8 | fast | 100.0 (100.0) | 0.09 | 0.48 | 0 | 11.3 | 1.9 |
  | noise 8 | robust | 100.0 (100.0) | 0.07 | 0.28 | 0 | 23.3 | 3.9 |
  | bloom | fast | 100.0 (100.0) | 0.16 | 0.83 | 0 | 12.3 | 2.3 |
  | bloom | robust | 100.0 (100.0) | 0.05 | 0.20 | 0 | 24.8 | 4.8 |
  | bright room | fast | 100.0 (100.0) | 0.12 | 0.49 | 0 | 11.0 | 1.8 |
  | bright room | robust | 100.0 (100.0) | 0.11 | 0.28 | 0 | 23.0 | 3.8 |
  | dark room | fast | 100.0 (100.0) | 0.10 | 0.94 | 0 | 11.0 | 1.8 |
  | dark room | robust | 100.0 (100.0) | 0.08 | 0.30 | 0 | 23.0 | 3.8 |
  | shake + drift | fast | 100.0 (100.0) | 0.09 | 1.42 | 0 | 11.3 | 1.9 |
  | shake + drift | robust | 100.0 (100.0) | 0.11 | 0.43 | 0 | 23.3 | 3.9 |
  | occlusion | fast | 100.0 (100.0) | 0.08 | 0.61 | 0 | 11.0 | 1.8 |
  | occlusion | robust | 100.0 (100.0) | 0.02 | 0.07 | 0 | 23.0 | 3.8 |
  | LED lag 60-250 ms | fast | 100.0 (100.0) | 0.12 | 0.60 | 0 | 11.0 | 3.3 |
  | LED lag 60-250 ms | robust | 100.0 (100.0) | 0.02 | 0.06 | 0 | 23.0 | 6.8 |
  | flickering LEDs | fast | 97.8 (97.3) | 0.09 | 1.46 | 0 | 11.0 | 1.8 |
  | flickering LEDs | robust | 99.3 (99.3) | 0.02 | 0.07 | 0 | 23.0 | 3.8 |
- Timing: after showing a pattern, frames from before `settleMillis` (70 ms) or exposed before the
  show are skipped; then the first frame whose LED pixels changed (tolerating a few pixels of
  motion) is taken. If the next frame differs from it, it was exposed while the LEDs switched,
  and that next one is taken instead. The next pattern is shown as soon as a frame is accepted;
  registration and checks run while the camera waits for it. A pattern may change none of the
  visible LEDs (few in view): such a frame is taken after twice the slowest change so far, but
  not three in a row, and all-off / all-on again must always show (a strip that froze on its
  last frame looks like that).
- Camera frames: CameraX ImageAnalysis luma plane, rotated upright, downscaled to ≤ 640 px.
  Exposure is lowered (about -1.5 EV) while framing; focus, exposure and white balance are
  locked for the capture (best effort).
- Registration: every frame is registered (translation, normalized cross-correlation on an
  image pyramid) against the first all-on frame, first by content that must match (pattern +
  inverse vs. all-on + all-off), then per frame against a synthetic image of the LEDs it lights.
  Hand shake and slow drift are compensated up to 10 % of the image (about 8°); more (or a moved
  final frame) fails with "the camera moved". Frames rolled (turned around the lens axis) more
  than 0.5° by the gyroscope are rotated back first, if that registers better. Groups of frames
  that are registered together (a pattern and its inverse) but moved against each other during
  the capture use the per-frame shifts measured while capturing.
- Motion (`MotionMonitor`, `MotionConfig`): the gyroscope (else the rotation vector, else the
  accelerometer) gives the angular speed, converted to image pixels with the camera's field of
  view (from focal length and sensor size, fallback 70°; about 8 px per degree at 640 px), so
  sensor and image registration share one unit. Indicator: Steady < 45 px/s, Moving ≥ 140 px/s,
  with hysteresis; a worse state must hold 300 ms, a better one shows at once. Without a sensor
  the indicator uses frame-to-frame image registration. During the capture each frame's speed is
  measured by the gyroscope (over its exposure) and by registering it against the next camera
  frame (it shows the same LEDs); above 150 px/s the frame is taken again once the phone has
  been below 60 px/s for 300 ms. With a gyroscope, image motion counts only from a confident
  match on a frame with background texture: in a dark room the frames show nothing but LEDs on
  black, and two different LED patterns match each other shifted along the strip (a pattern and
  its inverse, two sparse phases), which looked like hundreds of px/s ("moved too fast" in the
  dark, up to 0.1.47). Such estimates are ignored (counted in the Details). Abort if one frame cannot be taken within 3 s (even with steady moments in between),
  if the image drifted more than 8 % (≈ 51 px, 6°) from the first frame, or the phone rolled more
  than 5°. The message and the Details say which check fired, with the measured value and the
  limit; the Details also show the largest drift and roll of every capture. No camera frame for 3 s ends the capture with an error.
- **Strip drop-outs** (Wi-Fi gaps: WLED leaves realtime mode after 2.5 s without packets and
  plays its own effect): during the capture the app polls WLED's `/json/info` every second
  (`WledLinkMonitor`: `live` false after it was true, or no answer for 3 s, means "not
  following"), and in the image three bit frames in a row without a change, or an all-off /
  all-on-again frame that does not show, count as well. The capture then pauses ("Lost
  connection to the strip – reconnecting…"), keeps sending, and waits up to 10 s until WLED is
  live again and the camera sees all-on/all-off light the same LED pixels as at the start
  (drift-compensated, works with only part of the strip in view). Then it retakes the affected
  frames (by the image: those without a change; by the device: those of the last 4.5 s) and goes on; otherwise it stops
  with "The LED strip stopped responding (Wi-Fi?)…" and Retry. The 3D walk uses the same runner.
  While streaming DDP the app holds a Wi-Fi lock (low-latency mode on Android 10+, else
  high-performance) against phone-side power save.
- Timestamps: camera frames carry their arrival time and, where the camera's
  `SENSOR_INFO_TIMESTAMP_SOURCE` allows it, the start of their exposure, both on the
  `System.nanoTime` base (REALTIME sensor timestamps are moved from the `elapsedRealtimeNanos`
  base, like the motion sensor's; implausible ones are dropped). The gyro window of a frame covers
  its exposure.
- **Details** (Check step, and when the capture stops): where the time went per frame (wait
  after showing the pattern, extra stale-frame wait, re-takes, processing), re-takes by gyro or
  image, strip drop-outs (count, pause time, frames retaken), DDP frames and send errors, WLED
  polls, the gyro speed while steady, the camera's timestamp source, frame interval and pipeline
  lag (or, in demo mode, the virtual camera's render time), the motion sensor and the analysis time.
- Decoding: per pixel, D = on - off and the sign of pattern - inverse for each bit (ambient
  light cancels). Pixels that are bright and decided in every bit (margin ≥ 0.3 of D) vote for
  their LED; each LED is the weighted centroid of its votes. Outliers are dropped with the strip
  prior (LEDs with nearby indices must be near each other relative to the median spacing).
  The every-4th-LED frames then refine each position from its isolated glow (fixes bloom between
  neighbours) and find LEDs the decoding missed; the rest are interpolated along the strip.
- **Experimental detection** (issue #6): one switch "Experimental detection" on the Frame step
  and in the 3D walk, off by default (then the capture is exactly the one described above);
  when on, two check boxes: "Colour patterns (fewer frames)" and "Look again for missed LEDs",
  both on by default. The setting is kept (DataStore). Details of each below; comparison at the
  end of this list.
- **Experimental: colour patterns** (part of "Experimental detection"). Three code bits per frame, one in each of the
  LEDs' red, green and blue channels: all on (white), all off, the three primaries (every LED
  red, green, blue), then ceil(bits / 3) colour frames (3 for 150 LEDs): 8 frames instead of 11,
  no all-on again. The camera delivers colour frames only then (YUV_420_888 converted to RGB at
  the analysis resolution, no per-pixel allocations), and exposure is lowered to -2 EV and
  locked with the white balance. Decoding per pixel: the RGB minus all-off is unmixed with the
  inverse of the crosstalk matrix (how the camera's R, G, B respond to the LED's red, green,
  blue, measured from the primaries on the LED pixels) and divided by the unmixed white of
  all-on there, which cancels white-balance tints and LEDs of slightly different colour; a
  channel is set above one half, with margin |2 share - 1|; channels the white barely shows are
  undecided and the pixel does not vote; the neighbour checks are those of the grayscale path.
  After the last colour frame the runner checks the LED core pixels: if more than 25 % have an
  undecided channel it adds the 8 grayscale bit frames (16 in all) and those are decoded. A
  frame exposed while the LEDs switched is also caught by its colours (else it unmixes into
  wrong channels). Details: "Colour patterns" (undecided pixels, margins, fallback) and
  "Colour decoding" (mode, frames, crosstalk matrix, minimum channel margins). The simulation
  renders colour with overlapping filters, green most sensitive, per-LED colour variation and
  chromatic bloom (`ColorCameraConfig`); `ColorCaptureTest`, through the whole runner:

  | condition | mode | found % (min) | mean err px | max err px | wrong | frames | time s | gray fallback |
  |---|---|---|---|---|---|---|---|---|
  | noise 8 | fast gray | 100.0 (100.0) | 0.10 | 0.55 | 0 | 11.0 | 1.8 |  |
  | noise 8 | colour | 100.0 (100.0) | 0.15 | 0.55 | 0 | 10.0 | 1.7 | 1/4 |
  | bloom | fast gray | 100.0 (100.0) | 0.18 | 1.00 | 0 | 11.8 | 2.1 |  |
  | bloom | colour | 100.0 (100.0) | 0.30 | 1.45 | 0 | 13.3 | 2.3 | 2/4 |
  | bright room | fast gray | 100.0 (100.0) | 0.10 | 0.41 | 0 | 11.0 | 1.8 |  |
  | bright room | colour | 100.0 (100.0) | 0.18 | 0.56 | 0 | 10.0 | 1.7 | 1/4 |
  | dark room | fast gray | 100.0 (100.0) | 0.10 | 0.54 | 0 | 11.0 | 1.8 |  |
  | dark room | colour | 100.0 (100.0) | 0.18 | 1.17 | 0 | 10.0 | 1.7 | 1/4 |
  | shake + drift | fast gray | 100.0 (100.0) | 0.09 | 0.76 | 0 | 11.0 | 1.8 |  |
  | shake + drift | colour | 100.0 (100.0) | 0.14 | 0.78 | 0 | 10.0 | 1.7 | 1/4 |
  | occlusion | fast gray | 100.0 (100.0) | 0.09 | 0.61 | 0 | 11.0 | 1.8 |  |
  | occlusion | colour | 100.0 (100.0) | 0.13 | 0.62 | 0 | 10.0 | 1.7 | 1/4 |
  | LED lag 60-250 ms | fast gray | 100.0 (100.0) | 0.13 | 0.59 | 0 | 11.0 | 3.3 |  |
  | LED lag 60-250 ms | colour | 99.8 (99.3) | 0.18 | 0.98 | 0 | 10.0 | 3.0 | 1/4 |
  | flickering LEDs | fast gray | 98.7 (98.7) | 0.09 | 0.86 | 0 | 11.0 | 1.8 |  |
  | flickering LEDs | colour | 98.8 (98.0) | 0.13 | 0.86 | 0 | 10.0 | 1.7 | 1/4 |
  | warm room light | fast gray | 100.0 (100.0) | 0.12 | 0.68 | 0 | 11.0 | 1.8 |  |
  | warm room light | colour | 100.0 (100.0) | 0.17 | 1.30 | 0 | 10.0 | 1.7 | 1/4 |
  | coloured background | fast gray | 100.0 (100.0) | 0.11 | 0.64 | 0 | 11.0 | 1.8 |  |
  | coloured background | colour | 100.0 (100.0) | 0.15 | 0.61 | 0 | 10.0 | 1.7 | 1/4 |
  | white balance off | fast gray | 100.0 (100.0) | 0.10 | 0.58 | 0 | 11.0 | 1.8 |  |
  | white balance off | colour | 100.0 (100.0) | 0.16 | 0.57 | 0 | 10.0 | 1.7 | 1/4 |
  | LED colours vary 20 % | fast gray | 100.0 (100.0) | 0.10 | 0.62 | 0 | 11.0 | 1.8 |  |
  | LED colours vary 20 % | colour | 100.0 (100.0) | 0.15 | 0.64 | 0 | 10.0 | 1.7 | 1/4 |

  The fallback is always the dense S-curve (LEDs 3.8 px apart: neighbours' colours blend, about
  half the LED pixels undecided), once also the blooming freeform layout; there the capture
  takes 16 frames. Elsewhere colour takes 8 frames (~1.4 s) instead of 11 (~1.8 s), with a
  slightly larger error (0.15 against 0.10 px). In the 3D walk the crosstalk matrix is measured
  once and reused (3 frames fewer per view), checked against the LEDs' white in every capture
  (`docs/3d-mapping.md`, "crosstalk matrix once per walk"). Untested on real phones so far (chroma noise,
  real LED spectra). The demo renders colour while the switch is on; the 3D demo walk does not
  (it falls back to the grayscale frames).
- **Two-channel stage** (colour patterns): a strongly coloured room light (a red or blue LED
  lamp), a clipping or a noisy channel makes one colour useless while the other two are fine.
  After the last colour frame the runner measures, per channel, how many LED core pixels would
  still be undecided without it (`ColorBits.Info.undecidedWithout`). If too many are undecided
  (> 25 %) but dropping the worst channel leaves at most 15 %, the bits that channel carried are
  shown again in the other two (`PatternStep.ColorRepair`, two bits per frame: 2 frames for 150
  LEDs) and every pixel is decoded from the two good channels (globally per channel: simple and
  robust; per pixel a bad channel can be confidently wrong). Only if that does not help either,
  or two channels are bad, the 8 grayscale bit frames follow as before. Strong red light: 10
  frames instead of 16, blue: 9 (the dense S-curve falls back to grayscale either way).
- **Look again for missed LEDs, one LED at a time** (`SingleLedLook`, `SinglePlan`,
  `SingleLedDetector`; issue #6, the default `RefineMode.SINGLE`). Only the LEDs the capture
  missed light, one at a time, each frame against a dark frame: whatever lights up is that LED,
  also where LEDs overlap in the picture (a coiled strip: the Gray code mixes the codes of LEDs
  lying on top of each other, the single LED does not). A few at once only where they cannot be
  confused: each missed LED can only be within (1.3 d + 1) spacings of its nearest found LED by
  index (d LEDs away); LEDs whose such regions are at most 5 spacings wide, 2 spacings apart from
  each other and at least 8 LEDs apart along the strip share a frame (up to 4); a strip that lies
  over itself (at least 10 % of the found LEDs have a found LED within a spacing that is not
  their neighbour) always goes one at a time. Sequence: all off (waits for the found LEDs to go
  dark: the dark frame), up to 8 found LEDs far from the missed ones on (the clock reference:
  where they are now against the capture gives the shift since). The clock candidates are
  isolated found LEDs first (no other found LED but their neighbours within 2 spacings, found
  with confidence, not loose: not farther than 2.5 spacings per LED from their found neighbours
  by index, which is where the strip runs loose or the capture placed LEDs on a reflection): in a coil the capture may have placed a LED where its neighbour's glow is,
  and then the clock LEDs disagree although the phone did not move (anselm's first run, #6).
  Each is looked for within 1.5 spacings of where the capture put it (after a coarse registration
  of all of them, up to a fifth of the picture away: "Look again" after aiming the phone again,
  anselm #6). The view is what most of them agree on within 3-5 px (a quarter spacing): a shift,
  or with at least 4 agreeing a shift, turn (up to 15°) and scale (`ViewFit`); what
  is found is mapped back into the capture's picture through it; the others are dropped as
  misplaced. Nearer or farther than during the capture: if nothing fits at the capture's scale,
  the coarse registration is tried at 13 scales from 0.5 to 2 (about the candidates' centre), and
  the candidates are looked for again from the best one; from there on the search radii and the
  detector's spacing are those of the view. LEDs less than 3 px apart in the view cannot be told
  apart: the Check step says to go nearer; if nothing fits and the best scale was 0.75 or less (1.4
  or more), it says to go nearer (step back). Found LEDs that are not dark after "all off" do not
  end the look at once (the view may have changed): only if the candidates then do not light up
  anywhere does the strip count as not switching. If no 3 agree, the next two camera frames are looked at, then up to 16 candidates
  are lit at once (filled up closer together) and looked at twice; when lit candidates sit close
  to the chosen clock LEDs, these three are lit once more alone, for a clean clock reference
  frame. If still no 3 agree, the gyroscope decides
  (only if it ran all the time since the capture, and the picture did not fit far better nearer
  or farther, which the gyroscope cannot see): steady (under 1°, 12 px) means misplaced clock
  LEDs, the look goes on without a new shift; otherwise nothing is merged and the Check step says
  the picture could not be matched to the capture. The details name the clock LEDs, their
  disagreement in px and the gyroscope. Then one frame per LED (group) without waiting
  for the camera: each is held for 3 camera frames (at least 90 ms; several devices: plus their
  spread), and three of those found LEDs blink in turn as a **clock** (frame k lights clock LED
  k mod 3). Every camera frame is read by the clock: one clock LED on (above 70 % of its own
  brightness) and the others off (below 20 %) is a clean frame of that frame; a change of phase
  is the next frame, or the one after if one was never seen cleanly. So the latency of Wi-Fi,
  WLED and camera and its jitter need not be known, and each missed LED costs ~0.1 s instead of
  a round trip (~0.2-0.3 s): 27 LEDs about 3.5 s in all. Of each frame's camera frames the
  cleanest is used; the clock LEDs' glow (as bright as they showed) is taken out, the lit clock
  LED also measures the drift of the view while the look runs. A single LED is its brightest
  spot (3x3 mean, above 6 sigma of the dark noise), refined to the centroid of its core (above
  65 % of the peak within half a spacing), not of its whole glow: a reflection beside the LED,
  on the surface the strip lies on, widens the glow to one side and pulled positions outwards
  (anselm, #6); a glow whose centroid lies a third of a spacing off the core is flagged (kept at
  the core, low confidence, counted in the details); if
  another spot is at least half as bright more than 2 spacings away (a reflection, background
  where the view moved) it is dropped as ambiguous; in a group each LED is looked for in its
  region. Found LEDs must lie near at least one of their nearest found neighbours by index (in
  a coil a found neighbour may itself be wrong; at the spacing there, which is larger where the
  strip runs loose), and between them if both are at most 4 LEDs apart and agree with each other
  (distances to both add up to at most 1.3 times theirs plus half a spacing); they become found
  (filled dots), the rest is interpolated again. Found LEDs that do not fit the strip are looked
  at again too (`SinglePlan.suspects`; anselm's quadrants on his coil, #6): a run of at most 8
  LEDs that jumps away from the strip at both ends (more than 2.5 spacings per LED plus 2) while
  the found LEDs before and after it fit together. Seen alone, they move to where they are ("k
  LEDs that did not fit the strip were looked at again and moved"); not seen alone, they become
  estimated. Loose found LEDs are looked at alone too (on a reflection, the LED itself shows up
  elsewhere; really loose, it stays), but not seen alone they keep their place. Frames the camera never showed cleanly get one second chance (within the
  announced count: dark, clock, one per LED, the end, plus a quarter). In 2D it looks into every
  gap, at most 60 LEDs. It runs right after the capture when "Look again for missed LEDs" is on
  in the experimental detection (the camera is still running and locked, the phone still where
  it was: the best moment, and it costs only ~0.1 s per missed LED), and the Check step offers
  **Look again for missed LEDs** whenever LEDs were missed (also with the experimental detection
  off): the camera starts again and locks its exposure as for the capture. The 3D walk uses it
  too (once 70 % are located, see below). Simulated (`SingleLedLookTest`): a coil of 139 LEDs, 5
  turns with rings 1.5 px apart and the inner rings partly hidden: the capture finds 68 %, the
  coded look below has nothing to do ("no missed LED near found ones": no found LED is far
  enough from every missed one to serve as an anchor, which is why "Look again" did nothing for
  the tester's coiled strip), the single-LED look finds 43 of the 44 it looks for (99.3 % in
  all) in 47 frames, 4.8 s. Untested on real phones.
- **Coded look for missed LEDs** (`RefineMissing`, `RefineMode.CODED`, the earlier "second
  look"; no longer used by the app). Right after the capture (the camera keeps running; "Checking for missed LEDs…",
  then "Looking again for missed LEDs"), the capture is decoded and the LEDs it missed get a
  short code of their own: missed LEDs in gaps of up to 16 between found ones and up to 4
  beyond each found end of a strip (longer gaps are most likely out of sight, e.g. the back of
  a tree), at most 30, shortest gaps first (`RefinePlan`). Frames: those LEDs on, off, and one
  per bit of the Gray code of 1..n: 2 + ceil(log2(n + 1)) frames (6 for 12 LEDs), at twice the
  LED level (partly hidden LEDs show more). Every found LED stays dark, so a dim LED no longer
  drowns in its neighbours' glow, except up to 6 **anchor LEDs** far from the missed ones (at
  least 4 spacings), lit dim blue in every frame: where they show up against where the capture
  found them gives each frame's shift (compensated; that also covers the phone moving between
  the capture and the second look), and if they disagree among themselves by more than 1.5 px
  (the phone turned) or are not where expected, the sequence is taken again once, then given up
  (nothing merged). The first frame waits for the found LEDs to go dark (that shows the strip
  follows and measures the latency); the others wait 1.25 times the slowest latency, and a frame
  that differs from the next is replaced by it. A decoded LED is merged only if it fits between
  its nearest found neighbours by index (the strip prior of the decoder) and does not sit on a
  found LED; the rest are interpolated again. The Check step says "Experimental second look: k
  of the n missed LEDs found", the Details "Refine missing LEDs: looked for n, found k, …".
  It was the second look of the Check step's **Look again for missed LEDs** and of the 3D walk
  until issue #6 (a coiled strip: no anchors far from the missed LEDs, so it had nothing to do);
  both now use the single-LED look above. In the 3D walk the look runs only once at least 70 %
  of the LEDs are located, and then only for missed LEDs that still need work (not seen yet
  first, at most 15, in gaps of up to 16 and up to 4 beyond the ends: at most 23 frames of
  ~0.1 s), announced with the capture's frame count before it starts; it runs before the view is
  analysed (the status animation stays off until then). See `docs/3d-mapping.md`. The colour
  patterns are not used for either look: the LEDs it is for are the dimmest, where chroma noise
  hurts most. The simulation has partly hidden LEDs for it (`VirtualCameraConfig.dimmed`: 8-30 %
  of their light), and strong red / blue room light (`ColorCameraConfig.RED_LIGHT`, `BLUE_LIGHT`).
- **Comparison** (`DetectionComparisonTest`, through the whole runner, all four layouts with
  `SIM_STUDY=1`; 11 of 150 LEDs partly hidden, 3 fully hidden and not counted; time = simulated
  capture incl. the second look, measured with the coded look before the single-LED look; colour
  decoding: how the colour captures ended):

  | condition | mode | found % (min) | wrong % | mean err px | frames | time s | colour decoding |
  |---|---|---|---|---|---|---|---|
  | partly hidden | default | 93.5 (93.2) | 0.0 | 0.10 | 11.0 | 1.8 |  |
  | partly hidden | colour (gray fallback only) | 93.5 (93.2) | 0.0 | 0.14 | 10.0 | 1.7 | colour 3/4, gray 1/4 |
  | partly hidden | colour + 2-channel | 93.5 (93.2) | 0.0 | 0.14 | 10.0 | 1.7 | colour 3/4, gray 1/4 |
  | partly hidden | default + refine | 99.7 (98.6) | 0.0 | 0.10 | 17.0 | 3.3 |  |
  | partly hidden | colour + 2-channel + refine | 99.5 (98.0) | 0.0 | 0.14 | 16.0 | 3.2 | colour 3/4, gray 1/4 |
  | partly hidden + bloom | default | 94.9 (93.2) | 0.2 | 0.20 | 11.8 | 2.1 |  |
  | partly hidden + bloom | colour (gray fallback only) | 94.7 (93.2) | 0.0 | 0.33 | 12.8 | 2.3 | gray 2/4, colour 2/4 |
  | partly hidden + bloom | colour + 2-channel | 94.4 (93.2) | 0.0 | 0.33 | 13.3 | 2.3 | gray 2/4, colour 2/4 |
  | partly hidden + bloom | default + refine | 99.5 (98.6) | 0.2 | 0.21 | 17.8 | 3.6 |  |
  | partly hidden + bloom | colour + 2-channel + refine | 99.3 (97.3) | 0.2 | 0.33 | 19.3 | 3.8 | gray 2/4, colour 2/4 |
  | partly hidden + shake | default | 93.5 (93.2) | 0.0 | 0.10 | 11.0 | 1.8 |  |
  | partly hidden + shake | colour (gray fallback only) | 93.5 (93.2) | 0.0 | 0.15 | 10.0 | 1.7 | colour 3/4, gray 1/4 |
  | partly hidden + shake | colour + 2-channel | 93.5 (93.2) | 0.0 | 0.15 | 10.0 | 1.7 | colour 3/4, gray 1/4 |
  | partly hidden + shake | default + refine | 99.7 (98.6) | 0.0 | 0.11 | 17.0 | 3.3 |  |
  | partly hidden + shake | colour + 2-channel + refine | 99.7 (98.6) | 0.0 | 0.15 | 16.0 | 3.2 | colour 3/4, gray 1/4 |
  | red room light | default | 100.0 (100.0) | 0.0 | 0.13 | 11.0 | 1.8 |  |
  | red room light | colour (gray fallback only) | 100.0 (100.0) | 0.2 | 0.14 | 16.0 | 2.7 | gray 4/4 |
  | red room light | colour + 2-channel | 100.0 (100.0) | 0.2 | 0.17 | 11.5 | 1.9 | 2-ch (red) 3/4, gray 1/4 |
  | red room light | default + refine | 100.0 (100.0) | 0.0 | 0.13 | 11.0 | 1.8 |  |
  | red room light | colour + 2-channel + refine | 100.0 (100.0) | 0.2 | 0.17 | 11.5 | 1.9 | 2-ch (red) 3/4, gray 1/4 |
  | blue room light | default | 100.0 (100.0) | 0.0 | 0.12 | 11.0 | 1.8 |  |
  | blue room light | colour (gray fallback only) | 100.0 (100.0) | 0.0 | 0.12 | 16.0 | 2.7 | gray 4/4 |
  | blue room light | colour + 2-channel | 100.0 (100.0) | 0.0 | 0.17 | 10.8 | 1.8 | 2-ch (blue) 3/4, gray 1/4 |
  | blue room light | default + refine | 100.0 (100.0) | 0.0 | 0.12 | 11.0 | 1.8 |  |
  | blue room light | colour + 2-channel + refine | 100.0 (100.0) | 0.0 | 0.17 | 10.8 | 1.8 | 2-ch (blue) 3/4, gray 1/4 |
  | red light + partly hidden + shake | default | 94.7 (93.9) | 0.0 | 0.15 | 11.0 | 1.8 |  |
  | red light + partly hidden + shake | colour (gray fallback only) | 94.9 (93.9) | 0.0 | 0.15 | 16.0 | 2.7 | gray 4/4 |
  | red light + partly hidden + shake | colour + 2-channel | 94.2 (93.2) | 0.0 | 0.20 | 11.5 | 1.9 | 2-ch (red) 3/4, gray 1/4 |
  | red light + partly hidden + shake | default + refine | 99.5 (98.0) | 0.0 | 0.15 | 17.0 | 3.3 |  |
  | red light + partly hidden + shake | colour + 2-channel + refine | 99.7 (98.6) | 0.0 | 0.20 | 17.5 | 3.5 | 2-ch (red) 3/4, gray 1/4 |

  Default and colour patterns miss the partly hidden LEDs alike (with 8-30 % of their light
  they are lost in the glow their neighbours spill onto them, or too weak against the others);
  the second look finds them for 6 more frames (~1.5 s), also after the view drifted 18-25 px
  since the capture (shake). What it still misses: in the dense S-curve (LEDs 3.8 px apart) one
  or two of three dim LEDs in a row (their light mixes into other codes; the strip-order check
  drops those). Strong red or blue room light: the two-channel stage takes 9-11 frames where
  the colour patterns took 16 (the dense S-curve still falls back to grayscale, as without
  coloured light). In the 3D walk (`Refine3DViewTest`: the demo tree from six sides, 15 % of the
  LEDs partly hidden) a view finds 97.3 % of the LEDs it can see instead of 91.7 %, none
  wrong, for 6-7 more frames per view (14 -> 20.5; it looks for 9-21 LEDs per view, most of
  them behind the tree, and finds 2-6).
  Images (default left, everything experimental right; green found, cyan found by the second
  look, red circle missed, magenta wrong): `app/build/effects3d/detection-*.png` (not
  committed). Untested on real phones: real exposure, LED spectra and room lights may need
  other limits.
- Result: `LedMap` with normalized x/y per LED, a confidence and an `estimated` flag, stored as
  JSON in the app's files (`ledmaps/<room key>.json`), with the reference photo as a small
  grayscale JPEG in `photos/<room key>.jpg` (older versions kept it in `ledmaps/`; it is moved at
  start). Android's own backup and device transfer leave `photos/` out
  (`res/xml/data_extraction_rules.xml`, `full_backup_content.xml`); **Export backup…** keeps the
  photos, as `ledmaps/<room key>.jpg` in the ZIP as before.

`calibration/sim/VirtualCamera` renders what a camera would see of the simulated strip
(perspective, textured background with a window and a lamp, LED glow and bloom, noise,
occlusion, hand shake, latency) and `SimulatedMotion` moves it (shift, roll, motion blur) while
feeding a simulated gyroscope. The background is rendered once and sampled per frame; the demo
uses a cheaper, lock-free sensor noise and its preview reuses the capture's frames, so the demo
capture does not compete with itself for the CPU. The unit tests run the whole pipeline against it, and in demo
mode the calibration screen uses it instead of the real camera (long-press the stability
indicator to shake it).

## 3D calibration

For strips that are not flat (a tree, a shelf corner): "3D calibration" on the device screen,
or "3D map" in the map screen's menu. Walk around the setup with the phone; between captures
**the strip shows where work is left**: red blinking = not seen yet, amber pulsing = seen from
one angle only, dim green = located. When the phone is steady for a second at a new spot
(at least 15° from earlier views) with at least 3 blinking/pulsing LEDs in view, a short
countdown runs and the view is captured by itself (toggle "Auto-capture", or "Capture now").
The camera keeps running; the next spot can be chosen while the view is analysed. After a
capture the next one waits until the phone has moved to a new spot. The X in the capture
progress ring cancels a running capture (no view is added). Finish when
everything is located (or "Finish anyway"), check the 3D model (drag to orbit, pinch to zoom)
and save. In demo mode a virtual camera walks around a simulated tree: drag around the ring
under the preview. Details: `docs/3d-mapping.md`, "As built: phase 2a".

**Several strips** (a room): the walk covers the whole room with one map; a view need not show
all strips, it only has to share LEDs with views before it, so walk from one strip to the next
with both in the picture for a few views. If a strip moved, "Redo <strip>" on the 3D map screen
forgets where it was seen and continues the walk: capture it from a few angles, with a
neighbouring strip in view. See `docs/3d-mapping.md`, "Several strips".

## Map screen

Once a map is saved, the device's main screen is the map: every LED at its calibrated position
over the dimmed calibration photo (toggle "Photo"), drawn in its current colour with a glow;
off LEDs are dark grey, LEDs the camera did not see are rings. Two fingers zoom and pan ("Fit"
resets).

- Tools: **Brush** (drag; paints all LEDs within the stroke radius of the finger), **Tap**
  (toggle the nearest LED) and **Light** (live touch: LEDs near the finger glow with a soft falloff
  and fade out over 0.5 s behind it; nothing is painted).
- **Size** (Brush and Light): the stroke radius as 0.5x to 6x the median LED spacing (log-scale
  slider; defaults 1.5x for Brush, 2.2x for Light, each saved per device). When zoomed far out a
  fingertip minimum applies, which scales with the size. While the slider moves, a circle in the
  middle of the map shows the size.
- Colours: the default colours (warm white, white, red, orange, yellow, green, cyan, blue, purple,
  pink; see "Colours on the strip"), the last custom colours, **+** for any colour (hue,
  saturation and brightness sliders or a hex code) and the eraser. The same row picks the colour of
  the single-colour effects and of path points. **Brightness** scales what is sent (the slider is
  squared, so low levels are usable).
- **Fill all**, **Clear all**, **Recalibrate**. The overflow menu runs the test patterns (the map
  shows their live colours; "Stop" returns to the painting), hands the strip back to WLED (the
  map then shows the LEDs unlit, as WLED's own effect is on them, until you paint or start an
  effect again; the painting is kept), switches power, and opens the device & test screen.
- Every change is streamed over DDP (at most ~60 fps, with keep-alive). The painted state and the
  screen's settings are saved per room (`paint/<room key>.json`; one strip on its own:
  `paint/<room key>~<device>.json`) and sent again on the next connect (if anything is lit).

### 3D view

With a 3D map the map screen has a **2D | 3D** switch over the map (the 3D view is the default;
the choice is saved). A room with only a 3D map (no 2D calibration) opens the map screen too: its
2D view is the 3D map seen from the front.

- The model: LEDs depth-sorted, nearer ones bigger and brighter, guessed (unseen) ones as rings,
  a floor ring with a small amber arrow on the room's **front**.
- **Two fingers** turn the model (drag) and zoom (pinch); **double tap** goes back to the front
  view ("Front view" chip too). The **View** tool makes one finger turn it.
- **Set as front**: turn the model until you look at it from where you usually stand, tap
  "Set as front". Saved with the room's 3D map; default: the direction of the first 3D view.
  Effects use it for left/right/front/back, and the 2D view of a 3D-only room is drawn from it.
- **Brush**, **Reach: Visible** (default): paints what you see under the finger. A disc on screen
  shows the brush (its radius is the size in cm at the model's centre, at least a fingertip);
  of the LEDs inside it, the one nearest to you sets the front, and only LEDs within the brush
  radius (at least two LED spacings, at most 10 cm) behind that front are painted. So the far side of a tree or
  a strip behind the front one stays as it is, while a strip that curves away at the front is
  painted. Turn the model to paint the other side. **Reach: Through** paints a **sphere** in
  space around the picked LED instead (also strips behind within the radius; a translucent
  sphere shows it). The choice is saved. The size slider shows the radius in cm (twice the LED
  spacing per step: default 10 cm).
- **Light** uses the visible rule too: the LEDs you see under the finger glow (softer towards
  the disc's edge) and fade out. **Tap** toggles the picked LED.
- Painting is the same state in both views (one painting per room) and stops a running effect,
  as in 2D.

The logic is plain Kotlin in `map/` and unit-tested: `MapGeometry` (nearest LED, LEDs within a
radius or along a finger move, ranges), `Viewport` (map <-> screen with fit, letterboxing, zoom,
pan), `StrokeSize` (stroke radius), `LightTrail` (fade), `MapPainter` (the tools, blending, brightness) and `PaintSession`
(streams the painter to the `LedOutput` and animates the trail). `DeviceViewModel` holds them.
For 3D: `MapGeometry3D` (positions in metres, the room frame with its front, sphere selection,
front projection), `OrbitCamera` and `Projection3D` (the 3D view's projection, depth order and
touch picking; the Compose view and the JVM test renderer share them).

## Effects in space

The room screen has the tabs **Paint | Effects | Scenes | Setup**. In **Effects** the map stays
pinned at the top (a fixed share of the height), and one scrolling column under it holds the
effect carousel, the effect's name with Reset, Speed and Size (Path: its path tools), then all of
the effect's settings (Look, Motion, Music; the music's "Advanced" folded), so every change shows
on the map right away, and "Save scene" at the end. A section without controls for the effect is
left out (`ui/map/EffectSettingsLayout`). No help texts between the controls: a tap on the
effect's name (or its info icon) shows its description and the tips that apply. Folding
"Advanced" switches the beat test off. There is no settings sheet and no nested scrolling (a
sheet around its own scrolling column bounced on flings, issue #7). Effects use where the LEDs physically are, not
the wiring order: each LED's position is normalized to the strip's bounding box (aspect ratio
kept, longer side 0..1), so an effect spans the strip whatever its shape.

With a 3D map, the **2D | 3D** switch over the map decides where every effect runs: in 3D at
the LEDs' real positions in the room frame (up along gravity, left/right/front/back from the
room's front), normalized to the room's bounding box, with real sizes where it matters; in 2D on
the 2D map (a 3D-only room: the 3D map seen from the front). This holds for all effects, a scene's
crossfade (both effects) and the effect chosen after switching; the switch takes effect between
two frames (`EffectPlayer.view3D`, `EffectSpace.forView`, tested in `ViewModeTest`). A direction
set in space is seen from the front in 2D (see below); a flat direction in 3D is that direction
on the front view.
Without a 3D map the effects run on the 2D map.

- **Sweep**: bands of light move along a direction. **Waves** 1 = a single band crosses the shape,
  then the next (with an optional **Trail** glowing behind it); more = a train of waves (about
  that many crests along the room), the **Width** sets how sharp the crests are (at full width
  they merge into a smooth wave). One colour or a palette. Direction: drag on the 2D map, or with
  a 3D map pick **Up / Down / Left / Right / To front / To back** or swipe on the 3D view ("Flat"
  goes back to the 2D direction). Sweep up with a trail is the former *Rise*, several waves the
  former *Wave*.
- **Ripple**: rings spread from an origin and repeat; a tap moves the origin and fires a ring
  there (rings overlap and add up). With a 3D map they are spherical shells in the room (the
  former *Sphere*), and a tap on an LED (2D or 3D view) moves the centre there; "Room centre"
  puts it back.
- **Rainbow**: colour follows the position along a direction and scrolls (palette, scale,
  speed); a direction in space like Sweep.
- **Breathe**: a disc (with a 3D map: a ball) of light breathes out from an origin and back.
- **Plasma**: smooth noise flowing over the shape; with a 3D map 3D noise drifting through the
  room (the former *Nebula*).
- **Chase**: the classic light running along the strip index, for comparison.
- **Path**: a light travels along a path you draw (below).
- **Spin** (a lighthouse beam turns around a vertical axis, clockwise or counter-clockwise seen
  from above, with an afterglow; tap an LED to move the axis), **Rain** (drops fall at 1.6 m/s
  through vertical columns; size = column width, 5-25 cm) and **Fire** (flames rise from the
  lowest LEDs; size = how high they reach, 0.25-2 m). On a 2D map (no 3D map, or the 2D view)
  the map is seen as a wall in front of you, up being up on the map, sizes from the LED spacing
  (30 LEDs/m): Spin's beam turns in the plane of the map around the 2D origin (clockwise as seen
  on the map), Rain falls down the map in columns side by side, Fire is the fire seen from the
  side, burning up the map from its lowest LEDs. A direction set in space (Sweep, Rainbow,
  Spectrum) is seen from the front on the 2D map (Up = up the map); straight to the front or back
  it has none there, so the map's own angle is used (`Effects2DTest`).

Settings saved by older versions are converted: Wave and Rise become Sweep, Sphere becomes
Ripple, Nebula becomes Plasma, with the same look (`EffectMigration`, compared frame by frame with
the old effects in `EffectMigrationTest`). If both the old effect and the one it merged into had
settings, the ones in use win and the others are kept as a preset ("Wave (before the merge)").

In the 3D view a drag turns the model in effects mode; a tap on an LED moves the origin of
Ripple / Breathe / Spin there. **Directions in space** (Sweep, Rainbow): a one-finger swipe on
the 3D view sets the direction in the room (the screen direction of the swipe, as seen from the
current angle; two fingers turn the model). An arrow shows it, and a plane perpendicular to it
sweeps through the room.

### Path

A light runs along a smooth curve through points you set, with a colour and a speed at each
point (keyframes), in 2D and in 3D, across all strips of the room.

- **Edit path** (Path effect selected): tap an LED to add a point on it, or empty space for a
  **free point** (in the 3D view: in space, on the plane parallel to the screen through the
  selected point, so a path can leave the strips, run out of view and come back); drag a point
  to move it (onto an LED: it snaps there; elsewhere: free, at its depth; turn the model and drag
  again, or "Farther / Nearer", to change the depth); tap a point to select it; long press (or
  "Delete point") removes it. In the 3D view a drag elsewhere turns the model. The curve is drawn
  over the map with numbered points in their colours.
- The curve is a centripetal Catmull-Rom spline through the points (no loops or overshoot at
  uneven spacing); **Closed** joins the last point to the first.
- **Selected point**: its colour (swatches or a hue slider), its speed (0.1-3 m/s) and its width
  (how far from the curve LEDs light there, 2-50 cm; interpolated along the path like the speed). Between
  points the colour is mixed in OKLab (even brightness, no grey middle) and the speed changes
  linearly along the curve; the travel time follows from that speed profile.
- **Loop / Ping-pong / Once** (a tap on the map runs it again), **Speed** (multiplies all point
  speeds), **Head** (3-30 cm), **Tail** (5 cm - 2 m), **Width** (scales all point widths). Each LED takes the keyframe colour of its place on the path, so the tail keeps
  the colours the head passed.
- In 3D the curve runs through space (LED positions and free points); with free 2D points it runs
  on the 2D map. Speeds are in m/s (2D maps: from the LED spacing, 30 LEDs/m).
- A room can have several named paths (menu on the path's name: new, rename, delete). They are
  saved per room; points on LEDs remember the device and its LED number, so they follow when
  strips are reordered (points of a strip that is not in the view are left out).

### Presets and playlist

- **Save as preset** (top of the effects panel): the selected effect with all its settings
  (palette or colour, speed, size, waves, trail, direction, origin or axis, the path), named.
  Presets are per room and listed as chips: tap one to play it. **Edit…** renames, overwrites
  ("Save current effect here") or deletes them.
- **Recalibration-proof**: positions are not stored as coordinates only but relative to the LEDs
  near them (about ten LEDs by device and LED number: the nearest ones and the nearest in each
  direction, `rooms/Anchors`). After a new calibration the app fits the turn, scale and shift
  that takes those LEDs from their old to their new positions (weighted towards the nearest) and
  puts the point there: with the strips where they were it comes back to the same place (tested:
  within 4 cm in 3D, a few px on a turned 2D map), and a strip that was moved carries its points
  along. This holds for Ripple / Breathe origins, the Spin axis, free path points and the 2D
  direction (turned with the map); 3D directions are relative to the room's up and front, which a
  recalibration keeps. The current effect settings and the paths follow a recalibration the same
  way. A Path preset references its path and keeps a copy, so it plays even if the path was
  deleted since.
- **Playlist** (Edit… › Playlist): presets in order (▲ ▼ to move, ✕ to remove), each for its time
  (10 s to 30 min, default 1 min), optionally **shuffled** (every preset once per round, no repeat
  across rounds), with a **transition** of 1, 3 (default) or 5 s crossfade (both effects keep
  running while their colours blend) or a **hard cut**; a playlist stored with the old default
  (1.5 s) gets the new one, a value the user chose stays. With music on it can switch **every 4,
  8, 16 or 32 bars** (on the bar) instead of by time (falls back to the durations while no beat
  is found). "▶ Playlist" starts it; the panel shows what plays and when the next starts, with
  **Hold** (stay on this preset: its time stands still; tap again or Next to go on), **Next**
  and **Stop**.
- The playlist keeps playing in the background and with the screen off (see "In the background"),
  with Hold/Resume and Next in the notification. On Android 13+ the app asks for the notification
  permission when the playlist starts (it plays without it too). One thing at a time drives the
  LEDs: painting, a test pattern, choosing an effect or a preset by hand, calibration and leaving
  the room stop the playlist.
- Stored in `presets/<room key>.json` (`data/PresetRepository`); the logic is plain Kotlin and
  tested: `rooms/Presets` (capture, resolve), `rooms/Anchors`, `playlist/PlaylistRunner` (order,
  shuffle, timing, hold), the crossfade in `EffectPlayer`. A preset keeps the effect's music
  reactions too (`EffectParams.modulations`).

### Save on WLED (GIF)

**Save on WLED** (top of the effects panel) renders the selected effect as a GIF, uploads it to the
WLED and saves a preset that plays it with WLED's own **Image** effect: without the phone, without
custom firmware, and without music. Code: `export/`.

- **Only for a single WLED on an ESP32 with WLED 16 or newer** (any ESP32 kind: the stock builds have
  the GIF decoder for all of them; the ESP8266 has none). Whether the firmware really has the effect is
  asked before anything is written. Not for rooms with several WLEDs, USB or Spectrum.
- **Length**: the measured size of the encoded frames against the free space (`/json/info` `fs`), less a
  reserve of at least 40 kB so that WLED can still rewrite its presets and settings. An animation that
  repeats is exactly one round (at most 120 s, 10 to 25 frames a second); others are as long as fits, up to
  120 s, and their end fades into their start. With 4 MB flash and the effects' defaults
  (`GifMeasureTest`): 100 LEDs reach the 120 s, 500 LEDs 80 to 120 s, a 57 x 69 matrix 22 to 86 s.
- **Colours**: up to 255, chosen from the ones the animation shows (`GifQuantizer`), per frame where one
  palette is visibly off; no dithering. The values are gamma-encoded so that WLED's own gamma brings
  back the live look (`GifColors`).
- **No questions**: a tap starts at once; the dialog only shows the progress and the result. The preset is
  named "Raumlicht" and the next export replaces it; to keep an animation, rename its preset in the WLED
  UI. It always becomes the start preset (`bootps` in `psave`), also in place of one of the user's, which
  stays as a preset and is named in the result.
- **Nothing of the user's is overwritten**: files are named `raumlicht-*.gif`, and only presets showing such
  a file count as ours. Only ours named "Raumlicht" is replaced (`WledGifInstaller.Plan.target`), else a free
  preset number is used. A renamed animation is never replaced, not even for space: the export then says
  that there is not enough space, or no free preset. The presets are read
  again right before saving, so a number taken while rendering is not overwritten. A failed or cancelled
  upload is removed; once WLED was asked to save the preset, the file stays. If the old and the new animation
  do not both fit, the old one is deleted first (an error then says so).
- The encoder (`GifEncoder`) stays within the limits of WLED's decoder (AnimatedGIF 1.4.7, no frame
  buffer): rows of at most 160 pixels on a strip and 200 on a matrix, disposal 1.

### In the background

Whatever streams to the LEDs keeps going when the app goes to the background, the screen locks
or you leave the app with **back**: an effect, a playlist, or a painting with something lit. A
foreground service (`playlist/PlaybackService`, type connectedDevice, plus microphone while the
music reaction listens) shows the notification "Raumlicht: <preset, effect or Painting>" with
**Stop** (and, for a playlist, Hold/Resume and Next) and holds a partial wake lock; the output
keeps its Wi-Fi lock and DDP keep-alive. **Stop** ends the output and hands the strips back to
WLED (its own effect again); without the app on screen it also closes the room.

- **Stops by itself without a connection** (Settings › In the background › "Stop automatically
  without a connection", on by default): when for 10 minutes (`AutoStop.LIMIT_MILLIS`) none of
  the room's WLED devices could be reached while the app was not on screen, the service stops:
  the output ends, the wake and Wi-Fi locks go, the notification goes, and a small ordinary
  notification "Raumlicht stopped: 10 min without a connection to WLED" opens the app when
  tapped. Opening the app plays what played again (a playlist as its current effect): the room
  if it is still open, else when it is opened, as always. "Reachable" is what the app already
  knows, nothing is asked extra: a device is reachable if its last WLED poll (every 4 s)
  answered and its stream does not back off (`DdpOutput` / `SerialLedOutput.backingOff`), or if
  it is on a USB cable whose link is ready (plugged in, WLED found). Any one device reachable
  resets the timer; while the app is visible the timer does not run and it starts when the app
  goes to the background. A stopped room has no service and no timer. The log says when the
  timer starts, resets and fires, with each device's state. Code: `playlist/AutoStop` (tested
  with a virtual clock in `AutoStopTest`).
- The open room, its output and the render loop live in the process, not in the activity
  (`AppScope`: the `DeviceViewModel` has a process-scoped owner), so finishing the activity does
  not stop them while the service keeps the process alive. Opening the app again (or tapping the
  notification) shows the room as it is.
- **Back** on the map goes to the rooms list and the room keeps playing (a "Playing" bar there
  has Open and Stop); with nothing streaming, back closes the room as before. "Close room" in
  the menu always closes it.
- The service starts when something starts streaming, which is always from the app in the
  foreground; Android 12+ does not allow starting it from the background, and Android 14+ allows
  the microphone type only from the foreground, so the activity starts it again whenever it comes
  to the front (`MainActivity.onResume`). Turning music on in the app (foreground) adds the
  microphone type; the mic then keeps hearing with the screen off.

### Music ("React to music")

The switch in the effects panel lets the effects follow the music, heard through the phone's
microphone. The app asks for the microphone permission when it is first turned on (and says why:
nothing is recorded, stored or sent). The mic is on only while an effect plays with the switch on
(a red dot and "Mic · 124 BPM" show it); it stops when the switch is off, the effect stops or
painting starts. While the effect keeps playing in the background it keeps listening (the
service also declares the microphone type, which Android 14 allows when started from the app;
see "In the background").

- **Beats as they are heard** (`music/BeatDetector`): every hop (256 samples, 5.3 ms at 48 kHz)
  a short 512-point spectrum of the newest samples. Its low band (kick drums, up to 90 Hz; also
  from the long spectrum, steadier for soft kicks) counts when its level jumps (18 dB against
  10-25 ms before), stands out above its median by more than it usually varies and is near its
  peak of the last 1.3 s; the mids (the click of a kick) count by their spectral flux above
  median + MADs. All relative, so the volume does not matter. The onset strength (0..1) triggers
  on its rising edge above an adaptive threshold (median + 8 MAD of the last 0.3 s, at least 0.4
  of the recent strongest onset), at most every 0.1 s. No tempo needed: the **first kick** lights
  up, 3-7 ms after it starts (plus the next frame, ≤ 20 ms). The parameters are tuned by random
  search on synthetic tracks (`BeatDetectionTest`). These triggers drive the beats only until the
  tempo is found (on real music through a phone at a party they catch about half the beats).
- **What else it hears** (`music/MusicAnalyzer`, plain Kotlin): 1024-point FFT every hop;
  level, bass (40-150 Hz), highs and 16 spectrum bands, each with an auto-gain (a reference that
  jumps to peaks and sinks 2 dB/s), so a quiet room and a party both use the full range.
- **Tempo and beat clock** (`music/BeatTracker`), which do not need each kick to be heard:
  - Onset strength: the energy in 24 log-spaced bands (40 Hz-11 kHz), each against its own
    3 s average (adaptive whitening: volume, the phone's gain control and the colour of speaker
    and microphone drop out), ln(e / mean + 2), its rise over 2 hops, averaged over the bands.
    A crowd's steady noise barely rises, the beat rises in many bands at once.
  - Tempo (60-190 BPM) every 0.25 s: autocorrelation of the last 8 s, plus half of it at twice
    the lag, with a log-Gaussian preference around 120 BPM against octave errors, smoothed over
    ~1 s and refined to a tenth of a hop with a comb. Hysteresis: the clock keeps its tempo while
    it scores at least 60 % of the best; another tempo takes over after holding 2 s (an octave
    jump, e.g. 65 ↔ 130, 6 s).
  - Phase: a comb over the last 8 beats of the onset strength **below 4 kHz** (hi-hats often play
    on the off-beats; kicks and snares on the beats), its best offset is the last beat; a
    phase-locked loop moves the clock towards it, so it runs on through missed kicks, noise,
    breaks and quiet parts and re-syncs when the measured beat stays elsewhere for 3 s.
  - Lock: once the measured beats agree with the clock (consistency > 0.6 over ~1.5 s) for 1 s,
    typically 5 s after the music starts; it stays locked until they disagree for 8 s or a
    second of silence (below -56 dBFS). Confidence (0..1) = consistency × periodicity.
  - Bars: 4 beats; the first is where bass minus mids is strongest.
- **On the beat** (`music/MusicReactor`): until the clock locks, a beat fires on each trigger, at
  the next frame. Once it is locked, the beats come from the clock only (steady, on time:
  predicted, not heard), and Tempo reactions follow its phase. Under the switch, "Advanced: beat
  sync" has a **latency** (default 0, up to 300 ms) that makes the clock's beats come that much
  earlier (for a slow Wi-Fi or strip), and a **beat test**: the LEDs flash white on every beat.
- **Status**: "Mic · listening…" until the tempo is found, then "Mic · 129 BPM" with five dots
  and "sure / fairly sure / unsure" for the clock's confidence.
- **Reactions per effect**, several at once, each with its intensity (or rate), stored in the
  effect's settings and its presets (until changed, each effect has sensible defaults):
  - **Beat**: Ripple fires a shell from its centre (and drops its timed ones), Sweep a band, Path
    starts its light; Chase, Spin, Rainbow and Sweep's wave train move in steps on the beat. Every
    beat, every 2 beats or once per bar.
  - **Tempo**: the effect's round (a Spin turn, a Breathe in and out, a Sweep pass, a ring, a
    Rainbow cycle, the path) takes a bar, 2 beats, a beat, half or a quarter of a beat ("1 round
    per bar" … "4 per beat") and is pulled into phase with the beat count (a Spin turn starts on
    the bar, a Breathe on the beat); effects without a round (Plasma, Rain, …) run at BPM/120
    times their speed. Defaults: Spin and Rainbow per bar, Breathe per 2 beats. (Tempo amounts
    saved before 0.1.103 now mean a faster rate: the scale used to go from 2 bars to 1 beat.)
  - **Bass → light / size** (fast attack, ~0.2 s decay), **Volume → light / size**.
  - **Highs → sparkle**: single LEDs flash white with the hi-hats.
  - **Palette per bar**: the next palette every 1, 2 or 4 bars.
- **Spectrum** (new effect): the 16 bands from bass to highs along a direction (3D: up, bass at the
  bottom; 2D: the angle, or along the strip), each as bright as it is loud with its held peak
  glowing; or **bars**: each band's level is a height (lay the bands out sideways for a classic
  analyser). Without music a slow idle wave.
- **Demo**: the demo rooms offer a **demo beat** (synthetic, 124 BPM: kick, snare, swung-free
  hi-hats, off-beat bass and a pad; generated, not a recording, and not audible) instead of the
  microphone, so all of this can be tried without a party; real rooms use the microphone.
- Tests (`music/`): beat triggers on synthetic tracks (`TestTracks`: kick, snare, hats, bass,
  stabs, noise, tempo and volume curves; a trigger counts within -20/+50 ms of a kick): the first
  kick at 90/124/150 BPM triggers within 2.7 ms, all kicks found; a soft, clickless kick 100 %
  (mean 11 ms late); a fade -30 → 0 → -30 dB 98 %; jumps between 0 and -24 dB 78 % (after a drop,
  kicks are missed until the old peak is 1.3 s past); dense music (16th hats, bass line, stabs)
  93 % with 2 false; tempo changes 120 → 140 → 96 BPM 95 %; noise as loud as the beat 85 %, twice
  as loud 68 %; silence and room noise never trigger, loud white noise 4 and a strong rumble 8
  times in 20 s. Known weakness: half-time with a loud snare against a soft kick also triggers on
  the snare. `BeatDetectionImagesTest` plots onset strength, threshold, kicks and triggers on a
  track of varying volume (`app/build/effects3d/beat-detection.png`). Beat tracking (the clock) on
  synthetic beats at 90, 124 and 150 BPM, with noise, swing, a quiet room, a tempo change, a
  breakdown and silence: after lock-in its beats are 0.1-1.6 ms off on average. **Real music**
  (`RealMusicTest`, skipped unless `RAUMLICHT_TEST_AUDIO` points to a folder of WAVs with reference
  beats from madmom, kept outside the repository): 5 tracks (techno, electro house, hip-hop, pop
  with vocals, rock), each clean and as a phone at a party hears them (small speaker, room
  reverb, phone gain control; crowd noise — pink noise, babble, claps — at 20/10/5/0 dB SNR;
  "party": 10 dB, ±20 dB volume changes and clipping), streamed through analyzer and reactor
  as in the app. Mean over the tracks at the "party", before → after this rework: beat F-measure
  (±70 ms) 0.45 → 0.92, correct BPM shown 6 % → 92 % of the time, nothing shown 94 % → 5 %; the
  tester's techno track: F 0.56 → 0.94, BPM 30 % → 98 %, at 0 dB SNR still F 0.93. Plots per
  track and variant: `app/build/effects3d/real-music-*.png`, the table in `real-music.txt`.
  Through the whole
  chain at 50 fps every beat shows at the first frame after it was heard (first beat included;
  one or two may be missed before the tempo locks). The analysis takes ~1 % of real time on a
  desktop JVM and allocates nothing per block. `MusicImagesTest` draws
  `app/build/effects3d/music-reaction.png`: Ripple and Spectrum over 2 bars of the demo beat.

Palettes: rainbow, warm, ocean, fire, neon, and **your own**: "+ Palette" under the palettes makes
one from 2 to 5 colours (each picked like a single colour), spread evenly and blended in OKLab
(even perceived brightness; opposite hues such as orange and cyan meet in a soft grey), cyclic
like the built-in ones; "Edit" or a **long press** on its chip changes or deletes it, a long press
on a built-in palette makes an editable copy ("<name> (mine)"). A long press on one of the recent
custom colours (in every colour row) edits it in place or deletes it; on a default colour it
offers "Duplicate & edit". They are app-wide (`files/colors.json`, `data/ColorRepository`, with the recent
custom colours) and offered in every effect with a palette; an effect and a preset keep a copy
(`EffectParams.custom`), so a preset plays as saved even after its palette was edited or deleted
(editing a palette updates the room's current effect settings that use it). "Palette per bar"
steps from a custom palette through the built-in ones. Dragging on the map sets the direction (an arrow
shows it) or moves the origin; sliders do the same. Brightness is shared with painting. Switching
back to Paint stops the effect and shows the painted state again; a test pattern from the menu
pauses it ("Stop" resumes). The mode, the selected effect and each effect's parameters are saved
per device, and an effect that was running is resumed on the next connect.

`effects/` is plain Kotlin and unit-tested: `EffectSpace` (normalization, 2D and 3D), the effects
(`Effect.render(t, space, params, out)`, no allocation per frame), `EffectPalette`, and
`EffectPlayer`, which renders at 50 fps on a coroutine into the `LedOutput` (whose frame cap and
keep-alive do the rest). Effect time runs at 0.25x to 4x real time, so changing the speed does not
make the effect jump. `Effects3DBenchmarkTest` renders every effect on 2000 LEDs: 0.005-0.15 ms
per frame on a desktop JVM, no allocation per frame; `Effects3DImagesTest` draws contact sheets of
every effect over the 3D test scenes and the 3D paint view into `app/build/effects3d/`, and
`PathAndSweepImagesTest` the 3D Sweep, the Path effect and Visible vs Through painting,
`MergedEffectsImagesTest` the merged effects (`merged-effects.png`) and a crossfade between two
presets (`crossfade.png`).
`PathCurve` (curve, arc length, nearest point), `PathTiming` (speed profile and travel time),
`OkLab` and `PathEffect` / `PathTrack` (per-LED place on the path, precomputed) are in
`effects/`; the stored paths (`rooms/LightPaths`, `data/PathRepository`) in `rooms/` and `data/`.

**Demo:** the **3D room** on the start screen (a tree, a helix and a shelf corner, simulated)
comes with a ready-made 3D map, so the 3D view, the 3D effects and 3D painting can be tried
without a strip; "3D map › Add views" walks it with the virtual camera as usual. Every demo room
comes with an example path for the Path effect ("Up the tree": a spiral up the tree, slowing down
at the top, then fast out to a free point behind the room and back to the shelf, four colours; the
2D demos: along the strips with a fast detour beside them), with example presets (3D room:
Sunrise, Ocean waves, Shells from the tree top, Nebula, Campfire, Lighthouse, Spectrum and the
path; 2D demos: Amber sweep, Ocean waves, Ripples, Plasma, Spectrum and the path) and a playlist of five of them,
20 s each, to try presets and the playlist without a strip.

## Colours on the strip

A screen shows sRGB: the light of a pixel is about (value/255)^2.2, so half the value looks half
as bright. A WS2812 drives each LED with the value as a duty cycle, so its light is linear in the
value, and WLED's realtime mode passes our DDP values on unchanged (its gamma setting is off for
realtime data by default). Sent as they are, mid values are far too bright on the strip: that is
why (tester's report, 0.1.90) the old swatches looked like "warm white, warm white, yellow
(orange on screen), red, …, cold white": the effect default 0xFFB547 and warm white 0xFFB060 both
have a strong green and blue part that washes out to white, amber 0xFF8C10 has 55 % green and
shows yellow, and the violet and blue were weak against the bright whites.

- **Colour correction** (`effects/StripColor`, on by default, "LED colour correction" in the map
  menu): painting and effects decode each channel from sRGB to linear light before sending
  (brightness then scales the light, the slider squared as before). The strip then looks
  roughly like the screen: orange stays orange, pale colours stay pale but not white. The map
  and previews keep showing the screen colours. Not corrected: the LEDs' own primaries (a WS2812
  red is deeper, its green bluer) and its bluish white; dark values lose some steps at 8 bits.
  Calibration patterns, test patterns and blinking are sent raw.
- **Default colours** (`effects/LedColors`): warm white 0xFFD49A (sent as about 255, 168, 83),
  white, red, orange 0xFF8000, yellow 0xFFD200, green 0x00FF30, cyan 0x00E5FF, blue 0x0040FF,
  purple 0x8A00FF and pink 0xFF1493: one warm and one cold white and eight saturated hues around
  the circle, every colour except the whites with one channel at 0 (so nothing washes out). The
  default colour of single-colour effects and new path points is the warm white; settings saved
  with the old default get the new one.
- `ColorImagesTest` draws `app/build/effects3d/colors-strip-vs-screen.png`: the old swatches,
  the new ones and every palette on screen, on the strip as sent before (raw) and corrected.

## USB cable

An ESP with WLED can also hang on a **USB cable at the phone** (USB-C or an OTG adapter), next to
or instead of the network. The finder has a row **USB**: an ESP plugged in shows up there by
itself (no search; "Plug the ESP in with a USB cable" while there is none), with Blink and Add.
Android asks once whether Raumlicht may open it ("Always" remembers it), or the row has
"Allow". A room can mix USB and network devices; a device found on both is one device (its
MAC), and "Use over USB" / "Use over network" switch it.

- **Chips** (`res/xml/device_filter.xml`, library
  [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android), MIT): CH340/CH341,
  CH9102/CH343, CP210x, FTDI, PL2303 and Espressif's native USB (VID 303a: ESP32-S2/S3 CDC,
  ESP32-C3/C6/S3 USB-Serial/JTAG).
- **Protocol** (WLED's `wled00/wled_serial.cpp`): `v` answers "WLED <build>"; the app tries
  115200 baud for 6 s (the cable powers the ESP, it may be booting), then every other rate
  (WLED keeps a switched rate until it restarts). Name, LED count, version and MAC come from the
  serial JSON API (`{"v":true}` answers `{"state":…,"info":…}`; WLED discards one byte after the
  JSON, so a newline follows it). Then the rate is switched (`0xB0`..`0xB7`) to the smallest of
  230400, 460800, 921600 that carries the LEDs at 50 fps (frame = 6 + 3·N bytes, 10 bits a
  byte: 139 LEDs need 230400), checked with `v`; if WLED's answers do not come through it is asked
  back to 115200 and the next lower rate is tried. Native USB has no baud rate: nothing switched.
- **Output**: `usb/SerialLedOutput`, Adalight (not TPM2: WLED computes its LED count wrongly for
  many lengths), like `DdpOutput`: newest frame only, never faster than the cable carries it,
  keep-alive every second, the same back-off while the device does not answer. RGB only; WLED's
  auto-white makes the white of RGBW strips. A frame is written whole, in as many USB writes as
  WLED needs (native USB goes at WLED's pace: it reads between LED updates); one it does not take
  within a second is dropped ("USB: busy" / "took only n of m bytes"), not a lost connection, and
  the rest of a frame cut off that way goes out before anything else, so a `v`, a JSON command or
  the next frame never lands inside a frame. `awaitSent()` returns once the last frame is
  written: the calibration takes a pattern's "shown" time after it, not when it handed it over.
- **Every frame confirmed**: native USB has no flow control towards WLED. The ESP32-C3/S3
  USB-Serial/JTAG driver (Arduino core 2.0.x, which WLED 16 builds with) puts every USB packet
  into a 256-byte queue and drops what does not fit, and WLED empties it only when its loop
  gets to `handleSerial()`. A lost byte puts WLED's Adalight parser out of step: pixels shifted,
  and the next frame's header read as pixels (mixed patterns, a calibration that thinks the
  strip stopped). So frames go in chunks of 192 bytes with 3 ms pauses, and a `v` follows every
  frame: WLED answers it only at a frame header, so the answer says the frame arrived whole and
  was shown. No answer: the frame's length in zeros (they finish a broken frame; at a header
  WLED ignores them), `v` again, and the frame once more. The details count frames confirmed,
  unconfirmed and resynced.
- **Reading all the time**: the port is read in the background (`usb/InputPump`), like a
  terminal does, so WLED's answers never pile up on the ESP (newer Arduino cores also count the
  port as open only while the host polls it).
- **Status**: while frames go through (the last one within 2 s) nothing is asked: the last
  reply, with `live` from our own frames (WLED leaves realtime mode 2.5 s after the last one; a
  remembered reply's `live` is from when it came). Otherwise the JSON reply (2-4 KB, the stream pauses meanwhile) at most every
  10 s, `v` in between. Unplugged (Android's detach broadcast) = offline at once (the room goes
  on, the stream backs off); plugged in again it is found again and the stream resumes. A failed
  transfer alone is not a loss; three in a row, or three unanswered requests (WLED restarted):
  found again by itself.
- **Which USB port**: ESP8266 and the classic ESP32 talk through their USB-UART chip (UART0);
  there an LED output on GPIO1/GPIO3 (TX/RX) switches WLED's serial port off (on the ESP8266
  often GPIO3, for WLED's DMA output: move the LEDs to e.g. GPIO2). WLED's official
  ESP32-C3/S2/S3 builds (`ARDUINO_USB_CDC_ON_BOOT=1`) talk over the chip's own USB instead
  (Espressif VID 303a; GPIO1 does not matter), not over a CH340/CP210x on the same board: plug
  in the board's native USB port. The USB-Serial/JTAG's DTR/RTS lines reset the chip, so the
  app leaves them alone there (bridge chips: both stay low, as usb-serial-for-android opens them, so the auto-reset circuit of
  NodeMCU / D1 mini / ESP32 boards never fires).
  WLED debug builds print on the same port. Errors stay in the USB row with what was tried and a
  hint for the chip (no logcat needed).
- Code: pure Kotlin in `usb/WledSerial` (framing, parsing, rates), `usb/SerialWledLink`
  (detection, switching, JSON, frames, partial writes), `usb/InputPump` (background reads), `usb/UsbHub` (plugged-in devices, reconnecting),
  unit-tested against a simulated WLED (`FakeWledEsp`); the Android side (`usb/UsbWled`,
  `usb/UsbAttachActivity`) only lists ports, asks permissions and opens them.

## Backup

The **⋮** menu on the rooms screen has **Export backup…** and **Import backup…**. The backup is
one ZIP file (`raumlicht-backup-<date>.zip`, saved wherever the system file picker offers: phone
storage, Downloads, a cloud drive) with everything the app keeps: rooms and devices, 2D and 3D
calibrations with their photos, paintings and map settings, light paths, presets and playlists,
own colours and palettes and the settings (music latency, colour correction, auto-stop).

Importing shows what the backup contains and asks first; it **replaces** everything in the app
(no merging) and restarts the app. The replaced files are kept in the app's `files/before-import/`
until the next import. Format: `manifest.json` (`"format": "raumlicht-backup"`, `"version": 1`,
app id and version, date, settings) and the app's files under `files/`; backups of a newer format
version are refused. The passwords of WLED access points are not exported (the export option says
so): after an import, connect once through the finder's "Connect directly to a WLED". Code: `data/Backup.kt` (tested in `BackupTest`).

## Troubleshooting

- **Calibration very slow** (seconds per picture, "the phone moved too much"): check the first
  lines of the calibration **Details**. "debuggable" or a CPU benchmark of hundreds of ms means
  the app runs interpreted. GrapheneOS, for one, does not JIT-compile and debuggable apps are not
  AOT-compiled there, so only the (non-debuggable) release build from the `latest` release is
  fast on it.
- **No motion sensor data**: GrapheneOS has a per-app **Sensors** permission (App info >
  Permissions > Sensors). If it is denied, the gyroscope sends nothing; the framing step then says
  "The motion sensor sends no data" and the app judges motion by the camera image alone (works,
  but reacts later). The **Details** "Motion:" line shows how many motion events arrived. A sensor
  that stops sending (no event for 0.5 s) or sends only zeros is not used, so missing data never
  counts as "steady".

## Download

**[raumlicht-dev-latest.apk](https://github.com/raumlicht/raumlicht/releases/download/latest/raumlicht-dev-latest.apk)**: the newest build of `main`, from the GitHub release
[`latest`](https://github.com/raumlicht/raumlicht/releases/tag/latest). Download it on the phone and open it.

The app is also on Google Play (`de.soerface.raumlicht`), for now only for testers (internal and
closed testing, see [docs/play-release.md](docs/play-release.md)). If you'd like to test it there,
join via <https://play.google.com/apps/testing/de.soerface.raumlicht> or ask in an issue.

About the APK, "Raumlicht Dev":

- It is a separate app, `de.soerface.raumlicht.dev`, labelled "Raumlicht Dev" with a teal icon
  and a yellow **DEV** band. It installs next to the Play app and keeps its own rooms and
  settings; move them between the two with **⋮ > Export backup… / Import backup…** (works in
  both directions).
- It is the same code as the Play build of that commit: a **release build** (R8 optimized, not
  debuggable; debuggable builds run largely interpreted on recent Android versions, which made
  the calibration ~50x slower on a Pixel 8a), signed with the private Raumlicht Dev key, so
  newer Dev builds install over older ones.
- **Installed Raumlicht Dev before 2026-12-29?** Those builds were signed with the old, public
  key and cannot be updated by the new ones: **⋮ > Export backup…** in the old one, uninstall
  it, install the new APK, **⋮ > Import backup…**. Once; later Dev builds update normally.
- The version shown at the bottom of the app (`0.1.<commit count>-<sha>`) tells which commit it is.
- It can **export its log** (room **⋮ > Export log**, or in the settings): a text file through the
  share sheet with what the app did recently (stream statistics once a second, send errors, link
  changes, finder searches, calibration details, WLED polls, effects started and stopped), app
  version and device; no passwords or tokens. The log (`diag/AppLog`, the last 5,000 entries or
  2 MB) is kept in every build, only the Dev build offers the export (and writes it to logcat,
  tags `Raumlicht/*`). **⋮ > Connection & diagnostics** shows the live stream (frames/s, longest
  gap, errors, retries, transport) in every build, to copy.

## Moving to Raumlicht

The app was called "LED Strip" (`de.soerface.ledstrip`) until build 0.1.95. **Raumlicht**
(`de.soerface.raumlicht`) is, for Android, a different app: it installs next to the old one and
starts empty. To take your rooms, calibrations, paintings, paths, presets, colours and settings
along:

1. Update the old app to its last build,
   [ledstrip-0.1.95-759fe7ec.apk](https://github.com/raumlicht/raumlicht/releases/download/ledstrip-final/ledstrip-0.1.95-759fe7ec.apk)
   (release [`ledstrip-final`](https://github.com/raumlicht/raumlicht/releases/tag/ledstrip-final);
   it installs over earlier LED Strip builds).
2. In the old app: **⋮** on the rooms screen > **Export backup…**, save the file (e.g. to Downloads).
3. Install Raumlicht from Google Play (or Raumlicht Dev, [raumlicht-dev-latest.apk](https://github.com/raumlicht/raumlicht/releases/download/latest/raumlicht-dev-latest.apk)).
4. In Raumlicht: **⋮** > **Import backup…**, pick the file, confirm. The app restarts with your rooms.
5. Check that everything is there, then uninstall the old "LED Strip".

The same backup moves the app to another phone, or between Raumlicht (Google Play) and
Raumlicht Dev (APK).

## Build

Everything comes from the Nix flake (JDK 21, Android SDK platform 37 and build-tools 37.0.0):

```sh
nix develop                       # dev shell; writes local.properties with sdk.dir
./gradlew assembleDebug           # app/build/outputs/apk/debug/app-debug.apk (for development)
./gradlew assembleDev             # app/build/outputs/apk/dev/app-dev.apk ("Raumlicht Dev", published on Forgejo)
./gradlew assembleRelease         # app/build/outputs/apk/release/app-release.apk (the Play app as an APK)
./gradlew testDebugUnitTest       # JVM unit tests
```

or in one go: `nix develop -c ./gradlew assembleDebug`. On NixOS, if your shell exports an
`LD_LIBRARY_PATH`, prefix with `env -u LD_LIBRARY_PATH`.

Without Nix, any Android SDK with platform `android-37.0` and JDK 17+ works (Android Studio:
just open the project).

Versions: AGP 9.5 (built-in Kotlin), Kotlin 2.5, Gradle 9.9, Compose BOM 2026.09.00, minSdk 26,
compile/targetSdk 37. All dependency versions live in `gradle/libs.versions.toml`.

### Signing

Debug builds, and dev and release builds without a private key, are signed with
`keystore/debug.keystore` (passwords `android`, alias `androiddebugkey`). **This key is public**
(it is in this repo, see `keystore/README.md`); it exists so that APKs built on any machine install
over each other, and the release build over earlier debug builds. It never signs anything we
publish.

**Raumlicht Dev** (the APK on our Forgejo release) is signed with its own **private Dev key**
(`CN=Raumlicht Dev`, certificate SHA-256
`20a73b025c84ecb9574043d19fa7f4f72bd084eb7bb5d8d7c87ac8382e05281a`). Gradle takes it from the
environment: `RAUMLICHT_DEV_KEYSTORE` (path), `RAUMLICHT_DEV_STORE_PASSWORD`,
`RAUMLICHT_DEV_KEY_ALIAS`, `RAUMLICHT_DEV_KEY_PASSWORD`; without them `assembleDev` falls back to
the public key, and `-Praumlicht.requireDevKey=true` makes it fail instead. In Forgejo CI
(`dev-release.yml`) they come from the repository secrets (Settings > Actions > Secrets):

| Secret | Value |
|---|---|
| `RAUMLICHT_DEV_KEYSTORE_B64` | the PKCS12 keystore, base64 in one line (`base64 -w0`) |
| `RAUMLICHT_DEV_STORE_PASSWORD` | keystore password |
| `RAUMLICHT_DEV_KEY_ALIAS` | key alias |
| `RAUMLICHT_DEV_KEY_PASSWORD` | key password |

The job decodes the keystore to a temporary file outside the checkout and deletes it at the end.
On `main` (publishing) a missing secret fails the run; on other branches it only warns and builds
with the public key. `scripts/publish-apk.sh` publishes only an APK signed with exactly the
certificate above. Keep a backup of the keystore and its passwords outside the repo (a lost Dev
key means every tester reinstalls once more; nothing on Google Play depends on it).

Until 2026-12-29, Raumlicht Dev was signed with the public `keystore/debug.keystore` (certificate
SHA-256 `5d548db9…9e7c`). That key is in the history, so it is **retired**: Dev APKs signed with it
cannot be updated by the new ones. Export a backup in the old app, uninstall it, install the new
Dev APK and import the backup (once).

For **Google Play**, release builds (`bundleRelease`, `assembleRelease`) are signed with a private
**upload key** when one is configured (`RAUMLICHT_UPLOAD_KEYSTORE`, `RAUMLICHT_UPLOAD_PASSWORD`,
`RAUMLICHT_UPLOAD_KEY_ALIAS`, `RAUMLICHT_UPLOAD_KEY_PASSWORD` in the environment or in the
gitignored `upload-key.properties`); `scripts/build-play-bundle.sh` builds the signed AAB and
refuses to run without one. See [docs/play-release.md](docs/play-release.md).

The release build has `isDebuggable = false`, R8 (`isMinifyEnabled`, `isShrinkResources`; keep
rules in `app/proguard-rules.pro`, kotlinx.serialization brings its own) and a baseline profile
(`app/src/main/baseline-prof.txt`, installed by `androidx.profileinstaller`) that AOT-compiles
all of the app's own code. The calibration **Details** show the build type, whether it is
debuggable, the device and a small CPU benchmark (a fixed 5M-iteration float loop: a few ms
when compiled, hundreds when interpreted; it starts from the clock and prints a checksum, so the
compiler cannot drop it).

`versionCode` is the number of commits on `HEAD`, `versionName` contains the short commit sha.

Build types: `debug` (development, `de.soerface.raumlicht`, debuggable), `release` (the Play app,
`de.soerface.raumlicht`; `bundleRelease` is what goes to Google Play) and `dev` (the release
build as the separate app `de.soerface.raumlicht.dev`, "Raumlicht Dev": `applicationIdSuffix`,
the private Dev key when configured, otherwise the public key; its label and launcher icon are
in `app/src/dev/res`).

## Publish

```sh
scripts/publish-apk.sh
```

Builds Raumlicht Dev (`assembleDev`) of the current (clean, pushed) `HEAD`, deletes the previous
`latest` release and tag on code.soerface.de, recreates them at `HEAD` and uploads the APK as
`raumlicht-dev-<sha>.apk` and `raumlicht-dev-latest.apk`. It signs with the private Dev key (see
"Signing", needs the `RAUMLICHT_DEV_*` environment variables), never with the public debug key or
the Play upload key, and checks the APK's certificate before uploading. Needs a Forgejo token with write access to the
repo, from `$FORGEJO_TOKEN` or the file `$FORGEJO_TOKEN_FILE`
(default `/run/secrets/soerface_forgejo_token`).

Forgejo CI (`.forgejo/workflows/dev-release.yml`) does this for every push to `main` that is not
docs-only, so running it by hand is rarely needed.
Then it copies the APK to the public GitHub release
[`latest`](https://github.com/raumlicht/raumlicht/releases/tag/latest) as `raumlicht-dev-latest.apk`
(`scripts/publish-apk-github.sh`, with the secret `GH_RELEASE_TOKEN`: a fine-grained GitHub token,
raumlicht/raumlicht only, Contents: Read and write, expires 2027-12-29; without it the step is skipped).

Google Play goes through Forgejo CI (`.forgejo/workflows/play.yml`): every push to `main`
uploads to internal testing, a tag `v*` to closed testing, and production is reached only by
promoting a tested release by hand. The release flow, setup, store texts and console answers are
in [docs/play-release.md](docs/play-release.md) and `docs/play/`.

## Project structure

```
flake.nix                      Nix dev shell (JDK, Android SDK)
gradle/libs.versions.toml      dependency versions
keystore/debug.keystore        public signing key for local builds (never published ones)
scripts/publish-apk.sh         build Raumlicht Dev + upload to the "latest" release
scripts/publish-apk-github.sh  copy that APK to the GitHub release "latest"
scripts/play-upload.py         Google Play: upload, promote, staged rollout (CI)
.forgejo/workflows/dev-release.yml  CI: main -> Raumlicht Dev as release "latest"
.forgejo/workflows/play.yml    CI: main -> internal, tag -> closed testing, promote by hand
app/src/dev/res/               label and launcher icon of Raumlicht Dev
scripts/build-play-bundle.sh   signed AAB for Google Play (docs/play-release.md)
app/src/main/java/de/soerface/raumlicht/
  MainActivity.kt              single activity, hosts Compose
  AppScope.kt                  process-scoped owner of the room's ViewModel (plays on without the activity)
  wled/                        WLED JSON API client, LedFrame/LedOutput, DDP encoder + DdpOutput
  wled/sim/                    simulated WLED device (DDP receiver, virtual 2D strip layouts, demo room scene)
  rooms/                       rooms and devices, room-global LED addressing, room maps (pure Kotlin)
  usb/                         WLED over a USB cable: serial protocol, link, hub (pure), Android USB glue
  discovery/                   WLED finder: networks to sweep, sweep, mDNS, node lists, MAC de-duplication
  calibration/                 camera calibration: patterns, registration, decoder, LedMap;
                               DeviceIdentifier (which device is where), MapMerge (one strip again),
                               RefineMissing (experimental second look for missed LEDs)
  calibration/sim/             virtual camera (tests and demo mode)
  data/                        rooms (JSON), LED maps and paint (JSON files), old host setting (DataStore)
  ui/                          Compose screens, navigation, theme; DeviceViewModel owns the open room
  ui/rooms/                    rooms list, room screen (devices), finder, identify screen
  ui/test/                     LED test screen and patterns
  ui/calibration/              calibration screen, CameraX capture
  map/                         map painting logic: geometry (2D and 3D), viewport, 3D camera and
                               picking, tools, light trail, streaming
  effects/                     effects in space: normalized positions (2D and 3D), effects, palettes
                               (built-in and custom), colour correction for the LEDs, player
  music/                       microphone, analysis (beat triggers, tempo, bands), reactions
  playlist/                    playlist runner, the foreground service for playing in the background
  ui/map/                      map screen (touch painting, 2D and 3D view) and the small LED map view
app/src/test/                  JVM unit tests (WledClient, DDP bytes and timing, simulator incl.
                               DDP over loopback UDP, layouts, patterns, calibration end to end
                               against the virtual camera)
```
