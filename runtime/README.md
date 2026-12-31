# Android runtime AAR

SDK version: **0.1.4**. The build kit supports packaging with JDK 17 or 21 independently of the report helper. Runtime collection and upload behavior are unchanged. Cross-launch merging is currently disabled by the SDK acceptance gate pending renewed device validation of the internal memory guard. Raw gzip remains available even with the exact frozen package contract. Publication and deployment remain separate.

This independent Android library is not the P0 synchronous snapshot exporter.
It builds using the validated AGP 8.10.1, JDK 21 and SDK 35. It is built locally as an independent AAR; remote publication/deployment is separate.

Coverage Debug uses the non-exported init provider to call `CoverageRuntime.install(application)` early. The same singleton serves Debug upload/status controls; `status()` reads a volatile
status string. Network access occurs only for explicit Run upload or console
health/probe actions. Secondary processes remain unavailable. Ordinary Debug/Release
must not include the AAR or metadata asset. The opt-in Gradle exporter supplies both only in Coverage Debug.

One scheduled serial executor owns initialization, foreground 30-second
snapshots, best-effort background snapshots, upload snapshots, queue enumeration,
receipt acknowledgement and batch state. A serial preparation executor reads frozen
sources and computes exec/gzip; a separate single network executor sends fixed
requests. Workers never mutate queue/batch state. Blocked preparation/HTTP cannot
block periodic disk saves. Capture always uses getExecutionData(false).
The SDK checks both envelope JaCoCo version 0.8.16 and the locked runtime API's
full version 0.8.16.202610240946. Missing/wrong runtime yields no synthetic exec.

Private no-backup data is partitioned by Build/main/launch/run; installation and
launch IDs are random. Each completed object retains original metadata,
credential/origin, SHA/size and exec. Files and directories are synced before
atomic publication. Over-installation does not rebind pending objects. There is
no IPC, latest-only deletion, automatic networking or background upload service.
Only the validated current package Cycle participates in recovery, counts, upload
and retirement. Other Cycles/unknown objects are retained and ignored; old Builds
in the same Cycle keep their own original identity and credentials.

Uploads gzip the multipart body, retry the original object at most three times
for transport/5xx failures, reject redirects and retain rejected/unknown receipts.
200/201/202 receipts require matching Run/Cycle/Build/format/digests/size/state and
typed flags, integral JSON size and string received_at. Fractional size is not truncated into an accepted echo. Receipt bytes are synced before confirmed exec cleanup; restart
rechecks and resyncs a surviving receipt before cleanup. Queue capacity is 128 MiB;
full capacity fails snapshotting visibly, preserves all pending data, and still
permits explicit upload of earlier objects. Complete interrupted temporary objects are SHA/identity checked, re-fsynced and atomically promoted under their original Build/launch. Incomplete objects are retained and count against capacity. Current-Cycle raw state.json persists pending/uploading/retryable/permanent status,
batch-attempt count/time and stable error codes without changing original metadata.
Network/5xx retries reuse exactly one gzip body at most three times. Authentication,
raw preparation, encoding, state or receipt commit failures stop the batch.
Original permanent errors are retained and excluded from automatic direct retry.
A successful HTTP response must pass strict echo validation and durable local
confirmation before it completes any source.

Compilation alone does not prove power-loss safety or Android lifecycle behavior.
Actual device failure/recovery gates and remaining acceptance status are recorded in the tasks development status. SDK distribution, performance/resource budgets and full lifecycle operations remain separate from P2.

## Consumer independence

The runtime must not branch on a consumer's project name, package prefix,
product flavor, vendor dependency or business class. Application/variant/Build
identity comes from validated metadata and is retained on each immutable object.
Host Debug navigation supplies the entry; the SDK owns the independent native
detail Activity through `CoverageRuntime.install(application).openConsole(activity)`.
Generic build/engine
compatibility belongs in the common tooling, with explicit version/identity and
resource bounds, rather than consumer-specific runtime behavior.

## Coverage console

The non-exported `CoverageConsoleActivity` has the same form and operations as
the iOS SDK console: current Cycle/Build/variant, pending and validated receipt
counts, latest snapshot size/time, manual coverage upload, editable server URL,
address source, Save, Restore package default, GET `/health`, test-file upload,
request results and application settings. The merge switch explains unavailable package contracts or an unaccepted SDK policy.
The current SDK policy is unaccepted and defaults off pending renewed resource
validation. The package contract and public switch cannot bypass that gate.
The summary separates durable retryable/permanent raw failures, received objects,
aggregate-delivered sources, preparation/gzip sizes, fallback reasons and cleanup
errors. Local counts shrink after retirement; they are not a permanent ledger.
The SDK-owned day/night palette follows the iOS console: blue/white primary
actions, secondary surfaces with blue labels, a rounded URL field and status
panel, plus orange/green/red working/success/failure headings. Typed presentation
state supplies the status color without parsing messages or altering operation
availability. The theme applies only to the console Activity, not the host app.
The header centers its title using a trailing spacer matched to the measured
back-button width, preserving symmetry when the available width changes.
Width synchronization is posted after the current layout traversal so the
initial spacer update triggers a fresh measurement.
The Activity skips re-rendering the same immutable snapshot, so idle polling
does not continuously rewrite text or reset selection.

Opening the console and saving/restoring an address do not send requests.
Only a normalized URL is persisted in private SharedPreferences. User edits
allow http/https private or link-local IPv4 and non-empty `.local` roots with an
optional port 1–65535. User info, non-root paths, query, fragment, public IP and
general DNS names are rejected, matching the iOS boundary. Restore removes only
the override and displays the current package metadata URL.

A manual console action validates the typed URL, saves a changed override and
freezes the destination for that operation. Run uploads retain each original
envelope, Cycle/Build, payload and restricted token; only the request destination
changes. Failed or mismatched receipts retain data under the existing rules.
The public no-argument `upload()` also uses a saved override, and otherwise keeps
each envelope's original destination for compatibility. The console's unchanged
package default follows that same trusted-envelope route, including loopback-only
isolated fixtures. Manually edited or saved overrides still require the LAN-root
validation above; package defaults never authorize arbitrary loopback edits.
No token is copied to
preferences, UI or errors. Health is unauthenticated; the probe uses the current
package token, uploads only generated JSON and validates size/SHA echo. Neither
diagnostic follows redirects. Leaving the page stops UI polling; an explicitly
started operation remains runtime-owned and can complete without the Activity.

The serial runtime owner publishes immutable console state. The main-thread
Activity only renders and forwards intent; read-only counts do not trigger
queue cleanup. Configuration and health require the configuration store, probe
requires validated package metadata/token, and coverage upload requires the queue
and configuration store. These operations do not require a working capture agent:
when a new snapshot cannot be captured, existing pending objects remain uploadable
with their original tokens. Restore additionally requires a package default URL.
Upload-preparation errors update the sanitized public `status()` as well as the
console message, preserving legacy observers' failure signal.

Counts are owner-confined and fully checked at initialization and upload batch
boundaries. Successful snapshot saves and receipt acknowledgements update them
incrementally; callback rendering never traverses historical receipts. A storage
failure invalidates the cached counts rather than claiming confirmation, with a
boundary recheck restoring accurate counts. Receipt acceptance and payload cleanup
always retain their existing disk validations, independently of display counts.

Existing `status()`/`upload()` APIs remain available. Rebuild the
standalone AAR before building a new Coverage package; ordinary Debug/Release
continue to omit the runtime. Local validation uses `assembleDebug`,
`testDebugUnitTest` and `lintDebug`; these do not establish target-device visual
or lifecycle acceptance.

## Strict completion and retirement

Self-contained version-1 confirmations under `receipts/<run>.json` contain only
original metadata/digests/size and whitelisted strict echoes, never credentials.
An aggregate receipt binds every inherited identity and explicit source field.
Receipt routing tolerates absent/wrong-shaped metadata and oversized or malformed
unknown records without changing them; only an explicitly current-Cycle record
enters strict validation, where corruption still blocks confirmation.
Raw `uploaded` counts mean direct receipt only; aggregate source completion does
not rewrite original manifests. Complete 0.1.0 envelope/receipt pairs are converted
to a durably published self-contained record before releasing either old file.

Startup, actual Activity count 0→1 foreground transitions and manual batch completion
perform idle recovery/retirement. Periodic capture never maintains files; the entire
preparation/send/retry batch protects its inputs. Confirmed payloads are verified
with a 64 KiB streaming SHA buffer, deleted and namespace-synced before state/manifests;
exact empty directories follow, confirmation records release last. Recovery re-syncs
file/directory ancestry through the canonical no-backup anchor, including missing
paths after partial unlink/rmdir. Cleanup errors preserve required evidence and
never turn delivery into an upload failure or trigger networking. Unknown temporary
files pin ownership evidence; symlinks, unexpected types and identity mismatches
never authorize deletion. No recursive Build deletion or cross-Cycle cleanup exists.

## Offline exec merging (gated)

The AAR contains eleven Java-only upstream JaCoCo 0.8.16 exec/data/session classes
under a private relocated namespace. Build-time source hashes, license and
provenance are in [vendor](vendor/README.md); report, ASM, JDK tools and the device
agent are excluded. `ExecMergeEngine` bounds framing, UTF/session lengths and
probe allocation and a conservative resident-structure estimate before upstream decoding, validates each entry before upstream
OR, writes in stable class/session order and completely rereads output.

Only frozen, unconfirmed, upload-eligible originals with identical Cycle/Build/
device/app/variant/runtime/original connection credentials can group. At least two
launches are required; no same-launch substitution, cross-Build or recursive merge.
Aggregate metadata uses a fresh Run and sorted schema-1 provenance. Permanent
aggregate rejection persists against exact source identities and output size/SHA;
a fresh envelope cannot bypass it. A historical match skips only that group;
a newly received permanent aggregate error stops the batch. Disabling merge keeps
raw sources eligible under their own direct status and preserves all confirmations.
Earlier failed aggregates retire only after every exact source is independently
confirmed; required completion records remain pinned while dependencies survive.
Before removing an obsolete aggregate manifest without its own receipt, the owner
publishes a credential-free version-1 identity under `retirements/<run>.json`.
Recovery checks its exact sources against independent strict confirmations, resumes
only that exact directory, and syncs the deleted namespace before releasing this
identity and then the source confirmations. It is never an upload receipt. Unknown
files or changed identities retain the record and necessary confirmations.
Recovery first re-syncs `retirements/` and its directory ancestry even when no
marker is visible. A prior unlink whose directory sync failed cannot authorize
source-confirmation release; repeated sync failure stops retirement and retains
the confirmations until that namespace boundary succeeds.

Prepare freezes `android-run-aggregation/1` into APK metadata. Old/unknown contracts
use raw gzip; runtime never queries capabilities or infers support from health.
The API `setCrossLaunchMergeEnabled(boolean)` affects only the next manual action
and cannot bypass the acceptance gate. Repeated install preserves this process's
choice. The SDK-owned policy currently keeps merging unavailable pending renewed
device validation of its memory guard. All packages use original gzip until that
gate passes; an exact package contract alone cannot enable it.
No public API can supply or expand the internal resource limits.

Frozen ceilings: 32 sources, 32 MiB total input/output, 64 KiB canonical
metadata, 2,000,000 entries, 8,000,000 probes per entry and cumulative, 4096 sessions,
4096-byte UTF fields, 5 seconds preparation, 8 MiB complete gzip, at most 8× largest
original request, savings at least 128 B and 5%, at least 256 MiB free disk. An additional 32 MiB conservative
resident-structure ceiling counts entries, UTF storage, probes, indexes and sessions;
it can reject a group before numeric entry/probe/wire limits are reached. The engine
checks Java heap headroom with a 16 MiB reserve before upstream block allocations,
output-buffer growth and result copies. Each source/output reader checks the frozen
process policy before decoding and periodically during traversal; output writes and
full rereading are guarded too. These bounds narrow merge eligibility, never raw
framing or server acceptance. They do not guarantee survival against unrelated
concurrent memory exhaustion. Process
RSS lifetime high-water is limited to 512 MiB and peak-minus-batch-baseline
increment to 128 MiB. Unavailable memory evidence or any failed limit forces raw
fallback. Time checks cover reads, engine traversal, writing, gzip and durable
publication. Engine deadlines/interruption report resource fallback. Individual
operations can overrun; no parallel fallback starts before worker return.
Resource acceptance separately measures checked traversal, whole preparation,
unchecked calls and deadline overrun under a 250 ms observed-response criterion.
These measured acceptance conditions are not a real-time scheduling guarantee or
a claim that untested devices/loads have identical performance.

Compare the sum of complete deterministic raw multipart gzip bodies with the exact
aggregate body including provenance; send precisely the prepared bytes. Fallback
happens only before sending. Requests never change format after transmission starts.
The server still validates actual exec/class bindings, stores only real uploaded
Runs, and retains original inputs; source declarations authorize no server deletion.

Verification: `verification/tests/test_alignment.py` (real-file fault/recovery),
`test_runtime_console.py` (runtime/frozen HTTP batches), runtime JUnit (engine,
canonical JSON and transport), `verification/verify_exec_merge.py` (Java/Kotlin
full upstream/helper equivalence), and `verify_runtime_artifact.py` (AAR/D8 API 21).
All use disposable outputs. Desktop success does not establish D01–D06, coverage
installation, sudden-reboot durability, publication or deployment. After complete
retirement, local retransmission and old-SDK downgrade are unavailable. New builds
must use a fresh prepare/Build identity; never replace an already registered APK.
