# Engineering rules

Use the architectural checks from [deslop-please](https://github.com/deterministic-machines/deslop-please) (MIT) during code review. Run its CLI on supported source languages when present. Kotlin is not supported by the upstream CLI; apply the same checks manually to Android source, alongside Android Lint and tests. Do not report a CLI pass for Kotlin.

- module-cycle / tangle: identify responsibility and dependency direction; remove cycles and cross-layer knowledge rather than moving declarations to silence findings.
- field-leak / shallow-module: keep implementation state inside the module that owns it; expose operations that express intent rather than raw fields or unrelated helpers.
- Prefer deep modules with small interfaces. Do not add wrappers or one-method classes solely to improve metrics.
- For architecture changes, document the before/after dependencies and verify behavior with regression tests. Never hide findings in an allowlist just to obtain a clean report.
- Keep UI text short. Preserve explicit monitoring failures, privacy information and accessibility labels.
