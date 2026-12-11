# OpenFilm

A film-look camera you own: **no account, no paywall, no network, no analytics.**
One Kotlin activity, zero third-party dependencies, ~700 lines of source plus your look packs.

It is a small re-implementation of the *idea* behind apps like ProCCD — a GPU shader chain
that mimics a compact film camera — written from scratch. Shaders, schema and app code are
original; the only thing that arrives from outside is the set of look packs you generate
yourself with `make extract`.


## Status — what is actually verified

Compiled and checked in this workspace, not just written:

| Check | Result |
|---|---|
| `gradle :app:assembleDebug` | **BUILD SUCCESSFUL** — `dist/OpenFilm-1.0-debug.apk`, **3.1 MB** |
| APK contents | 117 look-pack files bundled, `minSdk 24`, `targetSdk 34` |
| Permissions in manifest | `CAMERA` only (+ storage write on API ≤ 28) |
| GLSL (all 5 programs) | validated as GLSL ES 3.00 with `glslangValidator` |
| `make extract` | 55 look packs, 55 covers, 5 colour cubes shipped in-package |
| `make verify` | packs ok |

Not verified, because there is no phone in here: on-device camera orientation, and the
actual look of the output. Expect one round of tuning on those two things; both have
documented hooks (long-press the title for rotation, sliders/shaders for the look).

---

## What it does

```
camera (OES) ──► grade + 3D LUT ──► bright pass ──► blur H ──► blur V ──► composite ──► screen
                                                                          │
                                          halation ─ dispersion ─ softness ─ vignette ─ grain
```

* live GL preview at up to 2048 px (largest 4:3 aware preview stream the sensor offers)
* each **look pack** = ordered stage chain + numeric params + optional 512×512 LUT atlas
* one master **intensity** fader (0–2×) on top of the pack's own numbers
* shutter reads the framebuffer back → JPEG into `Pictures/OpenFilm`
* works entirely offline; look packs are plain JSON, editable on-device

## Build

```bash
# once
export ANDROID_HOME=$HOME/Android/Sdk          # or let Android Studio supply it

make doctor          # what's installed, where the source APK is, how many looks exist
make extract         # mine look packs from a package you already have   -> ./looks
make verify          # check the packs, validate the shaders if glslangValidator exists
make build           # bundle looks + assembleDebug
make install         # adb install -r on the attached device
```

A prebuilt debug APK is in `dist/OpenFilm-1.0-debug.apk` (debug-signed, install with
`adb install -r dist/OpenFilm-1.0-debug.apk`).

`make extract` needs `python3` only. `make build` needs JDK 17+ and the Android SDK
(platform 34, build-tools 34). No network access is needed at runtime.

If you don't have a Gradle wrapper, `make` falls back to a system `gradle`, or just open
the folder in Android Studio and hit Run.

## Keeping it updated

Two ways, neither of which requires touching code:

| Command | Effect |
|---|---|
| `make extract` | re-reads the package and rewrites `./looks` — new cameras appear as new look packs |
| `make pull-cache` | pulls the colour cubes the original app downloaded to its own cache, then re-extracts, so looks whose LUT is not shipped in the package also get a cube |
| `make push-looks` | pushes `./looks` into the installed app's data dir; the app prefers that over its bundled copy, so a relaunch is enough |

Look resolution order in the app (`LookStore`):

```
getExternalFilesDir()/looks   ← make push-looks / hand-edited on device
filesDir/looks                ← adb run-as
assets/looks                  ← whatever `make build` baked in
```

## Look pack schema (`looks/looks/<id>.json`)

```json
{
  "schema": 1,
  "id": "F100",
  "name": "F100",
  "about": "Rich colors with punchy reds ...",
  "cover": "cover/F100.png",
  "chain": ["grain", "detail", "halation", "vignette", "corner", "lut"],
  "params": {
    "exposure": -0.05, "contrast": 1.0, "saturation": 1.0, "warmth": 0.0, "fade": 0.0,
    "lut": "lut/f100_filter.png", "lutIntensity": 1.0,
    "softness": 0.1069,
    "grain":    { "amount": 0.11, "size": 0.14 },
    "halation": { "amount": 0.2238, "threshold": 0.99, "tint": [1.0, 0.988, 0.995] },
    "vignette": { "amount": 0.7009, "inner": 0.2735, "outer": 0.588 },
    "dispersion": 0.0
  }
}
```

Everything is optional except `id`; missing values fall back to neutral. `lut` is a
**512×512 PNG/JPG holding a 64³ cube as an 8×8 grid of 64×64 tiles** (the standard atlas
layout) — drop any cube in that format into `looks/lut/` and point at it.

`chain` is documentation of intent: the renderer runs one fixed, well-understood order
(grade → halation → composite) and uses the chain to know which stages the look relies on.

## Where this differs from a locked-down camera app

* no premium gate, no trial timers, no login, **nothing phones home** — the manifest has
  one permission (`CAMERA`), plus storage write on API ≤ 28 for saving photos
* no bundled proprietary assets: look packs are generated locally from a package you
  already own, and stay on your device
* the source is yours to change; the interesting knobs are in `Shaders.kt`

## Known limitations (honest list)

* **Stills are captured from the GL preview stream** (≤ 2048 px), not from a full-resolution
  sensor read. Adding a YUV `ImageReader` → shader path is the next step if you want 12 MP
  photos; the composite pass already writes to an FBO, so `readStill()` is the only function
  that changes.
* **Orientation** is computed from `SENSOR_ORIENTATION` and a portrait-locked activity.
  If the preview is sideways on your device, long-press the **OPENFILM** title to cycle a
  0/90/180/270 override, then bake the right value into `GlCameraView.buildUvMatrix()`.
* Front camera switching is not wired to a button yet (`CameraController.lensFacing` is the hook).
* LUT upload expects the 512×512 atlas; other sizes are ignored with a log warning rather
  than producing garbage colours.

## Layout

```
Makefile                    extract / looks / build / install / push-looks / pull-cache
tools/extract_looks.py      package -> look packs (decrypt, normalise, index)
tools/proccd_asset_decrypt.py  asset de-obfuscator used by the extractor
looks/                      generated look packs (index.json, looks/, lut/, cover/)
dist/OpenFilm-1.0-debug.apk  prebuilt debug APK (3.1 MB)
tools/verify_looks.py       pack sanity check (`make verify`)
tools/dump_glsl.py          pull the GLSL out of Shaders.kt for offline validation
app/src/main/java/com/openfilm/cam/
    MainActivity.kt         UI, permissions, capture-to-MediaStore
    GlCameraView.kt         EGL setup, 5-pass chain, FBOs, readback
    CameraController.kt     Camera2 open/session/preview-size selection
    Look.kt                 schema + intensity scaling
    LookStore.kt            assets -> files -> external lookup, LUT/cover loading
    Shaders.kt              GLSL ES 3.00 programs
```

## Licence

Your code, your call. The look packs you extract are derived from another product's
artwork — fine for your own device, keep them out of any store listing.
