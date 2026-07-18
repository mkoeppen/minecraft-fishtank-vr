# Fish Tank VR

Head-coupled perspective for Minecraft. A webcam tracks your head; the on-screen
projection is rebuilt each frame as an **off-axis (asymmetric) frustum**, so the monitor
stops being a screen and starts being a window onto a 3D diorama.

Client-side Fabric mod. Nothing is synced; no server component exists or is needed.

## Status

| # | Deliverable | State |
|---|---|---|
| 1 | Fabric mod scaffold (26.2) | ✅ builds |
| 2 | Python head tracker | ⚠️ written, **never executed** — no Python installed |
| 3 | UDP receiver in the mod | ✅ verified in game, including malformed input |
| 4 | Off-axis mixin | ✅ verified in game, static test pose |
| 5 | Toggle key, culling fix, view-bob suppression | ✅ verified in game |
| — | Live head data driving the projection | ⛔ blocked on the tracker |
| — | Diorama scene, fixed viewpoint | not started |

Everything marked ✅ was observed working at runtime, not merely compiled.

## Prerequisites

- **JDK 25** — installed and verified (Temurin 25.0.3).
- **Python 3.12** — *not* newer. `mediapipe` 0.10.x publishes wheels for 3.9–3.12 only;
  on 3.13+ the install fails to resolve. **Still missing.**
- Gradle is not needed; the committed wrapper fetches 9.5.1 itself.

## Usage

```bash
./gradlew runClient
```

Load a world, then press **F8** to toggle the diorama view. The HUD and the held item
hide with it — `renderItemInHand` is gated on the same flag, so one switch covers both.

Until the tracker runs, the projection uses a fixed test pose
(`TerrariumConfig.useStaticTestPose`), which produces a visibly sheared, zoomed view with
no dependency on a webcam or the network.

**The zoom is correct, not a bug.** A 33.6 cm tall screen viewed from 60 cm subtends 31.3°
vertically, and that is the true geometric field of view. Minecraft's ~70° default is a
wide-angle exaggeration unrelated to where you actually sit. The narrowness stops being
noticeable once head motion supplies parallax.

## Configuration

`src/client/java/dev/markus/terrarium/config/TerrariumConfig.java`

| Field | Meaning |
|---|---|
| `screenWidthCm` / `screenHeightCm` | **Placeholder 27" values — measure yours.** Visible image area, excluding bezel. Defines the window the frustum projects through; wrong values visibly shear the scene. |
| `worldScale` | Blocks per centimetre of real-world head movement. Larger feels life-sized but amplifies tracker jitter. |
| `referenceEyeZCm` | Your habitual viewing distance. Only deviations from it move the camera along the view axis. |
| `cullFrustumFovDegrees` | 120° — confirmed sufficient, no edge popping observed. |
| `useStaticTestPose` | Set `false` to switch from the fixed test pose to live tracker data. |

## Running the tracker

Fully standalone — get it working before involving Minecraft.

```bash
cd tracker
python -m venv .venv
.venv\Scripts\python.exe -m pip install -r requirements.txt

.venv\Scripts\python.exe head_tracker.py    # debug window with live x/y/z overlay
.venv\Scripts\python.exe udp_listener.py    # second terminal: packets on the wire
```

Calling the venv's interpreter directly is deliberate. `.venv\Scripts\activate` fails on
a default Windows PowerShell with `PSSecurityException`, because the execution policy
blocks unsigned scripts. Activation buys nothing here, so there is no reason to relax a
system-wide security setting for it.

The model weights are not in the repo (3.6 MB binary). Fetch once:

```bash
curl -o models/face_landmarker.task https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
```

### Calibration

Two measurements dominate accuracy:

1. **Focal length** — `python head_tracker.py --calibrate` measures it. The FOV-derived
   fallback is only a guess.
2. **Your interpupillary distance** — set `INTERPUPILLARY_DISTANCE_CM`. Every depth
   estimate scales with it, so a 5% error becomes a 5% error in every reported `z`.

Also set `CAMERA_OFFSET_Y_CM` to how far the webcam sits above the centre of the visible
screen area; getting it wrong tilts the whole illusion.

## Wire protocol

One JSON object per datagram to `127.0.0.1:5005`, centimetres throughout. Origin is the
centre of the visible screen area — not the webcam, not the bezel.

```json
{"x": -3.4, "y": 5.1, "z": 62.0}
```

`x` positive to your right, `y` positive up, `z` perpendicular distance from the screen
plane (always positive; non-positive values are rejected as degenerate).

## Implementation notes

Things that cost time to discover and are easy to get wrong again:

**No `mappings` line in `build.gradle`.** From 26.x Minecraft ships unobfuscated and Loom
takes no mappings input. Adding `officialMojangMappings()` or Yarn is 1.21.x-era advice
and breaks the build.

**The projection matrix is built in `Camera`, not `GameRenderer`.** In the 26.x
render-state architecture `Camera.extractRenderState` bakes it into
`CameraRenderState.projectionMatrix` and `GameRenderer.renderLevel` merely copies that
field. Hooking `GameRenderer` per older tutorials targets the wrong place.

**Minecraft uses reversed-Z.** `Projection.getMatrix` passes the far distance as JOML's
near argument and vice versa. `OffAxisProjection` mirrors that swap, and measures the
frustum extents on the matching plane. The intuitive ordering renders the scene sorted
back-to-front and fails silently rather than loudly.

**Both the frustum shear and the eye translation are required.** The shear alone only
skews the image, which reads as distortion. Parallax — near things sliding further than
far things — is what the brain reads as depth.

**API names that moved:** `fabric-key-mapping-api-v1` / `KeyMappingHelper` (not
`KeyBindingHelper`), `KeyMapping.Category` is a record over `Identifier` (not a String),
and `Options.hideGui` is gone — use `Hud.toggle()`.

## Stack

| Component | Version |
|---|---|
| Minecraft | 26.2 |
| Fabric Loom | 1.17.16 |
| Fabric Loader | 0.19.3 |
| Fabric API | 0.155.2+26.2 |
| Gradle | 9.5.1 |
| Java | 25 |
