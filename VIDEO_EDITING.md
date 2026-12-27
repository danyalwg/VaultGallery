# Video editing

Version 1 provides a working gallery-integrated video editor built on Android media components and
the shared design system.

## Operations

- Independent trim start/end handles
- Transport playhead and playback-preserving seeking
- Transform workspace with a movable crop frame, aspect presets and rotation
- Output sizing, speed and a dedicated Audio tool for keeping or muting original sound
- Looks and tone adjustment
- Subtitle panel
- Undo/redo
- Save copy without changing the original
- Device-aware output estimate
- Cancellation and explicit failure reporting

## Interaction model

Scrubbing uses low-latency seeks while the finger moves and one exact seek when released. A playing
video remains playing after a scrub unless the user explicitly paused it. Crop and transform handles
retain one uninterrupted pointer gesture.

## Export safety

Exports render to an app-controlled destination and show progress. Before publishing a public copy,
Vault Gallery checks that video dimensions can be read and that the staged bytes match the rendered
file. The source is not overwritten. Cancellation during rendering leaves the original unchanged.

Secure outputs remain inside Secure Gallery unless the user explicitly exports them through an
authenticated flow.
