# OpenFilm feature parity roadmap

This project stays a separate OpenFilm codebase. It does **not** contain a decompiled commercial APK or copied application source. The camera behavior and rendering code are OpenFilm implementations; existing look-pack artwork/data is kept separate and should not be redistributed unless you have the rights to do so.

## Phase 1 — camera controls and filter shelf (implemented in this source tree)

- A second horizontal sub-filter shelf below the camera-look carousel. Each selected camera/look gets a curated family of variants drawn from the 10 OpenFilm styles (Original, Warm, Cool, Mono, Fade, Chrome, Sepia, Dream, VHS, and Bleach).
- A dedicated **Frames** screen with visual previews for six OpenFilm frame styles, a saved selection, and application to photo/booth captures.
- Filter intensity control and live GL preview; the same filter pass is used for saved captures.
- Selected sub-filter and strength are remembered per camera look.
- Camera2 exposure compensation, manual ISO and shutter presets (only when the device advertises manual-sensor support), white-balance presets, and zoom.
- Pinch-to-zoom and focus-on-tap in the viewfinder.
- Optional date stamp with selectable formats.
- Existing photo, four-frame booth, timer, flash, grid, crop ratios, front/back lens switch, and save-to-gallery remain available.

## Phase 2 — still-photo workflow

- Full-resolution still capture, with the look/filter pipeline applied to the sensor still rather than only the preview-sized stream.
- In-app gallery, photo import, crop/rotate/resize, reusable adjustment controls, overlays/frames, and batch editing.
- More capture metadata and per-camera control profiles.

## Phase 3 — video and creative outputs

- Filtered video capture and an editor for trim/crop/export.
- Collage/carousel layouts, stickers/text and reusable templates.
- Portrait/beauty controls and additional effects as independently-authored OpenFilm tools.

## Known Phase 1 boundaries

This is the first milestone, not a claim that the entire ProCCD feature set is complete. The six frame styles and the camera-family sub-filter groupings are OpenFilm-authored equivalents, not verified ProCCD presets; no ProCCD APKM or original filter/frame assets were obtained. The uploaded project had no frame-image assets to browse. The current renderer still captures at its preview pipeline's capped resolution. Video recording, import/editing, collage templates, Live Photo conversion, and RAW capture are not included in Phase 1. Device support for manual ISO/shutter and white balance varies; unsupported controls fall back or are shown as unavailable.
