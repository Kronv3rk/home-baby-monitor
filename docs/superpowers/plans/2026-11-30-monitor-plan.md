# HomeBabyMonitor implementation plan

**Goal:** Improve monitoring stability, navigation, appearance and audio-only support.
**Architecture:** Preserve foreground service and WebRTC transport, separate screen navigation state from the active monitoring session.
**Tech stack:** Kotlin, Jetpack Compose, Android SDK 36, Gradle 8.13, WebRTC.
**Spec:** docs/superpowers/specs/2026-11-30-monitor-design.md

## Phase 0: baseline
- [ ] Install the required SDK and Gradle; verify Gradle checksum.
- [ ] Run :app:testDebugUnitTest, :app:lintRelease, :app:assembleDebug on unchanged v0.5.2.
- [ ] Record all failures before touching product code.

## Phase 1: navigation and system theme
- [ ] Read MainActivity.kt, MonitorPalette.kt, MonitorScreen.kt, MonitorWidgets.kt, MonitorVideo.kt and AndroidManifest.xml.
- [ ] Add navigation and theme regression tests, then implement the system theme with Compose configuration, saveable UI state and appropriate system bar contrast. Keep video-overlay colors independent of theme.
- [ ] Ensure Back exits dialogs/manual pairing/fullscreen first; active service remains running. Verify via activity recreation and system back actions.
- [ ] Run unit, lint and device/emulator tests. Review diff.

## Phase 2: audio-only
- [ ] Map MonitorService.kt, MonitorBus.kt, rtc/RtcEngine.kt, core/WireProtocol.kt, watchdog and signalling interactions before defining the exact interface.
- [ ] Test mode transitions, camera release, audio continuity, disabled parent mic by default, denied camera permissions and reconnect behavior.
- [ ] Implement audio-only without starting or retaining camera or video encoder. Check foreground service type/permission requirements; support safe video activation while activity is visible.
- [ ] Make watchdog/telemetry mode-aware; intentional lack of video must not trigger a camera alarm, actual loss of audio/connection must still alarm.
- [ ] Add compact accessible controls on both roles. Verify device behavior.

## Phase 3: design
- [ ] Audit existing screens in Figma/Product Design; simplify copy and move advanced diagnostics into settings.
- [ ] Use theme-dependent glass-inspired surfaces, avoid expensive blur on video. Retain safety and error information. Test icon accessibility and night usability.

## Phase 4: quality and release
- [ ] Measure WebRTC stats, capture/encode/decode capabilities, battery/thermal behavior, reconnects and long sessions using real devices.
- [ ] Run security, protocol and regression tests; check permissions, sensitive logs and dependency risks.
- [ ] Review all changes, build locally, verify signature and upgrade path before publication.

This is the initial phase-level plan. Exact code interfaces and RED/GREEN tests for each task must be derived after baseline and service inspection; no unsupported claims of completion.
