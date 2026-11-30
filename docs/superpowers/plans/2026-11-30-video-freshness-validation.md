# Video freshness validation

A video frame is considered fresh for three seconds after the last decoded-frame callback, independently of the 12-second media watchdog and 8-second heartbeat watchdog. The service uses the same freshness state to clear the live status and stale frame diagnostics. The monitor draws a black cover with a warning until fresh frames return. With the existing two-second periodic check, the UI change can lag the three-second threshold by approximately one worker interval under normal scheduling. This is reception freshness, not measurement of camera-to-display delay or the age of a frame delayed in the network.

Four new JUnit tests cover initial waiting, expiry, fresh-frame recovery, audio/video mode changes, reconnects and delayed timestamps. The full local build passed 79 JUnit tests, 15 JVM smoke suites, release Lint (0 errors, 2 warnings), and debug APK assembly.

Two API 36 emulators paired in audio mode and switched to video. A temporary netem root qdisc on child wlan0 dropped 100% of outgoing packets. The UI showed "Видео задерживается" and no "Видео идёт" at the first successful automated observation 6.9 seconds after impairment began (including UI dump time). Removing the qdisc restored "Видео идёт" at an observation 5.6 seconds later; both app PIDs were unchanged. The original qdisc was restored. Exact frame-to-frame outage duration and visual pixel coverage were not measured. The test did not establish that the same WebRTC peer remained alive.

No production release published. Continued work: bounded recovery under sustained congestion, latency/queue instrumentation, and physical-device tests.
