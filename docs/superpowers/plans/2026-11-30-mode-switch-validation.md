# Video/audio mode validation

Local child-device mode control (no remote camera activation). Existing PeerConnection and audio tracks remain intact on a successful video-resource switch. Video sender is detached before releasing camera capture; video restoration requires permission, foreground camera service and an available negotiated video sender if paired. The mode announcement uses the existing encrypted control channel.

Validation: 58 JUnit tests passed, including 5 resource transition tests and 9 audio watchdog tests; Android Lint 0 errors, 18 existing warnings; debug APK built locally. Android 16 emulator: audio → video → audio before pairing retained the same process and foreground ServiceRecord. Camera AppOps reported active in video mode and no longer running after returning to audio. This single-device check preceded the final watchdog and startup-cleanup changes, which were rebuilt and unit-tested.

Outstanding: paired audio-first and video-first switching with a real negotiated WebRTC sender, audio continuity, screen lock, camera permission denial, decoder/encoder behavior on physical devices. No release published.
