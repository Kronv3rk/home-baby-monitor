# Session power verification

The CPU wake lock is non-reference-counted and acquired for ten minutes. The existing two-second watchdog tick renews it every five minutes. A stopped lease cannot be renewed by a late tick. If the watchdog stalls for longer than the remaining lease, Android releases the lock.

Four deterministic tests cover renewal, stopping, retries after acquisition failure, and inactivity. The full local build passed 64 JUnit tests; Lint reported 0 errors and 5 warnings. On an Android 16 AVD, an audio-only session launched without camera permission, retained its foreground service and partial wake lock after screen-off (mWakefulness=Asleep), and released both after explicit stop in the UI. Screen-off was observed for eight seconds; no claim is made about overnight audio reception or real battery consumption. Wi-Fi locking behavior is unchanged pending paired-device network measurements.
