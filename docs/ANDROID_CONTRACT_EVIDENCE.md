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

## Relay playback session isolation (next diagnostic)

The focused check additionally selects all 10 methods of
`RelayPlaybackContractTest`, for 67 source-selected methods at this
revision. The previous 57-method diagnostic remains independent and is
allowed to finish instead of being cancelled by a newer push.

The relay playback worker now owns its PCM queue, timestamp anchor and
output for its lifetime. The two additional contracts model an audio
write that remains blocked beyond the bounded stop join (including a
throwing stop), and allocation/write failures followed by successful
recovery. They verify the retired output cannot consume the replacement
queue or release the replacement output. Existing real Android
`AudioTrack` and renderer contracts remain in the selected suite. These
changes await Android execution; all 84 coverage-automation tests passed.

## Verified 57-contract Android diagnostic

- Source: `83c44bee28934230b457872deaa14e17ad4e6633` (normal, API 25).
- [GitHub Actions run 51961659396](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51961659396):
  job completed successfully, including compilation and emulator execution.
- Artifact 17916279973, SHA-256 independently verified:
  `045f08756388805676a9127a1022b4fa65772c6295e4b407b4fafdedbc3f0905`.
- All six transcripts were independently checked against the exact selected
  test method identities from the historical source: 21 + 3 + 16 + 8 + 5 + 4
  = **57/57**, with no failures, skips, duplicates or unexpected methods.
- This proves the listed Android contracts for that revision, not coverage
  acceptance for later revisions or all editions.

## Video pipeline lifecycle recovery (next diagnostic)

Four additional focused contracts bring the source-selected plan to 71
methods. They use real EGL and Android surfaces to cover partial input
allocation failures, failed frame consumption, concurrent release/restart,
and real decoder replacement after input-surface loss. The GL worker retires
its resources even when initialization or drawing fails; a new worker waits
for the prior worker to exit. An existing decoder on an abandoned surface
is discarded and the next valid keyframe can initialize a fresh decoder.
The fresh Android run is required; these contracts are not yet measured
as passed or as coverage gained.

## Queued AirPlay command ownership (next diagnostic)

The service now gates posted native video commands with both the receiver
adapter identity and handle, so even a reused native pointer cannot make
a queued command from a retired receiver valid. A Stop or last disconnect
received immediately after the first queued Play can end that playback
even before its session token was published. When an existing session
token was available, teardown still targets that specific token and
cannot stop a replacement.

The new real bound-service contract requires the first two queued loads
to execute and then terminate, first through Stop and then through the
last disconnect, and a fresh sender to open and terminate its own
session. The existing queued replacement/shutdown contract is also
selected. The focused plan now selects 73 contracts; Android execution
and fresh coverage measurement remain necessary.

## Verified 67-contract Android diagnostic

- Source: `f92ccdc88cf89485e7bf4eae355d814604d3a6c2` (normal, API 25).
- [GitHub Actions run 51962171884](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51962171884):
  compilation and all Android runtime contracts completed successfully.
- Artifact 17918060892, independently SHA-256 verified:
  `e765cc348b5bd9552ba156e27d9fa819a5a62e0f2256d6a87e0f3f8081e23bee`.
- All seven transcripts independently matched the historical source's
  expected test identities: 21 + 10 + 3 + 16 + 8 + 5 + 4 = **67/67**.
  No failures, skips, duplicate or unexpected test identities.
- This includes the real AudioTrack and injected relay audio worker
  replacement/failure contracts. It is runtime evidence for that commit,
  not a new four-edition coverage report.

## Atomic relay delivery and playback retirement (next diagnostic)

Authenticated network reads and decoding remain outside the relay
monitor. Packet delivery is now ordered with session replacement and
retirement, preventing an already-decoded packet from reaching the
replacement playback owner. Service relay teardown runs within the same
ordered callback rather than posting a later unowned cleanup. The
existing AirPlay takeover behavior is retained.

Two real authenticated peer contracts exercise an old packet waiting
for ownership and an in-flight callback while Stop waits. A bound
service contract requires the old mirror's session and playback to
retire before the next listener is published, then exercises a fresh
peer's independent ownership. Four existing service relay contracts
also join the focused plan. Each requested source-prefix group must
independently match at least one test, without duplicate test identities.
The fresh Android diagnostic selects 80 methods in total.

## Network recovery lifecycle (next diagnostic)

Network observer setup is now transactional: callback registration failure
retires all attempted callbacks independently and leaves the receiver
service available, even if platform cleanup also reports an error.
Repeated start/close is idempotent; restart creates new callback
identities, and a callback from the retired observer cannot enqueue a
check against its replacement. A failed platform network query is not
treated as a verified disconnect. The existing real default-network
and VPN transition tests remain unchanged.

Four new Android contracts use an injectable registration boundary and
the real main looper to verify the API-specific registration policy,
partial setup and cleanup failures followed by recovery, distinct route
transitions through an intermittent query error, and a retired callback
versus the replacement's actual scheduled debounce. They are selected
alongside the prior 80 methods, bringing the focused plan to 84.
The local coverage automation remains 87/87; fresh Android and full
coverage validation are still required.

## Verified 73-contract Android diagnostic

- Source: `98f821f0340031617fe58a42c2791d844de29f2b` (normal, API 25).
- [GitHub Actions run 51962973039](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51962973039):
  build and emulator job completed successfully.
- Artifact 17918113392, SHA-256 independently verified:
  `544cdd9dd0208f5e87c2a0e6f910c81129e52304478318a7d742c155e7a63300`.
- The source-selected historical plan and all nine raw transcripts were
  independently matched: 21 + 10 + 3 + 16 + 8 + 5 + 4 + 4 + 2 =
  **73/73**, with no failures, skipped, duplicate or unexpected tests.
- This includes the real EGL pipeline failure recovery/decoder
  replacement and queued AirPlay service ownership contracts.
  It does not certify later revisions or four-edition coverage.

## Verified 80-contract Android diagnostic

- Source: `84dbb7fefb9645da2fcb2821f8655fba0a867723` (normal, API 25).
- [GitHub Actions run 51963468548](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51963468548):
  compilation and emulator execution passed.
- Artifact 17918567402, SHA-256 independently verified:
  `56ee8ada3049d90421255084750663c6576c9c9fba643b08693cd60427730507`.
- The nine raw transcripts matched the historical source-selected plan:
  23 + 10 + 3 + 16 + 8 + 5 + 4 + 4 + 7 = **80/80**, without failures,
  skipped, duplicate or unexpected methods. This includes the new
  relay session-replacement and in-flight delivery regressions plus
  the existing real bound-service relay contracts.
- This is successful runtime evidence for that revision, not an
  acceptance result for a later revision or all four editions.

## Android DNS-SD discovery lifecycle (next diagnostic)

Multicast lease acquisition is idempotent, and partial acquisition
errors retire their owned resources. DNS-SD registration and TXT errors
are isolated per service so the receiver can remain available and
another service can still register. Registration listeners are owned
before calling the platform; immediate or asynchronous failure and
unregistration callbacks retire only their own listener. Release
clears ownership before invoking platform cleanup, attempts every
service independently and finally retires the multicast lease.

Four new contracts exercise real Android NsdServiceInfo descriptions
and platform registration callbacks at the injected backend boundary:
partial lease acquisition/cleanup failures and reuse, malformed TXT
plus synchronous registration failure and valid TXT preservation,
immediate/late registration callbacks and replacement identity, and
independent unregister/lease cleanup followed by new registration.
The shared focused plan now selects 88 methods; the 90 local coverage
automation tests pass. Android execution and exact coverage
measurement are still required.

## Verified 84-contract Android diagnostic

- Source: `e967bde188530217a959df9f0360cf57da7a5f29` (normal, API 25).
- [GitHub Actions run 51964254559](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51964254559):
  compilation and emulator execution passed.
- Artifact 17917988894, SHA-256 independently verified:
  `b1116d1b72f2260e12573e8e24682f3c643b24f07bbedecdb28b8813ae321f8e`.
- All ten raw transcripts matched the historical source-selected plan:
  23 + 10 + 3 + 16 + 8 + 5 + 4 + 4 + 4 + 7 = **84/84**, with
  no failures, skipped, duplicate or unexpected methods. The four new
  network recovery tests are included.
- The four DNS-SD contracts and the newer native/compatibility changes
  belong to later revisions and are not certified by this result.

## Cast V2 request, media-session and TLS identity contracts

The experimental URL-media receiver now accepts only non-negative
integer request IDs within the signed 32-bit bound. Its error reply
never tries to parse an invalid ID a second time; it omits the invalid
ID and preserves the live TLS connection and existing media session.
This does not enable Google device authentication or protected content.

A failed media replacement must not publish a new media-session ID or
overwrite the previous accepted media description. The load attempt
still consumes its existing rate-limit window, and only successful
player acceptance commits the replacement. When the player rejects
the request before changing ownership, the previous session remains
available for status queries; recovery accepts a later valid load.

The actual AndroidKeyStore-backed TLS key manager only returns the
certificate or private key corresponding to its selected RSA server
alias, returns no client identity, and supplies a fresh certificate
array. The listener uses that same manager; TLS trust is not weakened.

Three new integration tests exercise the real key manager and TLS
listener: exact server alias selection and certificate reuse,
malformed IDs that cannot stop an active session or disconnect the
sender, and rejected/recovered replacement loads with exact session
IDs, URLs and player events. The focused plan now includes all sixteen
Cast V2 socket/key-manager contracts and all six command-boundary
contracts alongside the previous 88 methods, for **110** selected
Android tests. The 90 local automation tests passed; these newer
Android contracts and exact coverage remain to be verified in CI.

## DLNA HTTP listener and complete request boundaries

The control listener is idempotent while active, cannot acquire a new
listener after its single-use worker pool has stopped, and clears its
advertised bound port on stop. Unsuccessful bind attempts close their
allocated server socket before fallback; if every attempt fails, a
later start can retry unless the server has been explicitly stopped.

Incomplete HTTP headers return an error before dispatch, and the
header-size limit includes the final four-byte terminator. Conflicting
case-insensitive Content-Length headers, non-decimal lengths and
unsupported framing are rejected before playback approval; an identical
repeated length is accepted. The valid 16 KiB header and 256 KiB body
boundaries remain supported. The prior body-truncation, overload,
SOAP fault and callback safety contracts remain unchanged.

Three new boundary tests exercise the actual listener and loopback
clients: exact header/body limits and complete termination, repeated
start/stop and actual port release, and both failed bind and allocation
paths followed by recovery on a healthy socket. The existing invalid
framing contract now also verifies that no approval request is issued.
All eleven HTTP boundary contracts plus the two selected real DLNA
listener integrations extend the focused Android plan from 110 to
**123**. The 90 local coverage-automation tests continue to pass.
Fresh Android execution is still required.

## Verified 88-contract Android diagnostic

- Source: `d330bbbc8c1c2a9336036fcb304846ea67a86b96` (normal, API 25).
- [GitHub Actions run 51965157479](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51965157479):
  compilation and emulator execution passed.
- Artifact 17919237965, SHA-256 independently verified:
  `15f4649da525c577a67a0d584acc8d1c388009b0497e701cc695f13a0ec25f56`.
- All eleven raw transcripts matched the historical source-selected plan:
  23 + 10 + 3 + 16 + 8 + 5 + 4 + 4 + 4 + 4 + 7 = **88/88**,
  without failures, skipped, duplicate or unexpected methods. This includes
  the four new DNS-SD lifecycle/registration contracts.
- This is historical runtime evidence, not acceptance of the newer
  four-edition coverage matrix.

## Decoder inventory recovery and Annex B restart boundaries

A repeated platform decoder inventory failure now returns no decoder rather
than escaping the recovery path. The preferred and fallback queries are
bounded; later selections can recover on the real inventory. Software
selection treats a stale capability entry as unavailable and continues
through the remaining candidates. An unavailable AVC or HEVC measurement is
not evidence to select an untrusted HEVC decoder; forced and trusted
selection retain their previous policy.

The decoder restart classifier recognizes both three- and four-byte Annex B
start codes, as well as zero padding, AVC IDR/SPS and HEVC BLA/IDR/CRA
and VPS/SPS NAL types. Forbidden-bit headers, emulation-prevention octets
and ordinary reference slices do not qualify. A new instrumentation
contract uses actual fixture access units and a platform MediaCodec: a
short-prefix reference slice cannot start the decoder, a short-prefix IDR
must reach its input queue, and subsequent frames must retain that instance.

Two new decoder selector contracts, all 26 selector methods, and the
additional video pipeline contract extend the focused plan from 123 to
**150** source-selected tests. The 90 local coverage-automation tests pass;
the new Android methods and all exact coverage counters still require
fresh CI evidence.

## Verified 110- and 150-contract Android diagnostics

Both normal API 25 diagnostics completed compilation and actual instrumentation.

| Source | Run | Artifact | Verified SHA-256 | Exact methods |
|---|---:|---:|---|---:|
| `e60db55f0c406cb5e36b3b3a111901976aabc3ff` | [51966372961](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51966372961) | 17919796271 | `833211f4b06f0fb7782dec9c8ccd2ae33dbd9d48fc75bce3e07ab344d51d9d60` | 110/110 |
| `c08679d5ac20322dc04b6023bf96c821806fd28e` | [51967695092](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51967695092) | 17919739995 | `43dc3b90b88a7c0320936e3a92b5becfd50571a42bc9796118ea58a25317fcfd` | 150/150 |

The archives were independently downloaded and hashed. Every raw transcript
was verified against the selected method identities from its own historical
source, with exactly one start and one successful completion per method and
no skips, failures or duplicates. The second result covers the actual decoder
inventory, all HTTP boundaries, the Cast TLS/socket contracts and the
short-prefix AVC restart. These are runtime diagnostics, not exact coverage
certificates for the four editions.

## Playlist, editor, and retained-frame regressions

The complete matrix for source `40ab48f5a6d2baf753312e28d4802b2eda9c6581`
([run 51963845927](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51963845927))
has reported failures, despite four successful sealed builds. Representative
verified failed archives include normal API 25 (17919863253, SHA-256
`6b4efb39fb4a92feb13db26ee81a874a8543eee8b96a9a0a4aee018745f2a17d`),
normal API 31 (17919689165, SHA-256
`426254056d58752166da79c652690d540b03b620d8fb65fdc48248137711e34e`),
normal API 32 (17920112261, SHA-256
`07bcb0aea1ba36a034ece8ebd4db84b9de994268306671963877611451e515f4`),
and DEAT API 25 (17921805940, SHA-256
`2730730df1b56bd66bc70369f357ce8faad4be6c92c91c60b036ea0ec0c6bf65`).
The raw transcripts identify playlist pause/command reset, settings
rebind/IME/scroll, and API 31/32 rendering failures. The latter still report
gfxstream lost/invalid ColorBuffers even using swangle. API 32 has additional
accessibility/window failures. No failed replay contributes accepted coverage.

Player actions now query their live command permissions and playWhenReady
rather than relying on the last rendered snapshot. The real playlist test
checks independently that the platform player revoked both commands and the
actual rendered transport controls became disabled (not merely absent). The
settings rebind test drives the touch editor using an actual pointer action
on the TV host, requires the actual IME Done to release focus and persist
the edited value, and lets the new viewport compose before continuing the
bounded search. It still verifies both models and their exact preference
values. The touch editor explicitly clears focus even if captured.

Negotiating a different video size now requests a repaint of any retained
frame. Both late-size pixel tests require the expected image immediately
after setting the size, without an unrelated margin update or another
frame. The viewport uses current EGL dimensions and a consistent layout
snapshot. Pixel expectations are unchanged; the API 31/32 graphics failures
are not yet resolved or attributed solely to the emulator.

The selected diagnostic includes these four additional UI/pixel methods
(**154** total), and the sealed matrix retains every test. Fresh Android
execution is required.

## Verified partial 154-contract diagnostic

Source `e1b5620ade8cb64e6c6412df8d83903bcfa2a62d`, normal API 25,
[run 51978151750](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51978151750).
Artifact 17924227129 independently downloaded and matched SHA-256
`f2b09a505ebdfb82ef5afd9ed96a483cfb5ca065e00672fd4ee90a0c53dae421`.
The source-selected methods and raw transcripts independently confirm
**153/154** successful methods; this workflow is failed, not green.
In particular the actual playlist contract and both strengthened late-size
pixel contracts passed. The only failure was the settings rebinding test,
before editing, because global pointer injection encountered a system input
consumer (UID 1000) and Android denied INJECT_EVENTS. The fixture now
delivers real DOWN/UP events to the owned settings decor, converts screen
coordinates to window coordinates, requires a visible in-bounds target and
verifies actual focus, IME Done, and all original preference assertions.

## Cast listener shutdown and platform-specific diagnostics

The normal API 37 matrix archive 17921660786 from run 51963845927 matched
SHA-256 `b67160ce15e8f890aae5bf10db4fd2b058ea8e87dd11d402f66d5ec6fdabda2d`.
Its actual pending-approval Cast V2 shutdown test found that a new TCP
connection could still succeed after close. The listener now uses a bounded
idle accept timeout, treats an idle timeout as a poll rather than a fatal
error, and awaits retirement of the accept thread after closing its socket.
Client ownership is independently synchronized so the accept loop can
retire without acquiring the lifecycle lock; a client awaiting UI approval
is not joined by close. The pending-approval test now also requires the
accept thread to be retired, and the new idle contract requires it to survive
multiple poll deadlines and then refuse a new connection after close.
The actual API 37 result must still validate this correction.

A differential renderer contract uses a real EGL window as the producer
instead of a locked software Canvas: it submits a green frame before
display attachment and a red frame after attachment, requiring both exact
painted colors and actual SurfaceTexture consumption. It supplements, not
replaces, the existing Canvas and real MediaCodec pixel contracts.

The Android diagnostic workflow now selects independent platform cohorts:

| API | APK | Source-selected methods |
|---:|---|---:|
| 22 | compat coverage-enabled | 52 |
| 25 | normal | 156 |
| 31 | normal | 42 |
| 32 | normal | 42 |
| 37 | normal | 19 |

The API22 cohort uses the same isolated-emulator root preflight as the full
sealed replay and includes the actual native ALAC, audio and Oboe contracts.
It builds with coverage instrumentation (these JNI methods are absent from
ordinary debug APKs), records the real root identity, and retains its own
raw profiles after success. APIs31/32 run the complete video pipeline class,
the affected accessibility/UI cohorts, and the playlist/IME contracts.
API37 runs every Cast V2 integration and the affected playlist/IME tests.
Every cohort records the actual API, selected APK/test-APK SHA-256 and raw
method transcripts; the runner fails on missing, skipped, duplicated or
failed methods. These remain diagnostics: their profiles cannot be merged
into the separately built sealed four-edition matrix. The acceptance gate
remains all 28 sealed API replays and all 48 exact coverage counters.
All 97 local automation tests pass, but the new Android executions are
required before claiming corrections or coverage.
