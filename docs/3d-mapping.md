# 3D mapping: design

Status: agreed with the owner on 2026-12-23. UX drafts are on the canvas at
https://claude.ai/artifact/Nj7tTAbNu9QDyegeWggvbC, pages "3D mapping" and
"3D calibration process".
Phase 1 (core reconstruction and simulation) is built: see "As built" below, which also
lists where it deviates from the design.

## Goal

The user walks around their LED setup and captures several views from different angles.
The app turns them into a **3D map**: a metric xyz position per LED, with "up" known.
From most angles not all LEDs are visible, because the strip wraps around objects.
Effects can then use real 3D space.

## UX flow (agreed)

1. **First view.** The user stands where most of the strip is visible. The app captures it
   with the normal 23-pattern capture of the 2D calibration.
2. **Walk.** Between captures, the **strip itself shows each LED's status**, streamed over DDP:
   - **Red, blinking fast (~2 Hz):** not seen in any view yet.
   - **Amber, pulsing slowly (~1 Hz):** seen in only one view, so its depth is uncertain.
   - **Dim green, steady:** located, from at least two clearly different angles.

   Brightness separates them for colour-blind users and for the grayscale camera:
   anything bright still needs work.
3. **Auto-capture** (owner request: no need to tap). While walking, the phone analyses the
   live camera preview. A capture starts by itself when all of these hold:
   - the phone has been steady (MotionMonitor "Steady") for about 1 s;
   - at least `minNeedyInView` LEDs that need work are visible (default 3), counted as bright
     blobs in the preview;
   - the viewing direction differs from every earlier view by at least about 15°, measured with
     the rotation vector sensor.

   Before capturing, a short countdown ring of about 1.2 s runs, with a haptic tick. Moving the
   phone cancels it. Then the normal capture runs: the strip shows the patterns, the camera
   turns off, and analysis starts. Auto-capture is on by default with a toggle. A manual
   "Capture now" button stays as a fallback.
4. **After each view** the reconstruction updates incrementally, in well under 1 s, and the
   strip shows the new statuses. Possible outcomes:
   - **The view linked:** statuses update.
   - **The view did not link** (too few known LEDs shared): it is kept as *pending* and retried
     after every later view. The user sees "Couldn't connect this view yet – step back towards
     your last position."
5. **Done** when every LED is located, or the user taps "Finish anyway (n guessed)".
   - LEDs never seen are interpolated along the strip.
   - The result screen shows the 3D model (orbit by drag), coloured by quality.
   - It shows the average reprojection error in px, the estimated position error in cm, and a
     strip length check (reconstructed length vs. `ledCount × spacing`).
   - Buttons: Add view, Save.
6. **Flat setups:** if all LEDs lie close to one plane (RMS distance under 3 % of the extent),
   say so: "Your strip is flat – the 2D map is all you need."

## Why it works: known correspondences

Normal photogrammetry has to find matching points between images. Here the Gray-code patterns
already give every detection its LED index, so correspondences come for free and need no
outlier-prone matching. What remains is classic multi-view geometry with strong priors:

- **Intrinsics are known per view:**
  - From `CameraCharacteristics.LENS_INTRINSIC_CALIBRATION` (fx, fy, cx, cy, s) and
    `LENS_DISTORTION` (k1, k2, k3, p1, p2), mapped into the analysis image: the crop to 4:3,
    the scale to the ≤640 px analysis size, and the rotation to upright.
  - Fallback: focal length in mm and physical sensor size, with no distortion.
  - Zoom stays at 1×; focus is locked during each capture already.
  - A shared focal-length scale is refined in bundle adjustment.
- **Gravity is known per view.** The accelerometer, averaged while the capture holds still and
  rotated into the upright image frame, gives the "up" direction in camera coordinates. Two
  rotation degrees of freedom are then known, and relative poses become 4-DOF: yaw plus
  translation. This makes initialization and PnP linear, robust, and immune to the
  planar-scene degeneracy of the essential matrix.
- **The strip is a ruler.** Neighbouring LEDs are `spacing` apart (100/30 cm at 30 LEDs/m). It
  serves three ways:
  - it fixes metric scale;
  - it adds soft residuals `| |X_i − X_{i+1}| − s |` in bundle adjustment, which places
    one-view LEDs along their ray and interpolates unseen ones;
  - it gives a final plausibility check on strip length.

  The spacing comes from a setting, defaulting to 30 LEDs/m; the owner's strip is 30/m.

## Algorithm (package `mapping3d`, plain Kotlin, JVM-testable)

Input per view, `ViewObservation`:
- `intrinsics` and `distortion`;
- `detections`: LED index → pixel (x, y) plus confidence. **Only LEDs actually detected**
  (`DetectedLed.estimated == false`); 2D-interpolated ones are never used;
- `gravityCam`: unit vector, in camera coordinates;
- `orientation`: an optional rotation-vector quaternion, used only for UX guidance and as a weak
  prior;
- the reference image, kept for display only.

Steps:
1. **Undistort** detections to normalized camera rays.
2. **Initialize.** Pick the view pair with the most shared detections, preferring a larger
   angle between the views.
   - Solve the 4-DOF relative pose using the gravity alignment, with RANSAC over minimal sets
     (2 points for yaw plus translation direction, or a linear solve) and a reprojection-error
     inlier test.
   - Fallback when gravity is missing or unreliable: essential matrix (normalized 8-point plus
     RANSAC).
   - Triangulate the shared LEDs (midpoint or DLT). Reject points with a ray angle under 2° or
     negative depth.
   - Set scale from the median distance between neighbouring LEDs that are both triangulated.
3. **Add views.** For every other view, solve gravity-aligned PnP (4-DOF, RANSAC) against the
   already-triangulated LEDs. It needs at least 8 inliers, and at least 12 known LEDs visible
   for the UX "can link" check. Then triangulate the newly shared LEDs. Views that fail stay
   *pending* and are retried after each successful addition.
4. **Bundle adjustment** (Levenberg–Marquardt) after every added view:
   - **Parameters:** view poses (view 0 fixed), LED points, and one shared focal scale.
     Rotations are parameterized with roll and pitch tied to gravity by a strong prior, not a
     hard constraint, so a noisy accelerometer can't break things.
   - **Residuals:** reprojection residuals weighted by detection confidence, with a robust
     (Huber) loss; strip spacing residuals; and a weak second-difference smoothness term.
   - **Size:** at most ~10 views × 6 + ~150 × 3 ≈ 510 parameters, so dense normal equations
     are fine.
   - **Linear algebra:** EJML (`org.ejml:ejml-simple`, pure Java) or a small hand-written
     Cholesky; choose whichever stays smaller.
   - Must run in under 300 ms for 6 views × 150 LEDs on a phone.
5. **Status per LED:**
   - `LOCATED`: in at least 2 views, with a maximum angle between its rays of at least 10° and a
     reprojection error under 2.5 px.
   - `ONE_VIEW`: in exactly 1 view, or in more views whose rays are under 10° apart. The
     position still comes from its ray plus the strip prior.
   - `UNSEEN`: in no view; the position is interpolated along the strip and marked estimated.
6. **Output:** `LedMap3D`, which is serializable:
   - per LED: x, y, z in metres in a gravity-aligned world frame (y up, origin at the centroid
     of the located LEDs), status, number of views, estimated error in cm, and `estimated`;
   - view poses;
   - focal scale, mean reprojection error, strip length ratio and a flatness metric.

## Simulation (extends `calibration/sim`)

- **`VirtualLayout3D`:** LED positions plus outward normals in cm.
  - Shapes: cone spiral (tree), helix around a cylinder, wavy wall (nearly planar), shelf
    corner (two planes at 90°), and the free-form 3D curve.
  - Visibility combines LED emission (the angle between the LED normal and the direction to the
    camera must be under about 80°) with occlusion by a solid core: the cone or cylinder the
    strip is wrapped on.
- **`VirtualCamera3D`:** renders from a camera pose (position plus orientation; gravity derived
  from the pose) with pinhole intrinsics and radial distortion. It reuses the existing
  glow, noise, background and latency rendering, and also provides a simulated accelerometer
  and rotation vector, with noise.
- **Tests:** run the **real** pipeline per view: the CalibrationRunner and CalibrationDecoder on
  the 23 rendered frames, then the reconstruction. Assert:
  - the mean and max 3D error in cm (targets: mean < 1 cm, max < 3 cm for the tree with
    6 views, no noise beyond the defaults);
  - strip length within 3 %;
  - status correctness compared with the true visibility;
  - a pending view that links later;
  - a focal error of ±5 % gets corrected;
  - gravity noise of ±1° is tolerated;
  - a planar wall gets flagged as flat;
  - wrong views are rejected: an unrelated pose with too few shared LEDs stays pending.

## As built: phase 1 (core reconstruction and simulation)

Package `de.soerface.raumlicht.mapping3d`, plain Kotlin, no new dependencies. Simulation in
`calibration/sim` (`VirtualLayout3D`, `VirtualCamera3D`). Tests in `app/src/test/.../mapping3d`.

### API for the app integration

- `CameraIntrinsics(width, height, fx, fy, cx, cy, k1, k2, k3, p1, p2)`: in analysis-image
  pixels, pixel centres at integers (like `DetectedLed`). `project(p)`, `undistort(u, v)`,
  `ray(u, v)`, `scaled(f)`.
  - `CameraIntrinsics.fromCamera2(calibration, distortion, preCorrectionArray, activeArray,
    streamWidth, streamHeight, rotationDegrees, maxSide = 640, cropRegion = null,
    distortionCorrected = false)`: maps `LENS_INTRINSIC_CALIBRATION` / `LENS_DISTORTION`
    through the crop region (centre-cropped to the stream aspect), the stream scale, the
    integer downscale of `GrayImage.fromLumaPlane` and the rotation. `streamWidth/Height` are
    the ImageProxy's size as delivered (before rotation), `rotationDegrees` its
    `imageInfo.rotationDegrees`. Unit-tested by rendering a blob into a stream buffer and
    converting it with the real `GrayImage.fromLumaPlane`: < 0.01 px for 4:3, 16:9, a 2x
    crop region and all four rotations.
  - `CameraIntrinsics.fromFocalLength(...)`: fallback from focal length, physical sensor size
    and pixel array size, no distortion.
  - `SensorRect(left, top, right, bottom)` stands in for `android.graphics.Rect`.
- `ViewObservation(id, intrinsics, detections, gravityCam, orientation?, reference?)`, with
  `ViewObservation.fromCalibration(id, result: CalibrationResult, intrinsics, gravityCam,
  orientation?)` (drops estimated LEDs). `gravityCam` points **down** in camera coordinates
  (x right, y down, z forward of the upright analysis image).
  - `ViewObservation.gravityFromAccelerometer(ax, ay, az, displayRotationDegrees = 0)`: from an
    averaged accelerometer reading (device coordinates) to `gravityCam`, back camera.
  - `ViewObservation.cameraOrientation(quaternion, displayRotationDegrees)`: rotation vector
    to camera-to-world (ENU) rotation; `viewAngleDegrees(a, b)` for the "≥ 15° from every
    earlier view" auto-capture check. Not used by the geometry.
- `Reconstructor(ledCount, spacingM = 1/30, config = ReconstructionConfig())`:
  - `addView(observation): ReconstructionUpdate` (a few ms on the JVM, see timings);
  - `removeView(id): ReconstructionUpdate?` (rebuilds from the remaining views);
  - `result(createdAtMillis = 0): LedMap3D`; `viewIds`, `isStarted`.
  - Not thread-safe; call it from one worker thread.
- `ReconstructionUpdate`: `viewId`, `leds: List<LedState>` (`index`, `status`, `views`,
  `seenInPendingView`), `counts: StatusCounts` (`located`, `oneView`, `unseen`, `needy`,
  `total`), `views: List<ViewInfo>` (`id`, `linked`, `detections`, `sharedKnown`,
  `reprojectionErrorPx`, `problem: LinkProblem?`), `newlyLinked`, `messages`,
  `focalScale`, `meanReprojectionErrorPx`, `flatness`, `millis`; helpers `statuses`,
  `linkedViews`, `pendingViews`, `viewLinked`, `needyLeds` (for the status stream and the
  "needy in view" counter), `complete`, `isFlat`.
- `ReconstructionMessage` (each with a UI `text`): `ViewLinked`, `ViewPending(viewId,
  problem)` ("Couldn't connect this view yet – step back towards your last position."),
  `PendingViewsLinked(ids)`, `NeedSecondAngle`, `FlatSetup`, `AllLocated`.
- `LinkProblem`: `NO_GRAVITY`, `TOO_FEW_SHARED`, `NO_CONSISTENT_POSE`.
- `LedStatus`: `UNSEEN`, `ONE_VIEW`, `LOCATED` (`needsWork`).
- `LedMap3D` (`@Serializable`): `leds: List<MappedLed3D>` (`index`, `x`, `y`, `z` in metres,
  `status`, `views`, `errorCm`, `estimated`), `views: List<ViewPose>` (`id`, `position`,
  camera-to-world `rotation` quaternion, `reprojectionErrorPx`, `detections`), `spacingM`,
  `focalScale`, `meanReprojectionErrorPx`, `stripLengthRatio`, `flatness`, `isFlat`,
  counts and `meanErrorCm`. World: y up, origin at the centroid of the located LEDs, z
  towards the reference camera (the first camera of the initial pair).

Notes for the integration:
- **Decoder:** decode 3D views with `CalibrationConfig(minFoundFraction ≈ 0.05)`. The 2D
  default (0.3) rejects views that see less than 30 % of the strip, which is normal in 3D.
- **Distortion correction:** if the camera applies `DISTORTION_CORRECTION_MODE` (many
  devices default to FAST), either turn it OFF for the 3D capture via Camera2 interop
  (preferred: the model then matches the raw frames) or pass `distortionCorrected = true`.
- **Gravity:** average the accelerometer while the capture holds still; a view without
  gravity stays pending with `NO_GRAVITY`.

### Algorithm as built, and deviations from the design above

- **Initialization:** for every pair of views with ≥ 12 shared detections, the
  gravity-aligned relative pose is found by a 1D search over the yaw (2° grid, then finer):
  for a fixed yaw the coplanarity constraint is linear in the baseline, which is the
  smallest eigenvector of a 3x3 matrix. Three passes drop outliers by reprojection error
  (6 px); the baseline sign comes from cheirality. The pair with the best score
  (inliers × min(1, median ray angle / 15°)) and a median ray angle ≥ 4° starts the
  reconstruction. *Deviation:* this replaces RANSAC over minimal sets; it is deterministic,
  needs no minimal solver and was robust in all tests.
- **No essential-matrix fallback** when gravity is missing: phones always have an
  accelerometer, so such views stay pending (`NO_GRAVITY`) instead.
- **Linking (PnP):** gravity-aligned, linear in (cos θ, sin θ, T), RANSAC over 3-point
  samples, 150 iterations, inliers by reprojection error (6 px). Needs ≥ 12 known LEDs in
  view, ≥ 8 inliers and ≥ 60 % inliers. Pending views are retried after every link until
  nothing changes.
- **Placing points:** LEDs in ≥ 2 linked views with a ray angle ≥ 2° are triangulated
  (least squares over all rays); LEDs in one linked view start on their ray at the depth of
  their nearest placed neighbours and are then positioned by the bundle adjustment's strip
  prior.
- **Bundle adjustment:** Levenberg–Marquardt. *Deviation:* every view has a full 3-DOF
  rotation increment plus its centre; roll and pitch are tied to the accelerometer by a
  prior (σ 1°) on the measured gravity direction rather than separate yaw/roll/pitch
  parameters. Gauge: the reference view's centre is fixed and its heading held by a stiff
  prior; scale comes from the spacing residuals (σ 5 % of the spacing). Smoothness: second
  differences, σ 50 % of the spacing. Huber loss at 2 px. Focal scale prior σ 8 %.
  After each run, detections more than 6 px off are dropped as outliers and it runs again
  (at most twice).
- **Linear algebra:** *no EJML.* The normal equations are an arrowhead matrix: LED points
  couple only with their strip neighbours (half bandwidth 8), the ≤ 6 × views + 1 camera
  parameters form a dense border. A hand-written banded Cholesky plus a dense Schur
  complement solves it without fill-in (~200 lines, no APK size impact).
- **Status:** as designed (LOCATED: ≥ 2 views, ray angle ≥ 10°, RMS < 2.5 px). An LED seen
  only in a *pending* view is reported as `ONE_VIEW` with `views = 0` and
  `seenInPendingView = true` (it was seen, but has no position yet).
- **Unseen LEDs:** interpolated linearly along the strip between measured neighbours; at
  the ends extrapolated at most 3 spacings, then held (like the 2D map).
- **errorCm** is a heuristic: for located LEDs depth × pixel error / focal, scaled by
  1/sin(ray angle); for one-view and unseen LEDs it grows with the distance in LEDs to the
  nearest located or measured one.
- **Before the start** (one view, or no pair with enough angle) `result()` places the first
  view's LEDs on their rays at the depth that makes the median neighbour distance equal the
  spacing.
- **Not built:** a second, disconnected reconstruction from pending views that overlap each
  other but not the main one. They wait until a linking view arrives.

### Simulation as built

- `VirtualLayout3D.create(shape)`: `TREE` (spiral on a ~1.15 m cone), `HELIX` (on a 13 cm
  pole), `WAVY_WALL`, `SHELF_CORNER`, `FREEFORM`; LEDs placed with exactly `spacing` between
  neighbours (straight-line, like a real strip). Visibility: emission angle < 80° and a ray
  march against the solid core (cone or cylinder).
- `VirtualCamera3D(layout, pose, intrinsics, config)`: projects with distortion and renders
  through the existing `VirtualCamera` (it got optional `imagePositions` and per-LED
  `ledGains` constructor parameters; LEDs dim with their emission angle). `gravity(random,
  noiseDegrees)`, `orientation(random)`. `CameraPose3D.lookAt/orbit`.
- Tests render the 23 pattern frames per view and run the real `CalibrationDecoder`
  (`RunnerTo3DTest` runs the real `CalibrationRunner` against a simulated WLED device and a
  lagging frame source), then the reconstruction, and compare against the truth after a
  rigid alignment on the located LEDs (scale is not fitted; it must come out right).
  The full accuracy table takes ~3 minutes and only runs with `ACCURACY_TABLE=1`.

### Results (JVM, simulated)

| layout | views | condition | linked | located | mean cm | max cm | one-view | one-view mean cm | scale | tilt | focal | length | flatness |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| tree | 6 | render noise 2.5 | 6/6 | 150 | 0.02 | 0.08 | 0 | NaN | +0.00 % | 0.25° | 1.001 | 1.000 | 0.213 |
| tree | 8 | render noise 2.5 | 8/8 | 150 | 0.01 | 0.07 | 0 | NaN | +0.01 % | 0.16° | 1.000 | 1.000 | 0.213 |
| tree | 12 | render noise 2.5 | 12/12 | 150 | 0.01 | 0.04 | 0 | NaN | +0.01 % | 0.10° | 1.000 | 1.000 | 0.213 |
| tree | 6 | render noise 6.0 | 6/6 | 150 | 0.03 | 0.07 | 0 | NaN | +0.01 % | 0.25° | 1.001 | 1.000 | 0.213 |
| tree | 8 | render noise 6.0 | 8/8 | 150 | 0.02 | 0.08 | 0 | NaN | +0.02 % | 0.16° | 1.001 | 1.000 | 0.213 |
| tree | 12 | render noise 6.0 | 12/12 | 150 | 0.02 | 0.06 | 0 | NaN | +0.01 % | 0.10° | 1.000 | 1.000 | 0.213 |
| tree | 8 | + 0.5 px detection noise | 8/8 | 150 | 0.16 | 0.41 | 0 | NaN | +0.14 % | 0.20° | 1.003 | 1.000 | 0.212 |
| tree | 8 | + 1.0 px detection noise | 8/8 | 149 | 0.41 | 1.05 | 1 | 0.3 | +0.72 % | 0.26° | 1.007 | 0.999 | 0.212 |
| helix | 6 | render noise 2.5 | 6/6 | 150 | 0.02 | 0.06 | 0 | NaN | +0.06 % | 0.24° | 1.002 | 0.999 | 0.117 |
| helix | 8 | render noise 2.5 | 8/8 | 150 | 0.02 | 0.06 | 0 | NaN | +0.05 % | 0.16° | 0.999 | 0.999 | 0.117 |
| helix | 12 | render noise 2.5 | 12/12 | 150 | 0.01 | 0.03 | 0 | NaN | +0.05 % | 0.10° | 1.000 | 0.999 | 0.117 |
| helix | 8 | + 0.5 px detection noise | 8/8 | 150 | 0.13 | 0.41 | 0 | NaN | +0.10 % | 0.15° | 0.983 | 0.999 | 0.117 |
| helix | 8 | + 1.0 px detection noise | 8/8 | 150 | 0.28 | 0.89 | 0 | NaN | +0.45 % | 0.18° | 0.966 | 0.999 | 0.117 |
| wavy_wall | 3 | render noise 2.5 | 3/3 | 150 | 0.16 | 0.31 | 0 | NaN | +0.39 % | 0.08° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 4 | render noise 2.5 | 4/4 | 150 | 0.17 | 0.30 | 0 | NaN | +0.40 % | 0.06° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 6 | render noise 2.5 | 6/6 | 150 | 0.17 | 0.30 | 0 | NaN | +0.42 % | 0.12° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 3 | render noise 6.0 | 3/3 | 150 | 0.16 | 0.31 | 0 | NaN | +0.40 % | 0.08° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 4 | render noise 6.0 | 4/4 | 150 | 0.17 | 0.30 | 0 | NaN | +0.40 % | 0.06° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 6 | render noise 6.0 | 6/6 | 150 | 0.17 | 0.31 | 0 | NaN | +0.42 % | 0.12° | 1.000 | 0.999 | 0.008 |
| wavy_wall | 4 | + 0.5 px detection noise | 4/4 | 150 | 0.29 | 0.56 | 0 | NaN | +0.62 % | 0.12° | 1.003 | 0.999 | 0.008 |
| wavy_wall | 4 | + 1.0 px detection noise | 4/4 | 150 | 0.53 | 1.10 | 0 | NaN | +1.14 % | 0.19° | 1.005 | 0.999 | 0.009 |
| shelf_corner | 3 | render noise 2.5 | 3/3 | 150 | 0.03 | 0.18 | 0 | NaN | -0.04 % | 0.08° | 1.000 | 0.999 | 0.102 |
| shelf_corner | 4 | render noise 2.5 | 4/4 | 150 | 0.02 | 0.14 | 0 | NaN | -0.02 % | 0.06° | 0.999 | 0.999 | 0.102 |
| shelf_corner | 6 | render noise 2.5 | 6/6 | 150 | 0.01 | 0.10 | 0 | NaN | -0.02 % | 0.11° | 1.000 | 0.999 | 0.102 |
| shelf_corner | 4 | + 0.5 px detection noise | 4/4 | 150 | 0.14 | 0.35 | 0 | NaN | +0.16 % | 0.03° | 0.998 | 0.999 | 0.102 |
| shelf_corner | 4 | + 1.0 px detection noise | 4/4 | 150 | 0.33 | 0.78 | 0 | NaN | +0.57 % | 0.03° | 0.997 | 0.999 | 0.102 |
| freeform | 6 | render noise 2.5 | 2/6 | 25 | 0.12 | 0.20 | 45 | 4.4 | -0.21 % | 0.48° | 1.000 | 1.001 | 0.083 |
| freeform | 8 | render noise 2.5 | 5/8 | 68 | 0.14 | 0.23 | 32 | 11.1 | +0.48 % | 0.12° | 1.002 | 0.995 | 0.214 |
| freeform | 12 | render noise 2.5 | 7/12 | 74 | 0.04 | 0.13 | 21 | 1.6 | +0.01 % | 0.19° | 0.991 | 1.000 | 0.210 |
| freeform | 8 | + 0.5 px detection noise | 5/8 | 68 | 0.17 | 0.50 | 32 | 53.2 | +0.13 % | 0.20° | 1.027 | 0.999 | 0.215 |
| freeform | 8 | + 1.0 px detection noise | 5/8 | 68 | 0.48 | 1.02 | 32 | 13.2 | +1.24 % | 0.41° | 1.058 | 0.994 | 0.215 |

Other cases (tree, 6 views): mild shake (0.7 px jitter per frame) mean 0.10 / max 0.21 cm;
gravity noise σ 1° mean 0.03 cm, tilt 0.79°; intrinsics 5 % too short/long: focal scale
1.046 / 0.958 (true 1.053 / 0.952), mean 0.02 cm; through the CalibrationRunner 0.02 / 0.07 cm.
Statuses vs. truth: tree 150/150, free-form (12 views) 149/150. Render noise is the
`VirtualCameraConfig.noise` sigma (2.5 = default); the old, exact noise is used throughout.

Caveat: the rendered LEDs are ideal points, so the decoder finds them to < 0.1 px; real
detections will be worse (LED package, bloom, rolling shutter, imperfect intrinsics). The
"det ±" rows add gaussian detection noise to show how accuracy scales with it. The
free-form curve with 45° steps between views links only partly: neighbouring views share
too few LEDs. That is the case the guided walk with ~15–30° steps is for. One-view chains far
from any located LED can sit far off along the line of sight (their depth is ambiguous);
their `errorCm` says so.

Timings (JVM, desktop CPU): 6 views × 150 LEDs, tree: `addView` 0–16 ms each (the first
links nothing, the costly ones run a full bundle adjustment), 17–26 ms for all six,
`result()` ~1 ms, `removeView` (rebuild from 5 views) 12–21 ms. Even 10x slower on a phone
this stays well under the 300 ms budget. Decoding a view (23 frames, 480x640) takes
~0.3 s on the JVM and dominates.

## App integration (second step, after the core is done)

- **`Calibration3DScreen`:** the walk/capture loop from the "3D calibration process" draft,
  with the live preview, the counters (needy LEDs in view, known LEDs in view), the auto-capture
  countdown, the manual button, the view list, and the hint texts.
- **Status streaming** to the strip over the existing `LedOutput` between captures (blink and
  pulse animated at ~30 fps).
- **Preview analysis:** threshold the downscaled luma and count blobs. Take the max over the
  last ~1 s, because statuses blink.
- **Sensors:** extend `MotionSensor` to also deliver gravity (accelerometer, low-pass filtered)
  and the rotation vector.
- **Result screen:** a 3D viewer (orbit and pinch) with Quality colouring and Save, persisted
  per device next to the 2D map in `LedMapRepository`.
- **The Map screen with a 3D map:**
  - painting on the orbitable projection: the brush hits the LEDs nearest the viewer, within
    the radius in screen space;
  - effects get xyz positions: 3D versions of Sweep (plane), Ripple (sphere), Rainbow (axis),
    Breathe, Plasma (3D noise), plus "Rise" (a plane moving along up) and "Spin" (hue around
    the vertical axis). Existing 2D effects keep working by projecting.
- **Demo mode:** a 3D simulated device (tree layout), with the virtual camera's pose driven by a
  "virtual walk" control (drag around a ring or a slider, as in the draft) instead of physically
  walking.

## As built: phase 2a (the 3D calibration flow in the app)

Plain Kotlin in `calibration3d` (JVM-tested), Android glue in `ui/calibration3d`.

- **`StatusAnimation`:** UNSEEN red `(255, 36, 12)` blinking at 2 Hz (50 % duty; a little
  green so its luma is ~98, pure red is only ~76); ONE_VIEW amber `(255, 140, 0)` pulsing at
  1 Hz between 8 % and 100 % (cosine); LOCATED dim green `(0, 40, 8)`, steady; before the
  first view all dim white `(60, 60, 60)`. Streamed at 30 fps between captures.
- **`NeedyLedCounter`** (preview analysis): frames box-downscaled 2x, kept for the last 1 s
  (at most one per 60 ms). VARYING mode (after the first view): peaks in max − min over the
  window ≥ 35 luma that stand out against a ring of radius 3 px by ≥ 25 and ≥ 40 % of their
  value; peaks within 1.6 px merge. So only LEDs that blink or pulse count: lamps, windows and
  the dim green located LEDs do not. BRIGHT mode (before the first view: the strip is steady
  dim white) uses the max image instead. The window is reset when the phone moves (raw gyro
  speed ≥ 140 px/s) and after each capture. On rendered frames of the tree it counts 85–97 %
  of the needy LEDs in view with no false spots, and 0 when all are located.
- **`AutoCapture`** (state machine, ticked every 50 ms): steady (indicator "Steady") for
  1 s, ≥ 3 needy LEDs in view (first view: ≥ 10 LEDs), ≥ 15° from every earlier view's
  direction (rotation vector; unknown = not blocking), then a 1.2 s countdown with one
  haptic tick. "Moving" (not "slight movement") or the scene no longer qualifying cancels it.
  Additionally the phone must have moved (gyro ≥ 140 px/s once) since the last capture
  attempt (counted from its start; a failed or cancelled attempt counts too), so it never
  captures twice at the same spot, also without a rotation sensor. Movement while the view is
  analysed counts. On by default, a toggle, and "Capture now".
  Bug fixed after 0.1.106 (issue #6, "a new round starts right after a capture at the same
  spot"): `AutoCapture` stays in FIRE until the capture is analysed, and the walk called
  "Capture now" on every tick in FIRE; while the view was analysed that call was *queued*, so
  a second capture started right after the first at the same spot. It did not show in the
  JVM tests, where the analysis takes no virtual time. Now the walk acts only on the change to
  FIRE and an auto-capture is never queued (only a tapped "Capture now" is);
  `WalkSessionTest.noSecondCaptureAtTheSameSpotWhileTheViewIsAnalysed` lets the analysis take
  2 s.
- **Cancel:** the capture progress ring has an X (`WalkSession.cancelCapture`, only while the
  patterns run, not while a view is analysed): the capture job is cancelled (camera unlocked,
  link monitor stopped), its frames are dropped, no view is added, the strip goes back to the
  status animation and the auto-capture waits until the phone has moved. No shake gesture
  (shaking already restarts a capture, see the shake retries).
- **`WalkSession`:** runs the status stream, the preview loop and the auto-capture loop. A
  capture stops the status stream, runs the normal `CalibrationRunner` (with motion re-takes)
  with `CalibrationConfig(minFoundFraction = 0.05)`, restarts the status stream, decodes,
  builds the `ViewObservation` (intrinsics of the actual frame, gravity averaged from 0.5 s
  before the capture to its end, orientation at its start) and calls `addView` on a
  single-thread dispatcher. The camera keeps running. Hints: first view, capturing,
  analysing ("you can already walk on"), all located, step back (the latest view is pending
  with TOO_FEW_SHARED), too close (< 15°), nothing needy in view, hold still, good spot.
  `removeView`/retake of the last view; `restore` re-adds saved views.
- **Sensors:** `MotionSensor(orientationSensors = true)` also keeps 20 s of accelerometer
  samples (`averageAccelerometer`) plus a low-pass, and the game rotation vector (else the
  rotation vector; the game one has no magnetometer jumps near power supplies). The display
  rotation for gravity/orientation is derived from `SENSOR_ORIENTATION − rotationDegrees` of
  the analysis frames, so it matches how they were rotated upright.
- **Camera2 (`Camera3D`):** at bind, if the back camera lists `DISTORTION_CORRECTION_MODE_OFF`
  and some other mode, OFF is requested on preview and analysis (Camera2 interop). A session
  capture callback records the `SCALER_CROP_REGION` and `DISTORTION_CORRECTION_MODE` of the
  results. Intrinsics: `fromCamera2(LENS_INTRINSIC_CALIBRATION, LENS_DISTORTION,
  PRE_CORRECTION_ACTIVE_ARRAY, ACTIVE_ARRAY, stream size and rotation as delivered, crop region
  from the results, distortionCorrected = the reported mode ≠ OFF)`; without a lens calibration
  from focal length and sensor size; else a 70° field of view. If the result's size differs
  from the decoded frame it is rescaled (guards against a changed downscale).
- **Result:** `LedMap3DView` (drag to orbit, pinch to zoom, y up; located amber, one view
  blue, guessed grey ring, camera positions as dots, a floor ring), stats (counts, mean
  reprojection px, ±cm, strip length check against `1/spacing` LEDs/m, flat notice), Add view
  and Save. Saved as `ledmaps/<key>.3d.json` (`Saved3D`: the map plus every view's
  intrinsics, detections, gravity and orientation, no photos); opening the 3D calibration
  again continues with those views ("Start over" drops them). The map screen shows a "3D"
  indicator in the top bar and a "3D map" menu entry; the device screen has a "3D
  calibration" button. The saved model is read-only there (Add views, Delete).
- **Demo:** `VirtualWalk` orbits a virtual camera around `VirtualLayout3D` TREE (demo LED
  count) at 2 m, following a target angle and height at walking pace (100°/s, 100 cm/s); it
  renders the simulated device's actual LED state (status colours and patterns) and feeds a
  simulated gyro, gravity and rotation vector from the same pose. The screen shows a ring to
  drag the phone around (grey dots: captured views) and a height slider.
- **Spacing:** fixed at 30 LEDs/m for now (the owner's strip); no setting yet.
- **Tests:** `StatusAnimationTest`, `AutoCaptureTest` (steady / needy / angle / countdown /
  cancel / busy), `NeedyLedCounterTest` (rendered frames, window and lamp ignored),
  `Saved3DTest`, and `WalkSessionTest`: the whole walk on the JVM in virtual time (simulated
  WLED device, virtual camera, real runner and decoder) auto-captures at 0°, 40°, …, all
  views link, all 150 LEDs end LOCATED after 8 views (mean 0.01 cm), it does not capture
  twice at one spot, 10° is too close and 30° is enough.

## As built: round 2 (stuck amber LEDs, linking, guidance)

Owner test with a real 139-LED strip (builds 0.1.44 and 0.1.47): many LEDs stayed amber
(ONE_VIEW) after a dozen views, auto-captured views often did not connect, and the walk gave
no clear direction.

### Root cause of "stuck amber"

A study on a realistic simulation (`RealisticWalkSim`, `StuckAmberStudyTest`, opt-in with
`SIM_STUDY=1`): true intrinsics differ from the assumed ones (focal +4 %, k1 +0.03), 1–3 px
detection noise per view, hand-held steps of 10–25°, height and aim changes, roll, 5 % misses.

- The old LOCATED rule (ray angle ≥ 15° and RMS reprojection error < 2.5 px) cut on an error
  that does not shrink with more views: with 2 px noise per axis the 2D error is about σ√2, so
  LEDs failed the RMS cut however often they were seen. Back-and-forth arc (2–3 px noise), 4→24
  views: the old rule located 27→10 / 35→15 / 36→22 LEDs (3 seeds, fewer with more views); the
  new rule 40→72 of about 85 LEDs seen twice. With 1–2 px noise both are about equal (78 / 76).
- A realistic walk of 14 views with 2–3 px blur: old rule 32 / 41 / 71 located, new rule
  98 / 104 / 105. The RMS cut was the reason for 42 of 60 non-located LEDs.
- A weak first pair (small step, noisy) left every later view pending ("linked 2/14" in one
  of three seeds): now the first pair needs 8° parallax, and a pending cluster that is larger
  than the model replaces it (see below).

### New LOCATED criterion

Per LED the position uncertainty in cm: the information Σ (I − d dᵀ)/σ⊥² over its rays (σ⊥ =
distance · σ_view / f), inverted; the largest axis, inflated by the normalised χ² if that is
above 1. LOCATED = uncertainty ≤ `locatedMaxUncertaintyCm` (2 cm) and consistent (χ²/dof ≤ 9).
σ_view is per view, robust: median 2D residual / 1.1774 (with a dof factor), at least 0.5 px.
Outliers are re-decided after every bundle round, per view at max(6 px, 4 σ_view). In the
simulation the true error / estimated uncertainty is 0.5–1.0, and the largest true error of a
located LED fell from 7.6 cm to 3.6 cm.

Each LED now carries `issue` (NOT_SEEN, ONLY_IN_UNLINKED_VIEW, NEEDS_SECOND_VIEW,
NEEDS_WIDER_ANGLE, INCONSISTENT, IMPRECISE), `rayAngleDegrees` and `reprojectionErrorPx`;
the result screen shows a summary ("12 LEDs need a wider angle · 3 have inconsistent views")
and a per-LED table, the walk Details the same summary.

### Every capture counts; linking

- Manual captures are always taken (also during the analysis: queued). The 15° rule only
  gates auto-capture. A view at the same spot adds observations, no angle.
- A capture stopped by shaking restarts by itself (twice) once the phone is steady; a frame
  waits up to 6 s for a steady moment; a view that decodes 3 % of the LEDs is used.
- A new view links by PnP from ≥ 7 known LEDs (6 inliers, spread over ≥ 5 spacings), else by
  relative pose to the linked views it shares ≥ 10 LEDs with (scale from the strip spacing,
  checked against the known LEDs). `relativePose` now refines every local minimum of its yaw
  grid (it converged to a false "forward motion" minimum on compact LED sets).
- Pending views are reconstructed as a cluster of their own; if it shares ≥ 6 located LEDs
  with the model, it is merged by a gravity-aligned similarity (yaw, scale, shift); if it is
  larger than the model, the model is rebuilt from the cluster first.
- Heavy overlap (a view where ≥ 20 % of the LEDs are closer than half a step to an LED at
  least 3 indices away, or many inconsistent LEDs): "This shape overlaps itself a lot – the 2D
  map may work better."

### Guidance (`WalkGuidance`)

The phone's position is estimated from the last linked view, turned by the change of the
rotation-vector heading since then. Candidate spots every 10° around the strip at three
heights (within 40° of some view) are scored by how many needy LEDs they would help (wide
enough angle to the views that saw them, facing outward, not missed before from there),
minus a travel cost. One directive: walk (a little) left/right, higher/lower, step back or
closer, aim at LEDs in the picture, or hold still, with an arrow and one sentence; below it
"n LEDs still need a second angle". A view that did not connect: "Couldn't connect this view –
include some green LEDs in the picture."

### Test round 0.1.47 (Pixel 8a)

- The status animation could reach the strip during a capture only through `start()` (screen
  re-created) or `pause()`; it is now blocked for the whole capture (`capturing` flag), and
  `WalkSessionTest.noStatusFrameReachesTheStripDuringACapture` fails if any non-pattern frame
  reaches the output between a capture's first and last pattern.
- The "need work in view" counter counted shaking edges of the room (617 on 139 LEDs): a peak
  now has to stand out against all but two pixels of its ring, in the brightness range and in
  the brightest frame, be bright at least once, and peaks within 2.2 px merge; the count is
  capped at the number of needy LEDs. The chip row no longer overlaps.
- Details shows per view how many LEDs lie far from their strip neighbours
  (`misfitIndices`): a clean view has 0; a view with wrong bits has several.

### Experimental: look again for missed LEDs per view (issue #6)

With "Experimental detection" and "Look again for missed LEDs" on, every view runs the 2D
calibration's second look (`RefineMissing`, README "Calibration") right after its capture, before
the view is analysed: `WalkSession.captureOnce` decodes while the phone still points at the spot,
the LEDs the view missed in gaps of up to 16 between found ones (and up to 4 beyond the found
ends) blink in a short code of their own while the found ones stay dark except the dim blue
anchors, and the recovered LEDs go into the view's `ViewObservation` like any other detection.
The phase stays CAPTURING (the status animation is off until the second look is done; the
progress counts on past the capture's frames); then the camera is unlocked and the view
analysed. Long gaps (the back of the tree) are left out: those LEDs cannot be seen from there.
`Refine3DViewTest` (the demo tree from six sides, 15 % of the LEDs partly hidden by 65-92 %):
found 91.7 % -> 97.3 % of the LEDs each view can see, none wrong, 14 -> 20.5 frames per view
(it looks for 9-21 LEDs per view, most of them hidden behind the tree, and finds 2-6). In the
whole walk (`WalkSessionTest.walkWithTheSecondLookForMissedLeds`) every view still links.

**Only once most LEDs are located** (issue #6, tester: "the target count increases 14 -> 21
while capturing, way too slowly"): running it on every view made every view 14 + 7 frames, and
the extra frames were only discovered after the capture had seemingly finished. Now
(`WalkSession.refinePlanFor`, `WalkConfig.refineAfterLocated`, `refineMaxLeds`):

- Views stay short (14 frames) until at least 70 % of the LEDs are LOCATED (green). Early on,
  the next views find the missing LEDs anyway.
- From then on the second look only considers LEDs this view missed that still need work
  (`RefineConfig.only`; LEDs already located from other views are left out): those not seen in
  any view first (`RefineConfig.preferred`), then the ones seen in one view, each group by gap
  length, at most 15 LEDs (2 + 4 = 6 frames).
- Whether it runs is decided before the capture, so its frames are part of the count shown from
  the start ("Capturing 3/20"); a shorter sequence (or none, nothing to look for) just ends
  early, only a re-take adds frames. Details say "Refine missing LEDs: not yet (n of N located,
  it starts at 70 %)" before.

In the demo walk around the tree (`WalkSessionTest.walkWithTheSecondLookForMissedLeds`) views
1-6 take 14 frames, from view 7 (114 of 150 located) 20 are announced and the count never grows
(with the single-LED look below: 37 announced; in this walk no view from 7 on misses a LED that
still needs work in a short gap, so it ends after the 14).

**One LED at a time** (issue #6, tester: "really try the variant where only a single LED is lit;
in 3D only once a threshold like the 70 % is exceeded"): the walk's look is now the single-LED
look (`SingleLedLook`, README "Calibration"; `RefineMode.SINGLE`), with the same gate (70 %
located), the same choice of LEDs (`RefineConfig.only`, `preferred`, gaps of up to 16 and 4
beyond the ends: `singleMaxGap`, `singleBeyondEnds`) and at most 15 LEDs (`singleMaxLeds`). In a
view of a 3D setup parts of the strip lie in front of others, which is where the coded look mixed
codes; a single LED cannot be confused. Each LED is held ~0.1 s (three camera frames; a clock of
three found LEDs tells the frames apart, no round trip per LED), so at most 2 + 15 + 1 + 4 + 1 =
23 frames are announced (instead of 6 frames of ~0.2 s), typically fewer are shown.
Chart: `app/build/effects3d/walk-frames-per-view.png` (rendered by that test, not committed).

### Experimental: colour patterns, crosstalk matrix once per walk (issue #6)

The colour patterns measure the camera's crosstalk matrix with three primary frames in every
capture. The walk now measures it once and reuses it (`WalkSession.reuseColorMatrix`,
`CalibrationConfig.colorMatrix`): 3 frames fewer per view (8 -> 5 with the fast sequence, 11 ->
8 in the walk with its sparse frames).

- A capture whose primaries were measured and that decoded cleanly in colour (no two-channel
  stage, no grayscale fallback) keeps its matrix, together with the LEDs' white unmixed with it
  (`ColorBits.unmixedWhite`: all-on minus all-off over the LED core pixels, scaled to its
  largest channel; `CalibrationConfig.colorWhite`).
- **Check in every capture that reuses it:** right after all-off the runner unmixes this view's
  white with the stored matrix; if a channel differs by more than 0.1 from the stored white
  (white balance or exposure changed, clipping, a wrong matrix) it inserts the primaries into
  this capture after all (`timings.colorRemeasured`; the frame count grows by 3 then) and that
  measurement is kept.
- A capture with the reused matrix whose colours could not be told apart (two-channel stage or
  grayscale fallback) drops it: the next view measures again.
- Details: "Colour matrix: from an earlier view, white check 0.023 -> reused (3 frames saved)".

`ColorMatrixReuseTest` (through the whole runner, matrix measured on the other layout, i.e. other
LEDs at another spot, then the scene captured; zigzag and spiral; 11 partly hidden and 3 hidden
LEDs where noted, not counted):

| condition | mode | found % (min) | wrong % | frames | primaries measured again |
|---|---|---|---|---|---|
| plain | measured every view | 100.0 (100.0) | 0.00 | 8.0 | |
| plain | matrix reused | 100.0 (100.0) | 0.00 | 5.0 | 0/2 |
| partly hidden | measured every view | 93.2 (93.2) | 0.00 | 8.0 | |
| partly hidden | matrix reused | 93.2 (93.2) | 0.00 | 5.0 | 0/2 |
| partly hidden + bloom | measured every view | 94.9 (94.6) | 0.00 | 8.0 | |
| partly hidden + bloom | matrix reused | 94.9 (94.6) | 0.00 | 5.0 | 0/2 |
| partly hidden + shake | measured every view | 93.2 (93.2) | 0.00 | 8.0 | |
| partly hidden + shake | matrix reused | 93.2 (93.2) | 0.00 | 5.0 | 0/2 |
| red room light | measured every view | 100.0 (100.0) | 0.00 | 10.0 | |
| red room light | matrix reused | 100.0 (100.0) | 0.00 | 7.0 | 0/2 |
| blue room light | measured every view | 100.0 (100.0) | 0.00 | 9.0 | |
| blue room light | matrix reused | 100.0 (100.0) | 0.00 | 9.0 | 2/2 |
| LED colours vary 20 % | measured every view | 100.0 (100.0) | 0.00 | 8.0 | |
| LED colours vary 20 % | matrix reused | 100.0 (100.0) | 0.00 | 5.0 | 0/2 |
| room light turned red since | measured every view | 100.0 (100.0) | 0.00 | 10.0 | |
| room light turned red since | matrix reused | 100.0 (100.0) | 0.00 | 7.0 | 0/2 |
| white balance changed since | measured every view | 100.0 (100.0) | 0.00 | 8.0 | |
| white balance changed since | matrix reused | 100.0 (100.0) | 0.00 | 8.0 | 2/2 |
| exposure changed since | measured every view | 100.0 (100.0) | 0.00 | 8.0 | |
| exposure changed since | matrix reused | 100.0 (100.0) | 0.00 | 5.0 | 0/2 |

(Without the refine step; partly hidden LEDs are what it is for.) Found and wrong are the same as
measuring in every view. The white check is conservative: in the simulation even a changed white
balance decodes correctly with the old matrix (the division by the unmixed white absorbs it), but
real cameras' colour pipelines are not linear, so it re-measures. In strong blue light the blue
channel clips in the white, the check fails and the primaries are measured (no saving there).
The 3D demo walk renders no colour, so reuse across a whole walk is only tested per capture;
untested on a real phone.

**Not done:**
- *Deriving all-on from the code frames:* all-on is the capture's reference (registration, the
  LED mask that shows the strip switched, the brightness/clipping check before any code frame)
  and the per-pixel white the colour shares are divided by. The code frames light each LED in a
  channel only where its code bit is set (LED 0 is dark in all of them), so the white cannot be
  rebuilt for every LED. Dropping it would cost robustness for one frame.
- *Two intensity levels per channel* (2 bits per channel): dropped by the tester (issue #6).

## Several strips (rooms)

A room's strips are one reconstruction over the room-global LED index (the devices one after
the other, `rooms/RoomAddressing`). Nothing in the reconstruction needs to see all strips at
once: a view links if it shares enough located LEDs with the model (PnP) or detections with
one linked view (relative pose), so walking from strip to strip with two of them in the
picture for a few views chains them into one model.

What changes with several strips (`StripBreaks`, the indices where a strip begins):

- Consecutive indices across a boundary are not neighbours: no spacing or smoothness prior
  between them in the bundle adjustment, no interpolation or extrapolation across them, no
  scale from such pairs, no neighbour depth; the crowding and misfit checks don't compare the
  last LED of one strip with the first of the next.
- A strip none of whose LEDs is placed yet gets its first depth from its own LED spacing in the
  view (as the first view of a walk), not from the median depth of the other strips. Without
  this, a strip 2 m further away started 2 m off and pulled the bundle's focal length to 0.3-0.5
  (wrong links, then nothing located).
- The walk's captures wait for the slowest device, as in 2D (`CalibrationConfig.waitForSlowestDevice`).
- The demo room with two strips walks around a tree and a helix side by side.

`MultiStrip3DTest`: three strips in a row 1.5 m apart (a tree of 100 LEDs, a helix of 60, a
wavy wall of 60), a realistic walk (`RealisticWalkSim`: focal off by 4 %, unmodelled
distortion, 1-2 px noise, 65° emission): around each strip, and between neighbours three views
from further back with both in the picture. No view shows all three strips; the first and the
last are never in one view.

| strip boundaries | seed | linked views | located | mean err cm | mean err per strip cm | centre distance err A-B / A-C / B-C % | scale |
|---|---|---|---|---|---|---|---|
| no | 1 | 24/24 | 154/220 | 2.19 | 0.49 / 0.46 / 0.40 | 0.6 / 1.0 / 1.6 | +1.05% |
| no | 2 | 11/24 | 47/220 | 6.06 | 2.63 / - / - | 23.5 / - / - | +5.36% |
| no | 3 | 24/24 | 161/220 | 1.89 | 0.55 / 0.47 / 0.31 | 1.5 / 1.2 / 1.0 | +1.20% |
| yes | 1 | 24/24 | 157/220 | 1.58 | 0.46 / 0.47 / 0.39 | 0.6 / 1.1 / 1.5 | +1.12% |
| yes | 2 | 24/24 | 158/220 | 3.55 | 0.47 / 0.48 / 0.51 | 1.0 / 1.8 / 1.8 | +1.72% |
| yes | 3 | 24/24 | 162/220 | 1.83 | 0.54 / 0.53 / 0.31 | 1.4 / 1.2 / 1.1 | +1.20% |

Each strip on its own is as exact as a single strip (0.3-0.5 cm); over the room the scale error
of the whole map (1-2 %) dominates, so strips 3 m apart are a few cm off. ("Located" is about
70 %: the walk only covers the front of the room.)

### Redo one strip

"Redo <strip>" (3D map screen) loads the saved views without that strip's detections
(`RoomMaps.remapViews`, which also follows reordered, removed and added devices) and continues
the walk. The other strips keep the old views; new views of the moved strip with a neighbour in
the picture link it in. Simulated (strip moved by 40 cm; error of its LEDs with the map aligned
on the other strips only):

| moved | seed | new views | strip err cm | others err cm | complete new walk, strip err cm |
|---|---|---|---|---|---|
| wall (end of the row) | 1 | 9 | 3.7 | 1.3 | 4.0 |
| wall | 2 | 9 | 24.5 | 1.0 | 7.6 |
| wall | 3 | 9 | 5.0 | 0.9 | 10.5 |
| helix (the only link between the others) | 1 | 12 | 6.4 | 3.9 | 5.7 |
| helix | 2 | 12 | 14.1 | 16.3 | 2.4 |
| helix | 3 | 12 | 10.5 | 1.3 | 8.6 |

Measured this way even a complete walk places the end strip of this row 4-11 cm off (it hangs
on the small helix, and the map's scale error adds up over 3 m). Redo is about as good when the
other strips stay connected among themselves; if the moved strip was the only connection
between the others (the helix here), their old views fall apart into two groups that only the
new views join again, and a complete new walk is better.

## 3D effects and painting

Built 2026-12-23, without hardware at hand: everything is checked by JVM tests and by images
rendered on the JVM with the app's own projection code (no emulator).

### Room frame and front

- `MapGeometry3D` (package `map`) holds a 3D map for painting and effects: world positions in
  metres (y up along gravity), `estimated` (unseen LEDs, drawn hollow), the spacing and the
  room's **front**.
- The front is a heading `frontYaw`: the direction from the setup towards the viewer is
  (sin, 0, cos) in the map's world frame. The **room frame** turns the world about the vertical
  so that the front is +z: x = right as seen from the front, y = up, z = towards the viewer.
- Default: the heading of the first calibration view (the view with the smallest id), from the
  LEDs' centroid towards its camera. "Set as front" in the 3D view stores the current view
  heading in `LedMap3D.frontYaw` (saved in `<key>.3d.json`, also from the single-strip view).
- When the 3D map is saved again (views added), the reconstruction may have picked another
  reference camera, so its world frame may have turned. `MapGeometry3D.yawChange` fits the yaw
  between the old and the new map over the LEDs measured in both (least squares on the centred
  horizontal positions) and turns the saved front with it; with fewer than 6 such LEDs the front
  goes back to the default.

### Effect space

`EffectSpace` keeps the 2D positions `u`, `v` (unchanged, so the 2D effects look as before) and
adds `x`, `y`, `z`: the LEDs in the room frame, their bounding box scaled so the longest side is
0..1, centred on 0.5, plus `metresPerUnit`. Without a 3D map the 2D map stands up (x = u,
y = 1 - v, z = 0.5, metres from the median LED spacing at 30 LEDs/m), so 3D effects would run;
the app only offers them with a 3D map. The 2D positions come from the 2D map, or for a room
with only a 3D map from its front projection (`MapGeometry3D.frontProjection`, which is then
also the 2D view).

| effect | what | parameters | test |
|---|---|---|---|
| Spin | a vertical half-plane turns around the vertical axis through the origin in 3 s, with an afterglow of 2.2 rad behind it; LEDs on the axis stay dim | beam width (9-72°), clockwise / counter-clockwise (seen from above), axis (tap an LED) | the brightest LED is at the beam angle, the afterglow is behind, nothing ahead |
| Rain | vertical columns (5-25 cm, by size) with 3 drops each, random periods; a drop falls at 1.6 m/s with an 18 cm tail | column width, palette | a drop takes 0.31 s for 50 cm |
| Fire | two octaves of 3D noise moving up at 0.7 m/s; heat falls with the height above the lowest LED | flame height 0.25-2 m | the lowest LEDs are far brighter than the highest |
| Sweep (merged: Sweep, Wave, Rise) | Waves <= 1: one band from below the lowest to above the highest LED along the direction in 2.5 s, colour per band, optional trail (4 band widths, 35 %, the previous band's at 60 %); Waves > 1: crests every 1/waves units moving at 0.3 units/s, each a band of the width (at most half the wavelength: then cos², the old Wave) squared | waves, width, trail, colour or palette, direction (2D angle, presets Up/Down/… or a swipe) | old Wave settings give the same frames (±1/255), old Rise within 2/255 (`EffectMigrationTest`); LEDs peak in height order for Up; crests move at the speed |
| Ripple (merged: Ripple, Sphere) | rings (2D) or shells (3D map) from the origin every 2.2 s at 0.4 units/s; taps fire extra ones from the tapped point (2D taps drawn in 2D, LED taps in 3D); a trigger (later: a beat) fires one from the origin | ring width, origin | each LED peaks at distance / speed; taps start at the LED; old Sphere shells at the same radius over real time |
| Plasma (merged: Plasma, Nebula) | 2D value noise, or with a 3D map the former Nebula's 3D noise | blob size, palette | old Nebula frames identical |
| Breathe | disc (2D) or ball (3D map) around the origin | softness, origin | renders |
| Sweep / Rainbow in space | the 2D effects with a 3D direction: position = x·d (room frame), a plane perpendicular to d sweeps through the room | direction: a swipe on the 3D view | LEDs peak in height order for d = up; flat (2D) output unchanged; swipe conversion (below) |
| Path | a light along a user-drawn curve with keyframes (below) | head, tail, width, mode, speed; the path | arc length, timing, colours, projection, persistence |

**Sweep in 3D.** `EffectParams.inSpace` with `dir3X/Y/Z` (unit vector, room frame) replaces the
2D angle when there is a 3D map; a swipe on the 3D view sets them, the 2D slider, a 2D drag or
"Flat" clear `inSpace`. The swipe (dx, dy) on screen (y down) becomes
`dx · right - dy · up`, with the camera's screen axes in world coordinates
right = (cos yaw, 0, -sin yaw) and up = (-sin pitch · sin yaw, cos pitch, -sin pitch · cos yaw)
(`OrbitCamera.screenToWorldDir`), normalized, then turned into the room frame
(`MapGeometry3D.toRoomDir`). Tests: on the front view right/up are room +x/+y; turned 180° a swipe
right is room -x, turned 90° it is "to the back"; from above, up leans to the back by the pitch;
for 50 random cameras and fronts a point moved along the direction moves along the swipe on
screen.

**Path.** A light along a smooth curve through control points (keyframes), 2D and 3D:

- Curve: centripetal Catmull-Rom (Barry-Goldman form, α = 0.5: no cusps or self-intersections at
  uneven spacing; equivalent to a cubic Bézier spline through the points), mirrored end points for
  open paths, closed paths wrap. `PathCurve` samples 48 points per segment, keeps the cumulative
  arc length, the arc length at each control point, and answers nearest-point queries.
- Speed: one per point (0.1-3 m/s), linear in arc length between points. Travel time is integrated
  exactly: over a stretch of length L with the speed going from v0 to v1,
  t = L · ln(v1/v0) / (v1 - v0) (L / v for equal speeds); inverse s(τ) = v0 (e^{kτ} - 1) / k with
  k = (v1 - v0) / L (`PathTiming`). The effect's Speed slider multiplies everything (effect time).
- Colour: OKLab mix of the two neighbouring keyframes by arc length. Each LED gets the colour at
  its own place on the path (precomputed): the head shows the colour of where it is, the tail keeps
  the colours it passed (chosen over "the head's colour everywhere", which makes the tail a single
  colour and hides the keyframes).
- Per LED (`PathTrack`, built once per path change: 9 ms for 25 points and 2000 LEDs on the
  desktop JVM): its nearest curve point s_led and distance d_led. Per frame: head s_h(t);
  behind = (s_h - s_led) · direction (wrapped on closed loops); level = max(head bump over the head
  radius, tail (1 - behind/tail)² for 0 < behind < tail); times (1 - (d_led/width)²)²; LEDs farther
  than the width stay dark. No allocation per frame.
- Modes: Loop (an open path runs on past its end until the tail is out, then starts again; a closed
  one goes round), Ping-pong (back along the same speed profile), Once (a tap restarts it).
- Free points (owner, after the mock): besides points snapped to LEDs, free points in space (room
  frame, metres, may lie outside the LEDs' box) so a path can shoot out of view and come back;
  LEDs only light where the curve passes near them, and time runs on meanwhile. 3D view: a tap on
  empty space adds a free point on the plane parallel to the screen through the selected point
  (else the LED nearest on screen, else the room centre; `OrbitCamera.unproject`); dragging a
  point moves it in the screen plane at its depth (dropped within 14 dp of an LED it snaps there);
  turn the model and drag again to change the depth, or "Farther / Nearer" (10 cm along the view
  direction, `OrbitCamera.towardsViewer`). On the 2D map free points are map positions.
- Width per keyframe (owner): each point has a width (2-50 cm, default 8 cm), linear in arc length
  between points like the speed; each LED uses the width at its own place on the path
  (`PathTrack.ledWidth`). The global Width slider scales all of them (0.25-4x); the tail length
  stays global.
- Space: 3D (room-normalized positions) if the space is 3D and no point is a free 2D point, else
  on the 2D map (u, v; free points in space are then left out, as they are without a 3D map). Metres per unit: the 3D extent, or for 2D the LED spacing (2D maps assume
  30 LEDs/m; a 3D room's 2D view uses its 3D spacing over the median 2D step).
- Stored per room (`paths/<storage key>.json`, `rooms/LightPaths`): several named paths, the
  selected one; a point is `(deviceId, led)` or a free `(u, v)` with colour and speed, so points
  follow device reorders; in a single-strip view points of other strips are left out.
- Editing: in effects mode with Path selected, "Edit path": tap an LED (2D: also free space)
  appends a point; drag a point onto an LED moves it (2D: or to a free spot); tap selects; long
  press or "Delete point" removes. The overlay draws the curve in the keyframe colours (projected
  from 3D in the 3D view) and numbered points.
- Demo paths: every demo room starts with one (`rooms/DemoPaths`): the 3D room's "Up the tree"
  (13 points a quarter turn apart up the tree, slowing to 0.12 m/s at its top, then out to a free
  point 1 m behind the room at 2.5 m/s and back to three points on the shelf's lowest row; amber,
  pink, blue, green), the 2D demos along their strips with a fast free point beside the map.

All effects allocate nothing per frame (checked with the thread allocation counter in
`Effects3DBenchmarkTest`; `EffectPalette.hsv` used to allocate a `Triple` per LED, now fixed).
Benchmark, 2000 LEDs (tree 600 + helix 400 + shelf corner 500 + free-form 500), desktop JVM,
1000 frames after warm-up (measured before the merge of issue #5: Rise, Sphere, Nebula and Wave
are now Sweep, Ripple and Plasma, which cost the same in 3D):

| effect | ms/frame | effect | ms/frame |
|---|---|---|---|
| Sweep | 0.013 | Rise | 0.015 |
| Ripple | 0.023 | Sphere | 0.026 |
| Rainbow | 0.037 | Spin | 0.077 |
| Breathe | 0.039 | Rain | 0.103 |
| Plasma | 0.078 | Fire | 0.142 |
| Chase | 0.005 | Nebula | 0.153 |
| Path | 0.011 | Wave | 0.060 |

Path (25 points over the 2000 LEDs, run of 2026-12-23): 0.011 ms per frame, 0 bytes allocated per
frame; its set-up on a path change (curve, timing, nearest point per LED) 9.1 ms.

Even 10-20x slower on a phone this is ≤ 3 ms of the 20 ms frame (50 fps). The player still
copies the frame once for the screen and builds the `LedFrame` (as before).

### 3D view and painting

- `OrbitCamera`: perspective orbit around the bounding-box centre, the eye 3.5 radii away;
  `yaw` is the heading the eye looks from, so `yaw = frontYaw` is the front view. One finger
  (View tool, effects mode) or two fingers turn it like a globe, pinch zooms (0.4-8x), double
  tap returns to the front view (pitch 0.25 rad).
- `Projection3D` projects all LEDs into reused arrays and keeps the drawing order by depth
  (insertion sort, nearly linear frame to frame). LEDs are drawn far to near, radius ×0.65-1.35
  and alpha 0.45-1 from the far to the near side; unseen LEDs as rings, the strip as a faint line
  between neighbours (not across strips), a floor ring with an arrow towards the front.
- **Picking** (`pick`): the LED nearest to the finger on screen within 28 dp; among those within
  6 dp of the nearest, the one nearest to the camera wins (so the front strip is hit rather than
  the one behind it). A finger move is sampled every 6 dp (`pickAlong`), so fast strokes leave no
  gaps.
- **Brush, Reach: Visible (default; owner's decision 2026-12-23)**: only what is visible from the
  current angle. `Projection3D.visibleWithin(x, y, r, tol)`: the LEDs whose screen position is
  within the disc radius r of the finger; the nearest to the camera of them sets the depth d0;
  only LEDs with depth ≥ d0 - tol are painted. r = the brush's world radius at the scene centre's
  scale (`StrokeSize.discPx`, at least a fingertip: 12 dp at the default size), so the disc shown
  matches the size control; tol = the brush radius, at least two LED spacings, at most 10 cm
  (`StrokeSize.depthTolM`: 10 cm by default; the cap is my addition: without it a 30 cm brush
  reached the back of a 26 cm helix, i.e. "visible" would depend on the brush width). A strip 25 cm behind the front one is not painted,
  one 3 cm behind is (it is not really hidden), and a strip curving away at the front is (its
  depth changes slowly across the disc). Along a stroke every 6 dp sample has its own d0
  (`visibleAlong`). The disc is drawn at the finger (a ring) and in the middle while the size
  changes. Seen through a gap (nothing in front), the strip behind is the front there and is
  painted: that is what you see. Tests (`VisibleBrushTest`): two strips one behind the other,
  tree and helix front vs back, the view turned 180° paints the other side and nothing of the
  first, a strip curving away, strokes.
- **Brush, Reach: Through**: the old sphere: around each picked LED every LED within the radius
  in space is painted (`MapGeometry3D.withinSphere`): a strip 3 cm behind is painted, one 20 cm
  behind is not. A translucent sphere shows the reach at the picked LED. (The earlier third mode
  "Under finger", every LED under the disc at any depth, was dropped for the two-way switch; old
  saved settings become Visible.)
- **Light**: the visible rule as well, intensity `LightTrail.falloff(screen distance to the finger's
  move, r)`; the light trail fades as in 2D. **Tap** toggles the picked LED.
- The painted state is the one `MapPainter` of the room (indices are room-global), so 2D and 3D
  views show and change the same colours; painting stops an effect as before.

### Merged effects and presets (issue #5)

Effects overlapped in 3D (Sweep and Wave, Ripple and Sphere, Plasma and Nebula), so they were
merged, and every effect uses 3D when the room has a 3D map (`EffectSpace.is3D`); only Spin, Rain
and Fire need one, and the "3D" badges are gone. `EffectKind.fromSaved` / `EffectMigration` read
the old names (`WAVE`, `RISE`, `SPHERE`, `PLASMA3D`) and convert their parameters: Wave's
wavelength λ = 0.12 + 0.8·size becomes waves = 1/λ and a crest width of λ/2 (exactly the old cos²
profile, also for long waves: the width slider stretches to reach λ/2); Rise's band width
(5-35 % of the room height) becomes Sweep's width in effect units with the room's height range,
its 3 s pass Sweep's 2.5 s by a speed shift of log4(2.5/3)/2, trail 1; Sphere's shell width and
speed are scaled to Ripple's. One limit: Sweep's narrowest band is 4 % of the room, so Rise's
narrowest bands in flat rooms come out a bit wider.

**Presets** (`rooms/Presets`) store the kind name and all `EffectParams`, and for the positions
**anchors** (`rooms/Anchors`): the point's offsets to about ten LEDs by identity (the 4 nearest
and the nearest in each of ±x, ±y(, ±z) cones), in the effect space they were made in. Resolving
fits a weighted similarity transform (weights 1/(d + ε)², ε = half the median distance; 2D:
closed-form angle; 3D: Horn's quaternion method by power iteration; both with a 5 % pull towards
no rotation so that LEDs on a straight piece do not turn the point around the strip; scale
clamped to 0.25-4) from the old offsets to the LEDs' new positions and takes the image of the
point. Because only identities and relative offsets are stored, it does not matter that a new
calibration has another frame, scale or bounding box (the normalization changes too). Tests
(`AnchorsTest`): the demo room recalibrated with 1-2 cm noise, turned by up to 1.2 rad and
shifted gives the origins back within 4 cm; a 2D map turned 20°, scaled 1.3 and shifted within
4 px (and the 2D direction turns by the same 20°); moving the shelf by 50 cm moves a point near
it by 50 ± 4 cm while one near the tree stays; an exact 3D similarity (oblique axis) is undone
within 1 %. Free path points (`PathPoint.anchor`) use the same; the ViewModel relocates the
current settings and the paths when a map is replaced (`setupPainting`).

**Playlist**: `playlist/PlaylistRunner` (pure: order, shuffle with a fresh order per round and
no repeat at round borders, switch times scheduled from the previous switch, a clock jump starts
the next entry now) driven every 250 ms by the ViewModel; `EffectPlayer.crossfadeTo` keeps the
old effect running with its own time and blends per channel with a smoothstep. The foreground
service (`playlist/PlaybackService`, connectedDevice, partial wake lock) only keeps the process
and CPU alive and shows the notification; the frames come from the room's ViewModel, which owns
the output (`PlaybackBridge` connects them). That ViewModel is process-scoped (`AppScope`), and the
service runs whenever anything streams (playlist, effect, painting: `DeviceViewModel.syncPlayback`),
so all of them survive the screen going off, the app going to the background and the activity
being finished (back out of the app); with nothing streaming, finishing the activity closes the
room (`uiClosed`).

**Music** (issue #5, part 3): `music/MusicAnalyzer` (FFT 1024 / hop 256, bands with auto-gain,
spectral-flux onsets, tempo by autocorrelation with a 120 BPM log-Gaussian prior plus half the
correlation at twice the lag, comb-refined period, comb phase over 8 beats with the newest tooth
at half weight, PLL with outlier rejection: off-clock phase measurements are not followed unless
they persist 4 s, the period follows the estimate only while the onsets are periodic, a tempo
change re-anchors after 0.75 s) runs on its own thread (`MusicEngine`, input `MicAudioInput` or
`DemoAudioInput`). Beats are reactive: `music/BeatDetector` triggers on onsets of a
short 512-point spectrum (low band level jump/median/peak + significant mid flux, threshold
median + k·MAD with floors, refractory) and `MusicReactor` fires at the next frame; the clock
(mapped to the monotonic clock) only fills in missed beats, the latency offset (+ half a frame)
ahead, while at least 60 % of its beats had a trigger (`MusicAnalyzer` agreement), and gives the
bar and the tempo reactions; `MusicLayer` in
the player applies `EffectParams.modulations` (or `EffectKind.musicDefaults` until
`reactionsSet`): triggers (`Effect.trigger`, `setBeatDriven`), steps (effect time eased in over
45 ms per beat), tempo lock (`Effect.cycleSeconds` per 1/2/4/8 beats, phase pulled to the beat
count), size/brightness, sparkles, palette steps. All of it fades with `ModInputs.live` (0 when
off or silent). The playlist can switch every N bars (`Playlist.bars`, via `MusicReactor.onBar`;
the runner's time is paused meanwhile) and has Hold (`PlaylistRunner.pause/resume`). Crossfade
default 3 s.

### Demo

"3D room" on the start screen: three simulated strips (tree 150, helix 100, shelf corner 100)
placed side by side as in the 3D walk's demo scene (`DemoScene3D.layout`). On first open it gets
a ready-made 3D map (`DemoScene3D.map`): five views from -60° to +60° around the front at 1.4 m;
LEDs seen from two of them at least 10° apart are LOCATED (±3 mm noise), from one ONE_VIEW, from
none UNSEEN (hollow). The strips' 2D layouts (for the 2D calibration camera) are their front
view. "3D map › Add views / Start over" walks the same scene with the virtual camera.

### Images

`Effects3DImagesTest` writes, with java.awt and the same `OrbitCamera` / `Projection3D`
(`Render3D`; Compose screenshot tests were not set up: Roborazzi/Paparazzi with AGP 9.5 /
Kotlin 2.5 / compileSdk 37 is not a quick fit):

- `app/build/effects3d/effect-<kind>.png`: every effect (the 2D ones too, on the front view), 6
  frames (0-2.5 s) over the tree, the helix, the shelf corner and the 3-strip room;
- `app/build/effects3d/paint-3d.png`: the paint view after a brush stroke over the tree (with the
  sphere preview), a dab on the helix, a stroke and the light trail on the shelf, from the front
  and turned 63°.
- `app/build/effects3d/sweep-3d.png` (`PathAndSweepImagesTest`): Sweep in space for two swipes
  (up on the front view; right-down on a view turned 63°), 6 frames each, with the arrow.
- `app/build/effects3d/path.png`: the Path effect, 6 frames over one run, on the 3D room and on the
  2D demo strip (a flat map), with the curve and numbered points drawn over it.
- `app/build/effects3d/paint-visible-vs-through.png`: one stroke across the helix with a 30 cm
  brush, Visible vs Through, from the front and from behind.
- `app/build/effects3d/merged-effects.png` (`MergedEffectsImagesTest`): Sweep with one band vs
  four waves going up, one band vs three waves along a swiped direction, Ripple on a 2D map
  (circles) vs with the 3D map (shells), 4 frames each.
- `app/build/effects3d/crossfade.png`: the crossfade from "Ocean waves" to "Shells from the tree
  top" (1.5 s), every 0.25 s.
- `app/build/effects3d/music-reaction.png` (`music/MusicImagesTest`): Ripple and Spectrum reacting
  to the synthetic 124 BPM beat over 2 bars (frames 40 ms after each eighth), with the waveform,
  the true beats and when the light of each fired beat shows.
- `app/build/effects3d/beat-detection.png` (`music/BeatDetectionImagesTest`): onset strength,
  threshold, true kicks and triggers over 24 s of synthetic music fading in from -30 dB, dense,
  dropping by 18 dB and fading out.
- `app/build/effects3d/colors-strip-vs-screen.png` (`effects/ColorImagesTest`): the old and new
  default colours and every palette on screen, on a strip sent raw, and on a strip corrected.

### Not built / open

- Music: only tested on synthetic tracks (and not on a phone): real mixes, a phone mic at party
  volume (clipping, the room's echo) need a real try; the detector's tuning comes from synthetic
  kicks and may need adjusting for real ones. Bars start
  where bass minus mids is strongest (a kick without a snare), which may pick beat 3; the
  playlist's "every N bars" counts from there.

- No hardware test yet. On a real strip check: the front default (is the first view really
  "the front"?), whether 10 cm is a good default brush, the rain speed and fire height in a real
  room, and the 3D view's frame rate with ~1000+ LEDs on the phone (the drawing, not the effects,
  is the expensive part: one radial gradient per lit LED).
- Fire starts at the room's lowest LED: a strip high up on a shelf burns only with a large flame
  height.
- Path: an LED takes one place on the path (its nearest point), so where the path passes the same
  LED twice it lights only on one pass. The set-up (nearest point per LED) runs on the main thread
  at every path edit (9 ms for 2000 LEDs on the desktop; a phone is slower).
- Path in the 2D view of a 3D room: free points in space are not shown there (no 2D position).
