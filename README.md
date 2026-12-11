# OpenFilm

A film-look camera you own: **no account, no paywall, no network, no analytics.**
OpenFilm is a separate Android Camera2/OpenGL ES app built with platform APIs and Kotlin.

The camera UI, rendering pipeline, and current filter layer are OpenFilm implementations.
This project does not use a commercial camera app's decompiled application source. The
existing look packs are separate data/artwork; keep them private unless you have the rights
to redistribute them.


## Status — current source snapshot

| Check | Result |
|---|---|
| `python3 tools/verify_looks.py looks` | **PASS** — 55 looks, 55 covers, 52/55 LUT cubes found |
| `python3 tools/dump_glsl.py /tmp/of-glsl` | **PASS** — extracted all 5 shader programs |
| Android compile | **Not run here** — this workspace has no Gradle installation or Android SDK |
| GLSL validator | **Not run here** — `glslangValidator` is not installed |
| On-device preview / camera controls | **Not tested** — requires an Android device |

The uploaded baseline README described an earlier successful APK build. No APK is included
in this source snapshot, and the Phase 1 edits have not been rebuilt in this environment.

---

## What it does

```
camera (OES) ──► grade + 3D LUT ──► bright pass ──► blur H ──► blur V ──► composite ──► screen
                                                                          │
                                          halation ─ dispersion ─ softness ─ vignette ─ grain
```

* live Camera2 preview with a GPU look pipeline; the current selected effect is also used for capture
* 55 camera-style look packs with numeric grading and optional 512×512 LUT atlases
* a camera-look carousel with a context-specific row of OpenFilm-authored sub-filters underneath; selections and strength are remembered per camera look (the variants are not verified ProCCD presets)
* a dedicated Frames screen with six OpenFilm border previews, a persistent frame selection, and borders applied to saved photo/booth captures
* Camera2 exposure compensation, manual ISO/shutter presets where supported, white-balance presets, pinch zoom, and tap-to-focus
* existing photo/booth modes, flash, 3s/10s timer, grid, crop ratios, front/back switching, optional date stamp, and save to `Pictures/OpenFilm`
* works offline; look packs are plain JSON and editable on-device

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

No APK is bundled with this source archive. After installing the Android SDK, build with
`make build`; the debug APK will be created by Gradle under `app/build/outputs/apk/debug/`.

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
* OpenFilm camera UI and rendering code are separate from the commercial application source
* this source archive contains user-provided look-pack artwork/data; keep those assets private unless you have redistribution rights
* the app label and interface use OpenFilm branding; attribution/provenance for the look packs is not removed
* the source is yours to change; the rendering knobs are in `Shaders.kt`

## Known limitations (honest list)

* **Stills are captured from the GL preview stream** (the capture path is capped at 1920 px),
  not from a full-resolution sensor read. A sensor still / `ImageReader` pipeline is planned.
* **Orientation** is computed from `SENSOR_ORIENTATION` and the portrait-locked activity;
  validate the output on real devices before release.
* Manual ISO/shutter controls depend on the camera advertising manual-sensor support; unsupported controls show as unavailable.
* Video recording, photo import/editing, batch edits, collage/templates, and RAW capture are later roadmap phases; see `FEATURE_ROADMAP.md`.
* LUT upload expects a 512×512 atlas; other sizes are ignored with a log warning rather
  than producing garbage colours.

## Layout

```
Makefile                    look-pack checks, bundling, Android build/install targets
tools/extract_looks.py      optional user-side look-pack data importer
tools/verify_looks.py       pack sanity check (`make verify`)
tools/dump_glsl.py          extract GLSL for offline validation
looks/                      look packs (index.json, looks/, lut/, cover/)
FEATURE_ROADMAP.md          staged scope and known feature boundaries
app/src/main/java/com/openfilm/cam/
    MainActivity.kt         UI, permissions, camera controls, capture-to-MediaStore
    CameraController.kt     Camera2 preview, exposure, white balance, zoom, focus
    CameraFilter.kt         OpenFilm-authored filter shelf and presets
    GlCameraView.kt         EGL setup, shader chain, FBOs, still readback
    Look.kt                 look schema, intensity and filter combination
    LookStore.kt            assets -> files -> external lookup, LUT/cover loading
    Shaders.kt              GLSL ES shader programs
```

## Licence

Your code, your call. The look packs you extract are derived from another product's
artwork — fine for your own device, keep them out of any store listing.
