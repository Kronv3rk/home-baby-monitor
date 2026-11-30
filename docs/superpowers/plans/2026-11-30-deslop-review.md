# Architecture review: audio monitoring

Reference: https://github.com/deterministic-machines/deslop-please/blob/main/README.md (README blob 59e8280c839eada8b5a67970a363356728b76d24).

The upstream CLI supports Rust, TypeScript, JavaScript, Go and Python. No tracked files in those languages were found in this checkout; Kotlin must be reviewed manually. Android Lint remains the automated platform check.

Findings:
- field-leak: MonitorService repeatedly reads and writes session state through MonitorBus, which also owns renderer attachment. Separate session state ownership from renderer ownership in a later tested change; do not make UI responsible for transport health.
- shallow-module / tangle: MonitorService.tick mixes protocol messages, camera recovery, adaptation, audio health, battery reporting and alarms. Separate video-specific work from periodic orchestration so audio-only mode cannot accidentally call camera recovery.
- SessionWatchdog owns connection and media freshness, including packet counter history. Keep counter bookkeeping private, rather than exposing timestamps to MonitorService.
- RtcEngine owns WebRTC objects and statistics retrieval. The service should consume measured audio health, not access PeerConnection or native tracks.
- Mode changes during an active connection need a dedicated lifecycle design and tests; current audio-only implementation starts a separate session. Do not simulate camera release by hiding the renderer.

The CLI has not been run against this Kotlin project. Findings above are a manual review, not tool diagnostics.
