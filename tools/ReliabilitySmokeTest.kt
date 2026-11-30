import com.homebabymonitor.core.*

fun main() {
    val capture = CaptureRecoveryGate()
    capture.start(1000)
    check(capture.next(12_000) == CaptureRecoveryGate.Action.NONE)
    check(capture.next(16_000) == CaptureRecoveryGate.Action.RESTART)
    check(capture.next(17_000) == CaptureRecoveryGate.Action.NONE)
    capture.frame(19_000)
    check(capture.next(26_000) == CaptureRecoveryGate.Action.NONE)
    check(capture.next(30_000) == CaptureRecoveryGate.Action.NONE) // still cooling down
    check(capture.next(40_000) == CaptureRecoveryGate.Action.RESTART)
    check(capture.next(61_000) == CaptureRecoveryGate.Action.RESTART)
    check(capture.next(82_000) == CaptureRecoveryGate.Action.EXHAUSTED)
    check(capture.next(90_000) == CaptureRecoveryGate.Action.NONE) // do not flood warnings
    check(capture.next(320_000) == CaptureRecoveryGate.Action.RESTART)
    capture.frame(321_000)
    check(capture.next(331_000) == CaptureRecoveryGate.Action.NONE)

    val alarms = IncidentAlarmController(reminderIntervalMillis = 60_000)
    check(alarms.update(emptySet(), 0).due.isEmpty())
    check(alarms.update(setOf("VIDEO_MISSING"), 100).due.isNotEmpty())
    check(alarms.update(setOf("VIDEO_MISSING"), 20_000).due.isEmpty())
    val reminder = alarms.update(setOf("VIDEO_MISSING"), 61_000)
    check(reminder.due.isNotEmpty())
    check(alarms.acknowledge(reminder.token))
    check(alarms.update(setOf("VIDEO_MISSING"), 180_000).due.isEmpty())
    check(alarms.update(setOf("HEARTBEAT_MISSING"), 180_001).due.isNotEmpty())
    check(alarms.update(emptySet(), 200_000).due.isEmpty())
    check(alarms.update(setOf("VIDEO_MISSING"), 200_001).due.isNotEmpty())

    val watchdog = SessionWatchdog(
        startupTimeoutMillis = 30_000,
        heartbeatTimeoutMillis = 8_000,
        videoTimeoutMillis = 12_000,
        reconnectTimeoutMillis = 8_000
    )
    watchdog.started(0)
    check(watchdog.problem(29_999) == null)
    check(watchdog.problem(30_000) == SessionWatchdog.Problem.NEVER_CONNECTED)
    watchdog.connected(31_000)
    watchdog.heartbeat(31_000)
    watchdog.videoFrame(31_000)
    watchdog.disconnected(32_000)
    check(watchdog.problem(39_999) == null)
    check(watchdog.problem(40_000) == SessionWatchdog.Problem.CONNECTION_LOST)
    watchdog.connected(41_000)
    watchdog.heartbeat(41_000)
    watchdog.videoFrame(41_000)
    check(watchdog.problem(41_001) == null)
    val adaptation = AdaptiveVideoPolicy()
    val profiles = listOf(VideoQuality.HD, VideoQuality.FHD_30, VideoQuality.FHD_60)
    check(adaptation.reset(profiles, 0) == VideoQuality.FHD_30)
    adaptation.applied(VideoQuality.HD, 10_000)
    check(adaptation.active == VideoQuality.HD)
    repeat(7) { check(adaptation.accept(ReceptionHealth(30.0, 0.0, 40.0), profiles,
        42_000 + it * 2_000L) == null) }
    check(adaptation.accept(ReceptionHealth(30.0, 0.0, 40.0), profiles, 56_000) == VideoQuality.FHD_30)
    println("Capture recovery, repeated/acknowledged alarms, reconnect watchdog: OK")
}
