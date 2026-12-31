## Standalone build verification

Run from the SDK checkout using absolute provider paths. The host harness now
requires `--kit "$KIT"` for its inventory. Its service installDist stays separate.

```sh
PYTHONPATH=build_tool python3 -m unittest discover -s build_tool/tests -q
PYTHONPATH="build_tool:build_tool/tests:$SERVER" python3 -m unittest verification.test_material_contract -q
python3 verification/verify_build_kit.py "$KIT" "$SERVER/ioscoverage/android_materials"
```

The first command needs no service source. The latter two are provider integration
checks. A full acceptance also runs fresh builds on clean repositories, compares
class/source/DEX and transform evidence, replays uploads and reads completion
through the report API. A packaging test cannot establish device behavior.

# Android registration and device verification

## Console regression checks

Run `JAVA_HOME=<validated-jdk-21> python3 -m unittest discover -s android_sdk/verification/tests -v`
from the platform directory. The runtime tests compile the real runtime, queue,
configuration and transports, substituting only the Android platform APIs and an
optional agent fixture. They use temporary queue files, real serial executors,
gzip loopback HTTP and strict receipts. The JSON test dependency is read from the
Gradle cache or `COVERAGE_TEST_JSON_JAR`. They cover unavailable capture recovery,
sanitized preparation failures, incremental snapshot/acknowledgement counts and
the absence of historical receipt reads during intermediate upload callbacks.
They do not validate Android lifecycle delivery, UI rendering, real JaCoCo output
or directory fsync/power-loss durability.

`verify_host_upload.py` now follows the host's “代码覆盖率” entry into the SDK
console. `host_coverage_console.py` locates the upload button and result state in
the observed, scrollable form, and reads completion without opening old status
dialogs or navigating back out of the console. Its navigation tests use synthetic
UI hierarchies, never a phone or service. Before any upload it requires the form
to show the isolated package default origin and no persisted user override;
it refuses a different destination instead of changing user configuration.
The actual host verifier still requires
the separately authorized isolated host context described below; local tests do
not substitute for its device/worker acceptance.

`verify_source_classification.py --result <completed-formal-directory> --output
<new-private-directory>` validates the original completion and replays JVM
nonmeasurement from frozen source, original line inventory and pinned JaCoCo
counters. It records every resolved/remaining unknown, unchanged measurable
counts, sidecar SHA/size, runtime and process peak RSS. It never edits the source
result, DB, APK or exec. Use a real host result for capacity evidence; a fixture
does not establish host resource budgets. New production results publish this
sidecar through the normal immutable analysis path.

P2 development also provides `verify_build_registration.py` for freshly built
T08 fixture contexts: real HTTP registration, GET verification, APK signature,
private distribution and exact replay, with no APK repacking. It requires
`--work`, new `--output`, and `--apksigner` paths. This is separate from the P1
repacking adapter below.

`verify_runtime_upload.py` uses an already installed, separately authorized
disposable SDK validation APK. It observes its SDK UPLOAD button, creates an
isolated server, registers the actual Build, temporarily reverses the fixture's
loopback port, verifies SDK gzip uploads/receipt cleanup, and removes only that
mapping on exit. Arguments: `--work`, new `--output`, `--adb`. It never proves a
formal report or target-host acceptance. Do not use it with business packages or a
real service endpoint. Use the current device matrix and tasks development status for actual acceptance coverage.

This verifier consumes the existing P0 fixture's original compiler/class archives,
pre/post compiler source digests and APK DEX. It freezes those source bytes in a
new temporary Git repository, adds schema 2 metadata to a copy of the APK, aligns
and signs that copy with a temporary fixture key, and verifies the signature.
It then exercises the real HTTP server and private process worker with a new
isolated registry/database/runtime. It does not install the APK or touch a deployed
service. Repacking/signing here is a test adapter, not the T08 build plugin.

From the platform directory (all paths below should be absolute):

```sh
python3 android_sdk/verification/verify_p1_server.py \
  --output /private/tmp/p1-registration-unique \
  --jdk "$ANDROID_JDK_HOME" \
  --build-tools "$ANDROID_BUILD_TOOLS" \
  --execution /private/tmp/p0-captured.exec
```

Use the cached JDK 21 / Android build-tools 35.0.0 and the P0 primaryDebug exec.
The output directory must not exist. The P0 fixture outputs and helper installDist
must already be present as described in ../p0/README.md. The verifier checks
pre/post source snapshots before using them; changed/missing inputs fail instead
of silently rebinding the current source. It does not rebuild or alter the host.
All commits made by this harness are inside its newly created temporary fixture
repository, never inside a workspace repository.

Expected: Build creation and exact replay, durable Run receipt, one persisted
generation, explicit android_analysis_not_available from the production worker,
and no increment on Run replay. evidence.json records input digests and receipts;
APK, class bundle, temporary signing key, SQLite and evidence stay under --output.
No real credentials are used. This proves P1 receipt/dispatch, not device SDK
retention, a usable Android report, or final target-host/iOS acceptance.

## P2 production-path and device verification

`serve_host_pipeline.py` creates only a new isolated registry/runtime/Cycle and
runs actual prepare → build → register → GET/APK/signature → private distribution.
Use `--jdk` for the packaging host JDK and optional `--analysis-jdk` for the
independent service JDK. The fixture records the packaging JVM's actual version.
It never repacks the APK. `--resume` only resumes frozen validation and exact
registration against that stopped disposable runtime. The service can receive
explicit device uploads and uses the real process worker/formal analyzer.
`create_runtime_fixture.py` creates a source-only Activity fixture in a new temp
Git repository; its fixture commits never mutate a workspace repository.

`device_queue_matrix.py` is restricted to `coverage.fixture.p2`. It observes the
actual upload/status controls, checks private queue byte identities and applies
503/409/wrong-receipt/held-response faults only through `http_faults.py` in the
isolated service after real Run commit. Cases cover finite retries, actual read
timeouts with concurrent periodic saves, force-stop before receipt, complete
staging recovery, capacity failure and receipt-based cleanup recovery. The last
case constructs the exact post-receipt/pre-unlink state from original server
bytes; it is not a physical power-loss claim. Existing old-Build pending objects
must retain their identity and payload. All outputs remain private runtime data.

`verify_device_union.py` uses normal Activity A-only/B-only launches, actual SDK
snapshots/HTTP and completion-validated ReportStore reads. It verifies strict
partial red, unloaded red, same-Build OR and repeat counts. Full Build inspection
is separate from MR diff, including independent source roots.

`verify_formal_analysis.py --failure-controls` operates only on an offline
runtime copy. It runs the real isolated worker/lease/scheduler/report reader,
proves corrupt input cannot replace latest success, and recovers the exact
Cycle-published/orchestration-unpublished window. Full deployment/resource
acceptance, T11/T12 inheritance and T15/T16 final field acceptance remain separate.

`verify_host_upload.py` reads the already-opened host Debug controls and requires
normal initialization snapshots plus no prior automatic upload. `--receipt-types`
returns a fractional size and numeric received_at after real persistence; the SDK
must retain every object, then acknowledge exact replays with normal receipts.
It waits for the real async report and reads main/independent source files.

These P2 upload scripts retain their historical in-object receipt assumptions.
Do not use their receipt-retention or corrected-echo retry expectations to accept
the 0.2 alignment candidate: confirmed objects now retire completely, and invalid
strict echoes become persistent permanent failures. Use the alignment tools below
and the completion-validated report reader for the current candidate.

`verify_pending_device.py` uses preserved old-package objects and a new empty
runtime to exercise actual 202 receipts, durable server retention and later exact
Build promotion. It never edits the old object's Build/launch/payload.

`create_runtime_negative_fixture.py` and `verify_runtime_unavailable_device.py`
exercise missing and real older runtimes. A test-only Application bootstrap
initializes the real old offline agent before providers without generating a
probe entry or exec; this isolates the SDK version check from an uninitialized
agent. These APKs are negative controls outside the distribution/analysis gate.

`verify_helper_failures.py` feeds altered ID/name/probe framing from a real exec
into the real locked helper, then executes actual timeout and JVM-failure
controls. Every case must fail without engine output. This complements the real
worker/latest-success and publication-window controls, rather than substituting
for them.

`verify_worker_rejection.py` intentionally poisons only an already successful
disposable service with a new wrong-class-ID Run. The real HTTP request commits
and schedules it, then the actual Java helper must fail while that input and the
previous completion-verified report remain. Do not run against a deployed runtime;
there is no negative-input deletion or success recovery shortcut for that Build.

`verify_engine_profile.py` validates the common bounded-computation derivative
without consumer code. Required arguments are `--java`, `--helper`, `--agent`
(upstream runtime Jar), `--d8`, `--android-jar`, and a new `--output` directory.
It reproduces the exact derived SHA in UTC and Asia/Shanghai, verifies the only
changed upstream class, rejects an already derived input, reproduces the default
ASM budget failure on generated Java control flow, executes original/instrumented
code with JVM verification, captures real exec, creates a real report and checks
D8's exact class/name/probe binding. Optional `--compare-classes` compares every
instrumented byte identity in an existing original-class archive against upstream.
The Java probe lives under `verification/java`; no production runtime hook is used.

`verify_formal_analysis.py` allows 600 seconds for full host archive verification
and immutable report publication. This verification wait does not change the
production helper's 120-second timeout, heap, process group or lease bounds.

## P3 development verification

`verify_history_structure.py --java <jdk21/bin/java> --output <new temp directory>`
compiles and executes independent A/B/local-edit/shift/restore/control versions,
runs the production helper, and checks production formal history decisions with
unchanged current counters and partial red. It reuses only the P0 offline JVM
execution harness, not the P0 proof implementation.

`verify_history_pipeline.py --output <new disposable pipeline output>
--java <jdk21/bin/java> --gradle <gradle8.13> --apksigner <build-tools35/apksigner>` exercises
two real registered fixture APK Builds, exact archived class JVM exec, HTTP upload,
production process worker and formal detail reads. Its dedicated temp-source guard
prevents use against business repositories or deployed services. It requires the
History fixture added to the source-only runtime fixture and a running isolated
`serve_host_pipeline.py`. This is JVM exec of APK-bound originals, not new device
execution or T15/T16 acceptance. Full P3 matrix/UI acceptance remains separate.

`verify_graph_history.py` and `verify_kotlin_graph.py` compile independent fixed
Git fixtures, capture real JVM exec and use production normalization/proofs.
They cover branches/loops/exception slices, changed guards/catch types, symbols,
root/module/source rejection and Kotlin cross-file inline/reified/default/lambda/
coroutine origins. Class IDs come from actual ClassInventory, and inputs retain
real source Git commits and class/exec/engine hashes.

`verify_p3_pipeline.py --output <new /private/tmp directory> --java <jdk21/bin/java>
--gradle <gradle8.13> --apksigner <build-tools35>` owns a fresh runtime/source Git,
builds/registers two APKs, produces independent APK-bound JVM exec, uploads via
HTTP and uses the production worker. It verifies B with no Run, then B zero hits,
exact-ref history, C with no Build plus late A, local evidence corruption, bad exec
preservation, immutable issued views and real report/source credential reads. It
stops only its own service on exit and preserves all inputs/results.

`serve_p3_browser.py --pipeline <that pipeline directory> --output <new temp dir>`
serves those real resolver outputs to production Web and extension content/API/DOM/
viewport/renderer code in a neutral browser fixture. Only GitLab/message transport
is substituted. Browser checks cover inline/parallel, fold/unfold/scroll, exact row
SHA rejection, late responses, four-state equality and separate formal/MR ratios.
This does not install an extension into a production GitLab tab or replace T15.

## P4 runtime-copy resource verification

`verify_p4_runtime.py --source <stopped disposable host pipeline> --output <new
/private/tmp directory>` copies its runtime, inventories every managed file by
size/SHA, runs production cleanup dry-run/apply, verifies zero Android byte
changes, and runs the current process worker/report reader. It samples its own
process descendants every 0.5 seconds and records per-process Python/Java RSS,
elapsed time, managed growth and method-structure bytes. Sampling is an observed
lower bound, not a heap limit or a multi-Build throughput guarantee. Analysis
failure remains a failing exit code. All outputs stay outside Git.

Use only stopped disposable inputs. This does not snapshot live databases,
authorize real cleanup, install APKs or replace T15/T16 field tests.

## Android/iOS 0.1.6 alignment automation

Use `test_alignment.py` and `test_runtime_console.py` under `tests/`, plus runtime
`testDebugUnitTest`, for current-Cycle isolation, durable error states, exact
confirmation, interrupted ordered deletion, group/rejection dependencies, bounded
preparation and frozen HTTP batches. `EngineResourceHarness` runs a million-entry
valid raw shape under `-Xmx256m`, requires a bounded resource rejection and verifies
raw gzip preparation remains possible. `obsolete-crash` injects abrupt exits during
obsolete aggregate retirement without its own receipt, including durable identity
publication and manifest/namespace removal. `marker-sync` keeps directory fsync
failing after marker unlink across repeated maintenance with the same and a new
owner, asserts source receipts stay byte-identical, and checks successful namespace
sync precedes release. It also models a non-durable marker unlink reappearing;
this explicit JVM fixture is not an actual reboot. `receipt-routing` and the real loopback
runtime test preserve unknown/foreign/oversized records while allowing current
pending upload; routed current corruption still fails strict validation.
These cases extend V02/V08/V10/V13/V15/V16; they are not device evidence. Android platform fsync is stubbed on the JVM:
these fixtures prove recovery decisions, not power-loss durability.

`verify_exec_merge.py --java <jdk21/bin/java> --helper <verified-installDist>
--output <new-private-directory>` compiles Java and Kotlin 1.8.10 fixtures, obtains
real upstream-agent exec, calls the production merger and compares full probe/session
facts, helper method/line data and every XML instruction/branch counter. It checks
partial and unloaded classes plus input-order/duplicate idempotence, without rebuilding
or modifying the helper. `verify_runtime_artifact.py --aar <runtime.aar> --java ...
--sdk <sdk-root> --output <new-private-directory>` verifies the eleven-class relocated
closure, packaged license/provenance and D8 API-21 output. Its source paths are SDK-root
relative; external paths may be absolute.

V01–V20 mappings and unresolved D01–D06 belong to the platform execution document.
No desktop test authorizes device installation/reboot, deployment or release.

## Authorized host alignment checks

Keep the host checkout and all source submodules at their verified MR/gitlink
identities. Use a separate checkout when the original workspace has changes.
`serve_host_pipeline.py` creates Cycles through the storage facade, including its
current round contract. An APK-only aggregation capability must remain outside
the Build manifest; `build_tool/tests/test_gates.py` checks the production bundle
identity against the real server manifest validator.

`alignment_device.py` observes the existing launcher, Debug entry and SDK console,
including Android's uppercase button labels. It reads selected Build directories
without rewriting the SDK queue. Its completion check requires the finished
operation heading as well as a receipt status; subsequent periodic captures can
prefix that status without reopening the completed batch.

`build_device_instrumentation.py --target-application <authorized-package>
--signing-json <owner-only-private-json> --java <java> --sdk <sdk> --output <new-dir>`
builds a separately signed test APK. Install only with device authorization. The
driver reads exact current-Build sources and invokes the installed APK's actual
merger and multipart gzip preparation. It writes only its own cache outputs,
does not submit Runs or enable the production merge policy, and measures RSS,
high-water increment, elapsed preparation and coarse operation durations. These
measurements do not establish system stopping latency or approved production
budgets. Pass a JSON array of queue-relative source directories as instrumentation
argument `sources`; the instrumentation class is
`platform.coverage.verification.DeviceMergeInstrumentation`.

Copy its outputs and the exact original sources into a private directory, with
`sources.json` entries containing `path`, `metadata`, `size` and `sha256`.
`verify_device_merge.py --pipeline <pipeline> --device-output <copied-output>
--java <java> --helper <verified-installDist> --output <new-dir>` revalidates frozen
artifacts and every original class. It compares complete probe/session facts and
all full helper XML/method-line counters under the existing helper resource
bounds. It never skips method structure to obtain a passing result.

After separate authorization for real exec uploads to the private loopback service,
`verify_alignment_faults.py --adb <adb> --pipeline <pipeline-or-build-view>
--output <new-private-dir>` operates an already-open SDK console. The runtime
symlink of a Build view must point into that same isolated service. It injects
responses only after real durable Run commit: three 5xx/read-timeout attempts,
permanent wrong receipts/409 across app process restart, periodic capture during
timeouts, process exit before receipt followed by exact replay and complete local
retirement, and temporary disconnection of only the owned USB loopback tunnel.
Permanent originals remain untouched. A real-device sudden reboot remains a
separate evidence requirement; the phone's Wi-Fi/mobile network settings are not
changed by this verifier.
The verifier retains failing artifacts and never clears app data or relaxes SDK
gates. All signing input, APKs, exec, metadata, UI dumps and results belong outside
Git and knowledge documents.

`build_device_instrumentation.py --kind resources` builds the separate D05 driver.
It uses the installed target APK's owner, preparation and network executors with
copied real sources in a private cache queue. It never changes the live SDK queue
or its production merge policy. `verify_device_resources.py --pipeline <same-private-pipeline>
--sources-tar <read-only-original-queue-backup> --sources-list <private-selection-json>
--instrumentation-apk <driver.apk> --adb <adb> --output <new-private-dir>` validates
source identity, metadata/payload digests, exact group and installed driver bytes
before running 2/32-source raw-versus-merge comparisons and the 33-source boundary.
Both modes have the same real agent capture load and 30-second cadence. Short
deadlines and memory/disk/request limits are separate negative cases; they record
the actual worker return and deadline overrun. Whole-prepare duration remains a
coarse upper bound on operations, not a stopping-latency measurement. Logical and
allocated queue bytes are distinct from volume free-space observations.

The experimental 512 MiB process/128 MiB increment limits are fixed test inputs,
not approved production budgets. Results remain `approved: false` until complete
device evidence is reviewed. `--skip-install` requires an exact installed APK SHA;
it cannot silently reuse an old driver. `--offline-fixture` restricts the run to
one two-source negative fixture and forcibly excludes network cases. Test fixtures
must be labelled separately from genuine host execution and never count as host
equivalence evidence. Some device installers require manual biometric confirmation
for a new test APK. An installation wait/failure produces no D05 acceptance result;
do not disable the device's security mode or treat a compiled driver as a device pass.

`--extended` repeats normal resource comparisons, then uses 1/2/3/4-second
preparation deadlines and an offline `operations` mode. The latter times actual
streaming SHA, file reads, raw framing, multipart gzip and the production engine's
final upstream reader with empty visitors. These are recorded separately from
the checked engine traversal and whole-worker elapsed time. A deadline is a
maximum local preparation time; it excludes network transmission. Artificially
short deadlines are negative tests, not new production ceilings. A first tiny
fixture can legitimately pass the savings rule; require an actual
`insufficient_savings` result for no-benefit acceptance. Reserved all-zero fixture
Cycle identity is permitted only in the isolated offline test queue with networking
forbidden; it never changes the live package/runtime Cycle.

The test APK builder packages all three verification instrumentation entries so
the same signed test installation supports engine, resources and durability.
`verify_device_durability.py` prepares `stage_snapshot` and `stage_receipt` boundaries
in a dedicated `no_backup/coverage-verification/<test-id>` queue using actual agent
bytes and strict real server receipts. It never issues a reboot/power command or
clears application data. The matching `recover_snapshot` / `recover_receipt` calls
require `--previous-stage <exact-ready.json>`, a changed kernel boot identity and
the driver's changed Android boot counter; receipt recovery uses actual ordered
retirement. Preserve before/after evidence and the physical restart method.
Each forced restart needs user authorization and manual hardware action; an App
restart or ordinary menu reboot is not sudden-restart evidence. Stage markers are
private diagnostics and cannot substitute for SDK confirmations. Canonicalize
only the newly owned test root to handle Android data-path aliases; never relax
the SDK's path validation or rewrite an existing source identity.

`verify_final_alignment.py --pipeline <registered-final-build-view> --adb <adb>
--output <new-private-dir>` verifies the already installed APK against registered
bytes, enters the host's existing Debug/console controls, checks the new-process
default and no implicit uploads, then uses the actual runtime upload API through
the UI. A private response hold scoped to that Build preserves exact originals
after real server commit for full helper comparison; releasing it lets strict
confirmation and ordered retirement complete. It also verifies explicit merge-off
raw uploads and the next process's default. `--existing-execution` uses only
genuine later pending after an observed lifetime-memory fallback; it never revives
confirmed sources or changes budgets. Preserve that fallback as its own result.

The resource driver captures the current production choice/policy before testing
and requires them to remain unchanged, so it works both before and after an SDK
policy is validated. `--smoke` performs only two-source offline raw/merge preparation,
with no uploads. An existing exact USB source/destination mapping can be reused
without changing/removing it; conflicting mappings reject, and only mappings
created by that invocation are removed. A report validation wait timeout remains
a timeout even if the production analysis later finishes; a subsequent read of a
completed immutable report is a separately recorded verification, never a reason
to increase the production helper's heap/CPU/time limits.

Use `python3 verification/compare_build_materials.py OLD.zip NEW.zip` for trusted
provider fixtures at the same commit and variant. It checks class rows, source
files, generated outputs, compiler/packaged transitions, DEX rules, modules and
scope facts. Review installation, exporter, plugin, artifact and task input hashes
separately. These are genuine observations and may change across builds.
