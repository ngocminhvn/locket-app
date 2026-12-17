# Media pipeline

The refactor moved code only; every numeric parameter below is the
pre-refactor value.

## Capture

- Two engines are kept: CameraX (`feature/camera/CameraScreen`,
  `CameraXSupport`) and Camera2 (`Camera2Backend`, `Camera2Support`).
- The camera opens only for the active/approaching page; a covering
  Rollcall surface unbinds it. Disposal never cancels a durable upload.
- The captured frame is shown immediately; preparation is asynchronous and
  the preview is replaced by the decoded exact upload bytes.

## Photo preparation (`core/media`)

- Original eligibility: at most 1,048,576 bytes; encoded target
  1,040,000 bytes; working side cap 4096 px; lossless WebP eligible up to
  2048 px, then an adaptive quality search. Never upscale, never lower
  quality for a benchmark.
- Preview and upload use the same complete WebP file.

## Video preparation (`core/media`)

- Existing limits and encoding settings are unchanged (20 s cap,
  100,000,000-byte cap, current encoder preferences in
  `feature/camera/CameraSettings`).

## Upload (`feature/upload`)

- `UploadCoordinator` + `MomentUploadStore` journal + `MomentOutboxJob`
  WorkManager job. Jobs persist account ownership before review ends,
  stream media (`MomentMediaTransfer`), checkpoint progress, retry only
  when safe and reconcile ambiguous posts with the server instead of
  replaying them.
- No periodic WorkManager job, polling loop or background service was
  added.

## Widget rendering (`integration/widget`)

- `LocketXWidgetUpdater` + `WidgetFrameRenderer` render the currently
  displayed moment; a tap resolves that same moment. Refresh is
  event/push-driven with a bounded fallback; redundant renders and
  downloads are skipped when state is unchanged.
- Caption rendering is shared with the app (`feature/caption`), including
  the existing bitmap cache budget.
