# 3D mapping: design

Status: agreed with the owner on 2026-12-23. UX drafts are on the canvas at
https://claude.ai/artifact/Nj7tTAbNu9QDyegeWggvbC, pages "3D mapping" and
"3D calibration process".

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
