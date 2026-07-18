# Fish Tank VR

Head-coupled perspective for Minecraft. A webcam tracks your head; the on-screen
projection is rebuilt each frame as an **off-axis (asymmetric) frustum**, so the monitor
stops being a screen and starts being a window onto a 3D diorama.

Client-side Fabric mod. Nothing is synced; no server component exists or is needed.

## Status

| # | Deliverable | State |
|---|---|---|
| 1 | Fabric mod scaffold (26.2) | written, **not yet compiled** |
| 2 | Python head tracker | written, **not yet run** |
| 3 | UDP receiver in the mod | written, **not yet compiled** |
| 4 | Off-axis mixin | **blocked** — see below |
| 5 | Config + toggle key + culling fix | not started |

Nothing in this repo has been executed yet: the machine it was written on has no JDK and
no real Python install. Treat every line as unverified until the first successful build.

## Prerequisites

- **JDK 25** — required by Minecraft 26.2. [Adoptium Temurin 25](https://adoptium.net/)
- **Python 3.12** — *not* newer. `mediapipe` 0.10.x publishes wheels for 3.9–3.12 only.
- Gradle is **not** needed; the committed wrapper fetches 9.5.1 itself.

## Stack

Verified against upstream, not from memory:

| Component | Version |
|---|---|
| Minecraft | 26.2 |
| Fabric Loom | 1.17.16 |
| Fabric Loader | 0.19.3 |
| Fabric API | 0.155.2+26.2 |
| Gradle | 9.5.1 |
| Java | 25 |

Note that `build.gradle` has **no `mappings` line**. From the 26.x series Minecraft ships
unobfuscated and Loom no longer takes a mappings input. Adding `officialMojangMappings()`
or a Yarn dependency is 1.21.x-era advice and will break the build here.

## Running the tracker

The tracker is fully standalone — get it working before touching Minecraft.

```bash
cd tracker
python -m venv .venv
.venv\Scripts\activate          # Windows
pip install -r requirements.txt

python head_tracker.py           # debug window with live x/y/z overlay
```

In a second terminal, confirm packets are actually on the wire:

```bash
python udp_listener.py
```

This mimics the mod's receiver exactly, so if numbers scroll there, the tracker and the
wire format are correct and anything that fails later is on the Java side.

### Calibration

Two measurements dominate accuracy. Both are worth doing properly:

```bash
python head_tracker.py --calibrate
```

1. **Focal length** — the calibration helper above measures it. The FOV-derived fallback
   is only a guess.
2. **Your interpupillary distance** — set `INTERPUPILLARY_DISTANCE_CM`. Every depth
   estimate is scaled by this, so a 5% error here is a 5% error in every reported `z`.

Also set `CAMERA_OFFSET_Y_CM` to how far the webcam sits above the centre of the visible
screen area. Getting it wrong tilts the whole illusion.

## Coordinate convention

Origin is the centre of the **visible screen area** (not the webcam, not the bezel).
Units are centimetres throughout the wire protocol.

- `x` — positive to your right
- `y` — positive up
- `z` — perpendicular distance from the screen plane, always positive

Wire format is one JSON object per datagram to `127.0.0.1:5005`:

```json
{"x": -3.4, "y": 5.1, "z": 62.0}
```

## Configuration

`src/client/java/dev/markus/terrarium/config/TerrariumConfig.java`.

`screenWidthCm` / `screenHeightCm` currently hold **placeholder values for a 27" 16:9
panel**. Measure your own visible image area, excluding the bezel, and replace them.
These define the physical window the frustum projects through; if they are wrong the
scene visibly shears as you move.

## Why deliverable 4 is blocked

The off-axis mixin needs the exact method in `GameRenderer` that builds the projection
matrix in 26.2. That name should be read from the real decompiled source, not guessed
from 1.21.x tutorials — the API has moved. Once a JDK is installed:

```bash
./gradlew genSources
```

then read the generated `GameRenderer` and pick the injection point. The plan from there,
per the agreed order:

1. Inject a **static** off-axis matrix first, purely to prove the injection point is
   reached and that it controls what is drawn. A hardcoded skew is unmistakable on screen.
2. Only then feed live head data through `OffAxisProjection.create(...)`.

The projection maths itself is already written and independent of any Minecraft internals:
`src/client/java/dev/markus/terrarium/math/OffAxisProjection.java`.

## Next steps

```bash
./gradlew build          # first real verification of the scaffold
./gradlew runClient      # launch; watch the log for the UDP listener line
./gradlew genSources     # unblocks the mixin work
```
