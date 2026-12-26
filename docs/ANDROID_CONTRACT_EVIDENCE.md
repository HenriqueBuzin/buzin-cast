# Official Android APKs — focused runtime diagnostics

The release/coverage acceptance criterion remains the complete sealed matrix in
[COVERAGE_MATRIX.md](COVERAGE_MATRIX.md): four editions, 28 required API
replays, all six JVM and six native coverage counters exactly 100% in
each edition, and successful CI for the same source commit. A normal debug
APK diagnostic does not satisfy that gate.

## Verified runtime result, 2026-12-26

- Source: `31607331fa4d1eecd8650584df72973644c7aec7` on `main`.
- GitHub Actions: [run 51960436209](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51960436209)
  / job 160652221848 (success).
- Android API 25, x86_64 TV emulator; normal debug APK.
- Artifact: `mirror-relay-contract-api-25` (ID `17917590283`).
- SHA-256 independently verified after downloading:
  `0a134eeb204c15469f69e849f5a0506982194201d37d9923d36a30a8d055ddb6`.
- Raw instrumentation: `OK (21 tests)`, 21.8 seconds. Independently
  validated the exact 21 expected method identities against the source,
  exactly one start and one successful completion per method, no skips,
  assumptions, duplicate identities or failures.
- This confirms the four session-replacement/listener/queue regression
  tests and every other MirrorRelay contract present in that source.

This is a real successful instrumented Android run, not a new coverage
percentage. It does not validate later edits or other editions.

## Expanded diagnostic (awaiting its own CI result)

The same independent workflow now builds from the current commit and
requires exact test identities for these source-selected suites:

| Suite | Expected tests |
|---|---:|
| MirrorRelayContractTest | 21 |
| UsbMdnsContractTest | 3 |
| UsbMdnsResponderContractTest | 16 |
| PhotoTransferContractTest | 8 |
| PhotoViewerContractTest | 5 |
| ReceiverIntegrationTest (all dlnaSsdp methods only) | 4 |
| Total | 57 |

The expanded check is driven by source methods rather than a stored count.
It preserves each instrumentation transcript, the exact successful or failed
suite summary, build log and emulator logcat. It fails if any method is
missing, skipped, duplicated, unexpected or failed. All 84 local coverage
automation tests passed, including three new focused-runner checks.

Recent changes pending fresh Android verification include bounding bitmap
memory after HTTP download, recycling a decoded bitmap when delivery is
cancelled, rejecting malformed foreign mDNS records, and restoring SSDP
discovery on the same agent after stop or a partial startup failure.
