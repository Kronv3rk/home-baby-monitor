# Wi-Fi reconnect regression

Before the fix, switching Wi-Fi off on the parent emulator for 12 seconds and back on did not restore the incoming audio status within 60 seconds. Android's process network binding was established only once, and the parent connector retained the original local IP. Android Network handles cease to be usable after disconnecting.

The parent connector now resolves its local Wi-Fi route before each attempt and refreshes the process binding if necessary. It uses the current source address instead of retaining the initial address. The Android log confirmed a new process binding after reconnection.

Verification on two API 36 emulators: pairing, incoming audio, audio-to-video and video-to-audio switches, loss indication after parent Wi-Fi disable, audio status restored 9.1 seconds after Wi-Fi enable. This is one observed UI recovery time, not an RTP outage duration or a guarantee on hardware. One transient UI automation null-root response was retried. All 64 JUnit tests, all 15 JVM smoke suites, debug APK assembly and release Lint (0 errors, 2 warnings) passed.

The child-side listener and discovery beacon are still tied to their initial Wi-Fi route; loss of Wi-Fi on the child phone or address changes require separate tests. No production release yet.
