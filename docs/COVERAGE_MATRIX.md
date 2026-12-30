# Current Android coverage matrix

The acceptance target is 100% of every applicable measured metric for each of
the four current APK variants independently. A passing unit-test module does not
establish whole-app coverage. Vega and the API17 frontend are separate targets.

The variants are `normal`, `compat`, `deat`, and `compat-deat`. The regional
variants use the DE/AT package identity and must reject recording and download.
Compatibility builds have API22 as their minimum; modern builds require API25.

## Verification checkpoint — 2026-11-19

All 35 contracts in the affected preview-host classes passed together on API22
(81.732 seconds, no skips). Assembly and lint passed in 1m1s. Evidence is
`build/tools-contract-host-selection`, with immutable app/test APKs, hashes,
the complete instrumentation transcript and continuous logcat. This is a
selected regional compatibility build, not a complete four-edition report.

Four new Tools contracts check relay receive availability, listening details
and stop controls, receiver status in the diagnostic dialog with Close/Back,
and recording controls according to the edition. Each independent blocker must
first recover to an observably enabled idle control, then disable it again;
consecutive disabled states cannot silently conflate. Restricted-edition
absence checks also require the capture state to produce an observable change
in the relay control. The recording-enabled branch still needs the full matrix.

The initial Tools cohort had three passes and one failed locator assertion:
it assumed every Compose action exposed the widget Button class. The fixture
now reads actual click actions and enabled/disabled ancestors. The strengthened
cohort then passed all three state cases but its first case failed before
entering the screen: ActivityScenario could not launch the animated preview
within 45 seconds. Both failed cohorts remain separate under
`build/clean-tools-selection` and `build/clean-tools-strong-selection`.

The debug preview now accepts `screen=contract_host`, an empty themed host for
contracts that install their own real component or inspect the activity window.
The eight affected classes opt in; ordinary preview screens retain their
behavior. This removes unrelated preview composition from the initial idle wait.
The real brand animation, gesture, logs, main-screen and Tools assertions remain
in the 35-test cohort. This result does not establish the cause of every older
timeout, including the incomplete API36 matrix described below.

The attempt under `build/android-coverage-main-states-api36` lost its controller,
emulator and Java processes during lint and produced no complete runtime report.
The recorded OS boot predates that attempt, so a restart is not established.
Its partial files contribute no accepted coverage.

The fresh attempt under `build/android-coverage-tools-states-api36` passed
assembly, module checks and lint in 15m33s, but stopped before runtime while
fingerprinting a generated class with a 267-character Windows path. The file
was present and readable through an extended path; the ordinary path reported
it missing. Live compiled-class roots now use the same extended-path handling
already used for archived roots. No class is omitted from the inventory.

The regression first reproduced that read failure, then all 26 coverage-tool
tests passed in 2.589 seconds. It checks the complete live class counts,
mutation detection for the long class, and identical archived fingerprints.
The real APK inventory also reads successfully: 407 app, 31 core and 58 domain
classes. A four-edition retry is in progress under
`build/android-coverage-live-paths-api36`; whole-app 100% remains unproven until
every required runtime report and metric passes.

Five main-screen state contracts passed on API22 (14.67 seconds, no skips).
They render the production MainScreen with an isolated, unbound ViewModel:
network ASK/SETTINGS actions and granted-access errors; PIN confirmation/Back
clearing state and dialog; tools/settings/log navigation and return to overview
when developer options are disabled; updated diagnostic sections and the initial
decode window; and metadata/cover-art replacement followed by the unknown-track
fallback. Cover-art verification checks the real painted pixel. These states
must not create a video surface. Preferences, logs, bitmaps and locale are
cleaned up or restored. Assembly and lint passed in 3m. Final evidence is
`build/main-screen-final-selection`.

The original tab assertion expected a selected ancestor to be clickable. The
captured accessibility tree showed Tools selected on a non-clickable ancestor;
the fixture now requires explicit selection anywhere in the bounded ancestor
chain. The initial numeric fixture also expected 1.25 ms to round to 1.3 on an
older Android formatter that rendered 1.2. The final fixture uses unambiguous
1.4 ms input with a temporary US locale and keeps exact text assertions. The
failed cohorts and semantics diagnostics are preserved separately.

An earlier four-edition attempt under `build/android-coverage-init-guards-api36`
hit its 900-second instrumentation deadline while the single-tap surface contract
was running. Its partial transcript includes all five initializer contracts
passing on API36, but there is no completed normal snapshot or report from that
attempt. Partial status is not whole-suite success; the gesture wait requires
isolated diagnosis before retrying the complete matrix. The selected main-screen
results are a separate compiled test APK and cannot be merged into that attempt.

Callback initialization now reports whether binding succeeded. It resolves the
VM, global receiver reference, class and all 22 required Java methods before a
receiver can be started. A failed lookup releases partial references and the
context's synchronization primitives while preserving the pending Java error.
Both native callers honor this result: the production JNI initializer returns
before creating a server, and the coverage callback owner only destroys a
successfully initialized context.

Controlled JNI-table contracts first reproduced three failures in the original
code (four tests, three failures, 0.031 seconds): VM failure left a bound context,
and allocation/missing-method failures continued making JNI calls with an
exception pending. The fixed contracts check every missing-method position,
allocation/class failures, VM status/null output, exact method IDs and reference
ownership. A real Java proxy without the admission callback also returns its
NoSuchMethodError through JNI, followed by successful initialization. Five new
contracts plus the existing callback and server contracts passed on API22:
14 tests, 14.08 seconds, no skips. Assembly and lint passed in 9m44s. Evidence is
`build/callback-init-green-selection`; the original failing cohort is preserved
under `build/callback-init-red-selection`. The fixture models JNI dependency
faults without exhausting an actual VM. These selected profiles do not establish
whole-app or four-edition 100% and cannot be merged into older compiled cohorts.

The prior regional retry was interrupted by a Windows restart at
2026-11-19 00:35:42 UTC, after its recorded start and before a completed report.
Its controller/emulator/Java workers were absent after restart. Completed earlier
normal/compat snapshots remain valid for their original compiled inputs; this
unfinished retry contributes no passing regional snapshot. The new initializer
changes native mappings and requires a fresh four-edition matrix.

Four relay-playback contracts passed on API22 (2.855 seconds, no skips), using
real silent AudioTrack output and the production VideoRenderer. They require
playback-head advancement, correct PCM format, release of the track and worker,
and new owners after restart. Invalid sample rates/channel counts terminate the
worker and permit a later valid session. Video reference NALs check dimension
and codec changes plus timestamp-anchor reset without starting a decoder.
A real pacing sleep exercises the 64-packet limit and overflow error, and stop
must interrupt that sleep, clear the queue and release output. A separate
far-future timestamp case verifies the bounded pacing policy. Assembly and lint
passed in 5m40s; evidence is `build/relay-playback-selection`.

The regional API36 attempt under `build/android-coverage-regional-surface-api36`
stopped when the Android instrumentation command reached its fixed 300-second
limit. Its final logcat still showed gesture tests completing and another test
starting. This attempt has no complete Android result/report and is not accepted
coverage evidence. The host runner now streams instrumentation output to disk,
preserving the last started test on timeout or failure, and accepts
`--instrumentation-timeout` with a positive duration (default 900 seconds).
Only a complete successful transcript can produce a pass or coverage checkpoint;
all strict status/count checks remain. All 25 automation regression tests pass,
including streamed output, configured/default deadlines, timeout retention,
skipped-test rejection and invalid-timeout CLI rejection. The regional retry
uses a fresh output directory and the expanded suite.

Three integrated player-gesture contracts passed on API22 (33.202 seconds,
no skips). Real Android MotionEvents traverse `VideoPlayerGestures` and the
production tap/seek/brightness/volume/zoom states. Single taps remain available
in enabled, disabled and locked modes; blocked double taps do not seek; a tap
during accumulated seeking does not toggle controls and normal tapping resumes
after the real indicator timeout. Drag and pinch tests reject changes when
blocked, then check the actual seek target, window brightness, AudioManager
volume change and zoom acquisition/release when enabled. Emulator volume and
window brightness are restored; the isolated ViewModel, scope and preferences
are released. Assembly and lint passed in 3m20s. Evidence is
`build/player-gesture-surface-selection/instrumentation.txt`.

The newer full API36 normal cohort passed 148 Android tests (223.551 seconds),
18 UBSan native cases and all 13 UI scenarios; its strict raw snapshot validates.
Normal measures 81.7101% Android/JVM lines and 96.0472% native lines, with
66.6667% native MC/DC. The compat cohort passed 151 Android tests (235.353
seconds), the same native/UI requirements and strict snapshot validation;
its corresponding line coverage is 82.9231% and 96.0611%, with 66.6667% MC/DC.
All measured counters remain below 100%. The normal test APK predates the three
indicator contracts and compat predates the three integrated surface contracts;
selected results from later test APKs cannot be merged into those reports.

Three gesture-indicator contracts passed on API22 (48.68 seconds, no skips),
using real Compose pixels and accessibility. They check progress fill at 0%,
25%, 50%, 100% and out-of-range values while preserving the displayed number;
updated and centered information text; and direction-specific double-tap
highlights, the untouched center/opposite side, and removal after the real
750 ms state timeout. Animations run at scale 1 and the original setting is
restored; the isolated ViewModel, coroutine scope and preferences are cleaned up.

The initial selected run passed the directional highlight test but failed to
find text through accessibility's direct text-search API. The corrected fixture
walks a nonempty accessibility tree belonging to the actual app, requires exact
visible text, and checks both the replacement and absence of the old text in a
valid tree. No rendering assertion was removed. Final assembly and lint passed
in 1m25s. Evidence: `build/gesture-indicator-accessibility-selection`; the initial
failed run remains in `build/gesture-indicator-selection`. These selected APKs
have their own hashes and do not establish whole-app or four-edition 100%.

The newer API36 matrix in `build/android-coverage-brand-logs-api36/matrix.json`
is complete: normal passed 139 Android tests, compat 141, and both regional
variants 144 each, alongside 18 UBSan native cases and all 13 UI scenarios per
edition. Android/JVM line coverage is respectively 81.5079%, 81.603%, 81.1888%
and 81.2604%; native lines are 93.1302%, 95.0595%, 96.1171% and 95.9524%.
All twelve counters remain below 100% in every edition. The driver validated
all fifteen required result labels in each immutable raw snapshot before marking
this run complete. Test APKs differ across these cohorts: ALAC contracts were
added after normal was archived and Oboe output contracts after compat. These
compiled identities cannot be merged or described as one identical test suite.

Four additional JNI dependency-failure contracts now exercise the real native
callback table with controlled JNI function tables: allocation failure (including
the second DACP string), failed array copies, unavailable VM/failed thread attach,
and throwing Java callbacks. Every scenario checks reference cleanup, forbids
JNI work with a pending exception or failed VM status, and delivers a successful
follow-up callback. The original code failed three of the four tests on API22:
video used a failed allocation, video called Java after a failed array copy, and
PCM used the output environment after GetEnv returned JNI_ERR. The production
bridge now guards these paths, cleans up the first DACP reference if the second
allocation fails, and clears stale PCM exceptions before allocating again.

The same four tests plus the existing normal callback-delivery contract passed
on API22 (five tests, 0.26 seconds, no skips); assembly and lint passed in 2m12s.
Evidence is `build/callback-fault-green-selection/instrumentation.txt`, with the
original failing run preserved under `build/callback-fault-red-selection`.
This is controlled fault injection, not real ART memory exhaustion. These new
compiled APKs need their own full four-edition matrix; selected results do not
replace whole-app coverage evidence or establish the 100% target.

The completed normal-APK run passed 114 Android instrumentation tests, 18 native
cases with UBSan, and all 13 UI scenarios including extended media controls and
rendered captions. Its archived report measures 78.2816% Android/JVM lines,
57.0034% Android/JVM branches, 77.718% native lines, 65.625% native branches and
40.4908% native MC/DC. The other measured counters also remain below 100%; the
strict target is false. This cohort includes the MIME-query fix and paced AAC
fixture but predates the eight selected Playback ViewModel contracts below.
The API28 matrix is now complete: normal passed 114 Android tests, compat 122,
and both regional variants 123 each. Every edition also passed 18 native cases
and all 13 UI scenarios. Compat measures 78.6029% Android/JVM lines and 57.4411%
branches; DE/AT measures 78.1534% and 57.5427%; compat DE/AT measures 78.5475%
and 57.8328%. Native MC/DC is 40.4908% for normal/compat and 47.8528% for the
regional builds, which include the newer DNS contracts. All four strict targets
remain false. The runner's final nonzero exit is the coverage gate, after all
four reports were generated; earlier interrupted attempts add no passing evidence.

Additional selected contracts passed on unchanged, fingerprint-checked APKs:
three DACP player tests and two AudioRenderer tests on API22, and six download
publication/export tests on both API22 and API36. An earlier API36 attempt with
the original three publication tests encountered a startup ANR and passed on
retry; the subsequent six-test execution passed on its first attempt.
These supplemental test APKs differ from the full-suite test APK and must not
be merged into its matrix as if their compiled identities matched.

The coverage automation regression suite passes all 21 tests. Whole-app 100%
coverage across all four variants remains unverified and is still outstanding.

The frozen compat replay on API22 completed all 122 Android tests, 18 native
cases and all 13 UI scenarios. Its original API28 and new API22 raw profiles
were merged successfully using the new replay CLI and identical compiled
fingerprints. The union measures 78.7576% Android/JVM lines, 58.1481% branches,
77.619% native lines and 40.4908% native MC/DC; `--require-100` correctly fails.
The replay report is `build/frozen-compat-api22-replay/replay.json`.

Six additional Cast command contracts passed on API22 in 0.06 seconds using an
unchanged app APK and a separate test APK. They check app availability limits,
launch/stop session identity, connection destinations, cached/atomic volume,
supported URL-media MIME types, URL precedence, protected/invalid media rejection,
receiver ownership/busy state, load throttling, seek/resume commands, player-state
reporting, terminal idle status and session-counter rollover. They exercise the
real command handler on the Android main thread with a recording playback port;
they do not open a listener, fetch external media or establish TLS certification.
This selected preflight is not a complete matrix snapshot and its results cannot
be merged with a different compiled test APK. The instrumentation evidence is
`build/cast-command-probe/instrumentation.txt`; a full rebuilt matrix must
include these contracts before claiming a measured coverage increase.

The initial frozen API36 replay stopped after two decoder-contract failures:
the tests selected the first AVC inventory entry even though they require the
standard software decoder. The helper now explicitly selects the Google/AOSP
software entry; all capability, fallback and format-key assertions remain.
The failed frozen replay is not accepted coverage evidence. A supplementary
manually packaged probe also crashed before running any tests; its cause is
unconfirmed and it adds no passing evidence.

The final Gradle-built compat DE/AT APK and test APK passed all 14 selected
contracts on API36 in 4.902 seconds: seven decoder contracts, six Cast command
contracts, and the new real-JNI callback contract. The latter checks byte-exact
video/metadata/artwork/PCM payloads, unsigned progress values, codec and PIN policy,
owned registration keys with duplicate/capacity limits, playback snapshot/reset
rules, and callbacks on native-created threads. Deliberately throwing Java
callbacks verify admission rejection, recovery on the next callback and PCM
exception cleanup. It opens no listener or player and does not exhaust memory.
The coverage-only JNI fixture calls the production callback table; its own code
is not added to the production inventory. Both Android assemblies and lint
passed. The selected evidence is
`build/native-callback-final-selection/instrumentation.txt`. The subsequent
API36 normal run passed all 130 Android tests and 18 native cases, but stopped
at the first UI scenario: `failure.png` shows a System UI ANR dialog over the
already-rendered Tools screen. This is an incomplete run, not accepted coverage.
Its artifacts remain at `build/android-coverage-callback-contracts-api36`.
The clean-boot retry at `build/callback-normal-frozen-api36-retry` subsequently
completed all 130 Android tests, 18 native cases and all 13 UI scenarios using
the exact frozen APKs, mappings and native executable, with fresh runtime data.
Its full raw snapshot passed the strict completeness and compiled-identity
validator. The normal API36 report measures 79.8549% Android/JVM lines and
60.7239% branches; native lines are 93.1302%, branches 79.9279%, functions
97.0297%, instantiations 96.5517%, regions 90.7581% and MC/DC 61.9632%.
Every applicable metric remains below 100%. These results apply to this normal
APK cohort, not to the other three editions or the later brand/log test cohort.

Six new rendering/launch contracts passed on API22 in 28.082 seconds using a
Gradle-built compat DE/AT APK and test APK. They inspect actual screenshot pixels
as the logo traces and fills, checking the rounded tile, B cutout, equal aspect
ratio and progress clamping. Launch cases cover disabled and natural completion,
remote key-down versus key-up, Back, and touch skipping; skip checks require home
to appear before the natural reveal can finish. Completed intros must release
Back handling, avoid activating home with the skip key, compose home once and
dispose it when the activity closes. The animator scale is enabled for each test
and restored afterward. Evidence is
`build/brand-launch-selection/instrumentation.txt`; the assemblies passed in
2m34s. These selected contracts need inclusion in the next full matrix before
their coverage can contribute to the four-variant target.

Three new log-screen contracts passed on API22 in 20.226 seconds. Real Compose
accessibility actions verify an initially empty screen, append/automatic scrolling
to the last of 101 entries, clearing and subsequent recovery. Export checks read
the actual FileProvider content URI and compare the empty and Unicode snapshots
exactly, including the chooser/send actions, MIME type and read-permission flag.
A recording Application intercepts chooser launches, so no external app receives
logs. A deliberately failing chooser launch must be contained and the next export
must succeed. Isolated files and cache directories are removed after the log
worker closes. Initial selector failures are preserved separately: the icon label
can be below its clickable accessibility ancestor, so the test now locates that
ancestor and still requires its real click action and resulting state changes.
Evidence is `build/logs-screen-accessibility-selection/instrumentation.txt`;
the failed selector run at `build/logs-screen-selection` adds no passing evidence.
A fresh four-variant API36 run including the brand and log-screen contracts has
started after successful completion of the frozen normal retry. These selected
results do not establish new whole-app percentages or satisfy the 100% target.

Two new ALAC contracts passed on API22 in 0.057 seconds using the Gradle-built
compat DE/AT APK and test APK. They decode original, non-silent stereo PCM16
through the production audio engine with software ALAC selected, checking every
sample byte, channel order, rate/channel metadata and timestamp. One corpus has
4096 frames followed by a short 128-frame packet; the other checks the engine's
352-frame default after an invalid zero-size format announcement. The short
packet must not publish stale samples from the larger interleave scratch buffer.
The coverage-only JNI fixture collects the real capture tap without starting an
audio output stream. The native engine and decoder implementation are unchanged.

`tools/generate_native_alac_fixture.py` constructs both stereo channels from
integer formulas, encodes ALAC and independently checks an exact PCM round trip
before writing packet files and hashes. The fixtures are instrumentation assets
and are not packaged in release apps. Both Android assemblies and lint passed
in 3m21s; selected runtime evidence is
`build/native-alac-default-selection/instrumentation.txt`. These selected data
are not merged into an earlier test-APK cohort. The already-frozen normal run
has 139 Android tests; subsequent builds can include the two new ALAC contracts.
Their measured coverage contribution still requires complete runtime reports.

Three Oboe-output contracts passed on API22 in 0.17 seconds. They verify that
post-close recovery opens and starts a different real stream, that callbacks
after stop or owner destruction cannot reopen output, and that an invalid output
format fails recovery without retaining a stream. A late data callback must
still safely fill its buffer with silence after the owner has been destroyed.
The fixture reads actual callback/stream references under the production mutex;
the only output-header change grants this test-access shim friendship. No output
handling logic or production state is replaced. OpenSLES was observed in the
emulator log; this is controlled callback delivery, not a physical device-loss
test. All opened streams are closed before the fixture returns.

Android assemblies and lint passed in 19m31s; the long lint phase was observed
walking source paths in Kotlin analysis, with the declared source roots intact.
No analysis scope was excluded to shorten it. Selected runtime evidence is
`build/native-output-selection/instrumentation.txt`. Earlier frozen normal139
and compat141 APK cohorts do not contain these three tests; subsequent builds
can include them. Their whole-app coverage contribution remains unmeasured
until those complete runs produce accepted reports.

## Run all four

Start an isolated Android x86_64 emulator with API25 or newer. Supply its serial
explicitly; physical devices are rejected before any installation or UI action.
Use the repository JDK, SDK, NDK and POSIX build tools as for a normal Android
build. On Windows, set `JAVA_HOME` and pass the POSIX tools directory when the
default `bash` points to WSL rather than the native build environment.

```powershell
python tools/run_android_coverage.py --serial emulator-5558 --bash-dir C:/msys64/usr/bin
```

On Linux or macOS, omit `--bash-dir`. `--sdk-root` overrides SDK environment
variables. The script copies the tracked **public** Appstore verification key
into an ignored debug fixture directory. It does not load regional signing
credentials, validate Amazon DRM, sign production APKs, or submit a release.

The command builds and lints each edition, removes any previous installation of
that package on the emulator, installs its debug APK and test APK,
runs native tests with UBSan, runs Android instrumentation and all UI/media
scenarios including extended playback tests, and writes separate JaCoCo/LLVM
reports. Runtime assertions fail immediately; insufficient coverage is reported
as `target_met: false` while the remaining selected variants are measured.
Use `--instrumentation-timeout 1800` to allow up to 30 minutes for the Android
test suite on a slower emulator.

Select a subset by repeating `--variant`:

```powershell
python tools/run_android_coverage.py --serial emulator-5558 --variant deat --variant compat-deat --bash-dir C:/msys64/usr/bin
```

Use an API22 emulator with only compatibility variants to exercise their minimum
platform. Also test compatibility APKs on newer APIs to cover platform-dependent
behavior. Use `--output build/coverage-api22` to keep a separate report directory.
Each completed variant also preserves raw execution data in a unique snapshot
with APK, test APK, class-file and native-library fingerprints. Testing fails if
those compiled inputs change before the report finishes. Before installing,
the matrix runner also verifies the native coverage library against the APK
entry using the build's NDK strip tool. Separate API runs
produce separate reports; percentages must never be averaged.

Replay a frozen snapshot on an x86_64 emulator without rebuilding its
app, test APK or native executable:

```powershell
python tools/replay_android_coverage.py --serial emulator-5562 --snapshot SNAPSHOT_API28_COMPAT --output build/replay-compat-api22 --require-100
```

Repeat `--snapshot` to select other editions, with one snapshot per edition.
The replayer validates complete archived evidence and checks the target API and
ABI before changing installations. It copies compiled inputs and pure JVM data
into a fresh directory, runs all native/Android/extended UI scenarios, and
recalculates coverage from the original and new raw profiles. Like a fresh
coverage run, it includes VPN and offline diagnostics on API23 and newer.
Prior Android profiles and success metadata are never copied into the new
runtime evidence.
The report and manifests remain bound to the original compiled fingerprints.

Use `--compile-only` to build and seal the replay inputs before an emulator is
available. Find each selected variant's `compiled_snapshot` in `matrix.json`
and pass that directory to `replay_android_coverage.py --snapshot` when the
emulator is ready.

```powershell
python tools/run_android_coverage.py --compile-only --variant deat --bash-dir C:/msys64/usr/bin --output build/coverage-compiled
```

If the original runtime was interrupted, its `raw` directory can be replayed
once compilation recorded `compiled-inputs.json`. This file fingerprints the
archived APKs, class mappings, sources, JVM unit profiles and native test
executable. The replay runs all checks from the beginning. Its report uses
only the fresh runtime profiles, and the merge tool requires a completed
`manifest.json` with successful runtime results.

Use `--collect-only` to archive a successful replay before reporting. This
mode runs the same runtime checks and saves the raw snapshot in `replay.json`
without starting Gradle. It allows another emulator to collect API-specific
coverage while the first build owns the Gradle outputs. Run the merge command
after Gradle is free to calculate the metrics from both snapshots.

To combine API runs, use the `raw_snapshot` paths recorded in their matrix JSON
files (relative to each run's report directory). Replace the two snapshot names
below with those directories:

```powershell
python tools/merge_android_coverage.py --snapshot SNAPSHOT_API22 --snapshot SNAPSHOT_API28 --output build/coverage-merged/compat --require-100
```

The merger requires the same edition and compiled fingerprints, successful
instrumentation/native results, every one of the 13 UI scenarios, and raw
Java/native profiles. It rejects a partial scenario list or a run recorded
with an Android instrumentation class or method filter, and checks the
compiled mappings before and after reporting. New snapshots
archive the APKs, class trees, unstripped native library, source trees and JVM
execution data before installing the app. Switching build variants therefore
cannot remove the mappings needed to replay a completed run. Older snapshots
without these archives still require the matching live build outputs. JaCoCo
and LLVM recalculate coverage from the union of execution data. Each edition
is merged independently, and incomplete coverage still fails `--require-100`.

## Read and enforce results

`build/android-coverage-matrix/matrix.json` contains the API, selected variants,
APK hashes, all measured counters, and a target result per variant. Each variant
directory retains build/runtime logs, Android XML, native JSON and the detailed
summary. Runtime screenshots and raw profiles remain under
`build/emulator-checks[-legacy][-nodownload]`.

The core and protocol JVM modules enforce 100% of their six metrics through
`:receiver-core:check` and `:dlna-domain:check`. Full-app acceptance additionally
requires every Android/JVM and native metric to be present, with nonempty
mapping inventories. Missing branch or MC/DC metrics cannot count as success.

`all_four_target_met` is true only when all four variants were measured in that
run and every reported counter is fully covered. Files from earlier runs are not
used to fill missing variants. Add `--require-100` for a failing exit status when
any selected variant misses the target. LLVM MC/DC, branches, regions, functions,
instantiations and lines are all included; Android/JVM reports instructions,
branches, lines, complexity, methods and classes.

New runs fingerprint the mapped production sources before compilation and check
them again before and after archiving. A source edit during that interval fails
the run instead of pairing edited text with an intermediate APK. Snapshots record
the source fingerprint alongside the compiled-input identities; the merge tool
rejects changes to those archived sources.

On Windows, the Python archive and fingerprint operations use extended paths
for generated class trees. Deep report directories can otherwise exceed the
legacy path limit when Hilt class names are appended. The archive regression
checks paths longer than 260 characters and still requires identical compiled
and source fingerprints; a partial copy cannot become a valid snapshot.

These are debug-instrumented execution results. They complement physical-device
testing and store-distributed license checks; they do not prove those checks ran.

The Android contracts include boot opt-in and broadcast filtering, settings links,
platform local-network permission checks, and safe JNI calls before initialization.
Relay contracts use real local sockets and encrypted frames for pairing, audio,
video, keepalives, malformed input, stream takeover and session teardown. The
paired-relay test allows 45 seconds for two real PBKDF2 derivations on software
emulators; it still requires successful authentication and delivered video.

DACP contracts supply discovery callbacks and use real HTTP sender fixtures.
They check stale and invalid resolution results, sender changes, all remote
actions, transport failures, and commands queued across a sender change. Each
command retains its resolved endpoint and token; reset and sender updates
invalidate earlier discovery callbacks.

Player contracts check the public Media3 playlist, metadata, artwork, duration,
position and available commands on its application looper. A real loopback HTTP
sender verifies play/pause and both next/previous command forms, including the
Active-Remote header. Missing or unresolved senders must not confirm a playback
change; unresolved commands retain their failed future.

Download publication contracts use isolated files and, on API29+, a private
in-process ContentProvider instead of the system download collection. They check
exact copied bytes, pending/complete metadata, missing or unwritable destinations,
null/empty provider query results, and idle cancellation. These utility contracts
do not enable download controls in the DE/AT edition. Additional lifecycle tests
run the real Transformer: unreadable input must reset progress and remove the
temporary export; repeated start must retain the active instance; cancellation
must clear that instance and remove its file. A synthetic local MP4 exercises
successful export and publication, checking all ten video samples, timestamps,
dimensions and pending-store completion through MediaExtractor. This is a local
media export, not a network transfer or a physical storage benchmark.

Gesture-state contracts use an isolated ViewModel without a bound receiver.
They check timeline guards, double-tap zone boundaries and direction changes,
seekbar and drag clamping, pending-scrub continuation, all content scales, zoom
limits and indicator expiry. A real emulator activity window and AudioManager
exercise brightness/volume limits and vertical-gesture selection; the original
stream volume is restored. These are state contracts, not pointer-detector or
complete touch-interface coverage. The selected six-test API22 run passes;
whole-variant reports must include the same tests in their compiled cohort.

Pointer-detector contracts dispatch Android MotionEvents through an emulator
activity's View tree and real Compose pointer modifiers. Five selected API22
tests check both drag axes and directions, below-slop motion, cancellation,
multiple-pointer rejection, pinch expansion/contraction, stationary pointers,
two-pointer pan, and events consumed in the Initial pass. This covers the
detector pipeline without claiming Android system InputDispatcher injection or
physical touchscreen validation. Callback positions, directions and ownership
release are asserted; the helpers do not replace the production detectors.

Photo-viewer contracts launch the real activity and serve synthetic red/blue
PNGs over emulator-loopback HTTP. Three selected API22 tests check decoded
pixels, rotation/scale controls, duplicate URLs, the 20-entry history limit,
wrapped navigation, the real slideshow timer, localized failure messages and
recovery. Bitmap recycling and visibility are checked when the activity closes;
the tests do not require external image hosts or personal photos.

Decoder-selector contracts query the real platform codec inventory and video
capabilities. Seven selected API22 tests check software selection, unsupported
MIME/sizes, AVC/HEVC identities, adaptive playback, generic low-latency retry
keys, frame-rate rejection, prefix matching and portrait fallback call order.
Capability queries normalize MIME names with Locale.ROOT: the earlier selector
accepted uppercase MIME during enumeration but then threw when querying that
type on Android. The regression also changes the default locale to Turkish and
restores it afterward. These contracts do not establish vendor-chip behavior.
The earlier 85-test whole-app report predates this production fix and must not
be reported as coverage of the corrected APKs.

Playback ViewModel contracts use an isolated application and preferences with
no receiver service bound. Eight selected API22 tests check pending/active media
controls, speed limits, silence settings, scrub settlement/timeout/cancellation,
cached preference flows, external preference writes, asynchronous log persistence
and clearing, transient service messages, PIN and permission-display state.
The real coroutine jobs and log worker are closed at teardown. These tests
exercise disconnected UI state, not bound-service commands or actual seeking
in a media player; whole-variant runs must measure those paths separately.

SOAP metadata contracts cover escaping, inherited and rebound namespaces,
default-namespace resets, raw XML fragments and already escaped argument text.
The protocol JVM tests use an independent DOM parser to check the reconstructed
XML; instrumented contracts also exercise the Android XML provider.

Native server contracts create real JNI contexts and verify advertised feature
bits and codecs, PIN metadata, occupied-port recovery, RTSP replies, direct-buffer
bounds and audio start/stop. Temporary pairing keys stay in the emulator app's
cache and are deleted after teardown.

The coverage-only DNS JNI fixture calls the production Android DNS-SD shim's C
APIs in memory. It checks empty and rebuilt TXT records, owned name/address
copies, optional length pointers, invalid record indices, feature bits at both
32-bit boundaries, invalid bit/value arguments, all PIN modes, codec combinations,
public-key removal and compressed-audio metadata changes. Oversized hardware
addresses must fail registration safely. The shim's record builder performs no
network announcement. The new contract passed within the DE/AT 123-test API28
instrumentation run; the full edition report still requires its UI scenarios.

AudioRenderer contracts check detached configuration, gain, codec labels and
diagnostic-buffer parsing against a real engine. Queued configuration changes
must leave the current buffer setting intact until the next decoded packet;
multiple queued updates apply the last value, with exact PCM and timestamps
preserved across the rebuild.

The software-AAC contract decodes checked-in silent AAC packets through the JNI
audio engine and checks every PCM block, timestamp, sample rate and channel
count. It also changes configuration between packets, toggles PCM capture and
requires the decoder latency callback. Independent FFmpeg decoding supplies the
fixture's sample-count and silence expectations. Metadata contracts check nested
DMAP containers, unsigned integer widths, Unicode, truncated messages, duplicate
tags, fallback track fields and preservation of existing artwork.

The platform-AAC regression uses real MediaCodec output, checks PCM and timestamps
on the native drain thread, and verifies capture shutdown and rejected-packet
counters with both latency configurations. A silent tail releases decoder
lookahead before checking the original fixture. On API21/22 the factory uses the
default AAC decoder by MIME and FFmpeg for ALAC, avoiding optional-codec creation
through the unsafe Lollipop NDK wrapper. The historical implementation is in
[AOSP Android 5.1](https://android.googlesource.com/platform/frameworks/av/+/android-5.1.1_r38/media/ndk/NdkMediaCodec.cpp);
the null-codec creation check appears in
[AOSP Android 6.0](https://android.googlesource.com/platform/frameworks/av/+/android-6.0.1_r81/media/ndk/NdkMediaCodec.cpp).

The platform-AAC fixture is paced at its 1024-sample/44100-Hz packet duration,
rounded up to 24ms. The earlier 10ms schedule sent over twice real time and
could exhaust codec input slots under emulator load. Rejected-packet counters
are checked after every input, while exact PCM bytes, every timestamp and
capture shutdown remain required. The revised selected test passed three API28
executions against the unchanged APK; full-matrix validation is still required.

Recorder-worker contracts create isolated files in the emulator cache. Media3's
Matroska parser checks AVC/HEVC dimensions and sample counts plus exact PCM bytes
and timestamps; the platform extractor can omit Matroska PCM on API22. The tests
also check stop-before-keyframe cleanup and format-change errors. A controlled
worker pause fills the real bounded queue to verify the storage-backpressure
failure and subsequent draining; it is not a physical slow-disk benchmark.

UI profile checks wait for a complete persisted preferences XML during a profile
change. Empty or malformed reads never count as a default profile or a successful
change; unavailable preferences eventually fail the same bounded wait.

Remote activation also waits for a valid accessibility hierarchy before reading
focus or sending a key. A transient missing hierarchy does not advance focus;
persistent unavailability fails the bounded wait without activating a control.

DNS wire contracts exercise compressed names, pointer loops and truncated
packets, UTF-8 label truncation and case-insensitive comparison. The decoder
rejects reserved label prefixes rather than treating them as labels longer than
63 bytes. These wire checks do not establish physical USB tether discovery.

Responder contracts use real emulator-loopback UDP for legacy queries and capture
multicast sends in a socket fixture. They validate record types and payloads,
legacy TTLs, cache-flush flags, UTF-8 TXT limits, duplicate removal, subnet filters,
foreign responders and goodbye records. Deterministic timestamps exercise probe,
announcement and retry intervals without waiting for real time to pass. A
separate emulator-only lifecycle case checks that idle discovery stops its worker.

Malformed-probe regression cases declare authority records but truncate the
question, record header, payload or compressed name. The responder validates
their framing before acting: malformed probes neither withdraw an active service
nor emit answers. Valid foreign probes and ordinary discovery queries retain
their existing behavior.

The native unit suite also supplies controlled JNI function tables to the real
log sink. It checks VM-query and thread-attachment failures, reference ownership,
class/method lookup errors, string-allocation failures and throwing callbacks.
The fixtures reject JNI calls made with an unavailable environment or a pending
exception. These tests do not exhaust real memory or abort a Java VM.

Native profiles from the unit executable contribute to the functions also
compiled into the app. The instrumented APK library defines the native mapping
inventory. The test executable is not supplied as an additional coverage object:
that would add helpers belonging only to the separate API17 frontend. This was
checked with the real LLVM tools: unit profiles covered all 196 mapped timeline
lines while the API17-only clock stayed outside the APK's source inventory.

Service audio position contracts bind the real stopped `AirPlayService` and
observe playback-state callbacks from its actual `MediaSessionCompat`. They
check pause/resume without rewinding extrapolated progress, repeated remote play,
duration bounds, degenerate progress, partial metadata and PNG artwork, current
and duplicate PIN delivery, and connection-approval bypasses. The tests restore
the exact approval preference (including an absent key) and wait for service
destruction without starting a receiver.

The initial six-test run with callback-based observations reproduced three
position defects: pausing rewound 1,321 ms to the last sender report at 1,000 ms;
pausing an over-duration report retained an invalid position; repeated play
published the old report. Capturing the extrapolated position before changing
playback state fixes these cases and keeps the stored position and time anchor
consistent. On API28, all six new tests plus the six existing DACP-player and
audio-metadata tests passed (12 tests, 2.685 seconds, no skips). Debug assembly
passed as well. Selected tests are regression evidence, not full-edition coverage.

The separate healthy API36 normal-edition baseline completed all 172 Android
tests, 18 native unit cases and the 15 required result labels. Its archived
compiled inputs, sources and raw profiles passed snapshot validation. It still
falls below the target: Android/JVM line coverage is 85.0059%, branch coverage
64.6584%; native line coverage is 96.1249%, branch coverage 83.7336% and MC/DC
67.0659%. That frozen cohort predates the service position fix and must not be
merged with profiles from the changed app. Completion still requires fresh,
matching evidence at 100% for every metric in all four editions.

Callback fault contracts also exercise 14 scalar/control callbacks under failed
VM lookup, failed thread attachment and a throwing Java consumer. They require
zero calls through an unavailable environment, no allocation/copy activity for
these callbacks, and successful delivery after the failure clears. Pairing
contracts model a counted null key slot left by failed `strdup`, checking that
lookups skip the hole, later duplicates remain recognized and a new key is
still stored within the table limit. Every remaining allocation stays owned by
the context and is released by its normal destructor.

On API28 the six callback-fault tests, one real-JNI delivery test and five
initializer tests passed (12 tests, 0.291 seconds, no skips); debug assembly
passed in 13 seconds. An export from the exact archived library and fresh native
profile verifies all independent conditions in the progress guard and both
pairing-key guards. The selected callback file still has seven uncovered MC/DC
conditions. These results do not establish 100% for the file, APK or four-edition
matrix. The earlier attempt that lost its local ADB-server connection during
test-APK installation never executed tests and supplies no coverage evidence.

The ALAC fixture now delivers encoded packets through the actual RAOP
`audio_process` callback before the production decoder and PCM capture tap. It
first checks that a missing engine, missing data and zero/negative packet sizes
produce no PCM. Valid packets must then preserve every stereo sample, timestamp,
sample rate and channel count, including the 4,096-frame packet, short 128-frame
tail and default 352-frame RAOP packet. Input and expected PCM hashes remain
checked against the original synthetic fixtures.

On API28 the related callback, initializer, ALAC and audio-lifecycle selection
passed all 15 tests in 0.343 seconds without skips; debug assembly passed in
13 seconds. LLVM export from that selection's exact archived native library
and fresh profile confirms independent coverage of all three audio-input guard
conditions. The callback file now has 42 of 46 MC/DC conditions covered in this
selection. Four remain uncovered, and this selected evidence is still separate
from complete reports for each APK edition.

HLS reset contracts initialize a real RAOP/HTTP connection owner without starting
listeners. They verify shutdown and end-of-stream with both absent and present
owners, the stopped playback sentinel, six exact Java stop events and normal
receiver destruction. The fixture uses an in-memory identity and no key file.

A separate controlled VM fault reports success without an environment. This is
a deliberately malformed dependency result, not behavior induced in ART. All
22 delivery scenarios must avoid JNI calls, allocations and copies for that
result, then deliver normally once the fixture restores a valid environment.
The related API28 selection passed all 16 tests in 0.307 seconds without skips;
debug assembly passed in 15 seconds. The exact library/profile export confirms
independent coverage of the HLS-owner and null-environment guards. The callback
file has 45 of 46 MC/DC conditions covered in this selection. That selection
does not cover TLS-key creation failure or establish the full four-edition target.

The frozen API36 compatibility baseline also completed its 172 Android tests,
18 native cases and all 15 required result labels; archived snapshot validation
passed. It remains below target, including Android/JVM line coverage 85.1486%,
branches 64.793%, native lines 95.9654% and native MC/DC 67.0659%. As with the
normal baseline above, its older compiled mappings cannot absorb profiles from
the subsequent service fix or changed native fixtures.

The modern standalone native unit suite now compiles the unchanged production
C callbacks and a C dependency fixture. Its 19th case wraps `pthread_key_create`
to return `EAGAIN`, then verifies that repeated progress deliveries neither
attach a JVM thread without a detach key nor use the unavailable JNI environment.
It runs after the worker tests have joined, using process-local test state that
does not depend on TLS itself. No real key exhaustion or ART-state reset occurs.
The legacy NDK/C++17 build retains its prior 18 cases and compilation path.

All 19 cases passed under UBSan on API28. ARM32/API22, ARM64/API22 and the legacy
x86/API17 unit executables also compiled. The first TLS-dependent mock timed out;
a subsequent C++ JNI mock exposed a C/C++ indirect-call type mismatch under
UBSan. The final C fixture fixes both test issues without disabling sanitizers.
Those unsuccessful attempts contribute no coverage profiles.

Merging the successful unit profile with the matching 16-test JNI selection,
and exporting only the archived APK library as a coverage object, produced no
LLVM warnings and verified all 46 callback-file MC/DC conditions. The inventory
still contains all 42 functions and 252 branches; 41 functions and 244 branches
are covered. This establishes 100% MC/DC for that file only. It does not establish
100% for its other metrics, the full native code, Android/JVM or any APK edition.

Touch-settings contracts render the actual settings screen with an isolated,
unbound ViewModel and drive its accessibility editors and real input connection.
They check blank, zero and oversized ports, digit normalization, unchanged-value
writes, trimmed receiver names, invalid custom resolution, exact custom sizes
and return to a preset. They restore their private preferences and close the log
worker without changing device settings or starting a receiver.

The first three-test run reproduced `NumberFormatException` when a port was
cleared and IME Done arrived before the next composition. `save()` used a prior
validation result with the current text. It now snapshots and validates the
same text immediately before committing it. The original assertions then passed
all three tests on API28 in 29.878 seconds; debug assembly passed in 50 seconds.
The failed run (two passes, one failure) remains separate from successful profiles.

The successful selection's APKs, native library, compiled classes and owned
sources were archived and checked before generating an Android-only report from
its matching execution profile. That report covers 415 of 601 settings lines
and 184 of 440 settings branches. These selected numbers are not a full-edition
or aggregate result; remaining lines are retained for choosing subsequent cases.
The separate frozen DE/AT baseline also completed all 172 Android tests, 18 native
cases and required runtime labels, passed snapshot validation and remained below
the 100% target. It predates this settings fix and cannot absorb its profiles.

Advanced settings contracts toggle 28 standard/developer switches through both
persisted and rendered states, enforce the fixed cushion and hardware-buffer
bounds, and adjust latency and adaptive buffering through real directional keys.
The numeric fields also verify returning a previously changed value to zero.
IME confirmation now receives the current editor callback through a lambda,
avoiding reuse of the earlier local function reference after a value update.

Window-event traces reproduced a second defect: key-down changed latency from
250 to 300 ms, while key-up immediately restored 250 ms. The custom step handler
consumed only key-down, leaving the Slider to finish its old value on key-up.
`dpadAdjust` now consumes the releases of its handled directional keys as well.
The successful trace contains nine directional releases that preserve their
committed latency/adaptive values, including both adaptive slider boundaries.

On API28, all six settings cases plus five existing main-screen cases passed
(11 tests, 51.943 seconds, no skips). The PIN-dialog check additionally exposed
an API28 accessibility issue: the model and screenshot showed the dialog closed,
but the active-root query returned null. The test now retrieves and refreshes
the focused application window, restores its accessibility service flags, and
still requires a nonempty app tree, cleared PIN and selected overview. It does
not accept an absent tree as successful dismissal. Failed attempts and their
diagnostics remain separate from passing profiles.

The matching selected Android report now covers 563 of 601 settings lines and
277 of 440 settings branches. The complete older frozen matrix also finished:
each of the four editions passed 172 Android tests, 18 native cases and all 15
required result labels; every archived snapshot validated independently. All
four remained below the metric target. Those older sources and mappings remain
reference evidence; the changed app still needs fresh complete edition reports.

The native timestamp/capture contract also checks the transition from an
unsynchronized sender clock to a synchronized clock. Empty and zero-timestamp
packets must not enter timestamped capture; nonempty zero-timestamp PCM still
plays unchanged, and the next synchronized packet is captured once and remains
audible. All 19 modern native cases passed on API28 with undefined-behavior
sanitizer traps enabled. Exporting that run against the matching application
library, without the unit executable as a coverage object, covers both conditions
of the capture/timestamp guard with no LLVM warnings. This is selected native
evidence, not a complete edition report or a four-edition 100% result.

The first fresh API36 run built successfully with lint and passed all 19 native
cases, but its 187 Android tests had seven failures: four main-screen checks and
three settings checks read old accessibility descendants. A failure screenshot
showed the current Open settings button while the queried tree described the
previous screen. Refreshing the root alone did not invalidate those descendants.
The two screen fixtures now explicitly clear the instrumentation accessibility
cache on API34+, where that SDK API is available, before reading current nodes.
All 11 settings/main-screen cases then passed on API36 in 82.172 seconds without
skips, with unchanged source and input fingerprints. The failed full-run profiles
are not accepted; a complete fresh edition run is still required.

The native backlog contract now advances a unit-only monotonic clock across an
underrun: sustained backlog must remain intact during recovery, must not trim
one nanosecond before the two-second throttle boundary, and must trim only the
excess at that boundary. The linker wrapper forwards normal clock calls to libc
and is enabled only in the modern unit executable; production and the legacy
unit build do not link this wrapper. Additional assertions exercise a multi-second
arrival spike and a full ring that must emit no accepted-clock metadata.

All 19 native cases passed on API28 with sanitizer traps. The matching app-library
mapping, excluding the unit executable as a coverage object, reports timeline
MC/DC 14/14, branches 90/92 and regions 150/152, with no LLVM warnings. Functions,
instantiations and lines are fully exercised for that file; the two remaining
branch/region gaps are retained. ARM32/API22, ARM64/API22 and legacy x86/API17
unit builds also compile. These are selected native results, not a whole-app or
four-edition 100% claim.

The subsequent full normal-edition Android run passed all 187 tests without
skips in 304.831 seconds, including the seven checks that previously failed on
API36. Its native suite also passed all 19 cases, and normal/advanced settings
passed the separate external UI checks. Remaining external scenarios and the
complete coverage report must finish before accepting its archived snapshot.
This run was frozen before the unit-only clock/bounds additions above; those
assertions have separate matching native evidence and must be included in the
final complete four-edition cohort.

Two additional ViewModel contracts verify asynchronous profile ownership. A
default-profile request cancels a preceding device probe, restores all tuning
defaults, and must not log cancellation as an error. An invalid profile must
leave the entire preference snapshot unchanged, report one failure, and allow
the next valid request to complete. The full ten-case PlaybackViewModel selection
passed on API28 in 5.267 seconds without skips; debug assembly passed in 42 seconds.
Its matching Android-only execution profile, APKs, native library, source and
class mappings were archived before reporting, with no unrelated JVM profiles.
The current full normal run predates these two cases; the next complete cohort
must therefore run 189 Android tests, plus the current 19 native cases.

The frozen 187-test normal cohort subsequently completed every required runtime
result label and generated both JaCoCo and LLVM reports. Its archived snapshot
validated independently, including the exact source/compiled-input identities.
The strict gate correctly remains below target: JVM branches are 3975/5948 and
lines 7298/8413; native branches are 792/916 and MC/DC 123/167. No complete-edition
metric is yet at 100%. This establishes a valid current production-code gap
inventory; it does not prove coverage for the other three editions or include
the later two ViewModel tests and unit-only clock assertions.

A coverage-only partial-server fixture now owns a real callback binding and its
initialized mutex/condition variable while leaving RAOP, discovery and audio
children absent. Its context uses the same private native state declaration as
the shipped bridge, moved unchanged into a shared header. The test invokes the
shipped JNI controls, verifies unavailable children reject activation/debug or
produce no records, and destroys the context through the shipped teardown path.
It opens no listener, decoder or output stream.

The final 17-case JNI/server/init selection passed on API28 in 10.902 seconds
without skips, after a 26-second initial assembly and 9-second final test assembly.
The matching library-only LLVM export reports all conditions covered for 18
partial-owner guards, with no warnings. All 24 shipped JNI entries are retained,
and the complete mapped native inventory remains exactly 916 branches, 202
functions, 204 instantiations, 1729 lines, 167 MC/DC conditions and 1510 regions.
The bridge file itself reaches MC/DC 39/47 in this selection; remaining paths stay
in the report. These changed source mappings must not absorb the previous full
187-test profiles. The next complete cohort must run 190 Android and 19 native
tests and still satisfy all runtime labels independently for every edition.

The software-AAC recovery case also sends a zero context handle, a null array
through the real debug JNI method, an empty array and an 8193-byte array before
valid audio. Rejected input must emit no PCM; the following 264 real decodes
retain the existing 263 captured packets, exact PCM bytes and timestamps, format
and latency assertions. The 17-case JNI/server/init selection passed in 10.532
seconds without skips. Its matching library-only export covers both conditions
of each debug-input guard and reaches bridge MC/DC 43/47 and branches 161/178,
with the same complete native inventory and no LLVM warnings.

A Windows restart interrupted the preceding full 190-case run after its native
suite passed and before Android instrumentation finished. That partial run has
no accepted result or replay baseline; its files remain diagnostic evidence.
The successful selected retry uses a separate output and cannot substitute for
the required complete four-edition acceptance run.

The subsequent frozen normal 190-test cohort completed all required runtime
labels, passed independent snapshot validation and remained below target. JVM
branches are 3986/5948 and native MC/DC is 146/167. It predates the following
decoder fix and must retain its own compiled mappings and execution profiles.

Coverage-only, thread-scoped PIN substitution now invokes the real JNI
initialization with generated values -1, 10000, 0 and 9999. Invalid values must
abort; valid boundaries and a following ordinary RNG-backed request must succeed.
The fixture checks that the wrapped generator was actually called exactly once.
Ordinary calls use the original generator, and noncoverage builds do not link
either fault wrapper.

The initial 18-case selection exposed a platform AAC packet-zero rejection.
The original failing API return was not recorded, so its exact cause is not
asserted. A separate contract then reproduced a concrete startup failure: when
the first input dequeue returns the valid transient TRY_AGAIN_LATER result, the
decoder made one attempt and rejected the packet (one test failed in 0.175s).
The decoder now permits one additional 95ms wait after its initial 5ms wait,
only until obtaining its first input buffer. Persistent starvation remains
bounded; subsequent live input retains its original 5ms budget.

All 19 JNI/server/init cases passed on API28 in 16.914 seconds without skips.
Contracts cover bounded persistent startup starvation, successful startup retry,
no warmup retry after input becomes ready, exact rejection counters and complete
PCM/timestamp recovery. The library-only export covers both new startup-guard
conditions and both PIN-bound conditions, with no LLVM warnings. Bridge MC/DC
reaches 45/47. The actual recovery code adds four mapped branches, three lines,
two MC/DC conditions and four regions; no inventory is removed. A current
noncoverage x86_64 native Debug build also passed, and its symbols confirm the
original PIN generator/JNI initialization are present while fault wrappers and
LLVM profile symbols are absent. No release APK was signed or published.
The current complete cohort now requires 192 Android and 19 native tests across
all four editions, with every metric and mandatory runtime gate still required.

Discovery-map contracts now exercise a missing TXT key and a missing TXT value
for each advertised protocol through the shipped JNI map getters. Scoped,
thread-local coverage fixtures affect only the requested owned context and
first record. Each case verifies that exactly one entry disappears, all other
entries remain unchanged and a subsequent ordinary request restores the full
map. Registration populates in-memory records without starting a listener.

All 20 selected JNI/server/init cases passed on API28 in 16.276 seconds without
skips. The matching library-only export has no LLVM warnings and covers all
47 bridge MC/DC conditions. It retains all 24 shipped JNI entries and exactly
the preceding recovery inventory: 920 branches, 202 functions, 204
instantiations, 1732 lines, 169 MC/DC conditions and 1514 regions. A separate
noncoverage native Debug build passed in 13 seconds; its library is byte-identical
to the preceding noncoverage build and contains none of the new fault wrappers
or coverage helper exports. No release APK was signed or published.

This adds one Android contract, bringing the current source suite to 193 Android
and 19 native cases. The already-running complete four-edition cohort remains
frozen at its preceding 192-test source identity. Its profiles must not be mixed
with this changed fixture mapping. These selected results establish neither
100% project coverage nor completion of the four-edition acceptance gates.

A real-stream output contract now holds the production output mutex on another
thread while querying diagnostics. The query must return the previously cached
underrun count within 500ms, preserve the stream and retain that count after
normal stop. The holder has a two-second release deadline so a blocking-query
regression produces a bounded failure rather than deadlocking the runner.

The 24-case output/JNI/server/init selection passed on API28 in 16.627 seconds
without skips. The matching library-only export independently covers both
conditions of the output diagnostic lock/stream guard, retains bridge MC/DC
47/47 and exactly preserves the preceding native inventory and 24 shipped JNI
entries, with no LLVM warnings. Only coverage fixture code and one Android test
changed; production output locking is unchanged. The current source suite now
has 194 Android cases; the ongoing frozen 192-case cohort remains separate.
A separate noncoverage native Debug build passed in 12 seconds; symbol checks
confirm the original entry points remain and the fault helpers are absent.

The ALAC contract also covers capture enabled before a PCM consumer is attached.
It decodes a real fixture packet through the normal RAOP callback with no sink,
attaches the consumer and then verifies every stereo sample, channel, timestamp
and short final packet using the existing fixture hashes. This adds one Android
case, bringing the current source suite to 195 cases.

All 27 selected output/JNI/server/init/ALAC cases passed on API28 in 17.888 seconds
without skips, after a successful 1m28s assembly. The matching library-only export
covers both conditions of the capture-enabled/consumer guard as well as the
output diagnostic guard and all 47 bridge MC/DC conditions. The mapped production
inventory and 24 shipped JNI entries remain unchanged; LLVM emitted no warnings.
A separate noncoverage native Debug build passed in nine seconds. These remain
selected contracts, separate from the ongoing complete frozen 192-case cohort.
The selected run's archived owned-source identity starts `2f864a89107d`; later
upstream source changes require fresh compiled mappings and execution evidence.

Five recording ViewModel contracts now bind a real stopped service and exercise
regular-file filtering and date ordering, canonical-directory traversal guards,
valid deletion, readable FileProvider sharing URIs and grant flags, unavailable
sharing targets, deferred refresh/deletion during armed capture, local playback
routing and disconnected actions. External chooser launches are captured at the
application context boundary; the provider and recording files remain real.
Each case cleans up its own files, closes the capture/service/log workers and
restores the launch-on-connect preference. DE/AT executes the same cases and
asserts the disabled recording actions cannot delete, share, capture or play.

The 21-case recording/playback/audio-state selection passed without skips on
API28 in both normal (7.231s) and DE/AT (6.676s) editions. Assemblies passed in
11 seconds and 1m40s respectively; matched archived-class JaCoCo reports passed
in seven and nine seconds. In the normal selection, recording-file validation
covers 14/14 branches; deletion, sharing and recording toggling each cover 4/4.
Refresh and playback retain uncovered paths, and the DE/AT private validation
helper remains uncovered because its public recording actions are disabled.
These counters remain visible in the reports; no coverage inventory is removed.

The current source suite now has 200 Android cases. The ongoing full four-edition
run remains frozen at 192 cases and must finish against its original mappings;
these selected profiles cannot replace its acceptance gates or establish 100%
coverage for the current source.

Six MainActivity lifecycle contracts now use Android-driven activity transitions
and a real bound receiver. They cover configuration recreation with a retained
ViewModel, callback replacement and ownership on destruction, idle foreground
shutdown, background retention, active sender/local-video/mirroring protection
and keep-screen-on changes. A separate real PiP round trip reopens the existing
activity through a launcher-equivalent intent and verifies the receiver session
survives. Stop-policy cases temporarily deny PiP so Android reaches onStop instead
of keeping the activity visible in its pinned window. Both PiP policy changes
check the effective AppOps decision and restore the original policy.

All six cases passed together on API28 in 104.910 seconds without skips. The
matching archived-class JaCoCo report passed in 15 seconds and confirms onStop
covers all 46 instructions and 12 branches; the PiP-mode callback covers all ten
instructions. onDestroy retains one uncovered branch. The production lifecycle
implementation is unchanged, and its source bytes match the preceding normal
192-case cohort. The final assembly passed in 36 seconds and lint passed in
4m46s in the separate clean checkout, with the same test source. These are
selected lifecycle results, not complete current-edition coverage.

The current source suite now has 206 Android cases. The preceding frozen
192-case cohort completed all required runtime gates independently for normal,
compat, DE/AT and compat DE/AT, with 19 native cases and all 192 Android cases
passing in each. Its strict 100% check still fails because coverage remains
incomplete; its profiles must remain separate from the changed current inputs.

The now-playing audio panel could compress its volume sliders into overlapping
rows on a short landscape viewport. The panel now bounds the cover art to the
available space and scrolls instead of compressing the controls. A seventh
activity contract starts a real bound audio session, scrolls to the receiver
slider, adjusts device media volume by touch and verifies single-step decreases
and increases with the remote's arrows. It also checks that sender volume stays
unavailable without a remote endpoint and restores the original device volume.

The isolated contract passed on API28 in 19.538 seconds. The matched JaCoCo
report covers all 329 instructions, 10 branches and 29 lines of `VolumeSlider`,
which was unexecuted in the frozen 192-case baseline. All 12 activity and main
screen regression cases also passed together on API28 in 168.854 seconds.
The source suite now has 207 Android cases. The in-flight 206-case matrix keeps its original source and
profiles, and the new test must run in a fresh matrix for all four editions.

A bound-service contract now resolves a loopback DACP endpoint and verifies
the real HTTP volume commands, remote token and sender feedback. The service
stops stepping when feedback crosses the target or reaches it, and independent
sender control preserves the receiver's device volume. The contract restores the
controller, preference and device volume after execution. The shared HTTP test
fixture listens only on loopback.

All 20 service, DACP request and DACP discovery tests passed on API28 in
3.342 seconds. The matched report covers 17 of 22 branches in `_clientVolStep`,
compared with zero in the frozen 192-case normal report, and all instructions
in `onClientVolumeQuery`. The current source suite now has 208 Android cases.

The same DACP contract now also verifies that retargeting while a command is
pending sends no second command, missing feedback expires the target, late
feedback does not continue an expired request and repeated identical feedback
stops at the 32-command limit. The 20-test selection passed again on API28 in
5.057 seconds. The matched report covers 4/4 branches in `_driveClientVol`
and 18/22 in `_clientVolStep`. The Android case count stays at 208.

A separate synchronized-volume contract checks that the receiver follows the
sender's mute request on the actual Android media stream. Duplicate mute reports
preserve the saved level, which the service restores on sender disconnect. The
21-test service and DACP selection passed on API28 in 8.389 seconds. The matching
report covers all 4 branches in `setClientVolume` and all 12 in `_applyClientVol`.
The current source suite now contains 209 Android cases.

The Android native unit executable now injects allocation failures into the
production DNS-SD initialization routine. The contract checks the error
reported at each allocation site, release of any partial state, and clean
initialization when allocations succeed again. The allocator wrappers are
linked only into the native tests.

All 20 native tests passed under UBSan on the API28 emulator. Exporting the unit
profile against the matching application library confirmed all three MC/DC
conditions of the allocation guard in dnssd_init. This result is from the
native unit run. The complete four-edition cohort has separate runtime gates.

The API28 four-edition attempt at 206 Android cases stopped in the normal
edition. Its runner reached the 900-second timeout while the framework waited
for the main queue to idle after the receiver started. The lifecycle fixture now
sets the system animator scale to zero while exercising the real activity
transitions and restores the original setting during cleanup.

The normal API28 lifecycle and main-screen selection passed all 12 tests in
117.152 seconds. This includes the previously stalled idle receiver lifecycle and
the real PiP round trip. The run verified that the emulator's original animator
scale of 1.0 was restored after the selection.

The DNS allocation test now checks each failure with and without the optional
error output. All 20 native tests passed under UBSan on API28. Export against
the matching application library covers all 12 branch outcomes and all three
MC/DC conditions in dnssd_init.

The service audio tests now verify that a music-to-mirror transition disables
the Android media session and clears the prior track and playback position.
Audio received for the mirrored screen stays in mirror mode. The normal API28
service and DACP selection passed all 22 tests in 5.383 seconds. Its matching
report covers 4/4 branches in onMirrorRunning and 9/12 in _setAudioOnly.
The source suite now contains 210 Android cases.

The full normal API28 run showed that disabling animations alone moved the
lifecycle stall to a later idle wait. The fixture now drives actual Android
activity operations and waits for their observed lifecycle stages. It leaves
the system animator scale alone. All seven lifecycle cases passed within a
210-case normal instrumentation run, including the previous stall, stop/resume,
configuration recreation and PiP. The run reached its end in 362.033 seconds
with two failures elsewhere, in settings buffer editing and diagnostic dialog
dismissal, so the complete edition remains unverified.

The settings fixture now checks that the actual editor has focus and shows its
normalized draft before dispatching IME Done. All six settings cases passed on
normal API28, including resetting the maximum output buffer to automatic sizing.
The same run still reproduced diagnostic dismissal failing in the Tools screen.

The Tools diagnostic fixture now waits for the diagnostic window to receive
input focus before injecting a touchscreen tap on Close or pressing Back. It
verifies the Tools screen is visible again after each action. The API28 normal
selection then passed all ten Settings and Tools tests in 48.080 seconds.
Both failures from the 210-case normal run are covered by that selection.
A complete matrix run is still required.

The 210-case API28 normal run passed 209 cases. Its only failure was an intro
touch test with a fixed wall-clock threshold. The skip tests now compose the
actual intro against a controlled animation scale and verify that home was
still hidden when the input arrived. The natural-completion case keeps the
ordinary animation clock.

The coverage-only Oboe fixture now rejects an invalid output format at startup
and tests losing an opened stream before it starts. The latter exercises a
real OpenSL ES stream, then verifies that the same output can reopen normally
with automatic buffer sizing. The 31-case normal API28 selection passed in
31.773 seconds. Its matched native report covers 4/4 branch outcomes in
AudioOutput::start and 17/20 in AudioOutput::openLocked.
The source suite now contains 211 Android cases.

The FFmpeg contract exercises the real software decoder's context, extra-data,
packet and frame allocation failures. It verifies that partial decoder resources
are released, covers an absent decoder and invalid ALAC configuration, and checks
that malformed packet input is rejected before a valid packet produces 352 stereo
frames at its supplied timestamp. The fixture is compiled in the production
decoder translation unit only for coverage builds to avoid extra coverage copies.

All 36 selected normal API28 tests passed in 37.164 seconds. The matched
native report covers 12/12 branch outcomes and both MC/DC conditions in
FfmpegDecoder::init. It also covers 10/12 branch outcomes in decode and both
MC/DC conditions of its input-length guard. The suite now has 212 Android cases.

The software decoder test now supplies an empty frame, a mono frame to the
stereo receiver, and an unsupported 32-bit PCM frame at the FFmpeg receive
boundary. Each uses a real compressed input packet. Unexpected frames emit
no PCM, and the next valid packet decodes with the expected timestamp.

All 36 selected normal API28 cases passed in 44.910 seconds. The matched
report covers all 44 branch outcomes in FfmpegDecoder, including 12/12 in
decode and 10/10 in toPcm, and all four mapped MC/DC conditions for the class.

The diagnostic output contract supplies controlled Oboe responses for an
unidentified backend and for AAudio reporting MMAP. The Kotlin receiver checks
the actual emitted log messages. A failed underrun query must retain the last
successful value. The suite also exercises real playback and reopening on the
emulator in its other cases.

All 37 selected normal API28 cases passed in 39.960 seconds. The matched
report covers all 42 branch outcomes in AudioOutput and OboeCallbacks. It also
covers both mapped MC/DC conditions in the MMAP decision and both in the
underrun polling guard. The suite now contains 213 Android cases.

The 211-case pinned matrix completed all runtime gates for normal and generated
its report while compat started building. The report measured 70.5111% of
Android/JVM branch outcomes and 92.0652% of native branch outcomes for that build.

The receiver notification test checks the platform notification returned by the
service for idle, PIN pairing, and audio playback. It checks artwork, the media
session token and transport actions. On the recording-enabled edition it arms
capture, verifies the recording notification takes priority, and sends its
actual Stop pending intent to return to the media notification.

All 23 service and DACP tests passed on normal and DE/AT in API28 emulators.
Their matched reports cover 16/18 and 15/18 branch outcomes in
AirPlayService._buildMediaNotification, respectively. The pinned normal
211-case report covered 9/18 in this method. The suite now has 214 Android cases.

The media notification test now exercises an absent session and an adapter
that returns no session token. Both cases keep the track title and omit
transport actions. The DE/AT test supplies an in-memory recording status to
exercise notification presentation. The normal test sends the live Stop action.

Both API28 editions passed all 23 service and DACP cases. Their matched
reports cover all 18 branch outcomes and 221 instructions in
AirPlayService._buildMediaNotification.

The pinned 211-case compat run compiled, passed lint and passed all 20 native
tests. Its one instrumentation failure came from the profile test assuming a
device probe would still be pending. The test now waits for a controlled probe
to start and verifies that it completes cancellation when the default profile
replaces it. The ordinary entry point continues to read device capabilities
on the IO dispatcher.

All 10 selected playback and profile cases passed on compat API28 in
4.044 seconds. The complete four-edition verification remains required.

The receiver display test verifies explicit portrait and landscape settings,
automatic orientation, and custom resolutions above and below the decoder's
width and height limits. The suite now has 215 Android cases.

All 24 selected service and DACP cases passed on normal API28 with the same
instrumented build in landscape and portrait. The combined report covers
17 of 18 branch outcomes and 157 of 159 instructions in
AirPlayService._displaySize.

Android display mode reports the physical panel dimensions even when the
emulator configuration rotates. The display calculation now takes the panel
dimensions and Android orientation as inputs. Instrumentation exercises
landscape, portrait, and square panels from a single emulator while the service
test still checks the live configuration and decoder limits.

All 25 selected service and DACP cases passed on normal API28. The matched
report covers all 18 branches and 143 instructions in receiverDisplaySize
and all 23 instructions in the AirPlayService._displaySize delegate. The suite
now has 216 Android cases.

The lifecycle instrumentation now checks resolution advertisements on a real
running receiver. It dispatches controlled configuration callbacks and
verifies that a new automatic orientation advertises once. Repeated
orientations, fixed resolutions and stopped receivers emit no update.
All eight lifecycle cases passed on normal API28. The matched report covers
7 of 8 branches and all 64 instructions in AirPlayService.onConfigurationChanged.
The suite now has 217 Android cases.

The compat report pinned at c13c113 passed 214 Android and 20 native cases
and all 15 runtime result checks. Its report measured 70.7297% JVM branch
coverage and 93.7229% native branch coverage.

The JNI callback tests now inject unavailable environments, peer-string
allocation failure and a Java exception into connection admission. Each
failure rejects the peer and the next valid callback can accept it. A PCM
case starts with a pending exception and verifies that it is cleared before
allocation and delivery. An unreferenced static callback stub was removed.

All 15 callback cases passed on normal API28. LLVM coverage from the
matching APK library shows all 6 admission and all 28 PCM callback branch
outcomes. The suite now has 219 Android cases.

The native video ready wait preserves one absolute deadline across wakeups.
It now releases the playback lock and returns on any condition-variable
error, including a timeout. The native unit contract exercises a wakeup
without readiness followed by readiness, timeout, and another error.

All 21 native unit cases passed on API28. The previous implementation failed
only the new case when the wait returned EINVAL. With the corrected build,
the unit profile mapped to the normal APK library covers all four branch
outcomes in android_raop_callbacks.c:_video_wait_ready.

The JNI attachment test lets the simulated JVM attach a native thread and
then injects a failure in the thread-local detach registration. The
production callback detaches the thread immediately, skips delivery, and
can deliver the next valid callback. The linker hook is coverage-only.

The normal API28 emulator passed all 16 callback tests. Their native
profile covers 13 of 14 outcomes in android_raop_callbacks.c:_get_env.
Together with the standalone TLS key-creation failure profile for the
unchanged callback source, all 14 outcomes are covered in the normal APK
mapping. The suite now has 220 Android cases.

The pinned c13c113 DE/AT run passed 213 of 214 Android cases. The settings
switch test found the ALAC title during an animated accessibility scroll,
then lost it before reading the rendered checked state. The settings test
now scrolls the real screen in overlapping increments and waits for the
layout before inspecting and clicking each control. The app retains its
default saved scroll state.

All six Settings cases passed on the updated DE/AT API28 APK at
1920 x 1080 and density 320. The previously failing switch case passed
two additional runs on the same APK.

The receiver integration suite now sends live SOAP requests to the DLNA
listener and verifies playback through its recording player port. Cases
cover seek, pause, resume, stop, live-duration reporting, rejected media,
player failure, ownership handoff, photo routing by file extension or MIME,
and expiration when no photo viewer opens.

All 13 receiver integration cases passed on normal API28. The matched
report for DlnaReceiver.kt covers 91 of 126 branches, including 25 of 30 in
the player-state tick, 15 of 16 in prepareAndPlay and 18 of 22 in its posted
callback. The suite now has 223 Android cases.

The DLNA tests now verify RenderingControl against the Android media stream,
including denial, volume clamping, sequenced GENA notifications, and
restoration of the original volume. A separate case holds the main looper
until AirPlay claims playback after the SOAP request was accepted, then
verifies the queued DLNA load is discarded.

All 15 receiver socket integration cases passed on normal API28. On the
identical application APK, the selected DlnaReceiver report grew from
91 to 94 out of 126 covered branches and from 108 to 116 out of 121 lines.
The suite now has 225 Android cases.

The DLNA integration tests now check the ownership and shutdown guards with
real requests queued on the Android main looper. Seek, pause, play and stop
do not reach a replacement FCast player. Closing the receiver discards a
queued load and volume update and closes its listening socket. Repeated
start calls create one listener.

All 17 receiver integration cases passed on normal API28. On the identical
application APK, DlnaReceiver coverage grew from 94 to 106 out of 126
branches. The suite now has 227 Android cases.

The receiver now validates each stored fallback MAC as six two-digit hex
octets before decoding it. Existing valid identities are kept. Invalid
values receive a new persisted AAI unicast identity. Its first octet
guarantees that it passes the zero and placeholder checks.

All 27 selected service and DACP cases passed on normal API28. The matched
report covers all 24 branches and 160 JVM instructions across the five
validation, persistence, generation and conversion methods. Hardware
interface enumeration is measured separately. The suite now has 229 Android
cases.

The network interface test uses the same selector called at receiver
startup. It verifies that unavailable or invalid hardware addresses
fall through to the saved identity. It also verifies that the selector
reads eligible Wi-Fi and Ethernet addresses lazily and keeps the first
usable address.

All 37 selected service, DACP and lifecycle cases passed on normal API28.
The matched report covers all 8 branches and 52 instructions in the
selector. It also covers the real Android adapter and two of its four
branch outcomes. The suite now has 231 Android cases.

If RAOP pairing or HTTP initialization fails, JNI destroys the partial
engine and callback binding and returns failure before the service tries
to start the listener. The lifecycle test forces this return status,
checks the service error state and resource release, and starts the
receiver successfully on its next attempt.

All 22 selected lifecycle and native receiver cases passed on normal API28.
The matching native profile covers both outcomes of RAOP initialization
and 19 of 22 branch outcomes in nativeInit. The suite now has 232 Android
cases.

The native init contract now forces RAOP allocation, RAOP configuration,
and DNS-SD allocation to fail separately. DNS-SD failure also aborts
initialization because RAOP needs its discovery context during requests.
After each injected failure the service reports the error and releases
its startup resources. A later attempt starts the receiver.

All 27 selected cases passed on normal API28, including the real JNI
callback lookup failure test. The matching LLVM report covers all 22
branch outcomes in nativeInit.

The foreground restart contract changes the active service's port to a
socket already held by the test. It verifies the receiver closes the old
RTSP listener and exits foreground mode on failure, then successfully
serves RTSP on the requested port once it is available.

All 28 selected cases passed on normal API28. Comparing the same app APK
before and after adding the case, restart coverage grew from 1 to 4 of
4 branches and failed-start coverage grew from 5 to 6 of 10 branches.
The suite now has 233 Android cases.

The service lifecycle test starts DLNA, FCast and Cast V2 through their
preferences and connects to each actual listener. USB-only mode closes
the three LAN listeners. Returning to LAN mode restores their sockets,
and stopping the service closes them again.

The initial selected run exposed a moving volume control during a touch
test. The gesture now settles before releasing its scroll, and the test
checks stable slider bounds before tapping. All 29 selected cases passed
on normal API28 after that adjustment. On the same APK, server startup
coverage grew from 19 to 29 of 42 branches. The suite has 234 Android cases.

The media ownership contract exercises the actual player as FCast hands
playback off to AirPlay and then to a local video. It checks that AirPlay
can pause immediately after requesting playback and that late AirPlay and
FCast commands leave the local video's speed, position and pause state intact.
AirPlay rate and seek commands now resolve ownership on the same queue as
playback startup and pass the active session token to the player.
All 30 selected lifecycle, receiver, and JNI tests passed on normal API28.
The matching JaCoCo report covers 17 of 22 branches in `beginMedia`.

The suite now has 235 Android cases. In the separate four-edition run pinned
at `1b991d4`, DE/AT passed all 231 Android tests, 21 native cases and the
required runtime gates. It reached 72.70% JVM branch coverage and 95.00%
native branch coverage. Those figures apply to the pinned build.

Four FCast socket contracts now verify playback and volume updates, pairing
refusal before the handshake, preservation of an active client when another
connects, and listener startup failure on an occupied port. All 21 selected
receiver integration tests passed on normal API28. The FCast receiver and its
update callback have identical compiled bytes across the two selected runs.
Together they went from 125 to 154 covered branches out of 208. The current
suite has 239 Android cases.

Three Media3 contracts exercise paused local playback with surface replacement,
seeking, speed, and subtitle changes, then verify that the renderer reports a
missing local file to its owning session. The session replacement contract
delivers late callbacks through the old listener and a recoverable error
through the active listener to verify ownership and retry notification.

All 33 selected Android cases passed on normal API28. With identical compiled
player classes, `AirPlayVideoPlayer.kt` went from 132 to 173 of 173 covered
lines and from 57 to 96 of 130 covered branches. The current suite has 242
Android cases.

The AAC configuration contract checks the exact AudioSpecificConfig bytes
for LC at 960 and 1024 samples and ELD at 480 and 512 samples. The fallback
contract injects platform configure and start failures independently in the
coverage build. It verifies release of each rejected platform codec, a
successful FFmpeg fallback with its own resource cleanup, and a clean failure
when the software allocation also fails.

The 19 selected native-audio Android cases passed independently on normal
and compat DE/AT API28. Both LLVM profiles cover all 10 branch outcomes each
in `codecConfig`, `startCodec`, and `makeDecoder`. The current suite has 244
Android cases.

Both new cases also passed on API22 using the same compat DE/AT APK and
test APK. Combining the profiles from that identical native binary raised
`startMediaCodec` from 8 to 11 of 14 covered branches.

In the separate full run pinned at `1b991d4`, normal passed all 231 Android
tests, 21 native cases, and the remaining runtime gates. It reached 73.05%
JVM branch coverage and 95.00% native branch coverage.

The automatic ALAC decoder contract delivers the original 352-frame stereo
fixture through the RAOP callback with the software override off. It checks
every PCM16 sample, channel order, frame count, and presentation timestamp.
The capture fixture accepts asynchronous output from a platform decoder and
joins it before reading the recorded PCM.

All 20 selected audio cases passed on normal and compat DE/AT API28. The
normal profile increased coverage of `startMediaCodec` from 7 to 9 of 10
branches. All six selected AAC and ALAC cases passed on the same compat DE/AT
APK on API22. Combining profiles for that binary covers 13 of 14 branches in
`startMediaCodec` and 116 of 130 in `audio_decoder.h`. The current suite has
245 Android cases.

The MediaCodec input contract uses a real dequeued slot and covers a missing
buffer, insufficient capacity, and rejection when queueing. It checks the
copied byte count, payload prefix, buffer index, and presentation timestamp.
The latency contract checks unmatched timestamps and verifies runtime metrics
with logging disabled. Both hooks are limited to the coverage build.

All 22 selected audio cases passed independently on normal and compat DE/AT
API28. On the unchanged decoder source in the normal build, coverage
increased from 10 to 14 of 14 branches in
`MediaCodecDecoder::decode`, from 2 to 4 of 4 in `LatencyProbe::match`, and
from 9 to 10 of 10 in `LatencyReporter::record`. The suite has 247 Android
cases.

The older full run pinned at `1b991d4` failed one compat DE/AT test after the
platform decoder rejected AAC packet 30. The same test passed in the newer
22-case regional selection. A full regional pass remains outstanding for
the current source.

The offline PCM fixture now lets the emulator wait up to 500 ms for a free
MediaCodec input slot. It still requires every submitted fixture packet to be
accepted and checks the decoded samples, frame sizes, and timestamps. The
separate startup and live-budget test still injects unavailable input with
the original timeouts and checks that the startup retry ends once the codec
accepts a packet. All 22 selected cases passed on compat DE/AT API28 after
the fixture adjustment.

The MediaCodec drain contract substitutes three output records in the
coverage build. The drain thread releases the missing, empty, and valid
buffers exactly once, and only the valid buffer reaches the PCM tap. The
test checks the byte offset and timestamp as well as the decoded samples.
The input-buffer contract also waits for codec warmup before checking what
happens after a slot is acquired.

All 23 selected audio cases passed on normal and compat DE/AT API28. The
matching reports cover all 10 branches of `MediaCodecDecoder::drainLoop`,
up from 7 of 10, and all 12 MC/DC conditions in `audio_decoder.h`. The suite
now has 248 Android cases.

The preferred AAC decoder contract supplies a real MediaCodec instance when
the named decoder is requested in the coverage build, then checks that it
starts, the MIME fallback is skipped, and the selected instance is released.
On API22 the contract checks that the named request is skipped and the MIME
decoder is used. The FFmpeg log contract captures Android log priorities and
checks warning and error formatting and filtering of informational logs.

All 25 selected audio cases passed on normal and compat DE/AT API28, and
all 13 selected decoder cases passed on the same compat DE/AT artifacts on
API22. The normal report covers 10 of 10 branches in `startMediaCodec`.
The combined compat DE/AT profile covers all 14 branches in that method.
Both reports cover every line, function, instantiation, region, and MC/DC
condition in `audio_decoder.h`. The two remaining branch outcomes are the
destructor's checks for an absent codec and a non-joinable drain thread.
The current suite has 250 Android cases.

`MediaCodecDecoder` now owns the started platform codec before launching its
drain thread. If thread creation fails, the codec is stopped and released
during construction unwinding, and decoder selection proceeds to FFmpeg.
Successful construction guarantees a joinable worker, which is joined before
the codec owner releases it. The regression forces `pthread_create` to return
`EAGAIN` and verifies platform and software resource cleanup.

All 26 selected audio cases passed on normal and compat DE/AT API28. All
14 selected decoder cases passed on API22 using the identical compat DE/AT
APK, test APK, and native binary. `audio_decoder.h` reached 100% on all six
native metrics in the normal selected run and in the combined compat DE/AT
profile. These reports cover this decoder source, while the full edition
reports cover the entire application. The suite has 251 Android cases.

The video decoder contracts now exercise Qualcomm option removal across
retries, the Adreno 620 operating-rate exception, Hisilicon, Exynos, and
Amlogic settings, and early return for codecs with native low latency.
The production selector still queries Android's actual codec capabilities
and renderer. The tests pass controlled codec names and capability responses
to the same format configuration code.

The nine selector cases passed on normal API28 and on compat DE/AT API22
and API28. The policy method covered 27 of 28 branches on API28, and 28 of
28 when combining the same compat DE/AT APK's profiles across both APIs.
The current suite has 253 Android cases.

The HEVC device contracts now exercise the selector's allowlist and blocklist
for emulator families, legacy software codecs, Adreno 399 and 400, Bravia,
NVIDIA K1 tablets, Sabrina, Fire OS, and PowerVR. They verify the Android 26,
28, and 29 thresholds using the same prefix policies as the platform selector.
All 12 selector cases passed on normal API28 and compat DE/AT on API22 and
API28. All 34 branches of the three device policy methods were covered in
the normal and combined regional reports. `DecoderSelector.kt` increased
from 102 to 122 of 188 covered branches in the selected normal run. The
current suite has 256 Android cases.

The full run pinned at `0a7158d` passed compat DE/AT with 247 Android tests,
21 native cases, and the remaining runtime gates. The edition reached 74.80%
JVM branch coverage and 96.97% native branch coverage.

The HEVC capability contracts check the decision order for the forced,
trusted, and measured fallback paths. For automatic fallback, AVC must
report that it cannot meet the request and HEVC must report that it can.
The trust contract verifies that software and ineligible hardware cannot
qualify through a performance class, native low latency, or a vendor match.
The platform adapter still gets device and capability data from Android.

All 14 selected cases passed on normal and compat DE/AT API28. Matching
JaCoCo reports cover all 16 branches of the two HEVC decision methods. The
API30 replay passed both new tests and failed the existing software AVC case
at 64 × 48. That API30 run remains incomplete. The suite has 258 Android
cases.

The API30 AVC replay was corrected after querying the emulator's actual
codec inventory. `OMX.google.h264.decoder` supports 64 × 48 on that emulator
and reports `isSoftwareOnly=false`. The selector now prefers platform
software flags where available, then tries known platform software prefixes.
Each candidate's size support is checked during the search so an incompatible
earlier candidate cannot hide a compatible one. The updated AVC contract
verifies a successful 64 × 48 selection and a size beyond the entire AVC
inventory. All 14 selector cases passed on normal API30 and compat DE/AT
API22.

The video capability contracts verify that an available performance-point
result decides the request, including when the advertised list is empty.
With no advertised data, the selector queries frame rates and retries portrait
dimensions in landscape order when needed. On API29 and later the tests use
Android `PerformancePoint` objects to check both resolution and frame rate.
All 16 selector cases passed on normal API30 and compat DE/AT API28. Their
JaCoCo reports cover both branches of the decision to use performance-point
data or the measured fallback. The current suite has 260 Android cases.

The full run pinned at `0a7158d` also verified the normal edition with 247
Android cases, 21 native cases, and all 15 gates. It reached 75.00% JVM branch
coverage and 97.28% native branch coverage.

The native bridge contracts exercise the actual RAOP log callback installed
at receiver initialization. They verify Android priorities for error, warning,
notice, info, and debug logs and check that message text preserves literal
percent signs. The debug AAC input contract uses a synthetic JNI table to
verify that an unavailable byte array is neither decoded nor released.
All 28 selected native bridge and audio cases passed on normal and compat
DE/AT API28. Each report covers all six RAOP log callback branches and all
ten debug AAC input branches. The suite has 262 Android cases.

The audio engine now returns a failure to JNI if allocation of a pending
configuration fails. The existing pending configuration stays in place.
A scoped allocator failure test verifies that the next real AAC packet
applies the retained configuration and that another update still works.
All 29 selected native bridge and audio cases passed on normal and compat
DE/AT API28. Both profiles cover all four branches of the audio engine
configuration method and both outcomes of its JNI result. The absent-handle
test lives in the separate `NativeBridgeContractTest` class. The modified
audio engine and its fixture also compiled for ARMv7 API22. The suite has
263 Android cases.

The frozen `0a7158d` full run also verified DE/AT with all 15 runtime
gates passing. It measured 74.66% JVM branch coverage and 96.96% native
branch coverage. These figures apply to the 247-case cohort.

Three Android settings tests switch discovery scope in both directions,
save the device orientation presets, and exercise blank, overflowing, valid,
and preset frame-rate values through the UI. All nine settings tests passed
on normal and compat DE/AT API28. The matching JaCoCo profiles cover both
discovery-summary branches, both frame-rate parsing branches, and all four
custom FPS editor action branches. Comparison with the identical compiled
settings class from the 247-case cohort identifies seven newly covered
branch outcomes in each profile. The suite has 266 Android cases.

Three bound-service contracts verify that invalid video dimensions preserve
the display state, a valid mirror takes over from the relay listener, and
orientation changes preserve the AirPlay session token. They also verify
that audio and track metadata survive the first of two disconnects and
that a mirror releases previous local playback without losing ownership.
All 19 service contracts passed on normal and compat DE/AT API28. Each
matching profile covers eight of ten video-size branch outcomes and the
previously uncovered callback that releases the old local player. The
suite has 269 Android cases.

Two service contracts connect an authenticated relay peer over loopback.
They verify relay ownership through a display resize, release on the end
packet, and preservation of the AirPlay mirror through queued relay teardown.
All 28 selected service and relay tests passed on normal and compat DE/AT
API28. Each matching JaCoCo report exercises 13 previously uncovered relay
callback branch outcomes. The video-size callback reaches nine of ten branch
outcomes in both profiles. The suite has 271 Android cases.

Two service contracts verify that the relay refuses peers during local video
or an AirPlay connection, accepts a peer when the receiver is free, and leaves
newer local playback active after queued mirror teardown. All 30 selected
service and relay tests passed on normal and compat DE/AT API28. The matching
JaCoCo profiles cover all four relay admission branch outcomes and both
outcomes of the queued playback ownership check. The suite has 273 Android
cases.

The frozen `0a7158d` run completed all four editions. Each passed the
247 Android cases, 21 native cases, and all 15 runtime gates. JVM branch
coverage ranged from 74.66% to 75.15%, and native branch coverage from
96.43% to 97.28%. The strict coverage gate remains below target in all
four reports.

Two lifecycle contracts exercise the foreground start action with a busy
RTSP port and the service recovery callback for stopped, disabled, USB-only,
disconnected, and reconnecting LAN states. The reconnecting LAN case checks
that the service replaces the receiver and responds over RTSP after restart.
All four selected lifecycle tests passed on normal and compat DE/AT API28.
Both JaCoCo profiles cover all ten network-recovery callback branch outcomes
and five of six foreground start command branch outcomes. The suite has 275
Android cases.

Two service tests deliver current and replaced player tokens to the playback
callbacks. They verify that dimensions, title, recovery, progress, and end
events affect only the current session. All 32 selected service and relay
tests passed on normal and compat DE/AT API28. The matching JaCoCo reports
cover all 12 branch outcomes of the size, title, end, and recovery callbacks,
and 13 of 14 playback snapshot branch outcomes. The suite has 277 Android
cases.

The `73f1e5e` run verified compat DE/AT with 275 Android cases, 21 native
cases, and all 15 runtime gates. It covered 4505 of 5896 JVM branches
(76.41%) and 906 of 922 native branches (98.26%).

Two settings contracts exercise the TV dialogs using key navigation. The
port test verifies invalid-draft rejection, cancellation, normalization,
and restored focus. The resolution test verifies that both dimensions are
applied together after the form is saved. All 11 settings tests passed on
normal and compat DE/AT API28. Each matching JaCoCo report covers 312 of 448
settings branches, up from 292 in the preceding settings run. The TV editor
file covers 28 of 77 branches on normal and 26 on compat DE/AT. The suite has
279 Android cases.

The audio diagnostics contract queues and applies a new engine configuration,
holds the rebuild lock, and polls from another thread. It verifies the cached
snapshot is returned while that lock is held and that the next poll sees the
new cushion. All 30 selected audio contracts passed on normal and compat
DE/AT API28. Both matching profiles cover all six engine debug branch
outcomes. Three API22 contracts passed with the same compat DE/AT APK and
native library as the API28 run. Their combined profile covers all 14 codec
startup branch outcomes, including the API22 AAC and ALAC paths. The engine
and its fixture also compiled for ARMv7 API22. The suite has 280 Android
cases.

The `73f1e5e` run verified normal with 275 Android cases, 21 native cases,
and all 15 runtime gates. It covered 4572 of 5976 JVM branches (76.51%) and
905 of 918 native branches (98.58%).

The Tools TV relay form contract checks read-only fields before editing,
remote focus movement, port normalization, and retention of accepted values
after reopening. The isolated ViewModel exercises the form without opening a
relay connection. All five Tools tests passed on normal and compat DE/AT
API28. The matching reports cover 14 of 16 relay dialog branch outcomes,
compared with three in the frozen run. Both reports also execute all
instructions in the three TV field update callbacks. The suite has 281
Android cases.

The ordered settings broadcast tests verify typed values and defaults,
ignored actions including JVM hash collisions, and rejection before
persistence. The nine selected contracts passed on normal and DE/AT API28.
Both reports cover all six JVM metrics for `SettingsReceiver`, including 21
of 21 branch outcomes. The foreground startup retry test now saves the port
before binding the service. In the frozen 275-case DE/AT run, a pending
preference restart closed the RTSP connection during the check. The corrected
test passed on DE/AT. The suite has 283 Android cases.

The adaptive AAC jitter contract feeds two consecutive timestamps with a
receiver-side stall and checks that the measured cushion reaches its
one-second limit while both packets still deliver PCM. It and the two
selected AAC regression tests passed on normal and compat DE/AT API28.
The matching LLVM profiles show one execution on each side of the ceiling
check in both editions. The suite has 284 Android cases.

The ALAC recovery contract rejects the first FFmpeg allocation, verifies
the retry deadline, and confirms decoded PCM after retrying the same format.
It then switches from 352 to 4096 samples per frame while keeping ALAC and
checks the new PCM size and timestamp. Both outcomes of the same-codec
format check execute in the selected LLVM profiles for normal and compat
DE/AT. The frozen 275-case profiles did not execute the format-change
outcome in either edition. The suite has 285 Android cases.

The receiver adapter tests cover repeated start and close, closing before
the first start, and refusal of connections after the listener closes. The
four selected contracts also exercised existing native initialization and
occupied-port failures. Normal and compat DE/AT API28 covered all six JVM
metrics for `AirPlayReceiverAdapter`, including 16 of 16 branches compared
with 13 in the frozen 275-case profiles for the same class. The suite has
287 Android cases.

Calibration tests check that an unsaved margin survives activity recreation,
Enter persists it, and both localized hints fit a narrow preview. The
preview's drawing paint is private, so Kotlin no longer emits an unused
accessor for the anonymous view. The targeted normal and compat DE/AT
API28 profiles cover all six JVM metrics for `CalibrationActivity`, including
16 of 16 branches. The suite has 289 Android cases.

The TV focus contracts verify the retry budget when a target is absent,
confirmation before or after a frame, and transfers between attached
controls in Compose. One transfer forces a transient failure in the target's
focus properties, then verifies that the next attempt moves focus. All six
JVM metrics for `TvFocus` were covered in the selected normal and compat
DE/AT API28 profiles, including 20 of 20 branch outcomes. The same bytecode
had 9 and 12 branch outcomes covered in the respective 284-case profiles.
The suite has 292 Android cases.

Network diagnostics use the same formatter for Android snapshots and
instrumented cases. The tests check the complete localized output for a
stopped receiver with no LAN IPv4, a VPN flag, and USB-only mode, and for a
running LAN receiver.
They also verify both states of DLNA and FCast. The formatter covers all 12
branches in the normal and compat DE/AT API28 selections. The full file
covers 15 of 18 branches, with three remaining in Android network capability
lookup. The suite has 294 Android cases.

The public diagnostics contract checks the report against the emulator's
active Android network. Running the same APK pair with connectivity and
then with no default network covers 17 of 18 diagnostic branches in the
normal and compat DE/AT API28 selections. The remaining branch requires
Android to report an active VPN transport. The suite has 295 Android cases.

The diagnostics contract also runs against a real Android VPN in a disposable
emulator. The debug-only service exposes a VPN transport to the app's package
and closes its tunnel after checking the report. For normal and compat DE/AT
API28, the connected, VPN, and offline profiles from the same APK pairs cover
all six JVM metrics for `NetworkDiagnostics`, including 18 of 18 branches.

The full matrix collector now runs the Android VPN and offline scenarios on
API 23 and newer, after the UI checks. It records each transcript and profile
against the installed APK pair and restores the emulator's network settings.
The relay form now sends Down from a valid pairing code to Connect. The
targeted compat test passed on API28 after the previous 284-case compat run
failed to reach Connect using Tab.

The experience profile contracts verify the saved video and audio settings
for Cinema, Presentation, Games, and Default. Invalid profiles and a device
without a supported mode leave the existing preferences intact. The implicit
Games profile reads the emulator's advertised AVC capabilities. Resolution
formatting now uses the non-null mode of a selected plan directly. All six
JVM metrics for `ExperienceProfiles` are covered in the selected normal and
compat DE/AT API28 profiles, including 24 branch outcomes. The suite has
298 Android cases.

The video surface tests exercise the real Android `SurfaceView`. They verify
that a live surface fits landscape and portrait bounds, notifies its owner
when removed, and respects caller-supplied playback dimensions. The selected
normal and compat DE/AT API28 profiles cover all six JVM metrics for
`VideoSurfaceView`, including 10 of 10 branches compared with 9 in both
284-case profiles. The suite has 300 Android cases.

The TV sidebar contract verifies that D-pad navigation moves focus while the
selection stays in place until OK, and that activation calls the latest
selection callback after recomposition. The selected normal and compat DE/AT
API28 profiles cover all six JVM metrics for `TvSidebar`, including 12 of 12
branches. The suite has 301 Android cases.

The About contract verifies the installed version and current copyright year,
the website and source intents, and that a missing browser leaves the dialog
open. It exercises returning from licenses with the button and Back, then
closing About. The selected TV profiles for normal and compat DE/AT API28
execute all 99 lines and 19 methods of `BuzinAbout`, including the link
fallback. They cover six of eight branch outcomes. The default-version
fallback and the non-TV focus outcome stay outside this TV selection. The
suite has 302 Android cases.

About now uses the version generated for its Gradle edition. The TV contract
checks that the displayed version equals the installed package version. A
second case exercises the ordinary Android UI mode and dismisses About with
Back. The combined selected profiles cover all six JVM metrics for
`BuzinAbout` in normal and compat DE/AT on API28, including all six branch
outcomes. The suite has 303 Android cases.

Connection approval contracts cover grant and denial deadlines, both
16-entry decision caches, shared requests for identical callers, timeout,
interruption, and replies from before a receiver restart. The production
constructor uses Android's monotonic clock and a 25-second request timeout.
The seven selected contracts cover all six JVM metrics for
`ConnectionApproval` in normal and compat DE/AT API28, including 44 of 44
branches. The suite has 308 Android cases.

The discovery-detachment contract keeps a real native listener and
temporarily hides its DNS records from the JNI bridge. It verifies opening
and closing the port, changing HLS while discovery is unavailable, and
restoring its advertised HLS flags. The selected normal and compat DE/AT
API28 profiles execute both outcomes of the discovery guard in start, stop,
and HLS configuration. The 295-case profiles had zero executions of the
unavailable-discovery outcome at all three guards. The fixture is linked
in coverage builds. The suite has 309 Android cases.

The JNI callback lifetime contract uses a native pthread and checks one
attachment across two deliveries and one detachment at exit. A separate
delivery with an already attached thread does not change ownership. The
destructor directly detaches the stored JVM because pthread calls it only
for a non-null thread-specific value. The normal and compat DE/AT API28
profiles run the destructor through real callbacks and the counted fixture.
All 12 selected cases pass on each edition. The suite has 310 Android cases.

Adaptive audio jitter now keeps its timing difference wide until the
histogram bucket is bounded. The native regression verifies a 180-day
clock gap saturates at the configured ceiling. Adaptive buffering starts
at zero and keeps the existing upper limit. Both selected editions passed
21 native UBSan cases and three Android AAC contracts on API28. LLVM
reports 14 of 14 branch outcomes in `DelayTracker::observe` in the native
unit executable and 13 of 14 in the selected APK runs. The unit executable
also compiled for ARMv7 API22.

The decoder takes a queued configuration with one atomic exchange. The
concurrent AAC contract verifies that a settings writer can queue changes
while the decoder delivers every PCM timestamp and that the next packet
applies the final 80 ms cushion. All four selected cases passed in normal
and compat DE/AT on API28. LLVM reports both outcomes of the exchange in
each edition: five packets consumed a configuration and 352 found none.
The suite has 311 Android cases.

The complete API28 matrix at `972df96` verified all four editions with
295 Android cases, 21 native cases, and all 15 runtime checks each. JVM
branch coverage ranged from 77.60% to 77.94%. Native branch coverage ranged
from 97.94% to 98.80%.

The DNS-SD TXT capacity contract fills a record with distinct keys, updates
one key at capacity, rejects an extra key, and checks that every remaining
key and value keeps its position. The fixture runs only in instrumented
builds. Both DNS-SD contracts passed on normal and compat DE/AT API28.
LLVM measured all six branch outcomes of `_txt_set` in both editions.
The matched 295-case profiles missed the existing-key update and the
new-key rejection. The suite now has 312 Android cases.

The adaptive delay contract uses explicit packet and arrival timestamps.
It verifies the initial cushion, a lower latency becoming the new baseline,
the ceiling after a later jitter spike, and the fixed cushion ignoring jitter.
The existing AAC integration contract exercises the same limit through the
decoder. Both cases passed on normal and compat DE/AT API28. Each LLVM
profile covered all 14 branch outcomes and both MC/DC conditions in
`DelayTracker::observe`. The suite now has 313 Android cases.

Three player remote-key contracts exercise select and directional keys with the
controls hidden, visible, and locked. They check that focus navigation remains
available, that hidden controls send signed seek feedback, that certain keys
reveal or unlock controls, and that media keys update playback or consume the
event. All three passed on normal and compat DE/AT API28. JaCoCo measured
50/50 branches, 239/239 instructions, 43/43 lines, and 26/26 complexity in
`handlePlayerKeyEvent` for both editions. The 295-case API28 profiles covered
28/50 branches in that method. The suite now has 316 Android cases.

The first verified edition of the API28 311-case matrix at `6e77219` is
compat DE/AT. All 311 Android cases, 21 native cases, and 15 runtime checks
passed. JaCoCo measured 4591/5892 branches (77.92%) and LLVM measured
905/912 branches (99.23%). The strict coverage gate remains open.

The playback surface contract measures real buffers for best fit, stretch,
crop in both aspect directions, and native-pixel sizing. It checks the
best-fit fallback before dimensions arrive and keeps the same surface while
changing modes. Two other contracts verify the four scale labels and icons
and the playback clock across the one-hour boundary. All five surface and
display cases passed in normal and compat DE/AT API28. Sizing covered 12/13
branches, up from 3/13 in the 295-case profiles. The remaining sizing branch
is the compiler-generated `NoWhenBranchMatchedException` default for an
exhaustive enum dispatch inside Compose. The labels, icons, and clock covered
all 10 branch outcomes across their three methods. The suite now has 319
Android cases.

Reading the composition density before the scale dispatch keeps the
modifier choice independent of composition-local reads. The normal and
compat DE/AT API28 profiles both cover all 12 sizing branches, 166
instructions, and 14 lines of the sizing lambda. All five checks passed in
each edition, exercising
the exact dimensions, the fallback, and the lifetime of the live surface.

The normal edition of the API28 311-case matrix at `6e77219` also passed
311 Android cases, 21 native cases, and 15 runtime checks. JaCoCo measured
4662/5972 branches (78.06%), and LLVM measured 904/908 branches (99.56%).

The remote seek feedback contract renders the indicator and checks that
it stays hidden until shown, replaces its signed offset and target during
seeks, displays a zero accumulated offset, and removes its accessibility
text when the overlay closes. It passed on normal and compat DE/AT API28.
The indicator's rendering lambda covered all four branch outcomes,
193 instructions, and 25 lines in each edition. The suite has 320 Android
cases.

The API22 replay of the frozen 311-case compat DE/AT APKs passed all 21
native cases. Two settings instrumentation cases failed: the audio-delay
slider range was not verified and the custom-height field could not be
focused. The replay did not produce an eligible merged coverage report.

The settings contracts now recognize the API22 SeekBar's zero-width
accessibility range. They verify the rendered value beside the actual
slider, the persisted preference, real keyboard focus, and DPAD changes.
On API28 they continue to verify the reported range value. The custom
resolution contract recognizes focus on the button or its labeled parent,
uses Right to move from Width to Height, and checks that the pair is only
saved together. Both contracts passed on the same compat DE/AT APK and
test APK on API22 and API28. The complete API22 replay remains pending for
the updated test build.

Player buttons now dispatch through the standard Compose click handler.
The input contract presses the same button by accessibility action, touch,
and remote OK and checks one action for each input. The toolbar contract
checks clipboard copying, availability of the download action, and
indeterminate and determinate progress. Touch is delivered through the
test activity's decor view so it reaches the real Compose pointer handler
on API22. Both targeted tests passed on compat DE/AT API22 and API28 and
on normal API28. Both API28 JaCoCo profiles cover all eight branch outcomes
governing copy and download visibility and progress. The suite has 322
Android cases.

The DE/AT edition of the API28 311-case matrix at `6e77219` passed all
311 Android cases, 21 native cases, and 15 runtime checks. JaCoCo measured
4588/5892 branches (77.87%), and LLVM measured 904/908 (99.56%).
The updated 320-case API22 compat DE/AT instrumentation run completed with
one failure in the activity idle-shutdown contract. Both settings cases
from the previous replay passed in that run.

All four editions completed the API28 311-case matrix at `6e77219`, each
with 21 native cases and 15 recorded runtime checks. The compat result was
4661/5972 JVM branches (78.05%) and 900/912 native branches (98.68%).
The four-edition coverage gate remains open.

The receiver now checks the bound service's current activity during
`onStop`. An API22 regression begins a connection at the lifecycle stop
event while the ViewModel snapshot still shows zero connections. This
reproduced an unintended receiver shutdown with the original APK.
The local-video scenario also reproduced a decoder error from a released
surface on API28. Playback surface callbacks on the main thread now
detach synchronously before the holder releases the surface and reject
invalid replacements. All four targeted lifecycle and renderer cases
passed on the compat DE/AT APK on API22 and API28 and on normal API28.
The API28 profiles cover all seven lines and 10/14 branches of `onStop`.
The suite has 324 Android cases.

The Android DNS-SD shim now returns its existing registration error code
when the discovery state is absent. Both invalid-state calls are covered
along with valid records, oversized hardware addresses, and TXT capacity.
Both API28 profiles, normal and compat DE/AT, cover all 18 RAOP
registration outcomes and all 14 AirPlay registration outcomes.

The 324-case API22 run at `2673805` passed the receiver idle and playback
surface cases. Two settings cases still failed after the earlier isolated
checks passed. The settings harness now waits for the updated accessibility
tree while scanning and uses the nearest labeled button group to check
focus. The three selected settings cases passed on API22 and API28 using
the same compat DE/AT APK pair.

Those matched API22 and API28 runs also passed the AAC decoder-selection
and automatic ALAC PCM contracts. LLVM covered both outcomes of the
device-API guard and both outcomes of the Lollipop ALAC fallback decision
in `startMediaCodec`. The merged profile uses the exact same native
binary and APK pair across the two devices.

Automatic picture-in-picture now checks the bound receiver's current
session. The API28 round-trip contract first leaves an idle receiver and
then starts a sender and issues the leave callback on the same main-thread
turn, while the ViewModel still reports no connections. It verifies that
the active receiver enters PiP and returns to the same activity. The
selected shutdown and PiP cases passed on normal and compat DE/AT API28.
Both profiles cover all six branches of the shared active-stream
decision and nine of ten branches in `onStop`.

The compat DE/AT API22 instrumentation suite at `ab239e5` passed all
324 cases, including discovery settings, both custom dimensions, idle
shutdown, and playback surface lifetime. The complete matched
four-edition coverage matrix remains pending.

The six lifecycle cases for `d227a50` also passed with the identical normal
APK pair on API36. The merged API28/API36 JaCoCo profile covered all four
branch outcomes in `onUserLeaveHint` and seven of eight in
`_shouldAutoPip`.

The binding-loss regression delivers the activity's ServiceConnection
callback while the receiver remains active and the ViewModel still reports
the previous connection. It verifies that leaving the activity keeps the
receiver running without entering PiP, then reconnects and verifies idle
shutdown. All seven selected cases passed on normal and compat DE/AT on
API28. Both profiles covered all 10 branch outcomes and all six lines in
`onStop`. The suite now has 325 Android cases.

The compat DE/AT edition of the API28 324-case matrix at `5e49ea9` passed
the 324 Android cases, 21 native cases, and 15 recorded runtime checks.
JaCoCo measured 4639/5887 JVM branches and LLVM measured 909/912 native
branches before merging any API22 profiles.

Two API22 codec cases replayed that edition's exact APK pair. Combining
their LLVM profile with the complete API28 measurements covered all 912
branches, 203 functions, 1751 lines, 171 MC/DC conditions, and 1500 regions
of the native app binary. Instantiations measured 204/205. The remaining
instance is the coverage bridge's inline copy of `monoNs` in
`audio_time.h`. This matched native result includes a selected API22 run
and the complete API28 suite.

The cached audio diagnostic contract now measures elapsed time with the
same monotonic clock used by the native audio code. The contract passed
on normal and compat DE/AT API28. Both LLVM profiles recorded two calls
to the previously unused coverage-bridge instantiation of `monoNs`.
The latest full build must
recalculate all six native metrics with its own matching profiles.

The lower player controls now have contracts for elapsed and remaining
time, rotate, lock, scale, and the availability of the PiP action. The
seek contract renders an unknown duration, then uses a focused slider in
an RTL layout to verify that Right advances, Left rewinds, and each
completed key gesture reports its end. The suite has 327 Android cases.
Both contracts passed on normal and compat DE/AT API28 and compat DE/AT
API22. The API28 reports cover all eight branch outcomes for the time
display, PiP action, known duration, and slider focus.

The normal edition of the API28 324-case matrix at `5e49ea9` passed its
Android and native cases and runtime checks. JaCoCo measured 4710/5967
JVM branches and LLVM measured 906/908 app-native branches.

The queued audio configuration contract now starts real Oboe output
before feeding AAC, checks that the next decoded packet opens replacement
output, and verifies that reissuing Start leaves that output active.
The test still checks the applied cushion and exact PCM timestamps and
bytes. The normal API28 profile executes both previously missing outcomes
that stop and restart an active output in `AudioEngine::decode`.

Two FCast socket contracts passed on the normal API28 build. One rejects
an HLS load during relay reception and accepts the same load after reception
ends, verifying default playback parameters. The other returns the playback
error to the client and verifies that the same connection responds to a ping.
The normal JaCoCo profile added three branch outcomes to the earlier full
API28 baseline for the byte-identical `FCastReceiver` class (139/186 to
142/186). This comparison applies only to that class. The complete matrix and
the regional variants still require their own reports.

The compact DE/AT build passed the audio scan contract on Android API22.
It drives the bound ViewModel through both scan directions and verifies the
HTTP commands and sender token at the loopback sender. Calls before a
controller is available and after unbinding send no scan commands. Against
the byte-identical `MainViewModel` class from the 324-case baseline, the
selected profile raised `audioScanBegin` from 2/6 to 6/6 branches and
`audioScanEnd` from 2/4 to 4/4.

The earlier FCast matrix assembled and passed lint for normal, but another
Gradle build switched editions before the runner archived the live mappings.
The runner rejected the missing mappings. This attempt produced no complete
edition report. The follow-up measures editions sequentially.

The sequential compact DE/AT run passed all 330 Android cases on API28,
including the new FCast and audio scan tests, and all 21 native cases under
UBSan. The runner then lost the accessibility hierarchy between the successful
dialog-close check and a second dump during the cancel scenario. The check
now reads the settled hierarchy once. The isolated cancel scenario passed
with the same APK after the fix.

Two AAC/ALAC codec contracts passed on API22 using byte-identical copies of
that run's app and test APKs. Combining their LLVM profile with the native
and Android instrumentation profiles from API28 measured 100% of all six
app-native metrics for compact DE/AT: 912 branches, 203 functions,
205 instantiations, 1751 lines, 171 MC/DC conditions, and 1500 regions.
This native result leaves the full runtime and JVM coverage gates open.

Four further contracts passed in compact DE/AT. On API22 the bound model
only opened a relay listener while the receiver was idle, and the playback
speed selector applied a preset, reset to normal speed, and closed via Back
or an outside tap. On API30 the settings screen handled denied and granted
overlay permission, including fallback to the app settings page. The
MediaSession also routed commands to the audio sender or local video player
according to the active owner.

Compared with the byte-identical class mappings of the 324-case baseline,
the selected JaCoCo profiles added 32 branch outcomes across the measured
classes for the model, speed selector, settings and service. The compact
DE/AT matrix APK was already frozen before these contracts were added, so
its reports still represent the 330-case suite.

The complete compact DE/AT API28 snapshot validated independently with
330 Android cases, 21 native cases and all required runtime scenarios,
including VPN and offline diagnostics. Against the 324-case report, JVM
branches increased from 4639/5887 to 4659/5887 (79.14%), and complexity
increased from 3934/5098 to 3956/5099 (77.58%). Native instantiations are
now 205/205, with the three missing API28 branch outcomes still in the
API22 decoder paths. The API22 replay uses the exact frozen APKs.

The FCast error contract passed for compact DE/AT on API28. A real local
FCast client received the error for its current media session and stayed
connected. Errors for local playback, replaced sessions and a detached
FCast receiver were ignored. The byte-identical service class's player error
callback reached 6/6 branches, up from 0/6 in the complete 330-case report.

The compact DE/AT API28 notification contract sent the real previous,
pause, next and resume pending intents. The local DACP sender verified
each HTTP command in order and the active remote token. In the
byte-identical broadcast receiver, JaCoCo covered 5 of 9 branch outcomes
that were untested in the complete 330-case baseline.

The compact DE/AT API28 relay contract passed with an authenticated local
receiver. It verified PCM format, timestamps and contents, then exact encoded
video bytes and dimensions. The receiver saw no video before dimensions
were available. Compared with the complete 330-case baseline for the
byte-identical service class, `onAudioPcm` rose from 0/4 to 3/4 branches and
`onVideoData` rose from 4/8 to 6/8.

The compact DE/AT API28 audio touch contract used the real player and a
local DACP sender. A held forward or reverse control sent its scan command
before the gesture ended. Releasing or cancelling the touch then sent
`playresume`. When added to the complete 330-case baseline's matching
class mappings, this profile covered six additional `MainScreen` methods
and one additional `MainViewModel` branch.

The first full API22 replay of the 330-case compact DE/AT APK completed
instrumentation with two failures: restoring receiver volume after
disconnect and focusing the touch port editor. Its full replay was
therefore not accepted as a completed coverage snapshot.

The affected service and settings test classes were repeated on API22
with the exact same app and test APKs. All 37 cases passed, including
both that failed in the full replay. A second full replay is running
with the same APKs and a fresh emulator boot.

The normal edition's local-network permission contract passed on
Android API37. A matching API28 instrumentation profile covers the
older platform path. Combining the two profiles for the identical
normal app and test APKs increased `hasLocalNetwork` from 1/4 to 4/4
branch outcomes. The API37 selection verifies both permission decisions
with a controlled context.

The complete normal API28 run passed all 334 Android cases, 21 native
cases and every required runtime scenario. All six app-native metrics
reached 100% in this run, including 908/908 branches, 203/203 functions,
205/205 instantiations, 1745/1745 lines, 171/171 MC/DC conditions and
1494/1494 regions. JVM branches reached 4755/5967 (79.69%), and
complexity reached 4020/5132 (78.33%).

The second complete API22 attempted replay passed the two cases that
failed previously, but could not enter text in the custom FPS editor.
The test recorded a visible label while the corresponding editor was
absent from the fresh hierarchy. The app's full API22 snapshot remains
pending while the test's focus handling is validated.

The touch editor fixture now retains the editor node identified by its
field label and refreshes that node during focus and text entry. This
keeps the assertion tied to the same field if the IME moves the label
outside the viewport. All 12 settings contracts passed on API22 with
the updated fixture.

The normal API37 permission UI rejected the first request, opened the
second request from the app, and automatically started the receiver
after the Android permission controller granted access. The app and test
APKs matched the complete normal API28 snapshot. The API37 profile raised
`MainActivity._syncLocalNetwork` from 1/14 to 11/14 branch outcomes and
`_requestLocalNetwork` from 0/4 to 2/4. A separate run verified that two
denials opened Android app settings. The emulator's system process crashed
after opening Settings, leaving the return-from-Settings path unverified.

The same normal APK pair passed all 16 decoder selection contracts on
API37. Compared with the complete API28 report for the matching classes,
the combined profiles covered 155/196 decoder-selector branches and 52/56
methods, up from 135/196 and 49/56. The newer platform run exercises
MediaCodec capability queries that are unavailable on API28.

The standard compat APK and its archived API28 test APK passed all 338
instrumentation tests, 21 native UBSan cases, and all runtime gates, including
VPN and offline diagnostics. JaCoCo covered 4795/5967 branches, 4057/5132
complexity units, and 7982/8445 lines. On this API alone, LLVM covered
909/912 branches, 1496/1500 regions, and 1748/1751 lines. Functions,
instantiations, and MC/DC reached 100%.

The byte-identical standard compat APK pair also passed the AAC
preferred-decoder and automatic ALAC PCM contracts on API22. With the
combined API28 and API22 profiles, LLVM covered all 912 branches, 203
functions, 205 instantiations, 1751 lines, 171 MC/DC conditions, and 1500
regions. This establishes all six native targets for standard compat.

A separate compat DE/AT API22 run passed 336 of 338 instrumentation tests.
Replaying the two failures three times with the unchanged APK pair passed
the custom-resolution focus test all three times. The relay audio and video
forwarding test passed once and timed out before authentication twice.
The service relay test now gives the software emulator the same 45-second
authentication wait used by the standalone relay contract and reports a
terminal sender error immediately. With the app APK unchanged, the adjusted
relay test and all 338 instrumentation tests passed on API22. The same
run passed all 15 gate entries, including 21 native UBSan cases. Its
archived profile covered 4670/5887 JVM branches, 3978/5099 complexity units,
and 903/912 native branches. The API28 replay passed all its applicable
gates with the same app, test, class and library hashes. Combined coverage
reached 4749/5887 JVM branches, 4033/5099 complexity units, 7963/8414
lines, and all six native targets, including 912/912 native branches.

Three additional compact DE/AT instrumentation contracts passed on API28.
The audio miniplayer applied a new track title and returned to the overview.
Subtitles imported through the content resolver into the bound player,
survived a rejected import, and were cleared by the remove action.
The DLNA control server served the device description on a fallback port
while another socket held its preferred port.

For byte-matched classes, the new profile added six branch outcomes and
two methods under `MainViewModel`, eight branch outcomes and three methods
under `MainScreenKt`, and two branch outcomes and two methods under
`ControlServer`, compared with the complete compact DE/AT API28 profile.

The next compact DE/AT API28 run verified that an in-flight subtitle
import is discarded after disconnect, replacement playback, or stop.
It also verified that losing an advertised USB link closes its socket,
sends zero-TTL records, and reports the loss once. The same run passed
the regional download policy test. With the preceding scope included,
coverage for byte-matched classes increased from 110/162 to 115/162
branches under `MainViewModel` and from 149/217 to 163/217 branches under
`UsbMdnsAdvertiser`. The standard edition's start/cancel path is measured
separately.

The API28 normal DE/AT run passed 337 of 338 instrumentation cases. The
single-tap gesture contract failed once, then passed three times with the
unchanged APK pair. Its fixture now waits for Compose to apply each gesture
mode and dispatches a tap's down and up events without an idle wait between
them. The same app APK passed all three gesture-surface contracts with the
adjusted test APK. A fresh normal DE/AT run then passed all 15 gate
entries on API28, including 342 instrumentation and 21 native UBSan
cases. That snapshot covered 4750/5887 JVM branches, 4039/5099 complexity
units, 7971/8414 lines, and all six native targets, including 908/908
native branches.

The compact DE/AT API28 remote-seek contract passed with a synthetic
40-second H.264 clip. Two right presses with the controls hidden showed
20 seconds of cumulative feedback and moved playback to 20 seconds. After
the feedback expired, a left press showed a fresh 10-second rewind and
moved playback back. The miniplayer contract passed in the same run. On
byte-matched classes, the profile added ten branch outcomes and five
methods under `MainScreenKt`.

The playback Download action passed on both compact editions on API28.
Standard compat started and cancelled an active export. Compact DE/AT
kept the downloader idle for the same action. The standard run used the
byte-identical app APK from the complete API28 snapshot and added three
branch outcomes under `MainViewModel` and one branch outcome and method
under `AirPlayService`.

After a later remote-seek run missed the one-second feedback window, the
fixture began delivering both right presses during the same main-loop turn
before waiting for the cumulative label. That case and the rotate-player
case passed twice on API28 with the same APK pair. The rotate control applied
both orientations on the same activity while retaining the paused session.
The new profile added four branch outcomes and one method under
`MainScreenKt` beyond the earlier remote-seek profile.

The same normal DE/AT app and test APKs from the complete API28 run
passed the picture-in-picture round trip and the disconnected-binding
contract on API36. The API36 profile exercised the automatic-entry
configuration introduced in Android 12. For byte-matched `MainActivity`
classes, the combined profile increased covered branches from 69/122 to 75/122,
methods from 33/44 to 38/44, and classes from 8/16 to 12/16.

All six Tools screen cases passed on compact DE/AT API28. The diagnostic
report test checks the rendered report after accessibility scroll actions
and after remote Down and Up, including the return to its initial position.
Android 9 did not emit observable scroll events for the accessibility
action, so the test compares the settled report pixels. It added five
branch outcomes and two methods under `ToolsScreenKt`.

A paused 1:4 video reproduced an Android API28 crash when Home
triggered PiP. The platform rejected the requested window aspect ratio.
The app now clamps only the PiP window ratio to the supported range. The
same narrow clip kept its paused session through PiP and fullscreen on
API28 using Home and on API36 using explicit entry. Accessibility Home did
not enter PiP on the API36 emulator, so automatic entry there is unverified.

The standard normal API28 run passed 343 of 345 instrumentation tests.
The two receiver failures were a reset during the optional LAN receiver
connection and an empty RTSP reply during restart. Both cases passed twice
on the unchanged APK pair. The fixture now waits for listener readiness
before asserting success and still rejects an incorrect RTSP status.
The two cases, two additional receiver restart contracts, and the narrow
PiP contract passed together on standard normal API28 with the adjustment.

The full standard normal API28 run at `538db32` passed all 15 gate
entries, including 347 instrumentation tests and 21 native UBSan cases.
The archived report covered 4852/5967 JVM branches, 4101/5132 complexity
units, and 8059/8445 lines. This run measured 905/908 native branches.
The remaining outcomes were in the Oboe output callback's attenuation
path, which did not execute in this run.

Compact DE/AT API28 passed the connection approval dialog contract with
Back, Decline, and Allow. The launch-on-connect case left the app
backgrounded after a disabled first connection and after an additional
sender, then showed the app for the next first sender. Together the
profiles added seven branch outcomes and ten methods across
`MainViewModel`, `MainScreenKt`, and `AirPlayService`.

The same edition passed the subtitle picker recovery contract. A missing
document activity kept its dialog open with an error, and a later picker
launch cleared the warning. This added six branch outcomes and three
methods under `MainScreenKt`.

The coverage-only Oboe fixture now checks the real callback's signed
stereo PCM at full, half, and zero gain without opening an audio device.
It passed on compact DE/AT API28 and exercised all four branch outcomes
in the callback. The new diagnostic fixture requires a fresh profile for
each complete APK measurement.

The Java consumer of Kotlin's legacy `PlayerPort` bridge kept an
on-demand item seekable with its reported duration. All 192 DLNA-domain
tests passed. Combining that JVM profile with the same archived Android
profiles and class bytes added one method and one class to the app report.

The complete normal DE/AT run at `538db32` on API28 passed 347 Android
instrumentation tests, 21 native UBSan cases, and all 15 runtime gates.
The archived report covered 4774/5887 JVM branches, 4060/5099 complexity
units, 8014/8414 JVM lines, and all six native metrics at 100%, including
908/908 native branches.

The archived standard normal API28 APK pair from the same revision
passed 17 scoped tests on API30 for overlay permission and the platform
decoder inventory. Combining the API30 profile with the complete API28
run on matching class bytes added seven branch outcomes and one method
under `SettingsScreenKt`, plus 18 branch outcomes and four methods under
`DecoderSelector`.

The standard compatibility API28 run at `538db32` passed 346 of 347
instrumentation tests. The subtitle session-transition test failed while
looking up a new child coroutine. The revised test holds the real file
read until the receiver detaches, the session is replaced, or playback
stops, then waits for that specific import to finish. The revised test,
the subtitle picker recovery, and the Oboe gain contract passed three
consecutive rounds on the standard compatibility build. The matching
native profile exercised all four outcomes in `OboeCallbacks::onAudioReady`.

The complete compact DE/AT API28 run at `538db32` passed all 347 Android
tests, 21 native UBSan cases, and 15 runtime gates. It covered 4775/5887
JVM branches, 4060/5099 complexity units, and 8019/8414 JVM lines. The
native report covered 906/912 branches. Its six missing outcomes were
in the pre-API23 AAC/ALAC selection and the Oboe attenuation callback.

The standard compatibility API28 run at `4b0fd2e` passed 351 Android
instrumentation tests, 21 native UBSan cases, and all 15 runtime gates.
It covered 4868/5967 JVM branches, 4129/5134 complexity units, and
8082/8447 JVM lines. The synchronized subtitle transition and
deterministic Oboe gain contracts passed in the full run. Native branch
coverage was 909/912. The only uncovered outcomes were codec selection
before API23, which requires a replay of the same APKs on API22.

On standard normal API28, taps on the video background showed and hid
the unlocked toolbar, then showed and hid only the unlock button while
locked. Unlocking restored the toolbar and the clip stayed paused. The
profile added four branch outcomes and two methods under `MainScreenKt`.
The Oboe gain contract passed in the same scope and exercised all four
callback outcomes on the native library matched to the installed APK.

The Tools screen requested the Fire TV mirroring activity and displayed
recovery instructions when launching it failed. The mirroring, relay
form, and recording policy tests passed together on standard normal
API28. The profile added three branch outcomes and two methods under
`ToolsScreenKt`.

The compact DE/AT API22 run at `4b0fd2e` passed 351 Android
instrumentation tests, 21 native UBSan cases, and all 15 runtime gates.
It covered 4740/5887 JVM branches and 4050/5101 complexity units. Three
AAC, ALAC, and output gain cases then passed on API28 with byte-identical
copies of the archived app APK, test APK, and native library. Combining
those native profiles covered both API-level decoder paths and all four
Oboe gain outcomes. The combined scope reached 910/912 native branches
and 170/171 MC/DC conditions. The remaining branch outcomes were both
in the Oboe backend and memory-mapping diagnostic log.

The standard normal API28 recording test used two actual files. Cancel
and remote Back preserved the selected file. Confirm removed only that
file and refreshed the list. Its touch-driven confirmation profile
added 15 branch outcomes and eight methods under `ToolsScreenKt`
relative to the complete standard normal `538db32` snapshot.

The legacy network selector passed against the real Android network list
on API28. The four connected diagnostics tests passed, followed by the
offline diagnostic after both emulator radios were disabled. Matching
profiles covered 11/14 branch outcomes inside the legacy selector.

On standard normal API28, a sender poll reopened pending playback after
a local Stop issued before media arrived. The service now suppresses
further polls in that state. The regression passed on the rebuilt APK,
including a subsequent explicit media load and Stop. The two playback
ownership cases also passed against the same APK pair.

The complete compact DE/AT API28 replay of `4b0fd2e` passed all 351
Android tests, 21 native UBSan cases, and 15 runtime gates. The exact input
hashes matched the API22 snapshot. The merged report reached all six
native targets, including 912/912 branches and 171/171 MC/DC conditions.
It measured 4821/5887 JVM branches, 4108/5101 complexity units, and
8055/8416 JVM lines.

The standard compatibility API22 replay of `4b0fd2e` passed the same 351
Android tests, 21 native UBSan cases, and all 15 runtime gates. Merging
its profiles with the byte-matched API28 snapshot reached all six native
targets. The combined report measured 4905/5967 JVM branches,
4156/5134 complexity units, and 8096/8447 JVM lines.

The standard normal API28 build at `711845e` kept its compiled APKs and
mappings when the Windows lint scan was interrupted. With those frozen
inputs, all 353 Android tests, 21 native UBSan cases, and 15 runtime gates
passed. The final report covered all six native metrics, including 908/908
branches and 171/171 MC/DC conditions. JVM coverage reached 80,248/86,570
instructions, 4,873/5,967 branches, 8,085/8,447 lines, 4,135/5,134 complexity,
2,175/2,351 methods, and 306/313 classes. The local Windows lint run did not
finish.

On standard normal API28, touching the pending video left its toolbar
visible. Remote Back returned to the overview while sender polling
continued. Compared with the complete standard baseline plus the earlier
touch-controls profile, this added six branch outcomes and one method
under `MainScreenKt`.

The queued AirPlay callback test rejected a request from before startup
and a request queued across shutdown. A fresh request opened playback
after the receiver restarted. The scope covered 5/6 outcomes in the
`onVideoPlay` handler. That test, the pending-video UI test, and the
earlier playback ownership test passed together. The ownership test now
uses a 40-second clip so playback stays available for the rate assertions.

The standard normal API28 VPN test verified that the initial network
snapshot does not trigger recovery, connecting and disconnecting a VPN
reports both route changes, and a queued check after closing the observer
leaves the restored route unchanged. Against byte-matched classes from
the earlier complete standard run, `NetworkRecovery` increased from 12/24
to 15/24 branch outcomes and from 9/10 to 10/10 methods.

The expanded diagnostic scenario checks that an unchanged route emits no
notification and that removing the VPN while both radios are off reports a
lost route. On API25, the platform's default-network callback missed the
VPN transition even though the diagnostics reported the VPN transport.
The observer now registers a separate VPN callback on API24 through API27
and applies the existing debounce and route comparison to both callbacks.
The online and offline diagnostics passed on API25 and API28 with
identical app and test APKs. The API25 emulator guest needed root ADB
for the radio toggle because its shell user lacks `CHANGE_WIFI_STATE`.
The combined scoped profiles covered 30/34 branch outcomes and all 10
methods in `NetworkRecovery`.

The normal DE/AT API28 snapshot at `2123209` passed all 356 Android tests,
21 native UBSan cases, and 15 runtime gates. All six native metrics reached
100%, including 908/908 branches and 171/171 MC/DC conditions. The JVM
totals were 79,426/85,759 instructions, 4,809/5,889 branches, 8,049/8,421
lines, 4,102/5,103 complexity, 2,170/2,352 methods, and 305/313 classes.

The settings contracts check that blank or zero dimensions leave the
saved resolution intact and that IME Done commits normalized valid
dimensions. The audio contract taps the delay slider, verifies the
persisted result, and checks that disabling and enabling the setting
restores the default delay. On standard normal API28, both passed and
raised byte-matched `SettingsScreenKt` coverage from 320/448 to 324/448
branches and from 169/187 to 172/187 methods.
The compact DE/AT API22 run improved the same counts against its combined
API22 and API28 baseline. The test sends the pointer events through the
activity window because API22's system input injection can target another
window and reject the gesture.

The relay contracts check that eight rejected peers expire a listener
without ending a stream, that a new listener can accept a peer, and that a
sender can retry after a rejected pairing. The accepted sender sends an
authenticated keepalive while idle, followed by video and a clean end
frame. All nine relay tests passed on API28 in both normal editions.
Against their byte-matched full baselines, `MirrorRelay` branch coverage
went from 82/122 to 87/122 in the standard edition and 88/122 in DE/AT.
Both compact editions passed all nine tests on API22 and reached 88/122
from 82/122 against their byte-matched API22 and API28 baselines. In the
first compact DE/AT run, both new scenarios passed and an existing
handshake test timed out. All nine passed when rerun with the same APKs
and more emulator memory.

The activity lifecycle contract started and stopped the bound receiver
through `MainViewModel`, used a DMAP audio title while the video had no
title, and switched to the title supplied by Media3 without changing the
audio metadata. This passed in standard normal API28 and standard compact
API22. Against each edition's byte-matched baseline, `MainViewModel`
covered 172/192 branches and 100/103 methods, up from 169/192 and 99/103.

The surface lifecycle contract uses real Android surfaces for mirroring
and media playback. It replaces both surfaces, verifies that stale
destruction callbacks leave the replacements attached, and verifies that
callbacks while the model is detached leave the service unchanged. The
contract and the title/receiver contract passed in standard normal API28
and standard compact API22. The additional profiles raised
`MainViewModel` from 172/192 to 174/192 branches and `VideoRenderer`
from 86/120 to 87/120 on the matching class bytes for both editions.

The log contract used a directory at the snapshot path to force a real
write failure. The log stayed visible and both entries were persisted
when storage became available. The sender-volume contract now dispatches
through the model and verifies that an unbound call sends no command.
Both passed alongside the two lifecycle contracts in standard normal
API28 and standard compact API22. This raised `MainViewModel` to 176/192
branches and 102/103 methods in each edition.

The recording-list contract now checks the byte sizes through the same
properties the UI reads. It passed in both standard editions and brought
the combined, byte-matched `MainViewModel` profiles to 103/103 methods.
Branch coverage remained 176/192 in those scoped profiles.

The bound playback contract verifies that receiver start and stop requests
are ignored while detached, then drives scrubbing and silence skipping
through the bound model and waits for ExoPlayer to apply the queued
commands. Starting new media clears the previous scrub target and the
optimistic silence setting. The contract passed on standard normal API28
and standard compact API22. It added seven branch outcomes to the
matching `MainViewModel` profiles, bringing both to 183/192 branches and
103/103 methods.
Normal DE/AT API28 and compact DE/AT API22 passed the same contract.
Each moved from 127/162 to 134/162 branches and from 96/103 to 97/103
methods against its byte-matched full baseline.

The relay model contract ignores a detached request, records the error
from an invalid port, and pairs successfully over a socket on the local
emulator interface using a trimmed address. The diagnostic contract
updates the model snapshot while diagnostics are enabled and preserves
the last snapshot after they are disabled. Both passed on normal DE/AT
API28 and compact DE/AT API22, increasing the scoped `MainViewModel`
branch count from 134/162 to 138/162 in each edition.
Both also passed against the unchanged, instrumented application APKs
from the standard normal API28 and compact API22 scrub runs. The new
test APKs increased each standard baseline from 183/192 to 187/192
branches while retaining 103/103 methods.

The log export contract stops the storage worker and waits for the
export coroutine to finish. It confirms the app keeps its visible logs
and produces neither a share intent nor a stale export file. The
recording contract uses a private fixture directory to verify first
launch without storage, clearing the list on detach, and clearing it
when the storage directory disappears. Both passed on normal API28
and compact API22, in both the standard and DE/AT editions. The DE/AT
recording list remained empty even when the test directory contained a
file. The byte-matched `MainViewModel` profiles moved from 187/192 to
188/192 branches in each standard edition and from 138/162 to 139/162
in each DE/AT edition.

The offline diagnostic contract also checks the address shown by
`MainViewModel` after the emulator loses its LAN IPv4 address. It
passed with Wi-Fi and mobile data disabled, before the VPN recovery
fixture started. On API28 the two DE/AT APKs each moved from 139/162
to 140/162 branches in the byte-matched model profiles. The standard
normal and compact APKs also passed on API28 and reached 189/192 branches
and 103/103 methods in each standard edition.

The four existing model contracts for media titles, surface ownership,
sender volume, and log storage recovery also passed on both DE/AT APKs
on API28. They reused the byte-identical application and instrumentation
APKs from the offline diagnostic runs and brought each regional profile
to 147/162 branches and 99/103 methods. The standard profiles still
show redundant null checks in the generated bytecode of recording-list
refresh and a second service lookup in recording playback.

Recording commands now resolve their directory through the receiver they
will use for the operation. List refresh handles missing receivers and
unavailable directories as an empty file list. The six standard normal
recording contracts passed against the rebuilt API28 application. The
matching profile covered all 32 branch outcomes in the five recording
methods, including valid playback, rejected paths, and detached actions.
The six recording contracts also passed in normal DE/AT API28 and compact
DE/AT API22. The staged app packages retained byte-identical native
libraries in all four variants. An interrupted ADB connection left the
first compact DE/AT transcript empty, so the passing rerun used the same
application and test APKs and required a complete transcript.

On API22, the isolated recording tests initially populated FileProvider's
cache with the temporary log directory. Priming it with the real app
context restored sharing and playback from internal recording storage.
The six standard compact contracts then passed and covered the same
32 of 32 branch outcomes in the five recording methods. The normal API28
recording suite also passed with the corrected fixture.

The normal and DE/AT normal full runs at `dda6d32` exposed a race in the
closed-log-worker contract. The test looked up the export coroutine
after dispatch, when it could already have completed. The model now
returns that coroutine's job and the test joins the exact operation.

The FCast socket contract checks that two immediately queued loads keep
the first DASH item playing, then accepts the HLS request after the load
cooldown. The compact DE/AT API28 run passed and added two branch outcomes
to a byte-matched `FCastReceiver` profile (159/208 to 161/208).
The four log screen contracts and the FCast cooldown contract also passed
together on standard normal API28.

The standard compact API22 run at `dda6d32` completed all 15 runtime
gates, including 369 Android instrumentation cases, 21 native UBSan
cases, the TV launcher, calibration and rendered captions.
The report measured 80,466/86,654 JVM instructions, 4,880/5,971 branches,
8,042/8,473 lines, 4,173/5,140 complexity, 2,197/2,352 methods and 306/313
classes. The API22 native profile measured 903/912 branches, 203/203
functions, 205/205 instantiations, 1,748/1,751 lines, 170/171 MC/DC and
1,495/1,500 regions. These counts are for a single API level. The prior
100% native result used profiles from API22 and API28 with matching APKs.

All 16 decoder selection contracts passed on API37 with the standard
normal application and test APKs archived at `2fd28fa`. The three matching
`DecoderSelector` classes had 135/196 covered branch outcomes on API28.
Adding the existing API30 profile brought them to 153/196, and adding the
API37 profile brought them to 160/196. Methods remained at 53/56. The
API37 run measured decoder selection only.

Two decoder inventory contracts exercise recovery after a failed regular
codec query and the distinction between an empty regular inventory and
an available software decoder. On standard normal API28 the same
instrumented APKs passed first the 16 existing cases and then all 18
cases. The three decoder class mappings increased from 1,218/1,493 to
1,243/1,493 instructions, 135/196 to 138/196 branches, 139/150 to 142/150
lines, 105/156 to 109/156 complexity and 51/58 to 52/58 methods. Both
counted classes remained covered. Running the same APKs on API37 raised
instructions from 1,312/1,493 to 1,337/1,493, branches from 148/196 to
151/196, lines from 141/150 to 144/150, complexity from 112/156 to
116/156 and methods from 53/58 to 54/58, with both classes still covered.
The standard compact API22 build at `b66c95d` also passed all 18 cases.
Compared with the 16 existing cases on the same APKs, decoder coverage
rose from 1,153/1,493 to 1,167/1,493 instructions, 123/196 to 125/196
branches, 131/150 to 133/150 lines and 100/156 to 102/156 complexity.
Methods stayed at 52/58 and classes at 2/2.

The standard normal API28 replay with the archived `2fd28fa` APKs
completed all 15 runtime gates. Its 370 Android instrumentation cases
included the closed log worker and FCast cooldown regressions, and all
21 native UBSan cases passed. The JVM report measured 81,282/86,666
instructions, 4,956/5,971 branches, 8,142/8,472 lines, 4,226/5,141
complexity, 2,211/2,353 methods and 306/313 classes. Native coverage was
100% in all six metrics. This report predates the decoder inventory
change and its two new contracts.

The TV form keyboard contract opens two real editors with the remote.
It verifies that the Android input connection's Next action moves focus,
and that only Done submits. The normal API28 focus suite passed all four
cases. Adding the new profile to the matching full `TvEditField` classes
increased coverage from 1,734/1,871 to 1,760/1,871 instructions, 58/77 to
60/77 branches, 55/79 to 57/79 complexity and 33/40 to 35/40 methods.
All 92 lines and five counted classes remained covered.
The standard compact API22 focus suite also passed all four cases. Its
byte-matched component comparison against the full API22 baseline
produced the same gains in instructions, branches, complexity and methods.

The normal DE/AT API28 replay of `2fd28fa` passed all 15 runtime gates,
370 Android instrumentation cases and 21 native UBSan cases. Its JVM
report measured 79,707/85,829 instructions, 4,867/5,893 branches,
8,089/8,436 lines, 4,166/5,106 complexity, 2,189/2,353 methods and 305/313
classes. All six native metrics reached 100% on this API. The report
uses the archived APKs from before the decoder inventory change and the
TV keyboard test.

The download publication contract now checks that a failed write or a
rejected finalization removes the pending MediaStore entry. A successful
publication retains its destination. The standard normal API37 build
passed all seven publication tests with the isolated provider. On the
same APKs, adding the rejected-finalization case raised `VideoDownloader`
coverage from 444/544 to 453/544 instructions, 19/28 to 21/28 branches and
22/30 to 24/30 complexity. The API28 run also passed and exercised the
legacy app-specific storage path. Both runs used local test media.

The standard compact API37 publication suite passed all nine cases.
The new cases verify that an unavailable output stream removes the
pending entry, and that an unavailable path lookup returns the download
folder and filename after a successful save. On the same compiled APKs,
the two cases raised `VideoDownloader` coverage from 457/557 to 475/557
instructions, 21/28 to 22/28 branches, 76/88 to 79/88 lines and 24/30 to
25/30 complexity. All 16 methods and three counted classes stayed covered.
The same test APK passed all nine cases on API22, where the MediaStore
cases return early and the legacy publication assertions still run.

The standard compact API22 replay at `2fd28fa` passed all 15 runtime
gates, 370 Android instrumentation cases and 21 native UBSan cases. The
JVM report measured 80,499/86,654 instructions, 4,882/5,971 branches,
8,043/8,472 lines, 4,175/5,141 complexity, 2,198/2,353 methods and 306/313
classes. The API22 native profile measured 903/912 branches, 203/203
functions, 205/205 instantiations, 1,748/1,751 lines, 170/171 MC/DC and
1,495/1,500 regions. These native counts are from API22 alone.

The same standard compact APKs passed all 15 runtime gates, 370 Android
instrumentation cases and 21 native UBSan cases on API28. Combining that
snapshot with API22 reached 100% in all six native metrics. The combined
JVM report measured 81,415/86,654 instructions, 4,984/5,971 branches,
8,161/8,472 lines, 4,251/5,141 complexity, 2,213/2,353 methods and 306/313
classes. The `2fd28fa` reports now confirm 100% native coverage for all
four variants. Every variant still has JVM coverage gaps.

The next archived cohort at `e7ae3da` passed all 15 runtime gates,
375 Android instrumentation cases, 21 native UBSan cases, and Android
VPN and offline diagnostics on API28 for both normal editions. Each
edition retained 100% in all six native metrics. The standard JVM report
measured 81,405/86,713 instructions, 4,985/5,977 branches, 8,156/8,485
lines, 4,259/5,146 complexity, 2,219/2,355 methods and 306/313 classes.
The DE/AT JVM report measured 79,866/85,876 instructions, 4,901/5,899
branches, 8,106/8,449 lines, 4,201/5,111 complexity, 2,197/2,355 methods
and 305/313 classes.

The standard compact API22 run at `bc8099d` passed lint, 386 Android
tests, 21 native UBSan cases, and all 15 runtime gates. Its API22-only
JVM profile covered 80,865/86,746 instructions, 4,935/5,977 branches,
8,081/8,495 lines, 4,237/5,150 complexity, 2,216/2,359 methods and
306/313 classes. Native coverage on this API was 903/912 branches,
203/203 functions, 205/205 instantiations, 1,748/1,751 lines,
170/171 MC/DC and 1,495/1,500 regions.

The TV frame-rate editor test verifies that Cancel discards the draft,
an overflowing integer leaves the previous frame rate intact, a valid
custom value persists, and choosing a preset replaces it. The focused
API28 run used the same standard application APK as the archived
`e7ae3da` instrumentation suite. Adding its profile to the two matching
`SettingsScreenKt` class files raised instructions from 8,109/8,345 to
8,199/8,345, branches from 335/448 to 337/448, lines from 586/594 to
588/594, complexity from 232/268 to 235/268 and methods from 173/187 to
175/187. Class coverage stayed at 1/1.

Two TV editor cases passed on API28 after adding an empty-frame-rate
check and saving a receiver name with leading and trailing spaces.
The blank rate disables Save and the name is stored without the outer
spaces. Adding the profile to the same two `SettingsScreenKt` mappings
raised instructions to 8,200/8,345, branches to 338/448 and complexity
to 236/268. Both cases also passed with the standard app on API30 and
the standard compact app on API22.

The mirroring fullscreen contract verifies that a disabled preference or
an active PIN leaves the overview visible, dismissing the PIN does not
automatically enter fullscreen, and a fresh mirror enters fullscreen and
returns to the overview on Back. The normal API28 main-screen suite
passed all nine cases. Adding its profile to 28 matching `MainScreen`
class files increased covered branches from 427/535 to 432/535,
instructions from 10,767/11,296 to 10,769/11,296 and complexity from
314/399 to 318/399. Line, method and class counts stayed the same.

The same fullscreen test passed on standard compact API22 with all nine
main-screen cases. It waits for the actual surface view to mount so that
Android scheduling of surface-holder callbacks does not determine the UI
policy result. Adding the new profile to the matching full API22 report
raised `MainScreen` instructions from 10,581/11,290 to 10,583/11,290,
branches from 422/535 to 427/535, and complexity from 310/399 to 314/399.
The covered line, method and class counts stayed the same.

On API30 the TV-sized emulator still exposed stale accessibility
descendants after the visible screen changed. The main-screen fixture
now refreshes those nodes before checking state or dispatching a click.
Both affected diagnostics tests passed in isolation, and all nine
main-screen cases then passed with the archived `e7ae3da` application
APK and rebuilt test APK. The resulting component profile matched the
already measured 432/535 branch outcomes.

On the same TV-sized API30 emulator, refreshing the relay form's
accessibility nodes restored reliable focus checks when moving between
fields. The remote-navigation regression passed in isolation, then all
eight Tools cases passed with the archived application APK.

The compact DE/AT API28 replay of `2fd28fa` passed all 15 runtime gates,
370 Android instrumentation cases and 21 native UBSan cases. The JVM
report measured 79,733/85,817 instructions, 4,867/5,893 branches,
8,093/8,436 lines, 4,164/5,106 complexity, 2,190/2,353 methods and 305/313
classes. Its API28 native profile measured 909/912 branches, 203/203
functions, 205/205 instantiations, 1,748/1,751 lines, 171/171 MC/DC and
1,496/1,500 regions. These native counts are from API28 alone.

The same compact DE/AT application and test APKs passed all 15 runtime
gates, 370 Android instrumentation cases and 21 native UBSan cases on
API22. Merging the two byte-matched snapshots yielded 100% in all six
native metrics. The merged JVM report measured 79,913/85,817 instructions,
4,900/5,893 branches, 8,110/8,436 lines, 4,194/5,106 complexity,
2,191/2,353 methods and 305/313 classes.

The TV custom-resolution contract starts with a preset, verifies that
Save is disabled with zero or one valid dimension, and enters values
with leading zeros through the remote editor. The normal API28 run
confirmed that saving both dimensions persisted the canonical `1280x720`
preference and kept the stored preset until the final Save action.
The other 12 settings cases also passed on the same standard normal
API28 APKs. Adding the custom-resolution profile to those cases raised
the matching `SettingsScreen` mappings from 7,742/8,345 to 8,096/8,345
instructions, 311/448 to 332/448 branches, 572/594 to 586/594 lines,
209/268 to 230/268 complexity and 165/187 to 173/187 methods. The single
counted class remained covered.
On compact API22 the resolution test now locates the saved draft after
the dialog closes, since dismissing the IME can scroll the editor out of
view. It then explicitly returns focus to Width before checking Right
navigates to Height. All 13 settings cases passed on standard compact
API22. Its byte-matched comparison showed the same gains as standard
normal API28, including 311/448 to 332/448 covered branches.

The MediaSession routing contract now checks play, pause, exact seek and
ten-second forward and rewind commands on a paused local video. It
also verifies that the video commands do not reach the audio sender.
The normal API28 test passed. Adding its profile to the byte-matched
full `AirPlayService` mappings raised instructions from 5,753/6,164 to
5,801/6,164, branches from 493/601 to 499/601, lines from 878/911 to
886/911, complexity from 420/538 to 426/538, and methods from 219/236 to
221/236. All 22 counted classes remained covered.

The AirPlay lifecycle contract checks that disconnecting one sender
keeps playback active, the last disconnect ends its AirPlay session,
and the queued teardown leaves a replacement local session active.
The standard normal API28 case passed. Adding its profile after the
MediaSession transport profile raised `AirPlayService` to 5,813/6,164
instructions, 504/601 branches and 430/538 complexity. Line, method
and class coverage stayed at 886/911, 221/236 and 22/22 respectively.
Both playback contracts also passed on standard compact API22. Adding
their profile to 33 matching `AirPlayService` class files raised covered
instructions from 5,733/6,164 to 5,793/6,164, branches from 492/601 to
503/601, lines from 872/911 to 880/911, complexity from 419/538 to
429/538 and methods from 219/236 to 221/236. All 22 counted classes
remained covered.

The full standard compact API22 run exposed a timing dependency in the
lifecycle test: the video decoder can advance the same session from
connecting to playing during the first sender's disconnect. The test
now checks that the original session token and AirPlay owner are
preserved. It passed on API22 with the same archived application APK
and the rebuilt test APK.

The compact API22 regression rerun also passed rotation and repeat
seeking with the archived application. The tests wait for the decoded
video dimensions and the settled seek duration before asserting the
next control action.

On API28 a real Media3 session reported the requested 1.5× playback
rate and attributed the end of the fixture to its owning AirPlay
token. Combining that profile with the matching four
`AirPlayVideoPlayer` class mappings raised instructions from 1,124/1,174
to 1,134/1,174, branches from 108/138 to 110/138 and complexity from
106/134 to 107/134. All lines, methods and counted classes stayed covered.

An API28 follow-up verified that relative seeking lands at the end of a
paused clip, and a new video preserves the last sender gain only when
requested. Media3 can report the last playable millisecond (999 ms on
the 1,000 ms fixture). Adding this profile raised the same player
mappings to 1,138/1,174 instructions, 112/138 branches and 109/134
complexity. Lines, methods and counted classes stayed at 100%.

A live HLS fixture built from the synthetic test clip exercised the
paused player before and after Media3 reports a ready live timeline.
The API28 case added three branches, eight instructions and two
complexity entries to the same player mappings, raising them to
115/138 branches, 1,146/1,174 instructions, and 111/134 complexity.

Two API28 cases verified that disabling recovery reports a transient
network failure to the owning session and that the text overlay ignores
bitmap cues and caps displayed text at 4,000 characters. The combined
player profile reached 116/138 branches, 1,148/1,174 instructions, and
112/134 complexity.

Two codec-selection cases passed on both API28 and API30. The real
platform encoder was excluded from AVC decoder selection, and capability
queries checked native low-latency support and rejected an unknown MIME
type. On matching `DecoderSelector` class files, adding both profiles
raised instructions from 1,243/1,493 to 1,311/1,493, branches from
138/196 to 144/196, lines from 142/150 to 144/150, and complexity from
109/156 to 112/156.

Two API28 relay cases verified that switching to receive closes an
unfinished sender pairing without replacing the new listener state,
and that the listener rechecks display availability after pairing
proof. The matching `MirrorRelay` profile grew from 88/122 to 89/122
branches, 1,271/1,557 to 1,276/1,557 instructions, and 50/78 to 51/78
complexity.

The standard API36 picture-in-picture run passed narrow playback,
the picture-in-picture round trip, and a disconnected activity binding.
Adding that profile to the 16 matching `MainActivity` class files
raised branches from 69/122 to 75/122, methods from 33/44 to 38/44,
and counted classes from 8/12 to 12/12.

All ten main-screen cases passed on API28 after adding a touch test
for fullscreen mirroring. The controls timed out, a real pointer tap
restored them, and Exit returned to the mirrored overview. On the
28 matching `MainScreenKt` class files, the focused test raised the
profile from 430/535 to 431/535 branches, 317/399 to 322/399 complexity,
and 21/22 to 22/22 counted classes.

The Appstore startup integration passed two API28 tests. Duplicate
purchasing registration still attempts license verification with the
application context, and a license startup exception does not escape.
The scoped run covered all 50 instructions in the initializer and its
SDK callbacks. The purchase response branches remain outside this run.

The follow-up API28 run passed four Appstore cases. It dispatched every
SDK purchase status locally, verified that fulfillment is requested
only for the successful receipt, and handled unavailable user, product
and purchase-update data. The purchase response handler reached 28/31
instructions and 3/4 branches. The SDK requires a non-null purchase
status when constructing its response.

On API28 the decoder restart test checked AVC and HEVC access units
and truncated headers. The method that scans for restartable frames
reached 30/30 branches. Adding the focused profile to the matching
`VideoRenderer` class mappings raised total branches from 87/120 to
93/120 and complexity from 67/101 to 73/101.

The compact DE/AT API22 run at `e7ae3da` passed 375 Android tests,
21 native UBSan cases and all 15 runtime gates. The API22-only JVM
profile covered 79,127/85,864 instructions, 4,824/5,899 branches,
8,004/8,449 lines, 4,145/5,111 complexity, 2,183/2,355 methods and
305/313 classes. It covered 903/912 native branches, 203/203 functions,
205/205 instantiations, 1,748/1,751 lines, 170/171 MC/DC and
1,495/1,500 regions.

The same compact DE/AT APKs passed 375 Android tests, 21 native UBSan
cases, all 15 runtime gates, and VPN and offline diagnostics on API28.
The validated API22 and API28 merge covered all six native metrics
at 100%. The JVM profile covered 80,029/85,864 instructions, 4,927/5,899
branches, 8,123/8,449 lines, 4,222/5,111 complexity, 2,198/2,355 methods,
and 305/313 classes.

The standard API28 diagnostics and playback-control profiles passed
ten focused Android tests. With the matching application class files,
the video diagnostics formatter increased from 2/4 to 4/4 branches,
the DACP controller from 32/34 to 34/34 branches, and the seek gesture
state from 23/26 to 26/26 branches. All six JVM counters reached 100%
for the seek gesture state.

The API28 headset-output test exercised the production classifier with
wired, Bluetooth and USB headsets, as well as speaker, HDMI, ordinary
USB and unknown outputs. The classifier reached 19/19 instructions,
10/10 branches, 5/5 lines, 6/6 complexity and 1/1 method.

Two API28 DLNA socket cases verified that the root URL returns the
device description, unsupported HTTP methods return 405, and legacy
POST event renewals keep the subscription ID and requested timeout.
The matching `ControlServer` mappings rose from 107/146 to 114/146
branches, 203/213 to 205/213 lines, and 73/110 to 77/110 complexity.

An API28 follow-up exercised a SOAP action supplied entirely in the
request body, rejected a header naming a different action, and verified
that description URLs reject control and event methods. The matching
`ControlServer` mappings reached 1,506/1,726 instructions, 119/146
branches, and 82/110 complexity.

Three focused tests passed on the standard API28 APK. The picture-fit
case saved all four fixed margins, switched overscan on and off, and
opened corner calibration. Adding the profile to the matching settings
class files raised complexity from 236/268 to 239/268 and methods from
175/187 to 178/187. The USB mDNS case kept the current advertisement
for incomplete or unrelated responses and sent goodbye records only
after a complete foreign response. It raised matching branch coverage
from 163/217 to 172/217 and complexity from 114/161 to 122/161. The
FCast socket case rejected invalid load fields and accepted explicit
null options with the default playback settings. It raised matching
branch coverage from 161/208 to 171/208 and complexity from 83/128 to
93/128. These are scoped counter gains for matching class files.

The standard API28 receiver lifecycle test held the configured loopback
port open, verified the AirPlay startup error, then confirmed that the
same service could retry and accept a connection on the released port.
The matching service mappings rose from 504/601 to 505/601 branches
and from 430/538 to 431/538 complexity.

Three DE/AT Android 36 audio cases passed after adapting the test input
to the smaller scrollable playback viewport. The cases verified remote
volume steps, touch scan release and cancellation, and the track title
after tapping the mini player to return to the overview.

The DE/AT API28 decoder settings test selected On, Auto and Off for
both HEVC and the decoder operating rate. Each selection was verified
against its own stored preference. On the matching settings class
files, it raised instructions from 8,109/8,345 to 8,125/8,345,
complexity from 232/268 to 234/268 and methods from 173/187 to 175/187.

The compact standard volume restoration case passed on APIs 22 and
28. The emulator media stream began at 11 of 15 on API22 and at 2 on
API28, exercising the wait for the initial volume-change broadcast
before connecting, muting and disconnecting the sender.

Two DE/AT API28 Cast V2 socket tests passed. The new case launched and
loaded a session, verified an unsolicited playback update and confirmed
the session stayed active after an invalid seek. The matching receiver
class files advanced from 209/260 to 217/260 branches, from 182/198 to
188/198 lines, and from 117/163 to 121/163 complexity.

The DE/AT API28 USB mDNS test opened a multicast socket on the
emulator's real loopback interface and checked its interface, port,
TTL, subnet and cleanup. The matching advertiser classes gained
69 instructions, 12 lines and two branches, reaching 165/217 branches.

The decoder format test passed on DE/AT APIs 28 and 30. It verified
SDR color overrides, input-buffer sizing and frame-drop options on
the supported API. The matching renderer files increased from
87/120 to 91/120 branches and from 67/101 to 70/101 complexity.

The DE/AT API28 renderer benchmark test verified reporting only when
enabled, frame and bitrate accounting, operation without a callback,
and reset on a new session. Adding its profile after both decoder
format runs brought renderer coverage to 95/120 branches, 194/216
lines and 74/101 complexity.

Six JVM cases executed the compiled local-network permission policy.
They covered all 21 instructions, 8 branches, 6 lines and 5 complexity
points in the decision method, including the case where a granted
permission should bypass the rationale query.

The standard compact API28 replay from `ccde252` passed 404 Android
tests, 21 native UBSan cases, all 15 runtime gates, and VPN and offline
diagnostics. The sealed-build replay generated a complete report using
its new runtime profiles. JVM counters reached 82,002/86,745
instructions, 5,063/5,977 branches, 8,208/8,494 lines, 4,344/5,151
complexity, 2,243/2,360 methods and 308/314 classes. Native functions,
instantiations and MC/DC reached 100%. API28 alone covered 909/912
native branches, 1,748/1,751 lines and 1,496/1,500 regions.

Two DE/AT API28 mirror relay tests passed. A peer stopped reading after
authentication, the sender filled its queue, and the slow-network state
survived the old worker's exit. The matching relay mappings advanced
from 88/122 to 89/122 branches and from 1,271/1,557 to 1,293/1,557
instructions.

The DE/AT API37 instrumentation confirmed the local-network permission
policy's 8/8 branches in the Android build. Two DE/AT API28 lifecycle
cases passed. The enabled auto-start preference started the receiver
on binding, and recreating the activity kept the same receiver instance.
The focused run covered 6/8 branches in `MainActivity._autoStart`.

The standard normal API28 recording test verified that playback is
disabled while a sender or relay is streaming. It also checked that
playback, export and deletion all become unavailable during recording
and return when capture stops. The matching 13 `ToolsScreenKt` class
files advanced from 119/159 to 124/159 branches and from 104/155 to
109/155 complexity points when the new profile was added.

The standard compact API22 replay of `ccde252` found one failure in 404
Android tests. The empty photo viewer's Close button initiated an
asynchronous activity finish, and fixture teardown raced with it.
The test now waits for the viewer's destruction before closing the
scenario. Two focused runs and all three photo viewer contracts
passed on API22 with the same application APK.

The normal edition on API25 and API28 passed the receiver's occupied-port
contract. Changing a running receiver to an occupied port closes the old
listener. Once the replacement port is free, the receiver resumes on it
and prepares only the AirPlay mDNS entry when audio advertising is off.
The fixture suppresses connection-triggered activity launches while
probing sockets, as those launches could keep the service bound on API25.
Against the 33 matching service classes, the API25 profile advanced from
504/601 to 507/601 branches and from 430/538 to 433/538 complexity points.
The API28 profile advanced the same baseline to 506/601 and 432/538.

The `140d648` normal DE/AT API28 replay passed 407 Android tests and
21 native UBSan tests. At the launcher gate Android's accessibility
dumper crashed while reading a disappearing node and exited without
output. The runner now retries a silent dump exit and requires a fresh
XML tree. ADB failures with diagnostics still fail the gate.

All ten USB mDNS responder contracts passed on API25. A complete
unrelated DNS probe produced discovery answers without displacing the
active responder, a delayed goodbye did not reset it, and a malformed
question was ignored. Adding this profile to the API28 compact snapshot
with six identical responder class files advanced branches from 174/217
to 178/217 and complexity from 124/161 to 128/161.

The launcher smoke initially timed out on a short Android viewport
because the About button started below the visible area. The launcher
gate now recognizes the ready status and then verifies focus, About
opening and About dismissal. The regional launcher passed that sequence
on API25 using the archived application APK.

The decoder selection contract passed on API30 and API36. On API36 it
found a software HEVC decoder, checked forced selection, and confirmed
that unforced selection prefers capable AVC and rejects requests without
measured AVC support or beyond both decoders' capabilities. Adding the
API36 profile to the three matching decoder class files advanced branches
from 138/196 to 152/196 and complexity from 109/156 to 118/156. The API30
profile exercised the missing-candidate path and added no new probes.

The normal DE/AT APKs from `83a913b` passed 409 Android tests and
21 native UBSan tests on API28. The same archived application and test
APKs passed three focused API36 lifecycle cases: narrow paused playback
in picture-in-picture, return to the same activity, and a disconnected
activity binding. For `MainActivity` and its nested classes, adding the
API36 profiles to the API28 instrumentation profile raised classes from
8/12 to 12/12, branches from 70/114 to 76/114, and complexity from 58/102
to 67/102. This comparison covers the matched activity mappings.

The API37 emulator suite now exercises the receiver with Android's
local-network permission denied, then granted. The normal DE/AT APK
from `83a913b` reported a start error on denial and ran after the grant.
Adding the two API37 profiles to the matching API28 instrumentation
profile raised service branches from 493/599 to 497/599 and complexity
from 418/537 to 422/537.

The complete normal DE/AT API28 report for `83a913b` passed all 409
Android tests, 21 native UBSan cases, all 15 runtime gates, and VPN and
offline diagnostics. This run used the viewport-aware launcher harness
from `c09ec21`. JVM coverage reached 80,566/85,930 instructions,
4,991/5,899 branches, 8,166/8,460 lines, 4,296/5,118 complexity,
2,222/2,362 methods and 307/314 classes. All six native metrics reached
100%: 908/908 branches, 203/203 functions, 205/205 instantiations,
1,745/1,745 lines, 171/171 MC/DC conditions and 1,494/1,494 regions.

The API22 compact instrumentation checkpoint exercises the legacy
network callback registration path. For `NetworkRecovery` and its
callback class, the matching API28 and API22 profiles cover 250/306
instructions, 28/34 branches, 33/40 lines and 21/27 complexity points.
The API28 profile alone covered 26/34 branches and 19/27 complexity
points.

The same normal API28 build passed the VPN transition test on API25,
including restoration of the original network and suppression of a
queued callback after close. Combining the matching API22, API25 and
API28 profiles raised `NetworkRecovery` to 298/306 instructions,
32/34 branches, 40/40 lines and 25/27 complexity points. The API25
offline scenario stopped at the emulator's radio-control command.
The minimum among the latest complete reports for the four editions
is now 4,222/5,111 complexity points in compact DE/AT (82.61%).

Two standard normal API25 FCast contracts passed. The receiver closed
the connection after an unsupported protocol version and discarded a
valid load already queued for the main looper when the receiver closed.
Adding the run to the matching FCast mappings raised branches from
161/208 to 164/208 and complexity from 83/128 to 86/128.

The normal edition API25 DLNA volume contract passed with a real
subscription renewal over the compatibility POST route. Volume changes
continued notifying the same subscription, and renewal after removal was
rejected. The matching control-server classes advanced from 107/146 to
111/146 branches and from 73/110 to 75/110 complexity points.

The same archived normal DE/AT APK from `83a913b` handled two local
network permission denials on API37 and opened Android app settings
from the permission action. Adding those profiles to the complete API28
profile raised `MainActivity` and its nested classes from 70/114 to
87/114 branches and from 58/102 to 76/102 complexity points. Android's
system process stopped responding after opening Settings, so the
return-from-Settings scenario still needs a complete run.
In a separate API37 run the app requested permission again after the
first denial. Granting permission in Android's dialog auto-started the
receiver. Adding that profile raised the matching activity branches to
89/114 and complexity to 77/102.

The API37 emulator suite runs this denial-and-retry flow. Select
`--case "local network permission dialog retry"` to run it by itself.
The case grants access through Android's permission controller and
checks that the receiver starts on its own. With `--coverage`, it
records denial and grant profiles. The host automation test verifies that
the runner selects the app's retry button between the two dialog actions.
The instrumented API37 case passed on the archived normal DE/AT APK.
Adding its two profiles to the complete API28 profile covered 88/114
activity branches, up from 70/114.

The normal edition API25 recording contract passed after forcing the
writer queue to fill. A restart was refused while the previous worker
still had queued packets. After the worker finished, recording could be
armed again and the saved file remained present. Adding this profile to
the matching recorder classes advanced branches from 48/66 to 52/66 and
complexity from 31/47 to 34/47.

The normal edition API25 recording contract also wrote a readable
Matroska file to internal storage when the external location was
unavailable. Combining both new recorder profiles with the matching
API28 mappings now covers 53/66 branches and 35/47 complexity points.

All five normal edition API25 recording contracts passed with the
space-limit fixture. It supplied controlled free-space readings to the
real recorder. Arming was refused below 128 MiB. At 32 MiB during capture,
the worker reported exhausted space and preserved a readable video frame.
On the same compiled APK, adding this test advanced recorder branches
from 50/66 to 53/66, lines from 57/60 to 60/60, and complexity from
34/49 to 37/49.

The normal edition API25 DLNA event test confirmed that a successful
callback resets consecutive failures. Three later failed deliveries
removed the subscription. The server sent events to the root path
when the callback URL omitted a path. Adding this profile to the three
matching subscription registry classes advanced branches from 35/52
to 42/52, methods from 28/29 to 29/29, and complexity from 38/55 to 45/55.

The complete standard compact API28 report for `83a913b` passed all
409 Android tests, 21 native UBSan cases and 15 runtime gates, including
VPN and offline diagnostics. JVM counters reached 82,085/86,755
instructions, 5,083/5,977 branches, 8,222/8,496 lines, 4,360/5,153
complexity, 2,245/2,362 methods and 308/314 classes. Native functions,
instantiations and MC/DC reached 100%. This API covered 909/912 native
branches, 1,748/1,751 lines and 1,496/1,500 regions. The remaining native
outcomes belong to the old-platform decoder path in `audio_decoder.h`.

The normal edition API25 subscription test verified that an expired
subscription could not renew and that unsubscribing a client discarded
its pending event. A following event reached the remaining subscriber
in order. The two new API25 subscription profiles combined with
the matching API28 classes cover 44/52 branches and 47/55 complexity.

Two API25 DLNA tests verified callback fallback after a TCP reset and
event submission racing registry shutdown. The stopped registry
discarded late notifications. Combining these profiles with the
earlier matching subscription runs covered 100/100 lines, 45/52
branches, and 48/55 complexity points in the subscription registry.

The normal edition API25 subscription contract also passed when a
callback closed without an HTTP response. It verified fallback to the
remaining callbacks and the renewal timeout returned for absent, malformed,
infinite, overflowing, and maximum values. With the matching API28 and
earlier API25 profiles, the registry reached 693/700 instructions,
49/52 branches, 100/100 lines, 52/55 complexity, 29/29 methods and
3/3 classes.

An API25 registry test delivered the initial event to the next callback
after an address without a host and an unreachable loopback callback on
the default HTTP port. With the earlier matching profiles, the registry
reached 697/700 instructions, 51/52 branches and 54/55 complexity.

The callback response reader now constructs the UTF-8 buffered reader
directly. This removes the redundant type check generated by Kotlin's
generic reader adapter. All 15 DLNA integration tests passed on API25
with the rebuilt normal edition APK. The matching subscription registry
classes reached 683/683 instructions, 50/50 branches, 102/102 lines,
54/54 complexity, 29/29 methods and 3/3 classes in that run.

The standard compact API22 replay of `83a913b` passed all 409 Android
instrumentation tests. Combining its instrumentation checkpoint with
the complete API28 native profiles for the same APK, test APK, mapping
binary and native test executable covered all six native metrics:
912/912 branches, 203/203 functions, 205/205 instantiations, 1,751/1,751
lines, 171/171 MC/DC conditions and 1,500/1,500 regions.

The complete API22 replay also passed all 15 runtime results for that
edition. Merging its verified snapshot with the matching API28 report
covered 82,202/86,755 JVM instructions, 5,108/5,977 branches,
8,235/8,496 lines, 4,381/5,153 complexity points, 2,245/2,362 methods
and 308/314 classes. The complete merge confirms all six native metrics
at 100%.

The normal edition API25 SSDP integration test passed using real UDP
sockets. It verified the renderer identity and description address in
the reply, ignored unrelated datagrams and unsupported search targets,
and suppressed replies to a loopback sender. Adding the matching
profile raised `SsdpAgent` from 13/24 to 19/24 branches and from 9/22
to 16/22 complexity points, reaching 73/73 lines.

Two API25 SSDP integration tests also confirmed startup announcements,
the refresh at half the advertised lifetime, and the shutdown
announcement on a real multicast socket. With the matching API28
profile, the agent reached 403/425 instructions, 19/24 branches,
73/73 lines, 17/22 complexity points and 10/10 methods.

The complete standard normal API28 report for `83a913b` passed 409
Android tests, 21 native UBSan cases, all 15 runtime results, and VPN and
offline diagnostics. JVM coverage reached 82,072/86,767 instructions,
5,084/5,977 branches, 8,217/8,496 lines, 4,362/5,153 complexity,
2,244/2,362 methods and 308/314 classes. All six native metrics reached
100%: 908/908 branches, 203/203 functions, 205/205 instantiations,
1,745/1,745 lines, 171/171 MC/DC conditions and 1,494/1,494 regions.

The guided calibration check now opens the preview from the Tools
screen with the remote. On API25 the matching normal APK passed all
four opens, save and cancel behavior, and both margin bounds. The
API25 profile added the calibration click handler, taking
`ToolsScreenKt` from 61/75 to 62/75 methods and from 109/155 to 110/155
complexity points.

The Tools recording contract passed on API25 with the TV viewport.
The Export button shared the selected file through a readable
`FileProvider` URI with a read grant. The same test confirmed that
cancel and Back preserved the file, and that confirmation removed only
the selected recording. The matching Tools profiles now cover 63/75
methods and 111/155 complexity points.

The same API25 Tools test confirmed that Refresh list discovers a
recording created after the screen opens and drops its row once the
file is removed. This adds behavioral assertions on the already
covered refresh path.

On API25, the Tools recording test used an actual Matroska file
generated by the recorder. Play passed the selected file's content
URI to the local video session, which then stopped normally. The
matching Tools profiles cover 64/75 methods and 112/155 complexity
points.

The compact DE/AT APK passed all 409 Android instrumentation tests
on both API22 and API28. Combining the native checkpoints from the
same APK, test APK, library and native test executable covered all
six native metrics: 912/912 branches, 203/203 functions, 205/205
instantiations, 1,751/1,751 lines, 171/171 MC/DC conditions and
1,500/1,500 regions. The broader runtime replays continued beyond
these checkpoints.

The complete compact DE/AT API28 report for `83a913b` passed all 409
Android tests, 21 native UBSan cases, 15 runtime results, and the VPN
and offline diagnostics. JVM coverage reached 80,578/85,918
instructions, 4,992/5,899 branches, 8,171/8,460 lines, 4,296/5,118
complexity points, 2,223/2,362 methods and 307/314 classes. Both
regional editions now share the 83.94% minimum among the latest
complete reports. The API22 replay is still needed for the complete
legacy merge. Its instrumentation checkpoint already covers the
three remaining native branch outcomes from API28.

The compact DE/AT API22 replay then passed all 15 runtime results.
The complete merge with the same API28 build covers 80,704/85,918
instructions, 5,020/5,899 branches, 8,184/8,460 lines, 4,321/5,118
complexity points, 2,224/2,362 methods and 307/314 classes. All six
native metrics remain at 100%. The normal DE/AT edition has the
lowest JVM metric at 83.94% complexity among the latest complete
reports.

The ordinary Android relay form test passed on API25. It checked that
the empty form and a port above 65,535 cannot connect, that typed port
and pairing-code values are normalized, and that a valid target
submits and returns focus to Tools. Combined matching Tools profiles
now cover 4,240/4,324 instructions, 128/159 branches, 162/164 lines,
118/155 complexity points and 67/75 methods.

Two API25 Tools tests passed after adding Cancel in the relay form and
Left in the diagnostics dialog. Cancel returned focus to the relay
button, and Left kept the diagnostic report open. The matching
profiles now cover all 164 Tools lines, 131/159 branches, 4,260/4,324
instructions, 122/155 complexity points and 69/75 methods.

All 21 decoder selection contracts passed on API36 with the normal
DE/AT APK and test APK archived from `9f7d980`. The matching API28
and API36 decoder mappings cover 1,402/1,493 instructions, 165/196
branches, all 150 lines, 130/156 complexity points and 57/58 methods.
The API28 profile alone covered 138/196 branches and 142/150 lines.

All 22 decoder contracts passed on API25 after adding renderer
detection coverage. The Qualcomm decoder policy used the priority key
for Adreno 620, kept the maximum operating rate for other or unknown
renderers, and cached the detection across attempts. The test included
an absent GL renderer and an EGL failure. The newly compiled API25
selector covered 134/196 branches and 56/61 methods.

The same rebuilt APK also passed all 22 decoder contracts on API36.
Combining the matched API25 and API36 profiles covered 1,469/1,524
instructions, 174/196 branches, 153/153 lines, 141/159 complexity
points and all 61 methods.

The API25 media controls run cycled through all four content-scale
options with the remote and returned to the original option while
playback stayed paused. The runner reads fresh accessibility XML
through ADB's raw output path and still requires a complete parsed
hierarchy. Combining the playback checkpoint with the matching
normal API28 classes raised `MainScreenKt` from 856/884 to 861/884
lines and from 322/399 to 323/399 complexity points.

The complete normal DE/AT API28 report for `9f7d980` passed all 420
Android tests, 21 native UBSan cases, 15 runtime results and VPN and
offline diagnostics. JVM coverage reached 81,316/85,929 instructions,
5,031/5,897 branches, 8,206/8,466 lines, 4,346/5,119 complexity points,
2,235/2,364 methods and 307/314 classes. All six native metrics reached
100%. Compact DE/AT now has the lowest metric among the latest
complete editions, with 4,321/5,118 JVM complexity points (84.43%).

The API25 media controls test also verified that Left and Right seek
when the playback slider has focus. Playback stayed paused, and the
full media controls scenario passed. With matching compiled classes,
the additional profile raised `MainScreenKt` to 867/884 lines,
325/399 complexity points and 190/208 methods.

The API25 media controls test now sends Right and Left while the
playback controls are hidden and verifies both seeks against the
player's reported position. The full scenario passed. The matching
MainScreen profiles reached 434/535 branches, up from 433/535.

The API25 playback screen test verified that the remote's first OK
press reveals the hidden locked controls and the second unlocks them.
Playback stays active throughout. The matching MainScreen profiles
now cover 435/535 branches and 868/884 lines.

The API25 ordinary Android overview test verified the ready state,
the prompt after a sender connects, and the stopped state when the
server update reaches the screen before the sender count clears.
Removing the sender restored the welcome view. The matching
MainScreen profiles reached 437/535 branches, 869/884 lines and
327/399 complexity points.

The compact DE/AT API28 run from `6bc2cac` found that the software
keyboard could cover the relay form's Connect button. The test now
dismisses the keyboard only when the action is unavailable and an
input-method window is visible. The corrected form test passed on
API28, including the disabled button for port 65,536 and enabled
submission with a valid port.

The wider API22 run also found that the keyboard could cover the
pairing-code field before validation. The test now waits for the form
actions before editing each field and dismisses a keyboard that appears
during that wait. The focused relay-form test passed with the rebuilt
compact DE/AT APK on API22.

The same archived APK and test APK from the `6bc2cac` compact DE/AT
run passed both lifecycle cases in an isolated API22 replay. The
focused run confirmed first-sender launch and activity recreation.
The earlier full-suite failures remain pending reproduction with
the complete lifecycle test class.

The subsequent compact DE/AT API22 run from `d62e95e` completed all
423 Android tests with one failure in the older relay form test.
Both lifecycle tests that had failed previously passed in that run.
The lifecycle fixture now restores preferences and PiP policy even
when waiting for service destruction fails, so a failed assertion
does not leave test settings for the next case. Both focused lifecycle
tests passed on API25 with that cleanup.

The standard API25 fullscreen-mirroring test displayed the stream
resolution, showed the waiting and active recording indicators, and
removed the indicator after recording stopped. Back returned to the
overview. The matching MainScreen profiles reached 438/535 branches
and 328/399 complexity points.

All four Amazon billing contracts passed on API25 with SDK response
fixtures. Only successful responses requested fulfillment, even when
an unsuccessful response carried a receipt. The callback compares
the single success status directly. The resulting billing code
covered both branches on API25.

All five Amazon billing contracts passed on API25 after adding the
license callback test. The test exercises the registered listener
with locally constructed responses for every SDK license status.
Billing coverage reached 107/111 instructions, 2/2 branches,
28/30 lines, 11/12 complexity points, 10/11 methods, and 2/2 classes.

The API25 SSDP announcement test now occupies the discovery port
before starting the agent. It checks that the bind failure is reported
and that the same agent announces startup, refresh and shutdown after
the port is released. The passing focused run covered 14/24 branches
and 12/22 complexity points in `SsdpAgent`.

Running both SSDP integration cases on the same API25 APK also verified
LAN search replies alongside port recovery and multicast announcements.
The matched profile covered 391/425 instructions, 18/24 branches,
74/76 lines, 17/22 complexity points, 10/10 methods, and 1/1 classes.

The API25 service integration test stopped a running receiver through
Android's service manager. It observed media-session destruction,
the stopped service state, and a refused connection on the former
listener port. Adding the matching profile to the standard API28
service coverage raised branches from 506/601 to 507/601 and
complexity from 432/538 to 433/538.

The API25 audio notification test also delivered the previously built
actions with no sender controller attached. Skip actions issued no
sender commands and the playback action still paused locally. Adding
the matching profile to the service-destruction and standard API28
profiles raised service coverage to 510/601 branches and 436/538
complexity points.

The API25 Android media-volume test delivered both a volume increase
and decrease to a local DACP sender, then confirmed that a
sender-initiated change updated the Android stream without sending a
command back. Adding the matching profile raised service coverage
from 510/601 to 511/601 branches and from 436/538 to 437/538
complexity points.

The compact DE/AT snapshot from `1e66f5c` passed all 423 Android
tests on both API22 and API28, as well as the 21 native UBSan cases
and all applicable runtime checks, including VPN and offline
diagnostics on API28. The merge verified matching APK, test APK,
JVM classes, and native library inputs across the two executions.
The combined report reached 81,598/85,948 JVM instructions,
5,071/5,897 branches, 8,241/8,469 lines, 4,384/5,122 complexity
points (85.59%), 2,245/2,367 methods, and 307/314 classes.
All six native metrics reached 100%. The standard normal edition
now has the lowest confirmed full-run result among the four editions,
with 4,362/5,153 JVM complexity points (84.65%) in its API28 report.

The API25 network playback test confirmed that the service rejects a
competing load during an AirPlay connection. With Cast playback active,
DLNA playback, seek, speed, gain, and stop requests left the current
player unchanged. The Cast owner could seek, change speed and gain while
paused, and stop playback. The matching service profiles reached
438/538 complexity points, 887/911 lines, and 222/236 methods.

The service photo test passed on API25 and API36 with a real loopback
HTTP image. A DLNA photo replaced the active video, the photo activity
reported a successfully loaded image, and starting another video
destroyed the viewer. The first API36 instrumentation launch crashed
before the test started. A fresh installation with runtime permissions
granted passed with the same APK pair. Matching service profiles
reached 512/601 branches, 894/911 lines, 441/538 complexity points,
and 225/236 methods.

The API25 media-volume test also fed the registered receiver events
with no current index, no previous index, and two equal indices.
These events left the sender volume target idle. With the earlier
matching profiles, service coverage reached 515/601 branches and
444/538 complexity points.

The API25 relay regression test verified that an AirPlay mirror-stop
callback before the first video packet leaves the relay connected.
After forwarding audio and video, the same callback ended the
authenticated session gracefully on both peers. The case confirmed
the behavior already reflected by the combined service counters.

The API25 MediaSession contract exercised audio transport without
a sender controller after the video ended. Local playback paused
and resumed, and video seek and stop left the audio position intact.
Skip actions did not reach the detached sender. Matching profiles
raised service coverage from 515/601 to 521/601 branches and
from 444/538 to 450/538 complexity points.

The API25 startup retry test confirmed that the restarted receiver
applies the benchmark preference and forwards real renderer statistics,
including the active display size, to the service log listener.
Rendering continued with no listener attached. Matching service
profiles reached 523/601 branches and 452/538 complexity points.

The complete standard normal API28 run from `447d309` passed
427 Android tests, 21 native UBSan cases, all 15 runtime results,
and VPN and offline diagnostics. Coverage reached 83,010/86,789
JVM instructions, 5,141/5,973 branches, 8,278/8,508 lines,
4,435/5,156 complexity points (86.02%), 2,268/2,367 methods, and
308/314 classes. All six native metrics reached 100%. The normal
DE/AT edition now has the lowest confirmed full-run measurement,
4,346/5,119 JVM complexity points (84.90%) from `9f7d980`.

The startup recovery test passed on API25 and API30 with the same
rebuilt APK pair. An automatic start reported the occupied port,
and restarting after release listened on the port again. A blank
stored receiver name advertised the default. The service uses
the existing preference validator for that fallback. The source
change requires fresh full-run coverage for the affected service.

The API25 native receiver integration test set the audio delay to
600 ms and verified that the real RTSP RECORD response advertised
26,460 samples of latency at 44.1 kHz. Combining this run with the
matching startup-recovery profiles covered 125/599 service branches
and 134/537 complexity points in those focused scenarios.

The API25 integration test also switched the audio delay back to
automatic while the server was running. It waited for the replacement
receiver and verified the default RTSP latency of 11,025 samples
(250 ms at 44.1 kHz) on the same port. The matching focused profiles
reached 129/599 service branches and 136/537 complexity points.

Two API25 service ownership cases passed with an authenticated
relay and a real local video fixture. An active mirror rejected
a competing FCast load and retained its session. A listener still
waiting for a peer closed when Cast video took ownership. Matching
focused profiles covered 202/599 branches and 183/537 complexity
points across the startup and ownership cases.

All 11 USB mDNS responder cases passed on API25. The added link
selection case used real multicast sockets on two emulator
interfaces and verified socket reuse, preservation on enumeration
failure, socket replacement and notification upon disconnect.
The focused report covered 26/34 scan branches and 188/217 total
responder branches, with 139/162 complexity points.

The API25 USB mDNS suite passed 12 cases after adding an exclusive
UDP bind on the discovery port. The advertiser withdrew its old
link, reported a disconnect once across repeated failures, and
opened a fresh socket after the port was released. The matching
responder profile reached 192/217 branches and 140/162 complexity
points.

The complete normal DE/AT run from `0280ba0` passed 429 Android
tests, 21 native UBSan cases, all 15 runtime results, and VPN and
offline diagnostics on API28. It covered 81,525/85,952 JVM
instructions, 5,053/5,895 branches, 8,235/8,472 lines,
4,375/5,121 complexity points (85.43%), 2,248/2,367 methods,
and 307/314 classes. All six native metrics reached 100%.
The lowest confirmed complete report among the current four
variants is now standard compact JVM complexity at 85.02%.

Replaying the standard normal `447d309` snapshot on API36
completed 427 Android tests with four failures: paused HLS
readiness, paused playback rotation, the sender volume control,
and SSDP multicast announcements. The failed replay has no
complete coverage report.

The focused API36 HLS case passed after the test began publishing
an advancing live playlist, used a synthetic 96x96 AVC segment,
and awaited playback readiness before pausing. It verified that
the live player stayed ready while reporting a zero playback rate.
The initial rebuilt test launch stopped before instrumentation.
Installing the same APK pair without streamed installation allowed
the focused run to complete.

The standard compact API22 replay of `0280ba0` reached Android
test 401 of 429 before the host's 900-second instrumentation timeout.
The replay command now accepts `--instrumentation-timeout` and passes
it through to the runner. The retry uses 1,800 seconds and the same
sealed APK inputs after the matching API28 execution completes.

DLNA now binds SSDP multicast to the interface for the advertised
description address when Android can resolve that interface. Both
focused API25 SSDP tests passed. The announcement test confirmed
the packet source matched the advertised address during startup,
refresh, and shutdown. The focused profile covered 20/26 branches
and 18/23 complexity points. The first API36 check was terminated
during Android app startup and did not execute the SSDP assertions.

The standard compact API28 run from `0280ba0` completed all 429
Android tests and all runtime checks, including VPN and offline
diagnostics. Its single-API report covered 4,446/5,156 JVM
complexity points (86.23%) and 1,748/1,751 native lines. The
matching API22 replay is needed for the combined edition report.

Both focused SSDP tests also passed on API36 using the same APK pair
as the API25 tests. The successful retry compiled both installed
packages on the emulator before starting instrumentation. Search
responses, packet source, and multicast startup, refresh, and
shutdown were verified. The matching API36 responder profile
covered 20/26 branches and 18/23 complexity points.

The focused API36 lifecycle run passed both paused-player rotation
and receiver volume with disabled sender volume. It exercised
the rotate control in both directions and verified that the same
paused session survived. The fixture uses a 64x64 playback sample
and searches app-owned accessibility windows for controls. The
successful run kept the emulator display awake and dismissed its
keyguard, after earlier attempts exposed only system windows.

The archived `447d309` APK pair reproduced two API25 audio
failures in a narrow viewport. Allowing the transport controls
to wrap kept fast-forward reachable. The updated tests scroll to
the sliders, wait for control positions to settle, and dispatch
touches to the activity in window coordinates. Both API25 cases
passed, including volume changes and DACP scan release and
cancellation.

The completed standard compact API22 replay of `0280ba0` passed
429 Android tests, 21 native UBSan tests, and all 15 required
runtime results. The merge with the API28 run verified matching
app APKs, test APKs, JVM class mappings, and native libraries.
The combined report covers 83,193/86,777 instructions,
5,172/5,973 branches, 8,303/8,508 lines, 4,464/5,156 complexity
points, 2,273/2,367 methods, and 308/314 classes. All six native
metrics reach 100%. The lowest metric across the four latest
complete edition reports is now normal DE/AT JVM complexity,
at 4,375/5,121 (85.43%).

On an API25 emulator with a narrow viewport, the complete
`MainActivityLifecycleContractTest` class passed all 29 cases after the
volume control began processing horizontal drags from the finger's
position and keeping focus when the drag ends. The test uses Android
touch events with the finger tool type, checks that the volume never
dips during a rightward drag, and verifies the next left and right
D-pad steps. The class also exercises hold/release/cancel for sender
scan and returns from the Tools mini player to the overview.

The standard compact API22 lifecycle run passed all 30 cases after
the fixture tracked activities relaunched by the receiver and waited
for their destruction before releasing the service. The new fullscreen
gesture case passed in that run and in a focused API30 run that waited
for the landscape window to settle. It verified independent brightness
and volume changes and checked that playback stayed paused.

The normal DE/AT API28 run from `37ce3d7` passed 433 Android tests,
21 native UBSan tests, all 15 required runtime results, and the VPN
and offline diagnostics. The sealed report covers 81,963/86,274 JVM
instructions, 5,085/5,899 branches, 8,294/8,519 lines, 4,411/5,130
complexity points (85.98%), 2,260/2,374 methods, and 310/317 classes.
All six native metrics reached 100%. Across the four latest complete
edition reports, the minimum is now compact DE/AT JVM complexity at
4,384/5,122 (85.59%).

The focused API30 fullscreen gesture test also lowered brightness
without changing media volume and verified that leaving playback
restored the window's system-managed brightness. The test confirmed
that the live fullscreen playback controls could be shown and hidden
before sending the vertical gestures.

The sealed compact DE/AT `6673022` replay on API22 passed 433 Android
tests, 21 native UBSan tests, and all 15 required runtime results with
a 3 GiB emulator. Its API22-only report measures 4,354/5,129 JVM
complexity points (84.89%). The uncovered native audio paths include
decoder selection on API23 and later and AAudio output reporting.
The previous combined API22/API28 result of 85.59% belongs to
`1e66f5c`; a new combined result requires both runtime archives from
the exact `6673022` app and test APKs.

The compact DE/AT API28 replay matched the API22 compiled inputs and
passed the same 433 Android tests, 21 native UBSan tests, and 15
required runtime results, plus VPN and offline diagnostics. The
combined `6673022` report covers 82,087/86,252 JVM instructions,
5,111/5,897 branches, 8,311/8,519 lines, 4,432/5,129 complexity points
(86.41%), 2,261/2,374 methods, and 310/317 classes. All six native
metrics reach 100%. The lowest metric in the four edition reports is
now normal DE/AT JVM complexity, at 4,411/5,130 (85.98%).

The focused compact DE/AT API22 rendering test reproduced a flipped
frame when the pipeline consumed it offscreen before a display
attached. Applying the texture transform when each frame is consumed
preserved its orientation. The corrected APK passed both rendering
contracts, including display replacement and margin changes without
a new input frame.

The sealed normal DE/AT `83801aa` run on API28 passed 439 Android
tests, 21 native UBSan tests, all 15 required runtime results, and VPN
and offline diagnostics. It covers 82,037/86,276 JVM instructions,
5,103/5,903 branches, 8,299/8,515 lines, 4,424/5,132 complexity
points (86.20%), 2,260/2,374 methods, and 310/317 classes. All six
native metrics reached 100%. Across the four latest complete edition
reports, the minimum is now standard normal JVM complexity, at
4,435/5,156 (86.02%).

The sealed standard normal `33b3d3e` run on API36 passed 439 Android
tests, 21 native UBSan tests, all 15 required runtime results, and VPN
and offline diagnostics. It covers 84,003/87,113 JVM instructions,
5,236/5,981 branches, 8,390/8,551 lines, 4,520/5,167 complexity
points (87.48%), 2,294/2,374 methods, and 315/317 classes. The
API36-only native report covers 907/908 branches and 1,493/1,494
regions. Its remaining four native metrics reached 100%. The minimum
across the four latest edition reports is now normal DE/AT JVM
complexity, at 4,424/5,132 (86.20%).

The matching standard normal `33b3d3e` API28 replay passed all 439
Android tests, 21 native UBSan tests, and 15 runtime results, plus
VPN and offline diagnostics. The combined API28/API36 report
verified identical compiled inputs and covers 84,081/87,113 JVM
instructions, 5,258/5,981 branches, 8,398/8,551 lines, 4,540/5,167
complexity points (87.87%), 2,295/2,374 methods, and 315/317 classes.
All six native metrics reached 100% in the combined report.

The standard Compact `96d3de0` run on API22 passed 444 Android tests,
21 native UBSan tests, and all 15 required runtime results. The sealed
report in `build/coverage-96d3de0-compat-api22/run/compat` covers
83,067/87,091 JVM instructions, 5,148/5,979 branches (86.10%),
8,300/8,551 lines, 4,458/5,166 complexity points, 2,278/2,374 methods,
and 311/317 classes. Native coverage reaches 100% for functions and
instantiations, with 904/912 branches, 1,748/1,751 lines, 170/171 MCDC
conditions, and 1,496/1,500 regions. These figures describe API22 alone.
A matching API28 replay is needed to compare combined coverage with the
previous API22/API28 checkpoint.

The matching `96d3de0` API28 replay passed all 444 Android tests,
21 native UBSan tests, and 15 runtime results, including VPN and offline
diagnostics for the Android integration result. The combined report in
`build/coverage-96d3de0-compat-api22-api28/merged` verified matching APK,
test APK, classes, native library, sources, and compiled auxiliary inputs.
It covers 83,729/87,091 JVM instructions, 5,226/5,979 branches (87.41%),
8,363/8,551 lines, 4,522/5,166 complexity points (87.53%), 2,289/2,374 methods,
and 311/317 classes. All six native metrics reached 100% in the combined report.

Both DE/AT builds from `4016cbd` passed 450 Android tests, 21 native UBSan
tests, and all 15 required runtime checks. The normal build on API36 also
passed the VPN and offline diagnostics. Its sealed report covers 5,153/5,905
JVM branches (87.27%) and 4,467/5,136 complexity points (86.97%), with 100% on
all six native metrics. The Compact build on API22 covers 5,058/5,903 JVM
branches (85.69%) and 4,395/5,135 complexity points (85.59%). Its native
functions and instantiations reached 100%, with 904/912 branches, 1,748/1,751
lines, 170/171 MCDC conditions, and 1,496/1,500 regions. The Compact numbers
are for API22 alone. Compare them with the earlier combined checkpoint after
the matching API28 replay. Reports are in `build/coverage-4016cbd-deat-api36`
and `build/coverage-4016cbd-compat-deat-api22`.

Both matching DE/AT API28 replays of `4016cbd` passed 450 Android tests,
21 native UBSan tests, and all 15 runtime checks, with VPN and offline
diagnostics. The merge validated the frozen APKs, classes, native binaries,
sources, and auxiliary inputs. All six native metrics reached 100% in
both combined reports.

- Normal (API28 and API36) covered 82,680/86,301 JVM instructions,
  5,180/5,905 branches, 8,359/8,518 lines, 4,491/5,136 complexity points
  (87.44%), 2,279/2,377 methods, and 314/317 classes.
- Compact (API22 and API28) covered 82,241/86,279 JVM instructions,
  5,138/5,903 branches, 8,319/8,518 lines, 4,460/5,135 complexity points
  (86.85%), 2,268/2,377 methods, and 310/317 classes.

The combined reports are under `build/coverage-4016cbd-deat-api28/replay/deat/merged`
and `build/coverage-4016cbd-compat-deat-api28/replay/compat-deat/merged`.

The standard Normal API28 replay of the sealed `4016cbd` build passed 450
Android tests, 21 native UBSan tests, 15 runtime checks, and VPN and offline
diagnostics. Its API28-only report under
`build/coverage-4016cbd-normal-api28/replay/normal/merged` covers
83,649/87,138 JVM instructions, 5,204/5,983 branches (86.98%),
8,351/8,554 lines, 4,507/5,171 complexity points (87.16%), 2,291/2,377
methods, and 311/317 classes. All six native metrics reached 100%.
The original API36 run was interrupted by an emulator System UI ANR
and contributes no execution data to this report.

The standard Normal `d2af948` run on API36 passed 453 Android tests,
21 native UBSan tests, all 15 runtime checks, and the VPN and offline
diagnostics. Its API36-only report covers 84,229/87,258 JVM instructions,
5,247/5,983 branches (87.70%), 8,401/8,559 lines, 4,543/5,177 complexity
points (87.75%), 2,308/2,383 methods, and 316/318 classes. All six native
metrics reached 100%. The sealed report is under
`coverage-d2af948-normals-api36/run/normal` in the coverage workspace.

The matching standard Normal `d2af948` replay on API28 passed 453 Android
tests, 21 native UBSan tests, all 15 runtime checks, and VPN and offline
diagnostics. The merge of API28 and API36 verified the frozen APKs, classes,
native binary, and source inputs. The combined report covers 84,315/87,258
JVM instructions, 5,274/5,983 branches (88.15%), 8,409/8,559 lines,
4,568/5,177 complexity points (88.24%), 2,309/2,383 methods, and 316/318
classes. All six native metrics reached 100%. The report is under
`coverage-d2af948-normal-api28-stable-ui-rerun/replay/normal/merged` in the
coverage workspace.

The standard Compact `d2af948` build on API22 passed all 453 Android tests,
21 native UBSan tests, and all 15 required runtime checks. Its API22-only
report covers 83,309/87,236 JVM instructions, 5,153/5,981 branches (86.16%),
8,316/8,559 lines, 4,472/5,176 complexity points, 2,289/2,383 methods, and
312/318 classes. Native functions and instantiations reached 100%, with
904/912 branches, 1,748/1,751 lines, 170/171 MC/DC conditions, and 1,496/1,500
regions. The sealed report is under
`coverage-d2af948-compacts-api22-clean-git/run/compat` in the coverage
workspace. The API28 replay must use the same archived inputs before its
results can be combined with this checkpoint.

The eight Compact API22 native branch gaps are in the platform audio decoder
factory and the AAudio output MMAP check. Both files reached full native
coverage in the earlier `96d3de0` report combining Compact API22 and API28,
and the native source tree is identical across those revisions. The compiled
inputs are tracked separately for each revision.

The JVM report now omits the Android-generated `BuildConfig` class and the
Hilt-generated `AirPlayApp_ComponentTreeDeps` class, matching the documented
production-class scope. Both classes remain in the archived class inventory
and its fingerprint. The Normal API28/API36 report was regenerated from the
same two sealed inputs under `coverage-d2af948-normal-api28-api36-owned-classes`.
A class-by-class comparison verified that these were the only two classes
removed from the report and every remaining counter was identical. All 316
production classes were already covered before the correction. JVM branch
coverage remains 5,274/5,983 (88.15%) and the six native metrics remain at 100%.

The matching standard Compact `d2af948` replay on API28 passed 453 Android
tests, 21 native UBSan tests, all 15 runtime checks, and VPN and offline
diagnostics. The API22/API28 merge used the same frozen APKs, classes, native
binary, and sources. The combined report covers 83,904/87,226 JVM instructions,
5,233/5,981 branches (87.49%), 8,374/8,556 lines, 4,537/5,173 complexity
points (87.71%), 2,299/2,380 methods, and 312/316 production classes. All six
native metrics reached 100%, including the eight branches missing on API22
alone. The report is under
`coverage-d2af948-compat-api28-replay/replay/compat/merged` in the coverage
workspace.

The Compact DE/AT `85d297d` build passed all 464 Android tests, 21 native
UBSan tests, and all 15 required runtime checks on API22. Its sealed report is
under `coverage-85d297d-compat-deat-api22/run/compat-deat` in the coverage
workspace. It covers 82,037/86,708 JVM instructions, 5,084/5,921 branches
(85.86%), 8,300/8,562 lines, 4,427/5,153 complexity points (85.91%),
2,274/2,386 methods, and 312/317 classes. Native functions and instantiations
reached 100%, with 904/912 branches, 1,748/1,751 lines, 170/171 MC/DC conditions,
and 1,496/1,500 regions. The API28 replay uses the same compiled inputs.

The Compact DE/AT API28 replay passed the same 464 Android tests and 21 native
UBSan tests, all 15 required checks, and VPN and offline diagnostics. The
snapshot verifier accepted both API22 and API28 with matching compiled inputs.
The merged report covers 82,719/86,708 JVM instructions, 5,163/5,921 branches
(87.20%), 8,362/8,562 lines, 4,491/5,153 complexity points (87.15%),
2,285/2,386 methods, and 312/317 classes. All six native metrics reached 100%,
including the eight branches and one MC/DC condition missing on API22 alone.
The combined report is under
`coverage-85d297d-compat-deat-api28-replay/replay/compat-deat/merged` in the
coverage workspace.

The Normal DE/AT `539e4c7` build passed all 472 Android tests, 21 native UBSan
tests, and 15 required checks on API28, including VPN and offline diagnostics.
The snapshot verifier accepted the archive under
`coverage-539e4c7-deat-api28/run/deat`. This API28 report covers
82,745/86,863 JVM instructions, 5,156/5,935 branches (86.87%), 8,363/8,576 lines,
4,486/5,163 complexity points (86.89%), 2,287/2,389 methods, and 312/317
classes. All six measured native counters reached 100%. The API36 replay uses
the same compiled inputs to measure platform paths added after API28.

The standard Compact `ad9174b` replay on API36 passed 473 Android tests,
21 native UBSan tests, all 15 required runtime checks, and VPN and offline
diagnostics. All 317 measured JVM classes ran. The API36 report covers
84,679/87,678 JVM instructions, 5,292/6,011 branches (88.04%),
8,455/8,612 lines, 4,584/5,197 complexity points, and 2,322/2,389 methods.
Native functions, instantiations, and MC/DC reached 100%, with 909/912
branches, 1,748/1,751 lines, and 1,496/1,500 regions. The verified report is
under `coverage-ad9174b-compat-api36-replay-calibrated/replay/compat/merged`
in the coverage workspace. The API22 replay uses the same archived inputs.

The standard Compact `ad9174b` replay on API22 passed the same 473 Android
tests, 21 native UBSan tests, and 15 required runtime checks. The combined
API22/API36 report verified the same archived APKs, classes, sources, native
library, and compiled test inputs. Its JVM counters are 84,908/87,678
instructions, 5,336/6,011 branches (88.77%), 8,477/8,612 lines,
4,621/5,197 complexity points (88.92%), 2,323/2,389 methods, and 317/317
classes. All six native metrics reached 100%, including 912/912 branches
and 171/171 MC/DC conditions. The combined report is under
`coverage-ad9174b-compat-api22-replay-known-image/replay/compat/merged`
in the coverage workspace.

The Normal DE/AT `7894941` replay on API36 passed all 475 Android tests,
21 native UBSan tests, all 15 required runtime checks, and VPN and offline
diagnostics. The JVM report covers 83,181/86,872 instructions,
5,200/5,935 branches (87.62%), 8,408/8,577 lines, 4,520/5,164 complexity
points (87.53%), 2,299/2,390 methods, and 316/317 classes. The only JVM
class not run was `MainViewModel.Recording`, which is still compiled into
the edition with recording disabled. All six native metrics reached 100%.
The verified report is under
`coverage-7894941-deat-api36-replay-clean/replay/deat/merged` in the coverage
workspace. A matching API28 replay uses the same archived inputs.

The Normal DE/AT `0008740` build passed 487 Android tests, 21 native UBSan
tests, all 15 required runtime checks, and the VPN and offline diagnostics
on API28. Its JVM counters are 83,126/87,109 instructions, 5,200/5,961
branches (87.23%), 8,386/8,598 lines, 4,521/5,185 complexity points
(87.19%), 2,298/2,398 methods, and 312/317 classes. All six native metrics
reached 100%. The sealed report is under
`coverage-0008740-deat-api28-same-volume/run/deat` in the coverage workspace.
The previous API36 result used a different APK. A replay of this archive is
needed for a combined report.

The Normal Geral API25 run passed 488 Android tests, 21 native UBSan tests,
all 15 required runtime checks, and the VPN and offline diagnostics. Its
verified archive is under
`coverage-normal-api25-current-relay-closure/run/normal` in the coverage
workspace. The JVM counters are 84,345/87,946 instructions, 5,264/6,039
branches (87.17%), 8,397/8,634 lines, 4,569/5,220 complexity points
(87.53%), 2,316/2,398 methods, and 313/317 classes. Native branches reached
907/908 and MC/DC reached 170/171. Native functions, instantiations, lines,
and regions reached 100%. The matching API36 replay uses this archive to
measure paths available on newer Android versions.

The matching Normal Geral API36 replay passed the same 488 Android tests,
21 native UBSan tests, 15 required runtime checks, and VPN and offline
diagnostics. The combined API25/API36 report validated identical archived
APKs, classes, sources, and native inputs. It covers 85,243/87,946 JVM
instructions, 5,370/6,039 branches (88.92%), 8,497/8,634 lines,
4,651/5,220 complexity points (89.10%), 2,333/2,398 methods, and 317/317
classes. API36 exercised the AAudio MMAP condition missing from API25.
All six combined native metrics reached 100%, including 908/908 branches
and 171/171 MC/DC conditions. The report is under
`coverage-normal-api36-current-relay-closure-replay/replay/normal/merged`
in the coverage workspace.

The matching Normal DE/AT `0008740` replay on API36 passed the same 487
Android tests, 21 native UBSan tests, and 15 required runtime checks, plus
the VPN and offline diagnostics. The combined API28/API36 report validated
the archived APKs, classes, source fingerprints, and native inputs. Its JVM
counters are 83,660/87,109 instructions, 5,267/5,961 branches (88.36%),
8,438/8,598 lines, 4,573/5,185 complexity points (88.20%), 2,309/2,398
methods, and 316/317 classes. All six native metrics reached 100%, including
908/908 branches and 171/171 MC/DC conditions. The combined report is under
`coverage-0008740-deat-api36-replay-stable-window/replay/deat/merged` in the
coverage workspace.

The Normal DE/AT `0008740` API37 replay used the same archived inputs with
the emulator's `HardwareDecoder` feature disabled. The default goldfish
H.264 decoder failed when queuing input on this system image. With software
decoding, all 487 Android tests and 21 native UBSan tests passed, along with
all 18 required runtime checks and VPN and offline diagnostics. The three
local-network permission checks cover receiver recovery, requesting again
after denial, and returning from Android Settings.

The combined API28/API36/API37 report validates all three snapshots. Its JVM
counters are 83,760/87,109 instructions, 5,291/5,961 branches (88.76%),
8,452/8,598 lines, 4,592/5,185 complexity points (88.56%), 2,312/2,398
methods, and 316/317 classes. All six native metrics reached 100%. The report
is under `coverage-0008740-deat-api28-api36-api37-combined/report` in the
coverage workspace.

The Compact DE/AT APK with SHA-256
`1254220cd5ece1c4c5bc27864ea7a1ae73ce47f30e3f9e02c006cc4ff9ff00f8`
passed 493 Android tests, 21 native UBSan tests, and all 15 required result
groups on API22. The snapshot passed validation for APKs, source and class
fingerprints, compiled native inputs, and runtime results.

The API22 JVM report covers 82,809/87,110 instructions (95.06%),
5,158/5,959 branches (86.56%), 8,371/8,606 lines (97.27%),
4,497/5,186 complexity points (86.71%), 2,299/2,400 methods (95.79%),
and 312/317 classes (98.42%). Compared with the earlier API22
`85d297d` report, branch coverage rose from 85.86% to 86.56% and
complexity coverage rose from 85.91% to 86.71%.

The API22 native report covers 203/203 functions, 205/205 instantiations,
1,748/1,751 lines, 1,496/1,500 regions, 904/912 branches, and 170/171 MC/DC
conditions. The verified report is under
`coverage-compat-deat-api22-media-contracts/run/compat-deat` in the coverage
workspace. Replays on APIs 25 and 37 use the same archived inputs to
exercise additional platform paths.

The API37 replay of the same Compact DE/AT inputs passed 493 Android tests,
21 native UBSan tests, all 18 required result groups, and the VPN and offline
diagnostics. It used the API37 emulator with `HardwareDecoder` disabled,
as in the Normal DE/AT replay. The merged report confirms both API22 and
API37 in its input manifest.

The combined JVM report covers 84,049/87,110 instructions (96.49%),
5,312/5,959 branches (89.14%), 8,499/8,606 lines (98.76%),
4,620/5,186 complexity points (89.09%), 2,323/2,400 methods (96.79%), and
316/317 classes (99.68%). All six native metrics reached 100%, including
912/912 branches and 171/171 MC/DC conditions. The verified combined report
is under `coverage-compat-deat-api37-media-contracts/replay/compat-deat/merged`
in the coverage workspace. The API25 replay supplies a separate check for
legacy default-network and VPN callbacks.

The refreshed Compact Geral API22 replay passed all 497 Android tests,
21 native UBSan tests, and all 15 required result groups. The test APK
includes the revised progress-bar measurement and playback speed panel
tests. The verified report is under
`coverage-compat-geral-api22-media-contracts/run-revised/compat/merged`
in the coverage workspace.

The API22 JVM report covers 84,460/87,947 instructions (96.04%),
5,250/6,037 branches (86.96%), 8,426/8,642 lines (97.50%),
4,566/5,221 complexity points (87.45%), 2,327/2,400 methods (96.96%),
and 313/317 classes (98.74%). The native report covers 203/203 functions,
205/205 instantiations, 1,748/1,751 lines, 1,496/1,500 regions,
904/912 branches, and 170/171 MC/DC conditions. These counters describe
API22 alone. A combined report requires a replay of the same sealed APKs
and mappings on a newer API.

The refreshed Compact DE/AT replay on API25 passed 498 Android tests,
21 native UBSan tests, all 15 required result groups, and the VPN and
offline diagnostics. The disposable API25 image required restarting
ADB with root privileges for the shell's Wi-Fi controls.

The API25 JVM report covers 83,200/87,110 instructions (95.51%),
5,196/5,959 branches (87.20%), 8,396/8,606 lines (97.56%),
4,533/5,186 complexity points (87.41%), 2,307/2,400 methods (96.13%),
and 313/317 classes (98.74%). Native coverage is 203/203 functions,
205/205 instantiations, 1,748/1,751 lines, 1,496/1,500 regions,
908/912 branches, and 170/171 MC/DC conditions. The verified report is
under `coverage-compat-deat-api25-current-media/report`. The revised test
APK is being replayed on APIs 22 and 37 with the same archived inputs
for a combined report.

The combined Compact DE/AT report uses three validated snapshots from
APIs 22, 25, and 37 with identical app and test APKs. Each replay passed
498 Android tests and 21 native UBSan tests. APIs 22 and 25 passed all 15
required result groups, and API37 passed all 18. VPN and offline diagnostics
passed on APIs 25 and 37.

Combined JVM coverage is 84,165/87,110 instructions (96.62%),
5,324/5,959 branches (89.34%), 8,509/8,606 lines (98.87%),
4,639/5,186 complexity points (89.45%), 2,330/2,400 methods (97.08%),
and 317/317 classes (100%). All six native counters reached 100%:
203 functions, 205 instantiations, 1,751 lines, 1,500 regions,
912 branches, and 171 MC/DC conditions. The verified report is under
`coverage-compat-deat-current-media-matrix/merged`.

The Compact DE/AT JVM mapping still includes Compose-generated methods for
the recording controls. In the archived classes, `javap -v` reports
`BuildConfig.RECORDING_ENABLED` and `VIDEO_DOWNLOAD_ENABLED` as false, and
`javap -p -c` shows a `ToolsScreenKt` method that loads the recording button
labels. JaCoCo counts both branches of that method on `ToolsScreen.kt:63`.
The restricted-edition UI test confirms the controls remain hidden, so the
Tools screen cannot exercise these branches in the regional edition.

The refreshed Normal Geral replay on API25 passed all 498 Android tests,
21 native UBSan tests, all 15 required result groups, and the VPN and offline
diagnostics. The replay used a disposable emulator with ADB restarted as root
for the offline Wi-Fi controls. Its test APK includes the synchronous download
retry contract and predates the focused settings and photo additions.

The single-API JVM report covers 84,731/87,969 instructions (96.32%),
5,289/6,039 branches (87.58%), 8,442/8,642 lines (97.69%),
4,596/5,222 complexity points (88.01%), 2,328/2,400 methods (97.00%),
and 313/317 classes (98.74%). Native coverage is complete for functions,
instantiations, lines, and regions. The remaining counters are 907/908
branches (99.89%) and 170/171 MC/DC conditions (99.42%). The verified report
is under `coverage-normal-current-api25/replay/normal/merged`. A newer API
replay of these same archived inputs is required for the combined report.
Both missing native outcomes on API25 come from `audio_output.h:168`.
The run exercised AAudio with a memory-mapped stream, but never returned
false from the AAudio memory-map check. The Compact DE/AT combined report
exercised both results at that location with its own archived app binary.

The combined Normal Geral report uses validated snapshots from APIs 25 and 37
with identical app and test APKs. Both replays passed 498 Android tests,
21 native UBSan tests, and the VPN and offline diagnostics. APIs 25 and 37
passed all 15 and 18 required result groups, respectively.

Combined JVM coverage is 85,565/87,969 instructions (97.27%),
5,398/6,039 branches (89.39%), 8,539/8,642 lines (98.81%),
4,683/5,222 complexity points (89.68%), 2,348/2,400 methods (97.83%),
and 317/317 classes (100%). All six native counters reached 100% with
908 branches, 203 functions, 205 instantiations, 1,745 lines, 171 MC/DC
conditions, and 1,494 regions. The report is under
`coverage-normal-api25-api37-serialized/merged`.

The focused Compact Geral API22 run passed three Android tests and the edition
policy check. Its app APK matches the archived full API22 replay byte for byte.
Comparing the JaCoCo probes against that replay found two newly exercised
branches in the TV welcome Start and Stop action (`MainScreen.kt:677`) and
three in USB discovery record-type selection (`UsbMdnsAdvertiser.kt:299`,
`:301`, and `:310`). The test APKs differ, so this diagnostic comparison is
outside the validated full-suite merge.

The combined Compact Geral report uses validated snapshots from APIs 22
and 37 with identical app and test APKs. Each replay passed 497 Android tests
and 21 native UBSan tests. API22 passed all 15 result groups. API37 passed
all 18, including the local network permission checks, and passed the
VPN and offline diagnostics.

Combined JVM coverage is 85,615/87,947 instructions (97.35%),
5,408/6,037 branches (89.58%), 8,546/8,642 lines (98.89%),
4,695/5,221 complexity points (89.93%), 2,351/2,400 methods (97.96%),
and 317/317 classes (100%). All six native counters reached 100% with
203 functions, 205 instantiations, 1,751 lines, 1,500 regions,
912 branches, and 171 MC/DC conditions. The verified report is under
`coverage-compat-geral-api37-serialized/merged`. Its test APK predates the
focused TV and USB tests.

The focused Compact Geral API22 run also passed the independent sender volume
contract and the advanced settings model-rebinding contract, with the edition
policy check. The JaCoCo class counters for `AirPlayService` and
`SettingsScreenKt` were already covered by the archived full API22 profile at
the points exercised by these two contracts. The assertions now verify both
volume commands and the preference writes after changing the settings model.

The subtitle import contract passed on API25 when the document was missing
and on API37 when the document provider returned no stream. In both cases
the previously imported caption file was preserved. The focused API37 APK
matched the archived Compact Geral app APK. Comparing its JaCoCo data against
the full API22 baseline raised `ExternalSubtitles` from 20/22 to 22/22
branches, from 157/164 to 164/164 instructions, and from 16/17 to 17/17 lines.
These counters describe the class-level comparison of the two profiles.

The Normal DE/AT build prepared with `--compile-only` replayed both corrected
contracts on API25. The Cast V2 shutdown probe reserved its own local port
before closing the listener, then verified connection refusal. The settings
contract brought the advanced switch back into view after each model change.
Both selected tests passed along with the edition policy check.

The refreshed Normal DE/AT replay passed all 503 Android tests and 21 native
UBSan tests on API25. All 15 required result groups and both network
diagnostics passed. The full run also passed the updated Cast V2 shutdown,
advanced settings rebinding, and TV resolution controls contracts.

The API25 JVM report covers 83,227/87,132 instructions (95.52%),
5,202/5,961 branches (87.27%), 8,396/8,606 lines (97.56%),
4,538/5,187 complexity points (87.49%), 2,308/2,400 methods (96.17%),
and 313/317 classes (98.74%). Native functions, instantiations, lines, and
regions reached 100%. Native branches reached 907/908 (99.89%), and MC/DC
reached 170/171 (99.42%). The verified report is under
`coverage-normal-deat-api25-rebinding-retry/replay/deat/merged`.

The combined Normal DE/AT report uses validated snapshots from APIs 25 and 37
with identical app and test APKs. Both replays passed 503 Android tests,
21 native UBSan tests, and the VPN and offline diagnostics. APIs 25 and 37
passed all 15 and 18 required result groups, respectively.

Combined JVM coverage is 84,075/87,132 instructions (96.49%),
5,316/5,961 branches (89.18%), 8,494/8,606 lines (98.70%),
4,629/5,187 complexity points (89.24%), 2,328/2,400 methods (97.00%),
and 317/317 classes (100%). All six native counters reached 100% with
908 branches, 203 functions, 205 instantiations, 1,745 lines, 171 MC/DC
conditions, and 1,494 regions. The report is under
`coverage-normal-deat-api25-api37-serialized/merged`.

## Compact replay and focused contracts

The full API22 replay under `coverage-compat-pipeline-and-publication-api22-api37`
ran all 505 Android tests. It recorded 504 passes and one failure, with zero
skips. The receiver did not close a rejected pairing within the test's socket
deadline. All 21 native UBSan tests passed. The Android failure prevented a
combined report. The subsequent run of all 13 relay contracts on API22 passed
under `focused-relay-rejected-pairing-api22`. The timeout assertion now captures
listener thread stacks if the failure recurs.

Both video-rendering and publication contracts passed on APIs 22 and 37. The
four receiver-reply contracts passed on API37. Diagnostic probe comparisons
against the matching Compact app and class files recorded two additional
covered branches in `VideoPipeline`, one in `CastV2Receiver`, and one in
`FCastReceiver`. These focused runs used a different test APK from the previous
paired Compact report, so the published coverage totals still come from the
previous validated pair.

The API22 offline diagnostic passed under `focused-legacy-offline-ethernet-api22`.
The harness disabled the emulator's retained virtual Ethernet link during the
check and restored it, the original radio states, and connectivity afterward.
On API22, pass `--legacy-offline` to `tools/replay_android_coverage.py` with a
test APK built from revision `332ef04` or later. Newer APIs retain the VPN and
offline diagnostics.

## Updated Compact Geral report

The paired replay under `coverage-compat-relay-isolated-api37-awake/merged`
uses matching app and test APKs and compiled mappings from APIs 22 and 37.
Both ran the same 507 Android tests without failures or skips, plus 21 native
UBSan tests. API22 ran the 13 relay contracts separately and matched both
execution lists against the full discovery list. API22 passed 15 required
result groups and the offline diagnostic. API37 passed 18 groups and the VPN
and offline diagnostics.

Combined JVM coverage is 85,640/87,947 instructions (97.38%), 5,422/6,037
branches (89.81%), 8,550/8,642 lines (98.94%), 4,710/5,221 complexity points
(90.21%), 2,352/2,400 methods (98.00%), and 317/317 classes (100%). The
previous validated Compact Geral pair covered 5,408 JVM branches. All six
native counters remain at 100% with 912 branches, 203 functions, 205
instantiations, 1,751 lines, 171 MC/DC conditions, and 1,500 regions.

## Updated Normal DE/AT report

The paired replay under `coverage-normal-deat-observer-api37-recovery/merged`
combines the saved API25 run and the completed API37 retry. Both used the same
app APK, test APK, and compiled mappings. Each passed the same 510 Android
tests without failures or skips and all 21 native UBSan tests. API25 passed 15
required result groups and API37 passed 18. Both passed the VPN and offline
diagnostics.

Combined JVM coverage is 84,162/87,132 instructions (96.59%), 5,331/5,961
branches (89.43%), 8,502/8,606 lines (98.79%), 4,642/5,187 complexity points
(89.49%), 2,328/2,400 methods (97.00%), and 317/317 classes (100%). The
previous validated pair covered 5,316 branches. The new report records seven
additional covered branches in `AirPlayVideoPlayer.kt`, three in `Tv.kt`,
two in `VideoPipeline.kt`, and one each in `CastV2Receiver.kt`,
`FCastReceiver.kt`, and `VideoDownloader.kt`.

All six native counters reached 100% with 908 branches, 203 functions, 205
instantiations, 1,745 lines, 171 MC/DC conditions, and 1,494 regions.

## GitHub Actions acceptance

The Android workflow has separate build, replay and per-edition acceptance
jobs. The `seal` job archives one instrumented APK/test APK and its compiled
JaCoCo/LLVM mappings per variant. The `emulator` jobs replay that frozen build,
preserve logs on failure, and export only verified runtime profiles and
manifests. Modern editions retain APIs 25, 28–37; compact editions run APIs
22, 25 and 37 so their minimum and newer platform paths are represented.

The `coverage` jobs reconstruct snapshots only from the matching sealed
build, verify required UI, native, Android and network results and their
fingerprints, and recalculate all twelve coverage counters from raw profiles.
They report successful replays even when another supported API fails, but
`acceptance.json` remains false unless every required API completed and the
merged JVM and native metrics are exactly 100%. No per-API percentages are
averaged. A failed or absent runtime artifact cannot contribute to acceptance.

The API37 CI emulator uses its supported software H.264 decoder, matching the
validated historical replay configuration. Android animations retain their
usual scale during instrumentation; the runner still stabilizes only the
API28 shell UI checks when needed. These are emulator configurations, not
changes to the production receiver or a reduction in playback assertions.

The first sealed CI run (#747, commit `c291bbf`) passed its APK/lint job,
but its Compact seal stopped in Gradle configuration because the pinned
Kotlin 2.4.21 plugin could not be resolved. The downloaded failure log
contains the missing plugin marker, before application compilation. The
coverage build now retries only that diagnostic twice, with 10s and 30s
backoff, refreshes dependency resolution on those retries, and preserves the
previous attempt logs. A compiler, lint or test-task failure is not retried.
An unresolved plugin after three attempts remains a failure. The JVM setup
steps in this workflow share the Gradle dependency cache seeded by the APK
job; no test, API or metric is omitted. The 70 Python automation checks
passed locally, including the five new retry regressions. Android runtime
results and coverage for these changes are still pending.

### 2026-12-26 Android CI failure triage

[Run #747](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51948342935)
is evidence for `c291bbf`, not for the newer contracts. At this checkpoint
the normal API25 and API29 replays succeeded, including their required
network diagnostics. APK/lint and three of the four sealed jobs passed;
the compat seal failure remains covered by the Gradle retry fix above.
The first completed failing normal replays recorded:

| API | Android tests | Failed | Failure evidence |
|---|---:|---:|---|
| 30 | 515 | 3 | emulator-normal-api-30 |
| 31 | 515 | 8 | emulator-normal-api-31 |
| 32 | 515 | 26 | emulator-normal-api-32 |
| 36 | 515 | 1 | emulator-normal-api-36 |
| 37 | 515 | 2 | emulator-normal-api-37 |

The API30/31/32 logs showed clipped relay fields and failures to navigate
settings. The touch relay tests now locate each editor by its label, retain
exact field/focus/IME/validation checks, and scroll in both directions.
Finishing a touch setting releases the editor focus; the rebinding test
requires this before proceeding. API31/32 also threw `NoSuchMethodError`
for the PiP aspect getter, which is public from API33. The test checks
the actual builder input on Android 12 and still requires a real pinned
activity and the original playback session. API31/32 emulator logs showed
lost ColorBuffers and stale or black frames; the workflow switches those
images to software ANGLE while retaining the real decoded-pixel checks.

API36's Cast V2 close probe is addressed by the distinct reserved source
port in `e87f8b0`. API37 exhibited a similar DLNA close probe problem
(connection reset instead of refusal). The DLNA test now reserves a
distinct source port before shutdown and requires a refused connection
after an attempted restart, as well as no queued load or volume change.
The TV Relay test now requires the prior dialog window to disappear
and the main control's window to be active and focused before sending
remote OK again; it verifies all three accepted values after canceling
a draft, not just the address.

The 70 Python coverage automation tests passed locally; the workflow
YAML parses and the Git diff has no whitespace errors. The local worker
does not have an Android SDK/emulator. All Kotlin changes and ANGLE
configuration require a fresh complete CI run. No new coverage percentage
has been certified, and the per-edition twelve-metric 100% acceptance
threshold remains unchanged.

### Further verification and Cast V2 lifecycle contracts

Run #747 subsequently completed the normal API33, API34 and API35
replays successfully, bringing the verified normal API subset to
25, 29, 33, 34 and 35 for that historical revision. The checksum-verified
`buzin-cast-checks` artifact (17912418146) contains the receiver-core
JaCoCo XML: 1,533/1,533 instructions, 97/97 branches, 146/146 lines,
122/122 complexity points, 85/85 methods and 21/21 classes. This is
100% for the independent JVM core, not for the full Android app.
The APK/lint job passed both JVM modules' Gradle checks; its earlier
artifact did not include the DLNA domain JaCoCo XML, so the workflow
now explicitly generates and uploads both module reports and results.

Three new Android contracts exercise the Cast V2 listener with real TLS
clients: rejection of a competing client outside the admission cooldown
and subsequent reconnection; release of the bound listener when identity
storage fails during startup, including refusal after attempted restart;
and the scheduled watchdog closing an overdue client without closing
the listener. The watchdog test models a stale write timestamp and
requires actual socket closure, worker exit and successful replacement
client, rather than depending on platform-specific TCP buffer sizes.
Idempotent startup is also checked against the actual listening port.
No production receiver code or acceptance threshold is changed.

The per-edition CI summary now publishes exact JVM and native counters,
the verified API subset and missing API list. A partial report whose
counters happen to reach 100% is explicitly not certified; neither a
missing report nor rounded-up percentages can indicate acceptance.
All 73 local coverage automation regressions passed, including three
summary-specific cases. The Android contracts await fresh CI execution;
their coverage gain remains unmeasured.

### Probe-based triage of the verified normal API subset

The five completed normal runtime artifacts for APIs 25, 29, 33, 34 and
35 and the normal seal from run #747 were downloaded and individually
SHA-256 checked. The existing sealed-evidence validator restored and
matched all five snapshots, including the required test transcripts and
network diagnostics. Across 80 Android execution profiles, the raw
JaCoCo probe data was OR-merged by class ID and probe count. The archived
class binaries matched 453 executed class IDs, with zero name/ID
mismatches. This is a diagnostic subset of `c291bbf`: probe counts
include compiler-generated paths that the official JaCoCo report may
filter, and are **not** instruction, line or branch coverage percentages.

| Class | Unhit / recorded probes |
|---|---:|
| MainScreenKt | 438/3796 |
| SettingsScreenKt | 385/2845 |
| VideoControlsKt | 150/1078 |
| MirrorRelay | 121/356 |
| ControlServer | 65/333 |

The new MirrorRelay contracts exercise real idle accept polling followed
by a wrong-key rejection and a correct authenticated peer; stopping an
authenticated receiver with exactly one end callback; replacing a
listener during pairing without a stale worker overwriting the new
session; and reconnecting after an authenticated TCP transport is reset.

Inspection of ControlServer also identified two concrete lifecycle and
framing defects. Accepted sockets queued behind the four HTTP workers
were not explicitly closed when shutdown discarded their tasks, and
an incomplete request body could still reach the SOAP router even when
its declared HTTP length was larger. The server now tracks and closes
all accepted sockets, including queue rejection and concurrent stop,
rejects invalid Content-Length values and rejects premature body EOF
before dispatch, preserving the SOAP Invalid Args fault for control
requests. A real-socket contract fills the 32-slot queue, verifies excess
client rejection and closes all clients on stop. A second sends complete
SOAP XML with a deliberately incomplete HTTP length, verifies that no
playback action happened, then verifies the identical correctly framed
request succeeds. Existing framing cases now also check malformed and
overflowed length headers.

All 73 local coverage-automation checks passed again. The six new
Android contracts and the ControlServer production corrections are
awaiting the next sealed CI matrix; the historical probe data cannot
certify their coverage or their execution.

### Reconstructed official historical coverage (normal)

[Diagnostic run](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51958017547)
completed successfully after explicitly initializing the Android SDK on the
hosted runner. Both the full matrix coverage job and the standalone diagnostic
now initialize the SDK before invoking sdkmanager. The diagnostic artifact
17916097104 was downloaded and matched SHA-256
`50ecafa0c659517f92a5a91182cc1cf228ae17abfdf06f678da6638d7adbbd72`.
It contains the actual JaCoCo XML, LLVM coverage JSON, exact counters and
strict acceptance result for source commit `c291bbfa1ee8f71f02eda0e5865d406580259592`
from run #747, normal APIs 25, 29, 33, 34 and 35. **This is not coverage
certification for the current main commit.**

| JVM counter | Covered / total | Percent |
|---|---:|---:|
| Instructions | 85721 / 88033 | 97.3737% |
| Branches | 5427 / 6041 | 89.8361% |
| Lines | 8542 / 8648 | 98.7743% |
| Complexity | 4712 / 5225 | 90.1818% |
| Methods | 2348 / 2402 | 97.7519% |
| Classes | 317 / 317 | 100% |

| Native counter | Covered / total | Percent |
|---|---:|---:|
| Branches | 908 / 908 | 100% |
| Functions | 203 / 203 | 100% |
| Instantiations | 205 / 205 | 100% |
| Lines | 1745 / 1745 | 100% |
| MC/DC | 171 / 171 | 100% |
| Regions | 1494 / 1494 | 100% |

The strict gate returned 1: five of eleven required APIs contributed and the
JVM counters contain misses. The source run has since passed API28 normal
and API25 DE/AT; these newer artifacts were not included in the diagnostic.
API30 DE/AT failed two relay-touch tests with the same clipping/locator
symptoms described above; the 515-test transcript was checksum-verified
and the existing fixes await validation on the latest full matrix.

Largest missed instruction counts in the actual report:

| Source file | Missed instructions | Missed branches | Missed lines |
|---|---:|---:|---:|
| MirrorRelay.kt | 365 | 41 | 4 |
| MainScreen.kt | 220 | 83 | 7 |
| CastV2Receiver.kt | 213 | 32 | 11 |
| AirPlayService.kt | 184 | 67 | 14 |
| ControlServer.kt | 181 | 22 | 6 |
| FCastReceiver.kt | 170 | 24 | 3 |
| MainActivity.kt | 152 | 32 | 14 |
| VideoRenderer.kt | 95 | 14 | 17 |
| SettingsScreen.kt | 19 | 96 | 0 |

Some of these protocol gaps are the subject of the newer tests above;
API37 network permission and API22 compatibility paths require their
specific emulator evidence. The official target remains all twelve
metrics for each of four editions with all 28 API replays for the same
commit, without synthetic coverage or exclusions to hide implementation.

The audio mini-player contract exercises a real Media3 silence playlist:
next/previous, play/pause, opening the row separately from its nested
buttons and disabled navigation with no media. The shared audio-session
contract now also checks that a connection-reset notification emits its
exact diagnostic and preserves session ownership before the corresponding
disconnect. Both are unverified against Android until the new CI run.
All 78 Python coverage-tool regressions passed locally.

### Multi-edition historical diagnostic and decoder / FCast fault contracts

[Diagnostic run 51959152831](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51959152831)
planned and reconstructed both editions with matching historical runtime
evidence. The plan uses one scan of trusted main-push runs and selects a
matching sealed build per edition independently; an edition without
unexpired runtime evidence is explicitly listed as unavailable. The
normal and DE/AT jobs both completed successfully, and their artifacts
were downloaded and verified against the GitHub-provided SHA-256:

| Edition | Artifact ID | SHA-256 | Verified source APIs |
|---|---:|---|---|
| normal | 17916457299 | `d1df8bccb6cb2530411966bb2ea5d57b7d0e9de625d84a5ba1fa91b2b282899f` | 25, 28, 29, 33, 34, 35 |
| deat | 17916805795 | `c0ab77c6516aec9717aac20d20f73c37b1a6e0a056de63dc4765fb2142131582` | 25, 28 |

Both use the historical source run #747 and commit
`c291bbfa1ee8f71f02eda0e5865d406580259592`. The strict gate remains failed
for both editions because of missing APIs and uncovered JVM counters.
The compatible editions were unavailable at selection, not certified.
The new planner also verifies that each reconstructed report includes
all APIs recorded at selection; newer successful APIs may be included,
but disappearing planned evidence fails validation.

| JVM counter | Normal covered / total (%) | DE/AT covered / total (%) |
|---|---:|---:|
| Instructions | 85753 / 88033 (97.4101%) | 83644 / 87196 (95.9264%) |
| Branches | 5428 / 6041 (89.8527%) | 5264 / 5963 (88.2777%) |
| Lines | 8542 / 8648 (98.7743%) | 8443 / 8612 (98.0376%) |
| Complexity | 4713 / 5225 (90.2010%) | 4589 / 5190 (88.4200%) |
| Methods | 2348 / 2402 (97.7519%) | 2313 / 2402 (96.2948%) |
| Classes | 317 / 317 (100%) | 313 / 317 (98.7382%) |

All six native counters are identical and exact 100% in these historical
normal and DE/AT reports: branches 908/908, functions 203/203,
instantiations 205/205, lines 1745/1745, MC/DC 171/171, regions 1494/1494.
They do not establish coverage for the newer main commit. The four
unexecuted DE/AT classes belong to MainActivity's API31+ PiP lifecycle;
the available API25/28 evidence cannot exercise that platform path.
The checksum-verified DE/AT API31 failure transcript contains the same
eight PiP getter, settings focus and rendered-color failures as the
earlier normal API31 transcript, already addressed by changes awaiting
a fresh replay, not by lowering the test assertions.

The new FCast contracts gate its actual single-threaded error/status
writer to model an overdue write and exactly sixteen pending errors.
They require the real main-handler watchdog to close its socket and
worker, the seventeenth error to close only the overloaded peer, queued
errors to drain, and a replacement client to negotiate normally on the
same listener. They use actual TCP transport and the real production
queue; no timing assumption about OS socket-buffer capacities is needed.
The disconnect helper accepts a real EOF/reset and retains both a
total deadline and a strict byte bound.

VideoRenderer previously called stop and release inside one try block:
a failing stop skipped release. The cleanup boundary now attempts
release independently, with a deterministic fault contract exercising
success and both exceptional operations. Another contract models a
stale codec inventory entry using a real Android audio-only MediaCodec
that cannot configure AVC, checks the safe 1080p capability fallback,
then requires a real software decoder to accept a keyframe and be
released by stop. The existing real pixel-rendering contracts remain
unchanged. These Android changes require CI execution.
All 81 local coverage-automation regressions passed, and both
reconstructed historical reports independently passed the new validator.

### Historical evidence pagination

The historical diagnostic planner now follows the filtered GitHub
workflow-run listing up to the API's 1,000-result limit, and paginates
artifact listings for an eligible source run. This prevents concurrent
main-branch work from hiding usable seven-day evidence behind the first
50 runs or the first 100 artifacts. The first matching trusted source
for each edition is still selected independently; sources are never
mixed within an edition. Exact API evidence and coverage gates remain
unchanged, and an unavailable edition is not considered accepted.

At this checkpoint the historical run #747 also shows successful DE/AT
emulator jobs on APIs 29, 33, 34, 35, 36 and 37 in addition to 25 and 28.
The newer partial DE/AT measurement must be reconstructed and validated
before publishing updated JVM/native coverage numbers. The six normal
APIs remain verified historical evidence. The current full CI still
requires a fresh single-commit four-edition result. All 87 local
automation tests pass, including the two new pagination regressions.

### Verified eight-API DE/AT report and single-artifact reconstruction

The historical diagnostic [run 51963668355](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51963668355)
successfully reconstructed normal and DE/AT evidence from source run
51948342935 (`c291bbfa1ee8f71f02eda0e5865d406580259592`).
The DE/AT artifact 17917758346 was downloaded and independently
verified against SHA-256
`f6380a68024008c684fa72474fcb6976540424993a071dd908f127c2e68c0c1d`.
The diagnostic validator checked both raw measurement maps, the exact
counters, and all eight restored APIs (25, 28, 29, 33, 34, 35, 36, 37).
APIs 30, 31 and 32 remain missing; the strict gate returned failure.

| JVM metric | Covered / total | Historical DE/AT coverage |
|---|---:|---:|
| Instructions | 84322 / 87196 | 96.7040% |
| Branches | 5361 / 5963 | 89.9044% |
| Lines | 8512 / 8612 | 98.8388% |
| Complexity | 4670 / 5190 | 89.9807% |
| Methods | 2330 / 2402 | 97.0025% |
| Classes | 317 / 317 | 100.0000% |

All six native counters are exact 100%: branches 908/908, functions
203/203, instantiations 205/205, lines 1745/1745, MC/DC 171/171,
regions 1494/1494. This is a historical source measurement, not new
main acceptance.

The same diagnostic's compat-DE/AT job downloaded its one runtime
artifact successfully but the download action extracted it into the
evidence root, rather than a named per-API subdirectory. The merge
therefore incorrectly found zero replays, and the diagnostic job
failed with a missing report. Both the current full matrix merge
and the historical workflow now normalize the flat single-artifact
layout using its manifest edition and known API. Mixed layouts,
unknown flat files and incorrect edition/API identities fail; the
existing full sealed-build and runtime validators remain mandatory.

The actual compat-DE/AT seal 17912983552 (SHA-256
`9901ac126556863627cebab5bdd1e52a6894780868f961ba1188cfd7bb974772`)
and runtime artifact 17917387618 (SHA-256
`760479f4f75bf4a690015f14dcc491e5c97040512aee8f0ea0f2f3bbc83cd5e9`)
were independently downloaded and verified. Normalization preserved
all 35 runtime file hashes; restore and validate successfully matched
the sealed APK, test APK, class/native/source identities and required
runtime/network evidence for API25. The local worker cannot reconstruct
the actual percentage without the Android reporting toolchain, so the
hosted diagnostic must still produce the coverage maps. The 90 local
coverage automation tests passed, including three new normalization
regressions that preserve mandatory API and identity checks.

### Verified compat-DE/AT single-API diagnostic and native gaps

The [historical reconstruction 51964563346](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51964563346)
successfully rebuilt the normal, DE/AT and compat-DE/AT reports after
normalization of the flat single-runtime-artifact layout. The source
remains run 51948342935, commit
`c291bbfa1ee8f71f02eda0e5865d406580259592`. The compat-DE/AT report
artifact 17918556583 was downloaded and independently verified against
SHA-256 `be794c031b1ae7cda90949d706213f79af05ae6fce78c7ba05563648081cdb97`.
The diagnostic validator matched both raw measurement maps and their
exact counters; its strict gate returned failure. Only API25 is
certified in this historical report (API22 and API37 are still missing).

| JVM metric | Covered / total | Coverage |
|---|---:|---:|
| Instructions | 83428 / 87174 | 95.7028% |
| Branches | 5227 / 5961 | 87.6866% |
| Lines | 8413 / 8612 | 97.6893% |
| Complexity | 4561 / 5189 | 87.8975% |
| Methods | 2310 / 2402 | 96.1699% |
| Classes | 313 / 317 | 98.7382% |

| Native metric | Covered / total | Coverage |
|---|---:|---:|
| Branches | 908 / 912 | 99.5614% |
| Functions | 203 / 203 | 100.0000% |
| Instantiations | 205 / 205 | 100.0000% |
| Lines | 1748 / 1751 | 99.8287% |
| MC/DC | 170 / 171 | 99.4152% |
| Regions | 1496 / 1500 | 99.7333% |

Three uncovered native branch outcomes belong to the compat-only
Lollipop policy in `audio_decoder.h`: the real API level below 23, and
both ALAC/AAC outcomes of the inner policy. The preferred decoder
contract now also requires automatic ALAC selection on the actual API22
runtime to allocate and release real FFmpeg state without attempting
a platform ALAC codec. The existing exact PCM contract remains intact.
No simulated Android version is used.

The remaining native branch and MC/DC outcome is AAudio with MMAP
disabled in `audio_output.h`. The scoped Oboe diagnostic fixture now
independently supplies both MMAP states, including power-saving and
low-latency modes. Its existing contract checks the complete ordered
backend log sequence and still verifies stream closure and cached
underruns. The production audio logic is unchanged. New native
execution and measurement are required before claiming coverage.

The source compat-DE/AT API37 failure artifact 17917972696 was also
verified against SHA-256
`7b5ea9e27edc156f343dcbd3d8183cbb9b9ef5f78e99637703a3616e136036f4`.
It records 23 failures among 515 instrumentation tests: seven brand
launch, eleven gesture, three log-screen and two MainActivity lifecycle
contracts. Missing accessibility roots and targeted input rejection
suggest a foreground-window problem, but the final screenshot only
shows the launcher and the retained logs do not prove the cause.
UI timeouts in those contracts now record live window ownership, type,
title and focus before activity teardown; diagnostic exceptions cannot
replace the original assertion. No assertion or required API is relaxed.

### Compatible normal edition build recovered

The [four-edition matrix 51963845927](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51963845927)
for `40ab48f5a6d2baf753312e28d4802b2eda9c6581` successfully
completed its previously failing `seal (compat)` job. The compiled
artifact 17918724342 was downloaded, with SHA-256
`8fbe0e0b7f3708e4371c53e10cec9e82e3530a9900f66779e31a4edb5241404c`
independently verified. The actual `ci_coverage.py locate --variant
compat` validator confirmed the original APK and instrumentation APK,
class/native/source fingerprints, unit-test data and frozen native
executable in the compiled-only snapshot
`compat/raw/d11d2988f2834502aad0615ba16b9ec5`.

The APK SHA-256 is
`3d380b595053cfb3e4458a198fa9b6e1de4ff39c94308d38024ee655c982c429`,
and its instrumentation APK SHA-256 is
`a9fe721bbc1eecb1daa584992939afb4109261e9355ffc4514d9d2b6e9ad3a20`.
This establishes build and measurement-input integrity, not an Android
runtime pass or a coverage percentage. All three required compat
replays (22, 25, 37) and all twelve counters remain mandatory.

## API22 replay preflight — 2026-12-26

The API22 compat job in run 51963845927 (job 160672504450) booted the
emulator and reported that adbd was already root, then exited in
`ci_replay_android.sh`, before installation or replay. The previous preflight
required the output of `id -u` to equal 0, which is not portable to old
Android toolbox implementations. The revised preflight uses the ordinary
`id` command and requires a leading UID of exactly zero, independent of
group membership or adb's root message, with bounded reconnect checks.
It explicitly fails if a root shell cannot be confirmed. API22 still
requires `--legacy-offline`; no replay or network test is skipped.
The five new shell-preflight regressions exercise legacy/modern output,
reconnection, non-root and unavailable shells, and newer APIs that must
not request root. All **95/95** local automation checks pass. Fresh API22
CI execution is necessary to validate the suspected preflight cause.

## Complete Android instrumentation isolation — 2026-12-26

The DE/AT API28 replay artifact 17924121611 (SHA-256 independently
verified as `8a61f6ae7fe2635e626a0e90be8906cb4b170fa72885574381068200701bc444`)
retains the raw instrumentation transcript. The runner reached method 29,
`BrandLaunchContractTest.signalKeepsItsRingsWhenTheReceiverStops`, after
28 successful completions, and did not return within the 3,600-second
instrumentation deadline. The transcript does not establish where that
method blocked. The rest of the suite was not executed; it cannot count
as a passing replay or as complete coverage.

The complete coverage runner now discovers the exact compiled APK's test
class/method inventory, partitions whole classes deterministically into
bounded process groups, isolates window/receiver/codec-heavy classes,
and executes each discovered method exactly once. Every group must show
matching starts and successful completions, with no skips or duplicate
identities, and produce its own nonempty JVM and native profile. The
original whole-suite timeout still applies, with a 900-second individual
shard limit. Before each shard, the application and test processes are
stopped without clearing data or changing the installed APKs. A failed
shard retains its raw transcript and progress state, and later groups can
run within the original deadline for diagnostics. Any missing group,
failed method or missing profile prevents acceptance. Historical single
runner and API22 split transcripts remain readable; no API or required
metric is removed.

A separate verified API30 normal-edition failure artifact 17919514565
(SHA-256 `f0eceff5702e0f533e27f48a97c1db312fcb0fdb23467fd44fc40e7a57b6e508`)
shows a visible relay Cancel button and a disabled Connect button while
the form's port is 65536. Its touch-contract helper timed out waiting for
both controls AND the absence of an IME accessibility window. The helper
now checks actual visible application-owned control state first, dismissing
the IME when it blocks the required controls; all invalid/valid port,
normalization, cancellation and submission assertions remain mandatory.
The separate keyboard traversal contract retains its original checks.

All 102 local coverage-automation regressions passed, including exact
method identities, preserved historical layouts, failed shard retention,
and rejection of missing/empty raw profiles. These checks validate the
orchestration only; fresh hosted Android runtime results and all 48 exact
coverage counters are still required for acceptance.

## Verified live diagnostic: API22, API25 and API31 — 2026-12-26

The [targeted workflow 51980304390](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51980304390)
ran source `b8bb9f0b8dd82bd763d47d613be6c67083e4a60d`. Three completed
artifacts were downloaded and independently verified against their
published SHA-256 checksums. Their runner status codes show:

| Runtime | Successful / selected | Remaining failures | Artifact / SHA-256 |
|---|---:|---|---|
| API22 compat | 51 / 52 | One settings focus assertion | 17925370162 / `ae3da759dbb34080d48b3440a24306760699063c59ae29452d4965ef1388e305` |
| API25 normal | 155 / 156 | Same settings focus assertion | 17924358167 / `c02d6c3f37e1aba3e4cd1d6019b728884e951c1673a5412124bca2534ff32a47` |
| API31 normal | 31 / 42 | Ten video pixel assertions; one remote seek feedback assertion | 17924912486 / `1d3912b6ae517006ce674391076c7dce88b3441ffae1e8e4ad53cf361d3efcb6` |

API22 passed all 24 JNI contracts (ALAC, audio and output), all 26
decoder-selection contracts and the gesture contract. API25 passed
all 23 relay, all 23 selected receiver, and all eight selected video
pipeline contracts, including the real EGL producer. These are
successful runtime methods, not a complete replay or a metric
certificate. API31 ran the complete 19-test video class: nine passed,
ten observed black or stale colors, including decoded H.264 and the
actual EGL producer. The swangle backend did not resolve the failures.
Four of five selected MainActivity contracts passed; the failed remote
seek test observed +20s but did not observe -10s after the timeout.

Both old-API settings failures show the new receiver value saved and
the editor still focused after IME Done. The owned-window tap introduced
in the previous repair bypasses the system input dispatcher's normal
transition to touch mode. The touch-specific fixture now explicitly
enters and verifies Android touch mode before editing and restores the
original mode after testing. The original focus-release, model routing,
preference persistence and switch assertions are unchanged. The remote
seek test now dispatches both directions to the same owned player window,
requires each down event to be consumed, refreshes accessibility caches
on API29–33 as well as the newest APIs and records foreground-window
evidence on timeout. Both position and feedback assertions remain.

The new graphics contract verifies three distinct true-color frames
directly on the actual GPU framebuffer using glReadPixels, then verifies
the same colors in an ImageReader after each EGL swap, with no
SurfaceTexture or MediaCodec in the path. It records the GL vendor,
renderer, version and native EGL visual. The existing external texture
and decoded-video assertions are unchanged. This differential contract
will distinguish the EGL/readback path from the external-texture path;
it is not evidence of a graphics fix until executed.

Focused diagnostics now retain bounded logcat evidence per class, and
capture separate nonempty raw JVM/native profiles for **every** compat
class before its process is replaced, including failed classes if a
profile is available. Missing profiles block successful diagnostics;
failed transcripts remain failed even if the raw profiles exist.
Complete matrix failures also preserve the affected shard's logcat
before the next shard when the original deadline permits. Diagnostic
profiles are never merged into the sealed acceptance matrix. All
105 local coverage-automation tests passed; real Android execution
and all required metric counters remain outstanding.

### GPU/readback isolation and storage/listener failure contracts

The remaining API32 artifact from workflow 51980304390, 17925920419
(SHA-256 `32b296e7039b4a1dfc33eafe9b10f327bec1fcf493170e46957bfc506d85eb76`),
was independently verified. Its transcript has 20/42 successful methods:
nine video-pixel failures, two log-screen failures, four main-activity
failures and seven tools-screen failures. The logcat also records
OpenGLRenderer frames taking 39–48 seconds. API37 artifact 17925158290
(SHA-256 `55d65f865b102f61cb0674a1a964090911bf38f7f030d16395c0a27fb32e516b`)
has all 19 exact selected identities successfully executed.

The next workflow 51982147136 on `9de0d281022ddacce56d8705a9973623ca00a9b5`
produced three more checksum-verified artifacts:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 22 compat | 51/52 | 17925577847 / `c3b06cd739cf901af37e1a9f9f69d1ba5fe2a9b5d1dc71f5381dd9485f674228` |
| 25 normal | 156/157 | 17926520547 / `fad56cb8481339a2cb52b216bc3d930a5f62603aded452c89d86837fab5584fa` |
| 31 normal | 34/43 | 17925279256 / `e1460228c9e1f66d2c63139b8dff061e668a3814ea3564b658fb92909327367c` |

All six API22 classes now have individually captured nonempty raw JVM
and native profiles (each native profile is 47,776 bytes), including
the failed settings class. These are not sealed replay evidence. The API25
direct EGL window test passed; API31's same test reached ImageReader
comparison after a successful direct GPU readback for green, but received
magenta from an earlier frame. This failure reproduced without decoder
or external texture, establishing that the test's EGL-to-ImageReader
path itself is unreliable on that emulated graphics backend. It does
not prove that every production pipeline fault has been fixed. All 23
selected API31 non-video methods passed, including the remote seek
contract. The focused and complete matrices now try the current direct
SwiftShader backend with Vulkan disabled only on API31/32; the Android
Developer documentation lists both options as supported. No required
platform, method, graphics-pixel check or metric is removed.

On API25, Instrumentation.setInTouchMode did not propagate the requested
mode to the fixture. On API22 the mode assertion passed but the editor
remained focused. The phone-style settings contract now requires the
actual fixture window to own focus and a point inside its decor before
delivering a real shell-dispatched touchscreen tap through InputDispatcher.
It subsequently requires Android touch mode, editor focus, successful
IME Done, focus release, correct persistence and model rebinding. The
fixture still attempts to restore its original mode on teardown.

Historical JaCoCo artifact 17918229646 (SHA-256
`bd850b6d598638679f242cde3417f5913610eeca69a3793237eebe88a1e83570`)
was independently verified again before reviewing the remaining missed
paths. MirrorCapture now catches unavailable recording directories or
initial free-space probes, stays disarmed and permits retry; the worker
uses the same successfully prepared directory for the whole capture.
The new contract occupies the recording path with a real regular file,
verifies its contents are not destroyed, restores the directory and
parses the resulting MKV to confirm a real recorded AVC frame. It also
exercises a failed initial disk-space probe followed by a successful
recording.

ControlServer now retires the listener, workers and accepted sockets if
accept unexpectedly fails while running rather than retaining a dead
bound port. Two contracts verify the real loopback socket accepted just
before shutdown is closed without reaching the request handler and that
a controlled accept failure on a real bound listener releases the port,
terminates the worker pool and cannot reopen the stopped server. The
API25 diagnostic now also includes the entire real recording-worker class.
There are 166 selected API25 methods, 52 API22, 43 each API31/32 and 19
API37. The 105 local automation tests pass, and both edited workflows
parse as YAML. Actual Android build/runtime and all 48 exact coverage
metrics still require new hosted evidence.

### Focused measurement from verified class profiles

Workflow 51984435859 on `37773465cc99aac3cfc0fbdc92e252bb48316dbf`
completed with the following independently checksum-verified evidence:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 22 compat | 51/52 | 17926567529 / `01dde33606f08389dd341a358f13bdc6485c993d163543f832179354d5f51d07` |
| 25 normal | 165/166 | 17926259266 / `8a38ffdf621f2d2ca364062d11bb4d07bfd40ce4d3a3083a2348fd600a3abd58` |
| 31 normal | 34/43 | 17926218746 / `d108f33e28bab950aad17592fea7660e3f4b9b1128bbe80778b8a6dc5f8241ec` |
| 32 normal | 21/43 | 17927921163 / `6d8fcdd0b021e303cf2fa1ffe3710a036d25371bbc40446b6d552c254efb8062` |
| 37 normal | 19/19 | 17927033119 / `2f3697c0e96d95e8c7632bafceade10300ef984664e23864cb86843940f5b483` |

These are 290/323 focused methods (89.78%), **not** code
coverage or full runtime acceptance. All seven MirrorCapture and 13 DLNA
boundary methods pass on API25 including the three new recovery contracts.
The settings test still fails on API25 at the framework touch-mode check,
and on API22 after the shell touch fails to focus the receiver editor.
The direct SwiftShader GPU with Vulkan disabled did not resolve the nine
video-pixel failures on either API31 or API32. API31's other 23 selected
methods all passed; API32 still has additional UI failures.

A new graphics differential uses the real EGL window producer and an
independent SurfaceTexture GPU consumer. It requires three new frame
notifications, distinct timestamps, a successfully linked external-OES shader,
and exact green/red/blue GPU readback after each swap. The original CPU
ImageReader tests and all acceptance criteria remain mandatory. The new
method is not a validated workaround until its hosted execution succeeds.

API22 focused diagnostics now fingerprint the compiled classes, sources,
native library and installed APKs before runtime, and store SHA-256 for every
class's raw profiles. After runtime, even when a class fails, the workflow
generates a separate partial report from strictly verified successful class
pairs and the ordinary JVM unit tests. Failed/unexecuted groups are listed
but excluded, the native library is checked against the APK, and the compiled
identity is rechecked after reporting. It uses the existing full production
class inventory and native report collector, with no coverage thresholds
changed. The artifact has an explicit non-certification manifest; the native
unit test executable and the complete 28 replays are still only part of the
strict matrix. Local coverage-automation tests: 111/111. Hosted compilation
and the new partial measurements are pending.

### 2026-12-28 — completed replay evidence and next fixes

All five focused artifacts from workflow 52014525557 on
`d33fc0b82713f40ae3188d04fe5dba32bb66eaa0` were independently verified:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 22 compat | 51/52 | 17938795325 / `08aecf5e41b38c2202392da4d21d45a014493e14cd3c4e9c634e57fa4ce89f05` |
| 25 normal | 166/167 | 17937583066 / `fe7652d25c04c41617b42d41bf75b9677e0c93e7abf48d0cb310295bbb4a9865` |
| 31 normal | 34/44 | 17938425971 / `4776d8cf21a59b2c6d50624ab10d93e2b20fdfc6fcbe94e900ce4835464fb9e3` |
| 32 normal | 21/44 | 17938318589 / `8d65a3d73d91f049814c9a8ee9599633272afed4cce050728317a13cde9cd890` |
| 37 normal | 19/19 | 17938563327 / `7486f3971765ad42e2b6d101aab9adde9e04572441e1444734c6c8538e54e7ff` |

The GPU SurfaceTexture consumer passed independently on **all three**
platforms where selected (25, 31, 32). Both 31/32 still failed the original
EGL-to-ImageReader calibration and nine production display pixel checks;
API32 additionally failed 13 UI methods. The focused compat report
successfully measured five passing class groups plus JVM module unit
tests; its 12 counters are real but intentionally partial (for example
1,276/8,963 JVM lines, 820/1,754 native lines).

More importantly, full workflow 52037336644 on
`31294cd4c2de60c549f8c904e1f34d4845f97f0b` passed the APK check and all
four seals. Eight of 28 replay artifacts were accepted. Its four final
reports were independently downloaded and checksum-verified:

| Edition | Completed APIs | Report artifact SHA-256 |
|---|---|---|
| normal | 33,34,35,36,37 | 17954427644 / `d0712882a67b0c63f6340f43286b229db4b1b38d70bd17ea52e6d6562f852b5f` |
| deat | 33,34 | 17954906450 / `fb8846c5a7fe87ce64494c59ca6540947fc3e17cf2f49b50dd67077bad90b601` |
| compat | 37 | 17955110088 / `3d0e9cf55743a99a690e92ad7c0f88a6ec79a59cc19139bb8348c96131189b8b` |
| compat-deat | none | 17954607498 / `ea66a4fcb56062397a1396698b69152ced60a6b012a1445567dfa7f73659a044` |

Exact covered/total metrics (partial replay evidence, no certificates):

| Metric | normal | deat | compat |
|---|---:|---:|---:|
| JVM instructions | 87608/89447 | 85998/88610 | 87491/89425 |
| JVM branches | 5597/6179 | 5487/6101 | 5577/6177 |
| JVM lines | 8890/8963 | 8830/8927 | 8882/8963 |
| JVM complexity | 4883/5373 | 4805/5338 | 4863/5372 |
| JVM methods | 2432/2481 | 2408/2481 | 2425/2481 |
| JVM classes | 325/325 | 325/325 | 325/325 |
| Native branches | 910/914 | 910/914 | 911/918 |
| Native functions | 204/204 | 204/204 | 204/204 |
| Native instantiations | 206/206 | 206/206 | 206/206 |
| Native lines | 1748/1748 | 1748/1748 | 1751/1754 |
| Native MC/DC | 171/171 | 171/171 | 171/171 |
| Native regions | 1499/1504 | 1499/1504 | 1501/1510 |

The regional compatibility edition still has **no measured counters** from
this full run; no other edition's values are substituted.

The independent GPU consumer success justifies changing the *test display
sink*, universally rather than skipping problematic Android versions.
The production video pipeline displays to a graphics Surface, not a CPU
ImageReader. Its rendering contracts now use a real SurfaceTexture consumer,
require frame notification and fresh timestamp, and sample the exact
same coordinates, colors, aspect margins, orientation, preview/restart
and decoder output via GLES. The direct GPU calibration checks exact
producer framebuffer colors and exact consumer colors and now calibrates
the top/bottom coordinates with a real split-color producer. A separate
real CPU ImageReader/Canvas control retains three exact CPU-readback
color checks. The previous EGL-to-ImageReader failure remains recorded
above; the CPU path is not claimed fixed. No Android replay or production
coverage counter was removed. The new sink still needs hosted verification
with actual VideoPipeline/MediaCodec producers.

The API22/25 real shell touch could shift the viewport or fail to change
framework touch mode. The rebind fixture returns to an actual consumed
touch on its owned window, and continues to require real editor focus,
IME Done, observable focus release, persistence and routing. On the
production phone-style screen, keyboard-mode Done transfers focus to an
existing non-editor control in the same section instead of allowing the
framework to restore focus to the edit field. Touch mode still clears
focus; the television dialog is unchanged.

Normal and DE/AT native maps have only four uncovered branches and five
regions, all in the compressed codec TXT selection at line 320 of
android_dnssd_shim.c. The real DNS-SD JNI contract now asserts the
emitted codec lists for all four ALAC/AAC combinations, including empty,
and the absence of raw PCM or premature metadata. The focused API22
cohort now executes both NativeDns contracts. The remaining compat-only
native gaps are the old API <23 platform decoder branch; they require
successful older-runtime evidence.

Regional API36 and regional compat API37 failed the same real TCP
listener-stop contract: connect succeeded after close. The control
server now waits briefly for its accept thread to retire outside the
synchronization lock, avoids self-join, and preserves an interrupt.
The actual loopback contract additionally verifies the accept thread is
dead and still requires connection refusal; the controlled accepted-peer
race now coordinates a concurrent stop and requires retirement without
deadlock. Hosted builds/replays are needed to verify the fix. The local
coverage automation suite passes 111/111; no Android SDK is present
in this local workspace.

### Further JVM boundary coverage — 2026-12-28

While workflow 52290588779 for `d1e97e57fb0b2d336f47ffe88c03aabc3ee5c4c3`
was executing, the API22, 25 and 31 jobs completed compilation and entered
runtime. Neither their results nor new metric values were available yet.
The last verified full-matrix report therefore remains 52037336644
(8/28 successful replays; exact counters above).

The normal JaCoCo XML in that report identified unexecuted instructions in
VideoRenderer's exhausted input queue (lines 173–177), RelayPlayback's
AudioTrack startup failure (126–128), the unexpected USB mDNS worker error
(93–94), NetworkRecovery's real Android request registration (46), and
Display's legacy/missing-display branches (12–18). It also showed the
default ControlServer authorization callback and old download publication
paths had not been measured by the five successful normal replays.

Seven new instrumentation methods address those boundaries:

- The real MediaCodec input pool is held until it reports sustained
  exhaustion, and a subsequent reference frame must increment the drop
  counter exactly once without retiring the live codec. A new session
  must accept a real keyframe with reset statistics. The test does not
  replace the codec or assume a vendor-specific pool size.
- Relay audio startup now explicitly releases the native allocation on
  failed play while preserving the original failure, even if release
  also throws. The boundary contract checks both failures and the normal
  start path alongside the existing real AudioTrack playback contracts.
- The USB mDNS worker now keeps only one active thread, clears any retired
  link after failure, and permits retry on the same actual interface
  until stopped. A real loopback multicast socket is opened, a controlled
  enumeration failure retires it, and the retry must own a different,
  live socket. The final stop must close the replacement.
- A real NetworkRecovery public-constructor contract requires the actual
  platform registrations to initialize a fingerprint matching the
  current network and sorted link addresses, then verifies closure and
  initialization with distinct callback identities after reopening.
- The display contract compares real public output against the actual
  display mode or older getRealSize API and verifies the resource
  fallback using an actually absent display ID.
- A real idle HTTP listener must survive a bounded accept timeout and
  continue answering, then retire and allow an independent socket to
  bind the same port. The accept timeout bounds asynchronous Android
  descriptor closure, complementing the previous accept-thread join.
- A public-constructor loopback SOAP status request verifies the actual
  default authorization callback and unchanged idle session state.

API22 partial measurement now also selects four existing pre-Q
download-publication contracts: exact copying, existing-name preservation,
missing/unwritable storage and removal of an incomplete copy on missing
source. These complement rather than replace any sealed full replay.
The focused cohorts now select 174 API25, 60 API22, 45 each API31/32 and
19 API37 methods. All 111 local coverage-automation regressions pass.
There is no local Android SDK; new instrumentation build, execution and
coverage changes are pending hosted verification.

### First hosted results from the GPU/DNS change

Two artifacts from workflow 52290588779 on `d1e97e57fb0b2d336f47ffe88c03aabc3ee5c4c3`
arrived during the next round and were independently downloaded and
checksum-verified:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 22 compat | 53/54 | 18046719159 / `e600f53731f23a3ee9e0b8a238d6ab1c3278ecd3f6f2084da3484648da4b1da0` |
| 25 normal | 167/167 | 18049000926 / `5eeb5f7a30e3f68e139a2f7c5e5ce18facb70ab311b7c06273c1a1b457031c81` |

API25's complete selected cohort is green, including ten selected video
contracts and the receiver rebind contract. API22's real DNS-TXT contracts
both passed. The partial native map proves every true/false side of the
compressed-codec selection at android_dnssd_shim.c:320 now has an
execution count (15/10, 10/5, 5/5). This closes the four previously
uncovered sides in that function in this diagnostic; do not merge it into
an older sealed report. Full current native 100% remains to be measured.

The sole API22 focused failure now occurs *after* the receiver value was
correctly saved and displayed: the old editor is still focused after IME
Done. The prior touch-mode/keyboard-mode distinction proved insufficient
on that image. Phone-style Done now always requests focus on the existing
non-editor row, checks its observed focus state and retries for at most
eight composition frames using the existing focus helper. The fallback
remains clearFocus if the target cannot be reached. The actual rebind
contract now requires the row to gain focus without toggling its setting,
in addition to the original focus release, persistence and model-routing
assertions. This follow-up is not yet hosted-validated; the preceding
API25 pass cannot validate the new source revision.

### Completed focused GPU evidence and foreground-window/FCast follow-up

The remaining three artifacts from workflow 52290588779 on
`d1e97e57fb0b2d336f47ffe88c03aabc3ee5c4c3` were downloaded and verified
against their GitHub SHA-256 digests:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 31 normal | 44/44 | 18048018161 / `1edbae18f9b43e6cf37d0a5cf07782c87e1f9f3b5e73316a5fcd9114222ae614` |
| 32 normal | 31/44 | 18049162863 / `01f449cc2003b1168a3d8098b93d30c0bc680c2d6d564352e1b44fac1c55d971` |
| 37 normal | 19/19 | 18048379233 / `8450a41688b50505a751b3f8c7771e49f02de50d0e18010e9456aacf8efa61be` |

All 21 real video methods passed on **both API31 and API32**, including
the independent GPU consumer, real codec frames, lifecycle, color and
geometry checks. API32 still fails precisely 13 non-video methods:
2 Logs, 4 MainActivity and 7 Tools; Gesture, Settings, Sidebar and
the remaining methods passed. Its logcat records system renderer frames
lasting up to 107 seconds, while the preview activity itself is reported
displayed and its accessibility root exists. This establishes a graphics
improvement, not a full UI or performance fix. The completed selected
cohort is 314/328 passing (including 53/54 API22 and 167/167 API25);
see the individual terminal counts below; these are focused results,
not coverage percentages. The last sealed acceptance is still 8/28.

The successful Settings and Gesture fixtures already explicitly enable
interactive-window inspection. Logs, Tools and MainActivity now do the
same, restoring the original accessibility flags after each method.
Their node lookups query a refreshed actual active/focused app window
first, with active-root fallback, and still require real visible labels
and accepted actions. Tools touch selection still requires the window
to be simultaneously active and focused. On failure, a bounded tree
description records descendant visibility, geometry and hierarchy in
addition to the foreground window identity; it does not return synthetic
nodes or change a timeout. Hosted execution will determine whether this
resolves the remaining UI failures.

Two new FCast runtime contracts use real LAN TCP sockets. A delayed
approval test holds the actual authorize call across at least two
scheduled status deadlines and posts a playback error on main. A
pending peer must receive no data; denial must end its socket without a
handshake, and acceptance must begin with the actual v2 handshake,
then deliver status, authorized errors and ping replies. Production now
distinguishes the reserved socket from the handshake-completed socket;
the periodic state and playback-error writers only use the latter.
The idle-listener contract verifies that real 500ms accept deadlines
do not retire the listener, then requires a handshake/ping and shutdown
of the accept worker with independent reuse of its bound port. These
are selected alongside the existing FCast watchdog/backpressure
regressions on API25 and the two new methods on API37. Three existing
Cast V2 TLS/key-manager/denial contracts are also selected on API22
to obtain real pre-23 key generation/transport evidence.

Focused diagnostics now retain an exact method ledger including passes,
failures, skips, incomplete starts and never-run methods. Invalid,
unexpected or duplicate identities invalidate the ledger; an old
transcript cannot be counted after a failed fresh-profile reset.
The report is written to the artifact and GitHub job summary, including
failed groups. Strict complete-transcript validation and raw-profile
verification are unchanged. We tested the new parser against all five
verified artifacts and the exact historical source-selected methods:
53, 167, 44, 31 and 19 passes respectively, 14 failures, no skips or
unfinished methods (314/328 selected). The Android percent is therefore
95.73% for this focused cohort; neither this nor the group summary is a
sealed coverage certificate. The local automation suite passes 114/114;
the edited workflow parses, and the new Android code requires hosted
build and execution.

### Confirmed API22/25/31 recovery and real EGL/capability allocation boundaries

The following diagnostic artifacts from workflow 52292278035 on
`b74ab0d9a0c0bd07d02dd56232c1424ac4c884fe` were independently downloaded,
SHA-256 checked and verified against their selected instrumentation counts:

| API | Successful / selected | Artifact and SHA-256 |
|---|---:|---|
| 22 compat | 60/60 | 18050655254 / `58cf44558a0a0fde59ddf49bbece66ee9777cd4ed059e0300d5d45b1d8f84f34` |
| 25 normal | 174/174 | 18048972955 / `3b4a59953d1d5db307d50cac136513ba60ab031e109b11da83a037d475ec649f` |
| 31 normal | 45/45 | 18050365707 / `88c8d5f4092b1436eebf3d507094309163e928aaff6adfec4b6561dadb959116` |

The API22 receiver-name rebind passed, including actual IME Done focus
transfer, and all new display, network and legacy download-publication
methods passed. API25's seven new boundary methods passed; API31
passed all 22 actual video methods and all 23 non-video methods.
This validates the earlier source revision only. API32 and API37 were
still running, and the latest foreground-window/FCast follow-up has not
yet been measured.

The API22 report is still a **partial diagnostic** (60 selected methods,
ordinary JVM module unit tests, no native unit executable). Nevertheless
it provides real evidence for every one of the seven missing branch
outcomes in the latest historical compat native report (17955110088).
The two mapped native sources have identical contents in the compared
source revisions; these are individual LLVM execution counts at
unchanged source coordinates, NOT a merge of different compiled builds.

| Native source coordinate | Previously missed outcome(s) | API22 observed true/false |
|---|---|---:|
| android_dnssd_shim.c:320:29–33 | false | 15 / 10 |
| android_dnssd_shim.c:320:37–40 | false | 10 / 5 |
| android_dnssd_shim.c:320:61–64 | both | 5 / 5 |
| audio_decoder.h:443:9–44 | true (pre-23 branch) | 12 / 0 |
| audio_decoder.h:447:13–43 | both (old decoder selection) | 2 / 10 |

Thus both legacy-only sides and the compressed-codec DNS-SD decisions
have now executed on the appropriate Android runtime. The false side of
the pre-23 branch is already in the historical full compat report
(15 executions). Current certification must still obtain all required
matching replays, including the regional compatibility edition; do not
combine these partial reports into a coverage certificate.

The partial API22 measurements are 21,144/89,954 JVM instructions,
1,395/6,199 branches, 2,132/9,002 lines, 1,225/5,396 complexity points,
665/2,494 methods, 113/327 classes; native 411/918 branches, 130/204
functions, 131/206 instantiations, 1,017/1,754 lines, 52/171 MC/DC
conditions and 737/1,510 regions. These are not new full-edition
percentages. The earlier sealed run for `16e38e8` (52290263121) has
passed APK validation and all four variant seals and is running the
28-replay matrix; it does not include these later source changes.

The production EGL initialization previously ignored several actual
EGL failure statuses and could leave a partially initialized display or
context behind when the constructor itself threw. The initialization
now validates display, initialization, config selection, context,
pbuffer and make-current results. Resources already acquired are
retired on failure, with idempotent retirement and without unbinding
a different current context. Two real Android contracts request three
impossible allocation configurations in succession and verify each
failure stage, successful retry and exact GPU green pixel; and switch
between two real contexts, close the non-current one and require the
remaining context to render an exact red pixel. The existing pipeline
startup failure/retry contract now also uses an actual impossible EGL
config rather than a synthetic constructor exception.

DeviceCapabilityProbe now treats each platform codec record
independently, including MIME/encoder inspection, capability-query errors
and absent video capabilities. A stale entry must not hide later usable
real AVC codecs. The new Android contract obtains a real AVC decoder,
triggers an actual unsupported capability query, supplies a real
non-video capability record, and verifies the next usable decoder's
precise supported modes and latency flag. It also verifies an inventory
with no usable video capabilities advertises no modes. The focused
API22 cohort includes this new contract and the existing unavailable
inventory and real AVC capability/profile tests.

The focused selections are now 186 API25, 66 API22, 47 each API31/32
and 21 API37 methods. All 115 local coverage-automation regressions
pass, including a new check requiring the real EGL and capability
boundary methods in their intended platform profiles. Workflow YAML
parses; hosted compilation and actual execution of these newest
Android contracts are still pending. The strict 48-metric and 28-replay
gates are unchanged.

### Gesture and photo ownership; Android 30 dialog evidence

The sealed normal replays on source `16e38e8`, run 52290263121,
returned 584/585 Android methods on API30 (one failure), and 576/585
on API31 (nine failures), with all 21 native unit cases passing in each.
Independent downloads preserved their failed evidence (API30 artifact
18050706344, SHA-256
`4a46ff38ffb6cd7035ff99d2cb78e0f643f7201c489daf23c41e7594c999ac37`;
API31 artifact 18050846109, SHA-256
`90a24752f323f640db952cbb34767f7363cb447721aa5fc7ee61798ca75dabda`).
API31's failures are GPU display pixel observations in the older
pipeline fixture. They predate the newer GPU observer/backend and
the 45/45 successful API31 targeted cohort; this does not certify a
new sealed replay. API30's sole failed method,
`relayTouchFormRejectsInvalidPortAndSubmitsValidTarget`, had accepted
the text action but lost the connection-code editor from the visible
dialog viewport. Its readback now scrolls on freshly observed
foreground nodes until the *exact* expected sanitized value is
visible; no second text-entry action is issued during readback.
A dedicated API30 diagnostic includes both real relay touch/keyboard
methods and the settings IME/focus regression.

Two new runtime contracts verify real Android resource ownership:
the volume gesture state receives actual AudioManager volume broadcasts
when composed, unregisters when the control is removed, remains
unchanged during a separately observed broadcast, re-registers when
mounted again, and unregisters on activity destruction. The original
media stream index is restored. The photo viewer receives a URL-less
new intent without replacing or recycling its existing pixels, wraps
backward from the first photo and cancels its active slideshow while
recycling the displayed bitmap on close. Both run in the focused
standard API25 and compatibility API22 cohorts.

The revised focused selections contain API25 188, API22 68, API30 3,
API31/32 47 each and API37 21 methods. Local automation regressions
are 117/117; both workflow YAML files parse. These new Android
methods still require hosted compilation/execution; all four sealed
edition gates and 48 metric thresholds remain unchanged.

API32's independent diagnostic on `b74ab0d`, run 52292278035 (artifact
18050501689, SHA-256
`b0ec7ab89eaf7096d847d3d73cfc32db5529d62d3f2ecc29a0819a6c7c9cd563`),
finished at 31/45 Android methods: all 22 video pipeline methods passed
but 14 UI methods failed (one Settings, two Logs, four MainActivity,
seven Tools). This predates the common foreground-window repair in
`3c3a407`. The Settings failure occurred after the renamed receiver
and port were rendered; the Developer options row could not be
observed despite scrolling. Settings now also uses the same fresh
foreground window selection and view-ID flags as the other UI
contracts, preserving the exact visible-row, focus, and persistence
assertions. A future failure will include actual scroll offset,
viewport extent and foreground tree evidence. Neither the old API32
failure nor successful focused video methods count as a sealed replay.

### Preference subscriptions and receiver reset

The Android settings event stream now preserves Android 11+'s null-key
`SharedPreferences.clear()` notification. A cleared store invalidates
the complete snapshot: audio configuration and other observed values
are reread, and the same debounced server restart path handles resets
as well as individually changed restart-required keys. Regular
non-restart keys are still filtered. The listener is now installed
before the first observed snapshot, eliminating the gap in which a
persisted setting could change before the subscriber was registered.
Distinct snapshots and listener disposal are retained.

Two Android contracts use actual SharedPreferences storage and
production flow consumers. The subscription test writes a real value
immediately before listener registration and requires the first
snapshot to contain that value, followed by listener disposal. The
reset test sets non-default audio/server preferences, observes a
non-restart audio update and a keyed restart event, clears the real
store on API30+ (explicit keyed removal on older Android, where
`clear()` does not promise a notification), checks exact default
AudioConfig and restart-event identity, and requires both collectors to
continue after the reset. The focused standard/compat profiles include
all seven preference contracts; the API30 and API37 profiles exercise
the two new methods. The new focused counts are API25 195, API22 75,
API30 5, API31/32 47 each, API37 23. All 118 local automation regression
tests passed; YAML and diff checks passed. Hosted Android compilation
and execution are required before accepting this revision's evidence.

Additional artifacts from the older sealed run 52290263121
(`16e38e8`) were downloaded and checked independently. Normal/API29
runtime artifact 18051401627 has SHA-256
`9b3db2cf6279c83bb6628e2b71dbda2aa6ff79c741e6ae0b90f21b00d8220539`,
all 585 instrumentation methods and all 21 native unit cases passed,
and the remaining runtime contracts passed. Normal/API32 failed
563/585 methods (nine old GPU pixel contracts and thirteen foreground
UI contracts), artifact 18049733563 SHA-256
`fe0ab47c5da69297182651be78887cc1a9397860bcc1ca70c3e41039cc56e202`.
These findings predate the later GPU observer and foreground changes;
the normal/API29 replay cannot be merged into a different compiled
source cohort. No metric or replay acceptance threshold changed.

### Relay dialog foreground focus and new targeted evidence

Focused run 52295917211 on `f0985dc` has independently verified
completed artifacts for API25 (186/186 methods, 18050694094, SHA-256
`28b6088e054af66f65362fe174b84d83cd755ae84e02ffdbac989ac78bcfa841`)
and API22 (66/66 methods, 18051890839, SHA-256
`f391453dd3ce023758dd931fbef63403f65aafc79410fd248562fd0958ea6690`).
API31 finished 46/47 methods (artifact 18051691694, SHA-256
`0968425589fdd86ab87d200336f268727af5c6382202c6a19692d760cfacbbd9`).
All 24 GPU/video contracts passed, including the new real EGL failure
cases; Settings 1/1, Logs 4/4, MainActivity 5/5, gesture 1/1 and
sidebar 1/1 passed. Only Tools (10/11) failed: after accepting and
reopening the relay form, editing the draft and pressing Back, the
test saw the parent return but the next physical OK did not reopen it.
The evidence showed the Tools activity, not a reopened dialog. No
skip or incomplete method was counted. These are focused results, not
sealed coverage acceptance.

The relay dialog now requests address focus from its own focused
Android window and requires the actual Compose address field to own
focus before the touch keyboard can open. After dismissal, the parent
waits for window focus, brings the connector button into view, and
requires observed button focus rather than assuming a successful
request takes effect. It does not request a disabled connector. The
existing regression continues to require one real DPAD OK and exact
accepted values after canceling an edited draft; its dismissal barrier
also observes the actual host window and an enabled visible focused
button. The new contract repeats three complete read-only form
Back/OK cycles, exactly one real OK per cycle, verifying the same
initial empty values, address focus and hidden keyboard. Failure
evidence now includes focused semantic nodes.

The focused selections are API25 197, API22 77, API30 5, API31/32 48
each, API37 23. All 119 local automation regressions pass; workflow
YAML parses and diff validation passes. New Android production and
test changes await hosted compilation/execution. The full gates
still require all 48 metrics and all 28 sealed replays.

### Android 28 animation lifecycle and graphical replay

The old normal/API28 sealed replay of `16e38e8` (run 52290263121,
artifact 18050987500, SHA-256
`8edd250abe7c0e0d4418d5aecc6c0f2355243119573a546893981001d3c1ce53`)
passed all 21 native cases and 572/585 Android methods. Ten completed
Android methods failed in the old GPU display/readback fixture,
including scheduled AVC output. One BrandLaunch method
(`signalKeepsItsRingsWhenTheReceiverStops`) started but did not finish
before the 900-second instrumentation deadline; two other BrandLaunch
methods never ran. The log confirms the host was resumed, but does not
identify the exact blocking call. These remain failed/incomplete
evidence, not a coverage checkpoint. The newer GPU display observer
has already passed API31's focused pixel contracts; its API28 behavior
requires independent testing.

The stopped Buzin signal keeps its identical static rings but no longer
owns an infinite animation transition. The rendering contract mounts a
static host first, activates the real animation with a bounded main
thread handoff, observes bright moving pixels, checks that stopping
restores the same original ring pixels, verifies restart restores the
lights, and always deactivates the animation before ActivityScenario's
idle-synchronized teardown. It also requires the composition to be
disposed on destruction. This avoids the known hazard of waiting for
UI idleness with a continuously animated component, without relaxing
rendered pixel assertions or changing the brand palette/artwork.
Stage logs distinguish activation, deactivation, and later failures.

A new independent API28 graphics cohort uses the same emulator GPU
backend as the sealed API28 replay, running all seven BrandLaunch and
24 VideoPipeline methods (31 total). The signal contract also runs in
standard and compatibility profiles. Focused totals: API25 198,
API22 78, API28 31, API30 5, API31/32 48 each, API37 23. All 120
local automation regressions passed; YAML and diff validation passed.
Hosted Android compilation and runtime validation are pending.

Run 52295917211 on `f0985dc` has additionally completed API37:
21/21 focused methods, artifact 18052480421, SHA-256
`a774e5674aeccc93b67833f6cd65dfd32a8e6e6b0f4826ded6d2e4ec0f40c2ce`.
With the previously verified API22/25/31 artifacts from the same run,
319/320 completed targeted methods are passing; API32 is still
running. These are not full four-edition metrics. All 48 metric
thresholds and 28 replay acceptance requirements remain intact.

### Sender volume cancellation and remote input (2026-12-28)

The real VolumeSlider previously guarded touch input and Material slider
interaction with its enabled state but its custom DPAD callbacks were
unconditional. Left/right remote steps now obey sender adjustability even if
TV focus stays on that control. The new instrumentation method dispatches
real horizontal touch moves and ACTION_CANCEL, checks a single completion
after cancellation and again after a normal release, verifies both DPAD
directions on the focused enabled control, observes the actual disabled
accessibility semantics and asserts no touch/remote callbacks, then re-enables
the same mounted slider and verifies recovery. No app coverage filters or
thresholds were changed. Every focused runtime profile includes this method:
API22 79, API25 199, API28 32, API30 6, API31/32 49 each, API37 24.
Local automation: 121/121 passed; hosted Android compilation/runtime pending.

Run 52295917211 (source `f0985dc`) also finished API32: 46/47 methods,
all 24 VideoPipeline and all 11 Tools methods passed. Artifact 18052965260,
SHA-256 `1c2131e72a04ac7f178c7df074e6609a0596556328372086fe036f9219a55032`.
The only API32 failure was
`SettingsScreenStateContractTest#rebindingSettingsUpdatesDisplayedValuesAndRoutesEditsToTheCurrentModel`:
the Developer options row could not be located after observed IME focus
transfer. The later accessibility traversal changes in `4680baa` and the
additional diagnostic context are not yet confirmed on API32. Across all
five completed focused jobs from the identical source, 365/367 methods
passed (99.46%); no partial run certifies any of the 48 full metrics or
28 sealed replay requirements.

### Focused platform dispatch repair (2026-12-28)

Run 52299632112 on `bc1087d`, Android 28 diagnostic job 161743783362,
compiled both debug APKs successfully and completed emulator boot.
The runner then rejected its own workflow tuple with
`Unsupported focused contract platform: 28/graphics_legacy/false`.
Artifact 18053090237 (SHA-256
`767dab2f99d18d4bcc9f3350a0177cac70e37a062619b78ed13f2fbf215a6e8d`)
contains the build log only; there are zero observed Android method
outcomes, not an app test failure or coverage evidence. Static inspection
found the same omission for API30/touch/false. The shell now accepts both
explicit tuples and still rejects all unsupported API/profile/legacy
combinations. The workflow invokes the same shell validation before SDK
setup/compilation. The local regression executes the real shell for every
actual workflow matrix row with isolated host/ADB fixtures, verifies the
correct APK paths, profile, permission flags, legacy root behavior and
hash output, and rejects an incorrect observed API before installation.
All 124 local automation tests passed; Bash syntax, YAML and diff checks
passed. Real hosted execution on API28/30 is still pending.

The older sealed normal/API36 replay from run 52290263121 (source
`16e38e8`) finished 584/585 Android methods, 21/21 native tests and 22/23
instrumentation shards. Artifact 18050933034, SHA-256
`6d15083b6fe6970d6b9f14a210e95a2182da2aa5ddc55df1653552078625e432`.
Its only Android failure was
`DlnaControlBoundaryContractTest#repeatedStartKeepsOneListenerAndStopCannotReopenAClosedPool`:
a real socket could still connect immediately after listener shutdown.
Later commits bound the accept timeout, join the retiring accept thread and
assert termination with real sockets. These changes must still be verified
in the full normal/API36 replay. The failed replay has no accepted runtime
evidence; its native and Android method counts are not coverage percentages.

### Actual sender UI-to-DACP volume path and settled signal frames (2026-12-28)

The new MainActivity lifecycle contract uses the real started receiver,
activity, displayed slider, pointer/key input, live loopback DACP HTTP
endpoint and production sender feedback callback. It observes independent
receiver volume, a visibly optimistic drag before sender acknowledgement,
restoration to the last acknowledged percentage on release, then real
feedback and Left/Right remote steps. It verifies exact HTTP command order,
Active-Remote header, no extra adjustment after acknowledgement and no
change to Android media volume. The test restores service, controller,
preferences and media-volume ownership. Focused profiles select it on
API22/25/31/32/37; the sealed replays still run all tests. Totals now:
API22 80, API25 200, API28 32, API30 6, API31/32 50 each, API37 25.
Local automation passed 125/125; Android compilation/runtime pending.

Run 52299632112 on `bc1087d`: API25 completed all 198/198 focused methods
including the actual settings rebinding, both relay TV contracts and
running/stopped signal images; artifact 18053660177 (SHA-256
`28e74dae4d4e23eda314641e4c2517bdb3c72a31e6328087f8ac83910919053f`).
API22 finished 77/78; artifact 18052696894, SHA-256
`885c2a1e9ecbce7283b2b06b17b6ff8e1e92bb8c7941194594388405ba2b54ab`.
Its only method failure was the Signal static-ring comparison. The log
contains active=true, active=false, active=false, with no intervening
restart; the cleanup assertion masked the original first-stop failure.
The contract now observes the actual snapshot composition commit before
sampling, captures the baseline only after two identical static frame
samples, retains exact Bitmap.sameAs comparison on both subsequent stops,
and includes peak/mismatch/dimensions in a failed assertion without
overwriting the primary exception. No design or pixel acceptance criteria
were relaxed. The exact API22 cause remains unconfirmed until hosted rerun.

The older sealed run 52290263121 (`16e38e8`) has a second accepted replay:
Normal/API34, 585/585 instrumentation and 21/21 native methods, all 23
shards and replay gates. Runtime artifact 18052362037 (SHA-256
`732a47e664f817b342b0b4ae3a4d4790f0073aecc4f1d4512c1f4cc7a7a95ecd`)
and emulator artifact 18052023838 (SHA-256
`c516355d0cf116b4156cfdae5db9225a02e75b27acf8614ff7a390f8f6f791e8`).
Normal DE/AT/API25 from the same run passed 584/585 instrumentation,
21/21 native and 22/23 shards; artifact 18052336705, SHA-256
`635a7679bc9a46553ca30ddef9f074a1d200d5f4e5d1e04254be64508d5ffb54`.
Its sole failure was the old settings fixture's global touch-mode
assertion after a shell tap; newer code uses real window-local touch
and observes editor/row focus directly, including the passing API25
diagnostic above. The regional sealed replay still must be revalidated.
Do not aggregate across source revisions or claim coverage acceptance
from any focused result.

### Restore the settings viewport after IME Done (2026-12-28)

Run 52299632112 (`bc1087d`) completed all remaining focused jobs.
API31: 47/48, artifact 18052184268, SHA-256
`68323f76cc397d34a7bd5038f869a77c116a8f9ca9cbb4ef83e079ff3ed185c4`.
The sole failed method was Settings rebinding. The real app root remained
at (0,-202)-(1920,878), with the IME accessibility window still present,
even though focus had moved to the non-editor row and ScrollState was
3808/3808. The last 202px of the settings window therefore remained
off-screen. This evidence identifies the viewport/IME problem, not a
missing preference or an arbitrary need to scroll farther. The settings
editor now requests platform IME dismissal through its attached Compose
host view after observed non-editor focus and the next composition frame;
if a different editor has obtained focus, the delayed hide is abandoned.
The earlier immediate Compose keyboard hide is retained. The regression
observes the original app root bounds and IME insets before the edit and
requires that same unpanned, keyboard-hidden viewport after Done, with
real preference persistence, focus transfer and subsequent Developer
options edits unchanged. It logs the before/editing/restored viewports.
Local automation 125/125 passed, diff validation passed. Android
compilation and runtime confirmation of this change are pending.

API32 passed 48/48 focused methods, artifact 18054550139, SHA-256
`66760968e19d8604c114d821d21204b1e61afb97d537f2190209323a1dafc5f2`.
API37 passed 23/23, artifact 18052962497, SHA-256
`99bd7844c235718e9293ff01f896e5fc67e91a0d10a45c943f831d4e6fdcbb11`.
API30 compiled and booted, but the old shell rejected 30/touch/false;
artifact 18053315681, SHA-256
`452fe9ac881cd47a5f88827939db9c8295a096461e5b7ea10c138f77fc343400`.
API28 had the identical dispatch defect; both are corrected in `4bb438d`.
Across the five jobs with actual instrumentation from the same revision,
393/395 methods passed (99.49%); the 31 API28 and 5 API30 selected methods
were not executed. Neither the job-level failures nor the unexecuted
methods can be counted green.

The older full run 52290263121 (`16e38e8`) accepted three more Normal
replays, APIs 33, 35 and 37. Each contains 585/585 instrumentation methods,
23/23 shards, 21/21 native methods and every required runtime result
(including the additional API37 permission cases). The three runtime
manifests have matching archived source, compiled auxiliary, APK,
test APK, class, native library and native-test hashes with API34.
Runtime artifact IDs and SHA-256:
- API33: 18053495838, `0a81f5bc47ecab171ad5a318c29174e7bc9d2aee040326169a25cfa188367163`.
- API35: 18051623405, `cd6c4337604f0bedab8e0ff90fca7e11cdf0f4418b17014edc39395958020520`.
- API37: 18053880328, `b447141c2e4e842ea4c95d4d292c84642688a63069c31a1fe59e99cbda9167aa`.
The same-source accepted replay count therefore reached 5/28 (Normal
APIs 29, 33, 34, 35, 37), not whole-app coverage acceptance. All four
variant gates and exact 100% metric thresholds remain required.

### Fail early on Android test compilation (2026-12-28)

The focused run 52302617604 on `5bfdf85` failed during
`:app:compileDebugAndroidTestKotlin` on APIs 25, 28 and 31 before any
emulator instrumentation ran. The new sender-volume UI contract assigned
`AirPlayService.dacpController` directly on setup/cleanup, overlooking
its intentionally private setter. The Kotlin compiler reported
INVISIBLE_SETTER at both assignments; these are compile failures, not
observed failed Android methods or measurements.

Verified build-log-only artifacts:
- API25 18053756701, SHA-256
  `d30f4b9cb47328deae0b30b07d4a2aba42a98e76a567d2a4156d4c1219bbc225`.
- API28 18052939079, SHA-256
  `530aea2abc1db9665290b8fad2926c4de8d71c9d596ccb679d1ffce558b6fce4`.
- API31 18053617253, SHA-256
  `4e8a41a528c34ff36a6f24612b9759a3f0c9ed9bbd16c7f512ea2bd56431d64e`.

The contract now uses the same test-only reflected field already used by
other DACP lifecycle contracts, asserts the actual installed/restored
controller identity through the public getter, and leaves the production
setter private. The original touch, HTTP, feedback and DPAD assertions
are unchanged. The primary APK CI job now compiles Android test Kotlin
sources for both ordinary and compatibility builds in addition to the
existing app builds and lint, before the four dependent sealed APK jobs.
Separate build logs are uploaded even on failure, with pipefail preserving
the compiler's exit status. A local regression checks both early Gradle
invocations, retained logs and the seal dependency. Local automation:
126/126 passed; YAML and diff validation passed. A complete Android SDK
is not available in this local executor, so actual Kotlin recompilation
and all runtime contracts remain pending in hosted CI.

### Preserve the full focused method inventory through host failures (2026-12-28)

Three additional artifacts from focused run 52302617604 on `5bfdf85`
contain only failed compilation logs, confirming the same two private
DACP setter errors before any method could execute:
- API22 18052994634, SHA-256
  `1ac2d413da90ec24d2e7b0a418e0baefe69fe66337616e64bb658fa334731bd1`.
- API30 18051809743, SHA-256
  `aeb874d2014f59f62583dafdd80be121784cca1e62537c98c2cf54594caf4f34`.
- API32 18054835926, SHA-256
  `2fe8a0a5ffc15d507a1c4cb1dd3efef863800a9e0bfd2037326245984a1c7855`.

The older full DEAT/API30 replay in run 52290263121 on `16e38e8`
also recorded 584/585 passing Android methods, one failure and 21/21
native cases (artifact 18054111501, SHA-256
`936f5973ad8e6b3eb67cb1c034108754d834058f952c054626579b0492360a97`).
Its only failed test is the same connection-code viewport readback
contract as Normal/API30, predating the `4680baa` scroll-only correction.
Neither the failing replay nor any compilation failure contributes to
coverage acceptance; the fixes still need their new hosted runs.

Each focused workflow job now inventories the source-selected exact
method names before validating the platform, installing build tools or
compiling APKs. It saves a whole `results.json` and `summary.md` with
all methods explicitly NOT RUN. Runtime preserves the complete ordered
inventory, publishes the active class as unconfirmed before calling
instrumentation and replaces its entry only with observed results.
Each file is atomically replaced; the JSON ledger is the durable
inventory. A GitHub summary step runs even after failure. Historical
prefix ledgers remain readable, but neither planned nor interrupted
groups can supply compatibility raw coverage, including if stale
profile files exist. The strict sealed replay and 100% thresholds are
unchanged.

Host-only regression tests verify all six source profiles (API25 200,
API22 80, API28 32, API30 6, API31/32 50 each and API37 25 methods),
zero ADB calls on initialization, lossless ledger state after an
interruption, continuation across a failed class, failure propagation,
and refusal to measure non-terminal groups. All 130 local coverage
automation tests pass. GitHub execution and actual APK coverage remain
unverified for this revision; the local executor does not have the
Android SDK.

### Real audio seek retirement and DEAT replay follow-up (2026-12-28)

Focused run 52302617604 on `5bfdf85` also failed compilation on API37
(artifact 18054326247, SHA-256
`43c99701a6a744a5599aae57e6ce4201c6b8e69e1a7c856fd2b37bea0caa906d`),
with the same two inaccessible DACP setter assignments. Consequently all
seven diagnostic jobs in this older run failed before instrumentation.

The full run 52290263121 on `16e38e8` accepted DEAT/API29, with all
585 Android methods, 21 native cases and 15 required runtime result
groups passing. Runtime artifact 18054791450 has SHA-256
`3089407692e712f3f0e9f5ab3f7c7328dd86676a171e3b30f244f81930fe1fae`.
Its DEAT manifest records APK
`7f9a6abca174485b28b3a6210e45ab0fd927992d5991489a5cc0d303dc241cf4`
and test APK
`d4f49b6e633b21b9245d2d3f2e8ba2bebd48d5a49695cd73d5b431d5d6f793e1`.
The same-source accepted replay count is now 6/28 (Normal APIs
29, 33, 34, 35, 37 and DEAT/API29).
The remaining newly downloaded DEAT runtime failures are not accepted:

| API | Passed Android methods | Failure evidence | Artifact / SHA-256 |
|---|---:|---|---|
| 28 | 582/585 | BrandLaunch shard interrupted at signal stop (one active, two not started); timed out | 18053474344 / `c1bce5f5a9d73490a278aba25f782d460a3f9d727cc9a899cf5536be668f1b11` |
| 31 | 577/585 | Eight old video pixel observation failures | 18054680975 / `dbfe29d8c3862d427f10b931fda85f141ee5eb7d56fb65cc063d0edf9f18643a` |
| 32 | 563/585 | Nine video pixel observations and thirteen foreground UI failures | 18053424906 / `82312e1fc1c6e9812e2cf7dfbfc2cfc8eaf26357f96f8019e8cd7ac01b3b44e5` |

All three failed DEAT replays passed 21/21 native unit cases. Their
observations predate the GPU consumer, foreground-window inspection and
inactive signal fixes; the same older failures also occurred in the
Normal edition. Do not infer DEAT success from Normal-only focused
diagnostics.

The mounted AudioProgressSlider contract now verifies a real ExoPlayer
with a 120-second silent source, a midpoint seek, removal of all media
between a consumed DOWN and the corresponding UP, a visible disabled
seek bar, a disabled touch that cannot change the empty player's
position, and restoration of seekability with a new 40-second source
and its actual 20-second midpoint. The slider resets its tentative
position when duration changes and verifies the live seek command and
the captured duration before committing, rather than trusting stale
composition state. No separate fake player or fabricated measurement
is introduced. This extends the existing instrumentation method,
including it in the standard, compatibility, graphics and latest
focused cohorts (not a replacement for the full replay). The focused
inventory is API25 201, API22 81, API28 32, API30 6, API31/32 51 each,
API37 26 methods. All 131 host coverage automation tests pass.
Android Kotlin compilation, runtime evidence and all coverage figures
for this revision remain pending; the executor lacks the Android SDK.

### Independent diagnostics for all four official editions (2026-12-28)

The seven previous focused configurations only installed the Normal or
Compat package; a green Normal/API32 diagnostic does not establish a
passing DEAT/API32 result. The old full revision `16e38e8`, run
52290263121, remained at six accepted sealed replays when checked;
its DEAT/API31 and API32 failures still require edition-specific
confirmation. The newer full and focused runs were queued, not certified.

The focused workflow now contains nine jobs and explicitly declares the
edition as part of each supported platform tuple. It retains the seven
previous jobs and adds DEAT/API32 (51 selected methods, including the
real pixel and foreground UI contracts) and Compat-DEAT/API22 (82
methods including native JNI and real UI). Normal/API25 and Compat/API22
also select the actual recording-policy contract (now 202 and 82
methods respectively); the graphics profiles already run it. The
recording-policy instrumentation asserts both restricted build flags
are false when the actual package is `com.buzincast.tv.deat`, rather than
allowing a broken regional build to choose the recording-enabled branch.

All four builds use explicit edition flags and separate output
directories; regional debug builds reuse the existing hashed public-key
fixture from the sealed matrix, never production regional credentials.
The host validates the API/profile/legacy/edition tuple before compiling,
and records the exact APK and test APK hashes, SDK, variant and actual
installed instrumentation target. The runtime rejects a mismatched
application identity before dispatching any methods. The DEAT runner
and raw-profile reset/readback use only its own package and sandbox.
Artifact names include the edition as well as the API.

Compat and Compat-DEAT diagnostic reports are independently measured
against their own APK, test APK, source and binary identity. Regional
JaCoCo and LLVM reporting retain the correct restricted-edition flags,
and mismatched edition, instrumentation, paths, or hashes cannot
establish an accepted partial report. An old partial report is removed
before any retry can fail origin verification. All partial reports
remain explicitly uncertified, not a substitute for the 28 sealed
replays or the 48 required coverage metrics.

Host regression tests exercise every actual shell matrix row and build
flag combination, the regional instrumentation and raw-profile protocol,
wrong package rejection, both report pipelines and stale-report
rejection. Local result: 136/136 coverage automation tests passed;
workflow YAML, Bash syntax and diff validation passed. The local
executor still has no Android SDK; hosted compilation and real
emulator execution of both new jobs remain pending.

### Mounted playback speed selector and actual player ownership (2026-12-28)

The previous full run 52290263121 on `16e38e8` was still processing
the remaining DEAT and compatibility replays, with six accepted
snapshots. No new source revision has been certified; the historical
Normal report from five APIs is evidence of 97.944% instructions,
90.581% branches, 99.1855% lines and 99.5624% native branches, not
current four-edition acceptance.

The prior contracts independently exercised speed preset/step controls
in a composed host and the bound player's model-level silence-skipping
command. A new MainActivity instrumentation method closes the gap
between those layers. With the real receiver and a local 40-second
video fixture paused, it uses touchscreen input to reveal the actual
toolbar and open the speed selector. Selecting the 1.5 preset and
toggling the visible silence-skipping switch must reach the real
ExoPlayer, the service's observed playback snapshot and the bound
ViewModel simultaneously, without resuming playback. The switch is
exercised in both directions and re-enabled. The method then sends a
single remote Back to dismiss the selector, positively verifies the
player regains its toolbar/remote interaction, and checks that the
original playback owner, player, URL and chosen parameters are intact.
A new real playback of the same URL must create a new session and
player with normal speed and silence skipping disabled. No fake
playback, internal direct parameter calls, or relaxed acceptance gate
are introduced.

The new method is explicitly retained in the standard, compatibility,
graphics and latest focused cohorts, including the DEAT/API32 and
Compat-DEAT/API22 diagnostics, as well as every complete sealed replay.
The nine job inventories are now Normal/API25 203, Compat/API22 83,
Compat-DEAT/API22 83, Normal/API28 32, Normal/API30 6, Normal/API31 52,
Normal/API32 52, DEAT/API32 52 and Normal/API37 27 methods (590 selected
method executions across distinct emulator configurations). All 136
host automation tests pass, including the source-selection assertion.
The local executor has no Android SDK, so the new Kotlin method's
compilation, real Android result and measured coverage delta are
not yet verified.

### Focused runtime evidence and Android 9 graphics producer (2026-12-28)

The completed focused run [52309587929](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52309587929)
at `91b9bdc` compiled and installed all nine declared edition/API
configurations and actually ran their tests. The terminal outcomes and
unexecuted inventory (not code-coverage percentages) are:

| Edition/API | Passed | Failed | Incomplete | Not run | Selected | Artifact ID |
|---|---:|---:|---:|---:|---:|---:|
| Normal/25 | 202 | 1 | 0 | 0 | 203 | 18060115381 |
| Compat/22 | 81 | 2 | 0 | 0 | 83 | 18059800947 |
| Compat-DEAT/22 | 81 | 2 | 0 | 0 | 83 | 18060050661 |
| Normal/28 | 7 | 1 | 1 | 23 | 32 | 18059593321 |
| Normal/30 | 5 | 1 | 0 | 0 | 6 | 18060281108 |
| Normal/31 | 51 | 1 | 0 | 0 | 52 | 18059128113 |
| Normal/32 | 51 | 1 | 0 | 0 | 52 | 18058899582 |
| DEAT/32 | 51 | 1 | 0 | 0 | 52 | 18059448658 |
| Normal/37 | 26 | 1 | 0 | 0 | 27 | 18060526517 |
| Total | 555 | 11 | 1 | 23 | 590 | |

The mounted speed and silence-skipping contract passed all seven
configurations that selected it. All nine configurations exposed the
same disabled sender-volume accessibility discrepancy: the actual
slider was disabled, but a separate node carrying its content
description reported enabled. The labeled node now explicitly exposes
disabled semantics, and the disabled modifier no longer forces touch
or D-pad focus; the existing direct touch and remote-step guards remain.
The original gesture regression is unchanged.

Both API22 compatibility editions also failed the stopped signal
comparison. The logs show a stopped-frame peak of 18, but the initial
reference differed in all 160,000 green pixels (maximum delta 26).
The reference acquisition now requires a predominantly black canvas,
the expected faint green intensity and all three ring extrema before
accepting two identical frames. The settled image after stopping and
restarting must still match the original bitmap exactly. This tightens
baseline validity instead of allowing a percentage of changed pixels.

The API28 pipeline instrumentation did not merely time out. It crashed
in the native Android 9 ranchu driver while the first method,
`restartingThePipelineDoesNotRenderUntilTheNewSessionHasAFrame`, was
calling `Surface.lockCanvas`. Logcat records SIGSEGV in
`QemuPipeStream::allocBuffer`, `gralloc_lock` and `nativeLockCanvas`.
On API28 only, synthetic pipeline input now comes from a real EGL
window on the same SurfaceTexture input, using actual solid or
two-color scissored frames, asserted GL success and swap. All other
APIs keep the canvas producer; the independent CPU ImageReader
calibration still uses canvas on every API. The consumer, exact pixel
and orientation checks, timestamp comparisons, and all lifecycle
assertions are unchanged. No production renderer path was bypassed,
no methods were excluded, and a successful rerun is still required.

The earlier complete matrix [52290263121](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52290263121)
at `16e38e8` finished with **12/28 sealed snapshots** included in
four historical partial merged artifacts. Every artifact reports
`target_met=false`. These are not the current revision's measurements:

| Edition | Artifact | Accepted APIs | JVM insn | JVM branch | JVM line | JVM complexity | JVM method | JVM class | Native branch | Native function | Native instantiation | Native line | Native MC/DC | Native region |
|---|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 18058363373 | 29, 33, 34, 35, 37 | 97.963 | 90.7752 | 99.1855 | 91.0851 | 98.025 | 100 | 99.5624 | 100 | 100 | 100 | 100 | 99.6676 |
| DEAT | 18057169458 | 29, 33, 34, 36, 37 | 97.182 | 90.4442 | 99.0702 | 90.5021 | 97.1786 | 100 | 99.5624 | 100 | 100 | 100 | 100 | 99.6676 |
| Compat | 18059282045 | 37 | 97.8395 | 90.3189 | 99.0963 | 90.5622 | 97.7428 | 100 | 99.2375 | 100 | 100 | 99.829 | 100 | 99.404 |
| Compat-DEAT | 18059016310 | 37 | 97.0685 | 90.0148 | 98.9806 | 89.9944 | 96.8964 | 100 | 99.2375 | 100 | 100 | 99.829 | 100 | 99.404 |

All figures are percentages from the artifacts' machine-readable
`merged/summary.json` and APIs from `merged/merged-inputs.json`;
18/48 counters are exactly 100% in that partial historical inventory
(5 Normal, 5 DEAT, 4 Compat and 4 Compat-DEAT). The official
acceptance criteria remain unchanged: all 28 same-revision sealed
replays, all 48 exact coverage counters, and successful required CI.

### Manual mirror preview and fullscreen controls (2026-12-28)

The work on this matrix is scoped to the four currently published
Android editions. Vega OS and older API17 applications are independent
workstreams, not substitutes for the current four-edition acceptance.

The previous partial reports show the main screen among the largest
remaining JVM branch and instruction gaps. Existing full-screen tests
cover automatic entry, Back, inactivity and restoration; the ordinary
screen's manual preview-to-fullscreen click and the two PiP callback
routes were not exercised together. A new mounted MainScreen contract
holds a running receiver with one sender, disables idle preview and
automatic fullscreen, and checks the ordinary overview before a mirror
starts. Opening the preview must expose both actual clickable controls.
A PiP click on the preview and another in fullscreen must each forward
exactly one request. Enter and exit use the actual visible accessibility
actions, and the return to the overview must retain the same connection
and active mirroring state. When mirroring ends, the preview surface and
both actions disappear; the connected-sender prompt remains. The PiP
callback is counted here; the separate real MainActivity PiP contracts
continue to validate the platform behavior. The ordinary overview
contract also now explicitly requires the stopped-message text during
the interval in which the stopped service still reports a sender.

The two ordinary overview methods are selected in standard, compat,
touch, graphics and latest diagnostics (all four editions). The API28
graphics legacy diagnostic remains focused on its existing crash
investigation. The now-selected method counts are Normal/25 205,
Compat/22 85, Compat-DEAT/22 85, Normal/28 32, Normal/30 8, Normal/31 54,
Normal/32 54, DEAT/32 54, and Normal/37 29 (606 selected executions).
All 136 local coverage-automation tests passed, including the explicit
profile inventory assertion. No production code or coverage gates were
changed. Local Android compilation and the new real runtime result
still require the hosted SDK/emulators.

### API28 pipeline recovered; range accessibility and delayed IME (2026-12-28)

Six completed jobs of diagnostic run
[52352827495](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52352827495)
at `af49e64` had the following fully verified method outcomes when
their ZIP digests and summaries were reviewed:

| Edition/API | Passed | Failed | Selected | Artifact ID |
|---|---:|---:|---:|---:|
| Normal/25 | 202 | 1 | 203 | 18075995371 |
| Compat/22 | 82 | 1 | 83 | 18074117798 |
| Compat-DEAT/22 | 82 | 1 | 83 | 18074726845 |
| Normal/28 | 31 | 1 | 32 | 18074213405 |
| Normal/30 | 5 | 1 | 6 | 18075706128 |
| Normal/31 | 50 | 2 | 52 | 18074709381 |
| Total completed | 452 | 7 | 459 | |

There were no incomplete or unexecuted methods in those six jobs.
**All 24 real VideoPipelineContractTest methods passed on API28**, where
the previous run crashed before completing its first method. All seven
API28 brand methods passed too, and both API22 compatibility editions
passed the stopped-ring test, DNS and ALAC contract groups. This is
actual runtime evidence for the repaired test paths, not a complete
coverage report or sealed replay.

The remaining common failure's newest accessibility tree shows a
disabled range owner and a separate content-description node with the
same bounds that still reports enabled. Compose can expose such a
description as a display-only child of the merged control; asserting
its enabled flag does not establish whether the real slider is enabled.
The instrumentation now resolves the exact label to a visible range
owner in its actual ancestor chain (with enclosing bounds), rejects
independent adjustment actions on the display-only label, and requires
the owner to expose the correct enabled state. For the disabled control,
it requires zero advertised adjustment actions and directly attempts
both accessibility scroll directions and, on API24+, set-progress:
each must be rejected. The original real cancelled drag, second drag,
touch, D-pad, unchanged volume/callback counts and re-enable assertions
remain. When re-enabled, the range must again be adjustable; on
API24+ an actual adjustment action must be advertised. Diagnostic
snapshots now include range and adjustment action information for
troubleshooting, including the known degenerate reported range on API22.

The API31 settings rebind test also regressed intermittently. It
committed the edit and moved focus to the correct non-editor, but the
Android 12 IME issued a delayed show after dismissal (the root was
panned up by 202 pixels). Production now observes the attached window
for up to three seconds on Android 12/12L after successful Done focus
transfer and reissues an insets hide only if the IME actually becomes
visible. It stops on row focus loss or window detachment, leaving a
subsequent editor's keyboard alone. The instrumentation additionally
requires the original unpanned, hidden-IME viewport to stay stable
for two seconds on these APIs, not just a transient sampled frame.
On other APIs it requires 300ms of stability. The test never dismisses
the keyboard itself.

The last three diagnostic configurations were still running when this
evidence was reviewed. The previous full matrix's 12/28 replays and
18/48 exact counters remain historical partial evidence; no new
four-edition coverage certification has been established. Local host
automation passed 136/136; the new Kotlin revision still requires
hosted Android compilation and runtime validation.

### Service-level consent, protocol isolation and settings traversal (2026-12-28)

Two more checksum-verified artifacts from run 52352827495 at
`af49e64` are now available: Normal/API32 artifact 18077305161
(51/52), and DEAT/API32 artifact 18076575764 (50/52).
This brings the eight completed focused jobs to 553 passing methods
out of 563 selected, ten terminal failures and no incomplete methods.
Both repeat the named-volume range failure corrected in the subsequent
`39fb07c` revision, whose hosted runtime has not yet started. DEAT/API32
also failed to reach the Developer options row after restoring the
un-panned, hidden-IME viewport (scroll 2188/3808, viewport 1080).
Unlike the API31 IME regression, its window bounds were already
correct; the failing assertion was finding the actual rendered row
within a long settings list. The accessibility search now traverses
overlapping three-quarter viewport increments and logs the requested
and settled scroll offsets and elapsed time. Its bounded traversal
budget is 30 seconds; all existing 15-second behavioral assertions,
the two-second stable Android 12 viewport requirement and real
visible-row/action checks are preserved.

The historical Normal report also identifies an uncovered branch in
the real service authorization entry point: the activity's previous
approval-dialog test called the approval manager directly. That
existing test now sets the actual receiver preference before binding
the service (and restores it during cleanup), starts the real bound
receiver, and submits non-loopback authorization requests through
`onConnectionRequest` for AirPlay and `authorizeConnection` for the
other protocols. It exercises Back denial, explicit denial and allow
through the actual UI for AirPlay, DLNA, FCast and Cast V2. The same
reserved peer address receives different decisions across protocols;
a repeated identical request must reuse its own temporary decision
without an additional prompt. Before each answer the actual service
request and bound ViewModel must agree, and the waiting thread must
still be blocked. Finally shutdown of the real server must release an
unanswered request with denial and clear the pending state from both
layers. No external network packet, fake approval manager or direct
dialog answer is used.

This existing method is now explicitly selected in standard, compat,
graphics and latest focused cohorts: Normal/API25 206, Compat/API22
86, Compat-DEAT/API22 86, Normal/API28 32, Normal/API30 8, Normal/API31
54, Normal/API32 54, DEAT/API32 54 and Normal/API37 30 (610 selected
method executions). Host coverage automation passes 136/136; Android
compilation and runtime remain pending. The complete replay and exact
coverage gates are unchanged.

### Live FCast admission and playback ownership (2026-12-28)

The final Normal/API37 artifact from run 52352827495 at `af49e64`
(18076601576, SHA-256
8758efff7e8379ebc73f74df6083271df82f5258d95bab00258eb3238b7f9f4b)
reports 26/27, with the recurring named-slider failure only. All nine
jobs now completed: **579/590 passed**, 11 terminal failures, zero
skips, incomplete or unexecuted methods. The failures were nine
sender-volume range assertions and two settings failures, already
addressed in the later revisions; retest required. The first three
jobs for the `39fb07c` diagnostic (52357148247) are now running.

The historical report shows gaps in the real service's playback-port
state and FCast protocol boundaries. A new instrumentation method
starts a real FCast TCP receiver on an ephemeral LAN port backed by
the bound AirPlayService playback port. It serves the bundled
40-second video fixture over loopback HTTP, with byte-range support,
and counts actual requests. While an AirPlay audio connection owns
the service, and again while an authenticated relay owns a mirror,
the exact FCast load command must receive the protocol error,
leave the existing session intact, open zero media HTTP requests
and preserve the client's connection (verified by heartbeat replies).
After the relay sends its end packet and relinquishes the display,
the same FCast socket sends the same load command: the real HTTP
fixture must be requested, the receiver must report a ready and
playing FCast-owned player, and real remote PAUSE and SEEK must yield
a paused service snapshot and ExoPlayer at 15 seconds with the same
session token. STOP must retire that owner. All endpoints are local
to the emulator; no external media or substitute player is used.
The fixture and service are released even on failure.

The new method is selected in standard, compat, graphics and latest
diagnostics, including all four editions. The nine profiles now
select Normal/25 207, Compat/22 87, Compat-DEAT/22 87, Normal/28 32,
Normal/30 8, Normal/31 55, Normal/32 55, DEAT/32 55 and Normal/37 31
(**617 selected executions**). A new host test ensures the method
cannot silently disappear from those cohorts. The host automation
suite passes **137/137**; Android compilation and current hosted
runtime are pending. Neither the production receiver nor any of
the 28 sealed replay and 48 exact coverage acceptance gates changed.

### Android 9 emulator color-buffer transport (2026-12-28)

The complete focused run [52357148247](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52357148247)
at `39fb07c` returned **604/606 passing method executions (99.67%)**,
eight of nine jobs green, two terminal failures, zero skipped,
incomplete or unexecuted methods. All nine artifact ZIPs were checked
against the GitHub-provided SHA-256 digests:

| Edition / API | Passed / selected | Artifact ID |
|---|---:|---:|
| Normal / 25 | 205/205 | 18075584918 |
| Compat / 22 | 85/85 | 18076766504 |
| Compat-DEAT / 22 | 85/85 | 18076516988 |
| Normal / 28 | 30/32 | 18077237907 |
| Normal / 30 | 8/8 | 18075888711 |
| Normal / 31 | 54/54 | 18076529797 |
| Normal / 32 | 54/54 | 18076593398 |
| DEAT / 32 | 54/54 | 18076919695 |
| Normal / 37 | 29/29 | 18076859760 |

All named volume ranges, settings traversal and Android 12 delayed
IME assertions passed. The remaining API28 failures were the real
scheduled AVC decode (26 distinct latched frames, none matching the
reference color) and independent CPU Canvas/ImageReader control
(expected green at both coordinates, observed black).

The API28 pipeline log contains 29 `updateHostColorBuffer: Unexpected DMA`
messages, including during both failing methods. The previous passing
API28 pipeline artifact 18074213405 contains zero occurrences. The
[Goldfish gralloc implementation](https://android.googlesource.com/device/generic/goldfish-opengl/+/868f84257a194212eca43bd76e0719275c9842f9/system/gralloc/gralloc.cpp)
shows that the warning occurs when neither DMA backing region is
available while the color-buffer update has selected the DMA path.
The [Android Emulator feature definitions](https://android.googlesource.com/platform/external/qemu/+/emu-master-dev/android/data/advancedFeatures.ini)
identify the DMA and direct-memory transport features.

The focused and exact sealed-replay workflows now request the explicit
non-DMA transfer path for API28 only (`-feature -GLDMA,-GLDMA2,-GLDirectMem`).
No app or instrumentation logic, test selection, image expectations,
coverage denominator, fallback verdict or mandatory replay is changed.
This is a targeted emulator configuration hypothesis, not yet a
verified fix. API28 must rerun with genuine matching CPU and AVC/GPU
pixels and the complete same-revision replay gate must still pass.
The earlier 604/606 diagnostic is not an exact coverage result.

### Full sealed replay audit after appearance integration (2026-12-29)

The API28 transport adjustment was verified by the next focused run
[52363137548](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52363137548):
all nine jobs green, including all 32 API28 methods (artifact
18080388636, SHA-256
07ad78771be7a0d84116c56336785384b376be543136ed4586dea44c332bee7d).
All 24 VideoPipeline and seven brand methods passed. The later
focused run [52380154783](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52380154783)
at `2208b15` also finished with nine green jobs.

However, the **complete** same-commit run
[52380154935](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52380154935)
failed all 28 required replays despite successful compilation and all
four sealed-input jobs. Downloaded all 28 emulator ZIPs and verified
their GitHub SHA-256 digests. The strict diagnostic ledger, using the
actual 611 discovered method identities per replay, classified every
selected execution with no duplicate or unexpected method identities:

| Edition | Required replays | Passed methods | Selected methods | Failed | Incomplete | Not run |
|---|---:|---:|---:|---:|---:|---:|
| Normal | 11 | 6683 | 6721 | 38 | 0 | 0 |
| DEAT | 11 | 6684 | 6721 | 37 | 0 | 0 |
| Compat | 3 | 1827 | 1833 | 6 | 0 | 0 |
| Compat-DEAT | 3 | 1812 | 1833 | 7 | 1 | 13 |
| **Total** | **28** | **17006** | **17108** | **88** | **1** | **13** |

Zero skips, 99.40% of selected method executions passed. This is **not**
a coverage percentage. All four SHA-256-verified report artifacts
(18097891042 Normal, 18098255645 DEAT, 18097416848 Compat and
18095814466 Compat-DEAT) contain empty completed-API arrays and
`target_met=false`. No exact current-revision metrics can be certified;
none of the 28 sealed replays is accepted. Partial method outcomes
cannot be merged as a passing replay.

The failure ledger exposed five high-frequency issues:

* About (20 failures): the revised UI scrolls its body; the old
  assertion required the copyright footer immediately after the
  version appeared. The contract now traverses the **actual** scroll
  accessibility action and requires each exact visible copyright,
  version and link label, clicks both external links, verifies their
  intents and missing-browser behavior, enters and exits the local
  licenses twice, and dismisses with Close. No text assertion removed.
* EGL (12 allocation-stage and 8 failed-startup failures): recent
  Goldfish drivers accepted the huge red-channel minimum that the
  previous config-allocation contract presumed impossible, while
  some reported a later failure stage. Both contracts now pass a
  deliberately invalid EGL config attribute enum to the real
  eglChooseConfig API. The distinct context and pbuffer failure stages,
  real successful pixel-producing retry, and resource-retirement
  assertions remain required. Normal EglCore requests are unchanged.
* DNS-SD (2 failures on API22): an empty TXT key was admitted by the
  older NsdServiceInfo implementation. The production registration
  boundary explicitly rejects that invalid key while registering the
  subsequent valid service. Existing exact TXT assertions remain.
* FCast (4 failures): receiving the version frame alone does not
  establish that readyClient has been published (the receiver assigns
  it immediately after the frame). The test now requires an actual
  ping/pong before invoking the player error callbacks, still requiring
  the first error to match the current FCast owner and the subsequent
  connection heartbeat.
* Settings (33 failures on API28, plus four isolated touch
  failures): trees reported descendants from different scroll positions
  despite the measured scroll offset. The traversal now refreshes
  each Android 9 node and clickable/checkable ancestor before making
  decisions. The real visible/action/focus/preference assertions and
  time bounds are preserved.

Remaining distinct failures include the Tools Miracast error
visibility, FCast queue-pressure measurement, narrow-video PiP and
relay blocked-sender shutdown, plus settings touch/focus cases;
these need further targeted evidence. The new fixes have not yet been
compiled or run on Android. The focused selection now explicitly
includes both About contracts and all four appearance contracts on
all nine profiles; all 22 settings methods and the Miracast retry
on API28; the failed EGL allocation stages on API37; the DNS-SD
regression on both API22 editions; and FCast ownership errors on the
receiver profiles. The nine profiles select 717 method executions
(Normal/25 216, Compat/22 97, Compat-DEAT/22 97, Normal/28 61,
Normal/30 15, Normal/31 63, Normal/32 63, DEAT/32 63, Normal/37 42).
The host automation suite passes 140/140. All four editions, 28
mandatory same-revision replays, 48 exact metrics and 100% thresholds
remain intact.

### Remaining full-replay transport, Tools and touch contracts (2026-12-29)

While the `d273593` compile and diagnostic jobs are executing
([52578360110](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52578360110),
[52578360208](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52578360208)),
address the other terminal failures found in the 28-artifact audit of
`2208b15` without changing the full replay inventory:

* DEAT/API36 (artifact 18095219652): the real FCast error queue
  reported 0 rather than 16. The connection's version frame precedes
  publication of the error recipient. Require a genuine PONG before
  gating the real executor, and again before the replacement client
  receives an actual playback error. The 16-entry limit, overflow
  disconnection, queue drain and independent new client checks remain.
* Compat/API25 (18096961676): the relay published its slow-network
  failure, yet the real blocked sender thread remained alive after
  socket close, with the peer still not reading. Explicitly shut down
  both I/O directions before closing the currently owned socket, then
  keep the existing five-second worker termination and message
  ownership assertion. Also assert the actual socket is closed and
  include its worker stack on failure. The authenticated real peer and
  bounded 120-packet queue are unchanged.
* Tools: Normal/API28 (18091213659) could not reach the Miracast error
  and Compat-DEAT/API22 (18096644439) failed an immediate absence
  assertion. Give the production scrolling body an optional
  ScrollState, defaulting to the same remembered state as before.
  The targeted fixture traverses that actual body in overlapping
  viewports. For absence, require the Miracast button and the next
  section heading (or the end of the restricted-edition body) in the
  same current viewport; for presence, require both button and exact
  error message. Require all three actual intent dispatches in order.
  Android 9 descendant and action-owner refreshes avoid treating a
  stale tree as visible. The independent remote diagnostic-dialog
  scroll test still exercises actual accessibility actions.
* Compat/API37 (18096552822): the narrow-video test did not enter real
  PiP after Home. Wait until the same resumed activity owns Android
  input-window focus with the same active session before sending Home.
  If the actual system PiP transition still fails, preserve relevant
  task-manager evidence in logcat. No explicit-PiP fallback and no
  relaxation of the paused-session, aspect-ratio or real-PiP checks.
* Normal/DEAT/API25 and Compat-DEAT/API22: the settings latency tap
  left the value at 250 ms. The previous two identical-coordinate
  events could be consumed for focus without creating an actual
  slider gesture. Both latency and adaptive buffer tests now locate
  the fully visible real range, dispatch a multi-event touchscreen
  horizontal finger drag to its midpoint, require the exact rendered
  midpoint while held and verify the preference remains unchanged
  until ACTION_UP. The existing exact persisted midpoint and
  subsequent reset/render checks remain.

These are targeted fixes and strengthened contracts, not new hosted
passing results. Both API22 editions now also select the stalled-peer
relay test and real FCast error-queue test; API37 selects the error
queue and narrow-video Home/PiP test; the graphics profiles select the
narrow-video test as well. All nine profiles select both preference
slider release contracts. New focused inventory: Normal/25 217,
Compat/22 100, Compat-DEAT/22 100, Normal/28 61, Normal/30 16,
Normal/31 65, Normal/32 65, DEAT/32 65, Normal/37 45
(**734 selected executions**). The host automation suite passes
142/142. No Android compilation or execution of these new changes
has been verified locally. The 48 coverage metrics, exact 100%
thresholds, 28 same-revision sealed replays and full test selection
remain unchanged.

### Cast V2 TLS recovery and intermediate diagnostic evidence

Diagnostic run [52578360208](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52578360208)
on `d273593` has six SHA-256-verified completed artifacts at this
checkpoint:

| Edition/API | Passed / selected | Artifact | Remaining failure |
|---|---:|---:|---|
| Normal/25 | 215/216 | 18169961354 | audio delay slider |
| Compat/22 | 96/97 | 18169986518 | audio delay slider |
| Compat-DEAT/22 | 96/97 | 18169279906 | audio delay slider |
| Normal/28 | 60/61 | 18170951310 | Miracast retry error |
| Normal/30 | 15/15 | 18169884336 | None |
| Normal/31 | 63/63 | 18171290805 | None |

These six jobs account for 545/549 (99.27%) focused executions, not
coverage acceptance; the other three diagnostic jobs were still running.
All 22 Settings and 24 VideoPipeline methods passed on Normal/API28.
The remaining four failures correspond to the slider and Miracast
contracts strengthened in `72862ab`, which still require hosted
confirmation.

Add a real Cast V2 TLS integration contract that rejects LOAD while
AirPlay or relay owns the screen, rejects the wrong destination,
invalid preferred URL (even with a valid alternative content ID),
embedded credentials, an oversized URL, DRM and unsupported MIME,
and checks that the recording playback port receives no load or
control side effect. Reuse the same TLS socket for a valid HTTP
audio LOAD with a preferred content URL, paused autoplay and explicit
start time; verify exact request and status metadata. Reject a stale
media-session STOP, accept SEEK with resume and STOP for the current
session, require terminal IDLE with zero supported commands, and
verify a final heartbeat. The Android listener, TLS handshake, framing,
request processing and reply serialization are real; the playback port
is a recording fixture, not a media decoder.

Include the test in standard, compatibility and latest focused
profiles, including both API22 variants. New focused inventory:
Normal/25 218, Compat/22 101, Compat-DEAT/22 101, Normal/28 61,
Normal/30 16, Normal/31 65, Normal/32 65, DEAT/32 65, Normal/37 46
(**738 selected executions**). The host suite passes 143/143.
Android compilation and execution of this new method still require CI.
No coverage threshold, exclusion, replay requirement, or release APK
was changed. The previous partial report is not a substitute for the
48 exact metrics and 28 accepted same-revision sealed replays.

### Completed focused diagnostic and API37 EGL driver crash repair

All nine jobs of diagnostic run 52578360208 (`d273593`) now
finished. The three additional artifacts were downloaded and their
published SHA-256 digests verified:

| Edition/API | Passed / selected | Artifact | Result |
|---|---:|---:|---|
| Normal/32 | 63/63 | 18170424562 | Pass |
| DEAT/32 | 63/63 | 18171066893 | Pass |
| Normal/37 | 41/42 | 18169829914 | EGL allocation method incomplete |

The full focused inventory for that source is **712/717 (99.30%)**:
four failed methods (three slider and one Miracast), one incomplete
method, zero skipped and zero not run. Both API32 editions, API31
and API30 passed their entire selected cohorts. This is not the
48-metric acceptance report.

Normal/API37 artifact 18169829914 (SHA-256
`53235d1e9479528e60fd49160030f38c09ee2392c88717b6f2662b53b5658879`)
shows a native SIGSEGV at address 0x63 (decimal 99) in
`libEGL_emulation.so!GfxstreamLog` inside `eglCreateContext`, after
successful completion of both other focused EGL methods. The
invalid-context-version fixture caused the emulator driver to crash
while formatting its diagnostic; instrumentation never finished
that method. Replace it with the standardized EGL_NO_DISPLAY
sentinel passed to the actual context allocator, and also use that
sentinel for the pbuffer allocator to avoid malformed driver sizes.
The real initialized display remains owned by EglCore for cleanup,
and at the pbuffer failure stage an actual ES2 context has already
been allocated. Require the exact EGL_BAD_DISPLAY error at both
stages; preserve the invalid config stage, no-current-context and
no-current-surface assertions, green pixel readback after every
failure, and idempotent closure. The ordinary constructor still
requests ES2 and a 1-by-1 pbuffer. No fake allocation, skipped stage,
or selected-test reduction.

Also add a real bound-service test that commits two distinct
preference configurations, waits for the actual audio renderer and
video pipeline to observe them, verifies all audio configuration
fields and the exact video margin, checks the stopped service is
not restarted or given a session, and restores the original persisted
keys (including absent keys) and live renderer settings. This is
configuration propagation evidence, not native audio output or a
pixel viewport test. Select the new method on standard, compatibility,
graphics and latest receiver profiles. Focused inventory:
Normal/25 219, Compat/22 102, Compat-DEAT/22 102, Normal/28 61,
Normal/30 16, Normal/31 66, Normal/32 66, DEAT/32 66, Normal/37 47
(**745 selected executions**). The host automation suite passes
144/144. Android build and runtime confirmation of both changes
remains pending. The exact four-edition coverage criteria and 28
same-revision sealed replays are unchanged.

### Focused run 52583615846 and current sealed replay triage

All nine focused jobs on `1a9f2b0` completed. All nine ZIP artifacts
were downloaded and checked against their published SHA-256 digests:

| Edition/API | Passed / selected | Artifact | Remaining result |
|---|---:|---:|---|
| Normal/25 | 217/218 | 18173096077 | audio delay draft |
| Compat/22 | 100/101 | 18172876097 | audio delay draft |
| Compat-DEAT/22 | 100/101 | 18172138295 | audio delay draft |
| Normal/28 | 60/61 | 18173596892 | EGL producer/consumer race |
| Normal/30 | 16/16 | 18172332176 | Pass |
| Normal/31 | 65/65 | 18173850535 | Pass |
| Normal/32 | 65/65 | 18172968263 | Pass |
| DEAT/32 | 64/65 | 18173082764 | Home/PiP transition |
| Normal/37 | 45/46 | 18171189998 | native EGL driver crash (already addressed by 2246f7c) |

**732/738 (99.19%)** selected methods passed, five failed, one was
incomplete, zero skipped and zero not run. Miracast and the new
real Cast V2 TLS contract passed. On `2246f7c`, the first three
focused artifacts (Normal/25 18174498609, Compat/22 18174222714,
Compat-DEAT/22 18174147434) are also digest-verified: 218/219,
101/102 and 101/102 respectively. The bound-service preference
contract passed in all three; the sole failure in each remains the
held audio-delay draft. Remaining jobs were still executing.

The ongoing complete sealed matrix 52578360110 (`d273593`) has
successful Normal API28/30/31/32/33 emulator jobs; the remaining
APIs are not accepted yet. Verify and repair the following failures:

* Normal/25 and DEAT/25 (artifacts 18173080054 and 18174592234)
  failed the audio-delay release. The focused method on later
  revisions still saw 250ms throughout the drag. In the actual
  Compose settings screen expose optional modifier parameters with
  unchanged default modifiers for the two audio sliders. The Android
  fixture observes the actual placed LayoutCoordinates, requires the
  whole layout area in the window, and dispatches the multi-event
  drag to its current local-to-window coordinates instead of virtual
  accessibility rectangle centers. Keep exact 500ms/adaptive draft
  text, range, unchanged preference while held, ACTION_UP
  persistence and disable/reset assertions. Log the actual layout
  and event positions to help investigate if the failure persists.
* Normal/API28 artifact 18173596892 shows the intentionally failed
  consumer retired SurfaceTexture while the real producer was still
  executing eglSwapBuffers (EGL_BAD_SURFACE). The fixture now blocks
  the first failed consumer until the actual producer finishes
  publishing and destroying its EGL window. Both actual pixel
 -producing retry and all retired-resource assertions remain.
* DEAT/API32 artifact 18173082764 records the real task as pinned,
  but mLastReportedPictureInPictureMode=false and PipTaskOrganizer
  deferring task info in state 3. The fixture had paused playback
  before waiting for decoder readiness. Require actual non-buffering
  progress, the 1:4 aspect ratio, then readiness and pause of that
  same session before Home. Whether this resolves the shell transition
  still requires Android evidence; no explicit PiP fallback or
  weakened platform/state assertion.
* Normal/API29 artifact 18172728621 passed the entire instrumentation
  inventory but crashed in the native recording smoke, in
  GoldfishGralloc::getHostHandle inside eglCreateWindowSurface.
  Try the existing non-DMA color-buffer configuration also on API29
  in both CI gates. This is an emulator driver workaround to validate,
  not an APK change or exemption from the real recording smoke.
* Normal/API35 artifact 18175655473 has two service playback
  readiness failures, following repeated MediaCodec::reclaim logs
  for the same c2.goldfish.h264.decoder. Try the platform software
  decoder emulator option already used for API37. Add a focused
  API35 job with the entire service contract class, preceded by no
  other class in that profile, plus all common UI contracts, so
  earlier player retirements and subsequent local/FCast media
  readiness are tested together. The complete sealed matrix still
  runs every test on all required APIs.
* Normal/API36 (18175485875) failed the FCast error-queue test before
  the PONG admission barrier added by 72862ab. The updated focused
  standard/compat tests have passed that method.

All listed failed replay ZIPs have been SHA-256 verified. New
focused count **808 selected executions across ten jobs** (745
previously selected plus 63 on API35). Host automation 145/145.
Android compile and execution of the proposed fixes remain pending;
the four-edition strict coverage gate is unchanged.

### Fullscreen transport UI regression (next current-APK revision)

Four more digest-verified ledgers from focused 52584662010
(`2246f7c`) are complete: Normal/API28 (18176305574),
Normal/API30 (18174839102), Normal/API31 (18175892839) and
Normal/API32 (18175719112). All selected methods in these four
jobs passed. They supplement the three prior API22/25 ledgers
with one held-delay assertion failing per job. These are focused
results on the intermediate revision, not accepted full seals.

The previous merged Normal coverage report (52290263121,
artifact 18058363373) showed the callbacks for the fullscreen
Play/Pause, toolbar Back and seekbar drag/release were not
executed. Add a real MainActivity transport contract:
* start a local 40-second fixture and observe a ready, paused
  ExoPlayer; require the download button to match the edition flag;
* touch Play, verify real position advancement, then touch Pause
  and verify the same session is paused;
* physically drag the actual seekbar, require scrubbing mode and
  the draft near the 20-second midpoint while the pointer is down,
  then release, check the settled player and published position,
  and require scrubbing mode and draft to clear;
* touch the toolbar Back button, require service/model inactivity,
  the player and session to retire, and Overview to reappear in
  the same activity.

Select the new method in standard, compat, graphics and latest
profiles, now **815 selected executions across ten jobs**.
The new method is also discovered by the complete sealed suite.
The host coverage-tool suite reports **146/146 passed**. Android
compilation and execution of the new method still require CI;
there is no new certified coverage percentage or weakened gate.

### Current runtime evidence and SSDP / settings input retirement

Focused run 52584662010 (`2246f7c`) finished with **741/745**
passing, four failures and no skipped, incomplete or not-run methods.
The final two ZIPs were digest-verified: Normal/API37 (18177065458)
47/47, including the real EGL allocation-failure/retry and Cast TLS
contracts; DEAT/API32 (18176970816) 65/66, with the automatic Home
PiP contract failing. This API32 result predates the prepared-decoder
Home change in 36469ed; keep the strict Android PiP callback/owner
requirement and await that newer runtime evidence.

Focused run 52595399951 (`e932a04`) now has three digest-verified
ledgers: Normal/API25 (18175364515) 219/220, Compat/API22
(18177650901) 101/103, and Compat-DEAT/API22 (18174939833) 102/103.
That is **422/426**, zero skipped/incomplete/not-run, on those
completed jobs. The new fullscreen play/pause/drag/release/Back
contract passed on all three, so the real UI transport callbacks
have execution evidence on these platforms. The held audio-delay
failure remains in all three; Compat also failed to locate the
touch editor following a model rebind.

The two verified Compat gesture logs show the actual delay slider
at y=928 in the 1080px window, with a fully placed layout and
correct window-local pointer positions but the draft stayed 250ms.
The adaptive slider passed at y=528. Arrange the actual slider in
the middle of the scroll viewport before starting the same held
gesture, observe Compose's final pointer pass without consuming
events, and preserve the exact draft, retained preference, release,
and reset assertions. For the rebound touch editor, search for the
live visible editable descendant through the scroll viewport rather
than relying on an earlier label snapshot. These are targeted
fixture changes; their efficacy must be confirmed on Android.

Full sealed run 52578360110 (`d273593`) on DEAT/API29 and API31
failed in ReceiverIntegrationTest (verified ZIPs 18175958728 /
18175258759). Both FCast error-queue failures preceded the PONG
admission barrier. DEAT/API29 additionally failed its exclusive
SSDP bind after stopping a successfully restarted listener (both
fault-start exclusive binds had passed). Require the original
scheduler exception, verify a real M-SEARCH response from the
recovered receiver, then verify the socket is closed and join the
actual retired listener and scheduler before the exact exclusive
bind. This checks real native resource retirement rather than the
timing of a close racing a blocked receive. A leaked socket or
thread still fails. No production networking change.

DEAT/API29 also crashed in `pipelineLifecycleEglWindowPublishesSuccessiveColorsToGpuConsumer`
(allocator stack from `EglCore.makeCurrent` in the GPU observer).
The non-DMA emulator options added after this failed run need to
be validated. Add a DEAT/API29 focused profile that replays the
complete ReceiverIntegrationTest and VideoPipelineContractTest
classes, in order, plus the common appearance and settings
contracts. Select the SSDP fault/recovery method on both Compat
editions as well. Current focused inventory: **918 selected method
executions across eleven jobs**. Host automation: **148/148**.
Full four-edition acceptance and the new Android execution remain
pending; no coverage exclusions, certification or relaxed gates.

### Fullscreen download start and cancellation through the actual activity

The historical merged Normal report (52290263121 / 18058363373)
showed a missed fullscreen download callback in MainScreen, despite
isolated toolbar and service download contracts. Extend the real
MainActivity transport tests: serve the 40-second fixture from a
loopback HTTP socket, wait for the actual paused ExoPlayer to buffer
the entire video, and preserve the exact player and session token.
Only after that, hold subsequent exporter requests without sending
a media body. On download-enabled editions require a physical touch
of the visible download action, an actual new HTTP request, the
indeterminate progress state in both service and ViewModel and a
real temporary export. Find its visible progress indicator inside
the original toolbar button, touch it, and require invocation of the
bound model action and cleared progress while HTTP is still held.
After releasing the blocked read (without any playable bytes),
require the exact temporary export to be deleted, the original
paused playback to survive and the download icon to return. On the
DEAT editions assert the control, progress, temporary export and
export request are all absent. Existing publication and direct
service contracts remain unchanged.

Select the new contract in standard, compat, graphics and latest
profiles: **925 selected executions across eleven diagnostic jobs**.
Host coverage-tool tests: **149/149**. The additional Android method
has not been compiled or executed locally. Prior complete and
diagnostic workflows were still processing; no new coverage metric
is certified yet. The strict 28-replay, 48-counter gate is unchanged.

### Verified focus completion and external restoration of the PiP task

The remaining seven focused ledgers from 52595399951 (`e932a04`)
were downloaded and SHA-256 verified: Normal/API28 (18177668953)
61/61, Normal/API30 (18177274084) 16/16, Normal/API31 (18177881935)
67/67, Normal/API32 (18179230499) 67/67, DEAT/API32 (18177354315)
67/67, Normal/API35 (18178743166) 63/63 and Normal/API37 (18180035736)
48/48. Combining those 389/389 runs with the three previously
verified ledgers yields **811/815 (99.51%)**, four failing methods
and zero skipped, incomplete or not-run methods. The automatic Home
PiP contract passed on the three graphics jobs and Normal/API37; the
complete API35 service class passed with the software decoder option.
The audio delay and rebinding failures on API22/25 still require
the newer fixture fixes to execute.

Two newly reviewed sealed replay failure ZIPs from 52578360110
(`d273593`) were also digest-verified:
* Compat/API22 (18179566345): the audio-delay release did not
  persist its midpoint. This run predates the later real layout,
  centering and pointer diagnostics.
* DEAT/API37 (18178193359): the FCast error queue and the native
  EGL allocation-failure crash both have subsequent candidate
  repairs already passing focused Normal/API37. Separately, the
  narrow video **entered** PiP but did not return to the existing
  resumed MainActivity after the test initiated an in-process
  activity start, leaving the launcher as the active root.

On the narrow-video path, use a real external Android activity
launch through the shell (matching the flags of the previous
reopen, not a forced stop/relaunch or a synthetic lifecycle
callback). Capture launch output and task-manager evidence on
failure. A background-process activity start/transition is a
plausible cause, not yet proven; the explicit PiP roundtrip keeps
its existing in-process launch. Strengthen the automatic path:
require the original prepared, paused ExoPlayer before Home,
during PiP and after return, both actual Android and Compose PiP
flags cleared, same resumed focused activity, same session owner
and ready paused playback. No relaxed assertion or fallback.

Add DEAT/API37 to the latest diagnostics and select both real
PiP roundtrips on graphics/latest. The exact failing edition now
has focused coverage of the EGL, FCast and PiP regressions.
Inventory: **979 selected executions across twelve jobs**.
Host coverage-tool tests: **150/150**. The latest active Android
run 52599150081 (`4f33f41`) has not published results yet. Neither
the new PiP fixture nor the entire four-edition coverage gate has
been certified on this revision.

### Accessible export cancellation and settled player controls

The focused run 52599150081 (`4f33f41`) published 11 digest-verified
ledgers: **898/925 passed**, one failed, one incomplete and 25 not
run. The DEAT/API29 job was cancelled partway through its real AVC
frame contract (75/101: all 66 receiver tests and nine video tests
passed); the missing executions are not successes. Normal/API25
failed to find the active download spinner after the HTTP export
had actually started. The newer focused run 52603822841 (`758fff8`)
subsequently passed that download contract and all three of the
previously failing audio-delay/rebinding checks: Compat/API22
(18185885475) 105/105, Compat-DEAT/API22 (18185765623) 105/105,
Normal/API25 (18184429759) 220/221. These three digest-verified
ledgers account for **430/431 (99.77%)**; the sole failing method
was the actual playback speed preset. Further jobs remain pending.

Expose the existing localized Cancel download label on both active
progress indicators, preserving their layout and progress semantics.
The component contract now tests both active cancel actions and
absence of unavailable controls; the real activity contract still
requires the actual HTTP export, exact temporary file and original
player/session ownership, then cancels by physically touching the
same toolbar control. DEAT must expose neither action. Select the
component contract on standard, compat, graphics and latest profiles.

For speed selection, wait for the refreshed accessible leaf and its
clickable owner's on-screen geometry to remain stable for 350 ms
before injecting a single real touch. A sliding panel may expose a
preset before it reaches the final touch coordinates; this hypothesis
requires Android confirmation. Preserve all actual player, service,
model, ownership, speed and silence assertions, with additional state
and screenshot evidence upon failure. No synthetic callbacks or
retrying failed assertions. Inventory: **987 selected executions
across twelve jobs**. Host coverage-tool tests: **151/151**.
The complete 48-metric/28-replay same-revision gate is still required;
neither focused pass rates nor planned inventory certify coverage.

### Reproduce sealed API28, API29 and API30 failures on their exact platform

Four additional focused ZIPs from 52603822841 (`758fff8`) were
downloaded and SHA-256 verified: Normal/API28 (18186390527) 61/61,
Normal/API30 (18185521570) 16/16, Normal/API31 (18186183705) 69/69,
Normal/API32 (18187246548) 69/69. Combining these with the three
previously verified ledgers gives **645/646 (99.85%)**, one failed
speed selection, zero skipped, incomplete or not-run. This is
diagnostic evidence from the previous revision, not a coverage
certificate. The following sealed replay failures from 52603821717
(same `758fff8`) were independently digest-verified:

* Normal/API30 (18186206506): the explicit PiP roundtrip entered
  PiP but its in-process launch did not resume the original activity;
  Pixel Launcher remained the active window. Use the same real external
  Android launcher invocation as the automatic PiP roundtrip, with
  the original activity and current receiver retained; both system
  and app PiP flags must clear, lifecycle must be RESUMED, focus must
  return and the same connected sender and ViewModel must survive.
  No new activity, forced exit, retry, or synthetic lifecycle callback.
* Normal/API28 (18186177458): HTTP export cancellation had cleared
  progress, retired its temporary file and retained the paused player
  but the final idle download label was not found. This predates the
  new accessible cancel label. Follow the fresh accessibility tree
  (refresh each descendant) and wait for the same actual toolbar
  button to settle after cancellation, requiring restored download
  and absent cancel affordance. Also directly test the component
  transition from determinate progress to idle and activate the
  restored download action. The possibility of a stale virtual node
  is a hypothesis pending Android confirmation.
* Normal/API29 (18185478605, GitHub job 162818618761): three methods
  of AirPlayVideoPlayerContractTest completed, then the emulator
  disappeared during playbackCanFinishAndReleaseWithoutObservers.
  Later shards could not connect to emulator-5554; the runner also
  reported connection refused on port 5554. The root cause of device
  disappearance is not established. Add an independent Normal/API29
  cohort with the entire AirPlayVideoPlayerContractTest class on the
  same GPU and API (no decoder substitution or test removal).

Select both actual PiP roundtrips, actual download start/cancel and
the component toolbar contract on Normal/API28, API29 and API30.
Keep all previous cohorts. The focused inventory is **1026 selected
executions across thirteen jobs**; **152/152 host coverage-tool tests**
passed. The new focused and sealed workflows still need execution
on this source revision. All 48 coverage metrics and 28 sealed
replays remain mandatory.

### 2026-12-30: full same-revision measurements, API29 decoder and calibration recovery

The complete sealed workflow 52620978016 on `736345d` published all
four coverage report ZIPs (SHA-256 checked against the GitHub artifact
metadata). **22/28** mandatory sealed API replays were accepted and
**25/48** metric counters reached exact 100%; no edition passed
its entire coverage gate. The reported percentages are unions of
successful, identical-build replays, not extrapolations and not
certification of the missing APIs.

| Edition | Artifact | APIs accepted | JVM instruction | JVM branch | JVM line | JVM complexity | JVM method | JVM class | Native exact metrics | All exact metrics |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| normal | 18208200762 | 8/11 | 98.1844% | 90.9534% | 99.4155% | 91.3924% | 98.4682% | 100% | 6/6 | 7/12 |
| deat | 18208375331 | 9/11 | 97.4094% | 90.6662% | 99.2828% | 90.8280% | 97.5648% | 100% | 6/6 | 7/12 |
| compat | 18208225759 | 2/3 | 98.0812% | 90.5892% | 99.3506% | 91.1557% | 98.5075% | 100% | 3/6 | 4/12 |
| compat-deat | 18207103448 | 3/3 | 97.4066% | 90.4406% | 99.3372% | 90.8082% | 97.7219% | 100% | 6/6 | 7/12 |

Compat native misses: branches 915/918, lines 1751/1754, regions
1506/1510; functions, instantiations and MC/DC are exact. The largest
JVM branch deficits across editions are SettingsScreen, MainScreen and
AirPlayService. Importantly, SettingsScreen's Android 12-specific
late-IME dismissal code (lines 779–786 in the measured revision)
cannot execute on the previous Compat API22/25/37 plan. Make API31
mandatory for both Compat editions, using the same sealed APK inputs.
This strengthens the gate to **30 sealed replays**, preserves all 48
exact metric checks and all previously mandatory APIs, and is verified
by the host matrix-versus-acceptance-plan test.

All thirteen focused ledgers from 52620977987 (`736345d`) were
downloaded and digest-verified: **921/1026 passed**, zero failed
assertions, zero skipped, two incomplete and 103 not run. Ten jobs
passed completely: Normal/API25 222/222, Normal/API28 65/65,
Normal/API30 20/20, Normal/API31 70/70, Normal/API32 70/70,
DEAT/API32 70/70, Normal/API35 63/63, Normal/API37 51/51,
Compat/API22 106/106, Compat-DEAT/API22 106/106. Both API28
download recovery and API30 PiP passed their sealed replays as
well. DEAT/API37 focused job 162854502704 had 51 not run due
to SDK package Android Emulator download Premature EOF before
boot. This does not indicate an app assertion failure; its sealed
API37 replay passed.

Six digest-verified failed sealed replay artifacts:

- Normal/API25 (18199197466), DEAT/API25 (18201452158): full Android
  instrumentation passed, but the separate real remote calibration
  scenario failed waiting for saved margin 4. Expose the actual
  Canvas preview's localized draft margin to accessibility, wait
  for the current draft after each physical key, require Tools
  window return and exact persisted value. Preserve cancel and
  both saturation bounds. Add a real activity accessibility
  contract for both bounds and save, without changing its artwork.
  Focused standard/compat also select the entire calibration class.
- Normal/API29 (18199805199), DEAT/API29 (18203441012): both lost the
  emulator at the exact fourth AirPlayVideoPlayerContractTest
  method, playbackCanFinishAndReleaseWithoutObservers. Focused
  Normal/API29 (18194665680) independently reproduced this at the
  same method (3 passed, 1 incomplete, 27 not run); focused
  DEAT/API29 (18193863159) lost the emulator during
  avcFramesReachTheDisplayWithScheduledAndImmediateRelease
  (75 passed, 1 incomplete, 25 not run). The recurring AVC path
  implicates the emulator decoder, not a proven app failure.
  Disable the host hardware decoder on API29 only, retaining the
  non-DMA GLES options and real Android software MediaCodec,
  rendering/pixel assertions, both whole diagnostic classes, and
  every sealed test. Candidate configuration requires CI replay.
- Normal/API35 (18201011427): ToolsScreenStateContractTest recorded
  OK (12 tests), but an ADB offline error prevented checkpoint
  collection. Later shards passed. Bound retries to reading the
  same coverage file on an explicit offline transport error;
  persistent offline, missing or empty bytes still fail. Never
  repeat instrumentation to fill an absent checkpoint.
- Compat/API22 (18205303737): seventeen lifecycle methods passed,
  then launchOnConnectBringsBackTheActivityOnlyForTheFirstSender
  first failed during service teardown; subsequent tests inherited
  it and the class timed out. Use regular activity finish rather
  than task removal for the reordered Android 5.1 activity, still
  requiring every observed activity destroyed and service lifecycle
  DESTROYED. Capture service bindings and task state on failure.
  Root cause is a candidate, not verified. Replay the entire
  lifecycle class for both focused API22 editions.

New diagnostic inventory: **1101 planned executions / 13 cohorts**.
Local coverage-tool regression suite: **157/157**. No Android SDK
runtime is available in this local executor; new Kotlin compilation,
emulator configuration, and all revised replay/coverage outcomes must
be verified by GitHub. No changes to the historical APK or Vega OS
projects, no published APK release, and no coverage exclusions.

### Target uncovered source lines shared by every published APK

The latest available exact counters remain those measured on
`736345d` (52620978016, 25/48 exact metrics). Workflow 52825611415
and focused workflow 52825611569 for `8cc223c` have not yet published
new artifacts. Do not carry forward a passing percentage for a newer
revision without its own verified artifacts.

To move beyond infrastructure and fixture recovery, compare the
JaCoCo XML line records from all four digest-verified reports
(18208200762, 18208375331, 18208225759, 18207103448). The intersection
of completely uncovered source lines identifies actual common
deficits, not just the largest percentages:

* BuzinWelcome.kt lines 146–149: the compact header never rendered
  in any edition. Render the actual welcome at a 360dp constraint,
  verify real visible non-overlapping vertically stacked brand/status
  bounds, start the bound receiver and require the running status,
  expand to 720dp and require horizontal alignment, then stop the
  same receiver. No accessibility-only replacement UI.
* MainScreen.kt line 928: toggle the real fullscreen mirroring debug
  overlay, check exact displayed codec/resolution, updated FPS,
  bitrate and client count, remove diagnostics and preserve the
  video surface, then use Back to return to the overview.
* ControlServer.kt lines 82–84 and 109–110: exercise real socket
  ownership when acceptor creation or Thread.start fails, require
  exception propagation, closure, independent same-port rebind,
  single-use worker retirement and a new successful HTTP server.
  In a second contract hold a real accepted TCP peer across stop,
  exercise bounded join expiry and caller interruption separately,
  verify preservation of the interrupt flag and real peer closure.
  The injectable thread factory defaults to the existing production
  daemon Thread; no listener or HTTP success is fabricated.
* VideoDownloader.kt lines 99–100: hold an actual HTTP export,
  invoke real Media3 cancellation and inject a post-cancel exception
  at that dependency boundary. Require exact temporary-file deletion,
  reset progress, no publication, then another independent actual HTTP
  export and clean cancellation. The production cancellation function
  is the existing Transformer.cancel call; no extra catch suppression
  or acceptance of failed export is added.

These five new Android contract methods remain part of the complete
sealed suite. Select all of them in standard, compat, graphics and
latest (including both DEAT editions), and select the two visual
contracts in the other cohorts. Diagnostic inventory:
**1151 planned executions / 13 cohorts**. The host coverage automation
suite passes **158/158**. Android compilation and runtime evidence
are pending: this executor has no local Android SDK. Nothing here
changes the coverage scope, limits, exact counter definitions, or
the 30 mandatory sealed replays. No APK release.

### 2026-12-30 — Notification denial, real receiver shutdown and playback transitions

Rechecked the SHA-256 digests and raw JaCoCo XMLs for the four reports
from 52620978016 (`736345d`). No newer coverage artifacts were available
when preparing this change. The 25/48 exact counters above remain a
historical measurement. The three partial native metrics in Compat all
point to the API < 23 decoder choice in `audio_decoder.h:443–448`. A
complete successful Compat/API22 replay is needed to measure that path.

* The emulator suite granted POST_NOTIFICATIONS before every launch.
  On API 33+ it now also starts the actual MainActivity without that grant,
  taps the system denial button, requires the app to return and the
  receiver to reach RUNNING while permission remains denied, then restores
  the suite's grant. Merging rejects API 33+ snapshots missing the new
  scenario. Existing API 37 local-network cases remain independent.
* Exercise the real FCast authorization and Cast V2 registration races
  during shutdown, including interrupted callers and a bounded listener
  timeout. Send non-finite string values over the FCast socket and check
  that playback remains unchanged. Require the DLNA acceptor to wait for
  the real shutdown interval when its peer is held.
* Drive the service's own Media3 player into a local DACP HTTP sender,
  hold the reply and change sender credentials. Cover absent adapters,
  failed activity launches and a stale stop-recording action. Preserve
  lifecycle cancellation and both debounce intervals with Flow.launchIn.
* Inspect two-finger consumption, independent indicator expiry, brightness
  overrides and unrelated volume events. The pinch loop now reuses its
  existing exact two-pointer check. SeekTriangles had no modifier caller.
* Add EGL display, initialization and binding failures with the platform
  EGL_NO_DISPLAY sentinel. Each case requires a fresh pixel-producing
  allocation. Assert a still-mounted fullscreen preview and actual absence
  of cancelled downloads on either side of API 29. Keep Android teardown
  diagnostics in bounded logcat records.

Host checks passed (161 coverage automation and 60 brand tests, plus
verify_brand.py). Focused inventory is **1,232 planned executions in 13
jobs**. Android compilation and runtime remain unverified locally because
the Gradle distribution could not be fetched and no SDK/emulator was
installed. All 30 required replays and all 48 exact counters still apply.
