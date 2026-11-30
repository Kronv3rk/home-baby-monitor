# HomeBabyMonitor: reliability and UI

Baseline: v0.5.2, e79138e. Preserve the native Android Kotlin/Compose application, local encrypted WebRTC architecture and existing capabilities. No mandatory cloud, model-specific hacks, or release signing changes.

## Requirements
- Follow the Android system light/dark theme automatically, including changes during an active session. Preserve session and playback, and leave video colors untouched.
- Use an iOS Liquid Glass-inspired visual language: restrained translucent controls, rounded surfaces, minimal copy, accessible icon labels, reduced effects on expensive rendering paths. Keep critical alarms, pairing, privacy and safety information accessible.
- System Back closes the topmost dialog, panel, or fullscreen view before navigating away. Back from active monitoring must not terminate the foreground service. Explicit stop remains available.
- Audio-only mode: continuously transmit child-side microphone audio; default parent microphone off; optional explicit talk. Stop and release camera capture and encoding, not just hide preview. Maintain connectivity, audio, warnings, and music. Support screen lock subject to Android foreground-service rules. Restore video safely when requested.
- Keep video quality device/network adaptive; 4K/60 only when both endpoints and conditions support it. Never claim unsupported performance.

## Approach
Incrementally improve current Compose screens and service/RTC interfaces; avoid rewriting the stack. A full rewrite is higher risk; hiding video alone does not meet the audio-only requirement. Keep changes in a local development branch, validate before merging or releasing.

## Acceptance
Test theme changes and system Back during video/audio sessions, audio-only start and transition, permission denial, loss/recovery of link, process/activity recreation, orientation changes, accessibility, device capabilities, resource release and long sessions. No silent loss of monitoring. Verify physical-device camera, audio, thermal and network behavior separately from unit tests. Do not remove safety notices; relocate non-urgent copy to accessible settings where appropriate.
