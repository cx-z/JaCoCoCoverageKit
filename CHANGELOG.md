# Changelog

## 0.1.4

- Support JDK 17 and JDK 21 on Coverage Debug build hosts while preserving the
  actual compiler JDK in the immutable build and source-scope evidence.
- Compile the build-only inventory with `--release 17`, independently of the
  provider's JDK. Keep the pinned instrumentation profile and dependencies.
- Runtime AAR version is 0.1.4; collection, upload and APK identity contracts
  are unchanged. The service analysis installation remains independent.

## 0.1.3

- Package Coverage Debug with the standalone build kit. The build host needs
  the business checkout, matching Android toolchain and configuration. The
  report helper and server run separately.
- Freeze the exact kit and Inventory installation for each build. Verify
  original artifacts through registration, GET ready, APK identity and signing.
  Resume interrupted distribution with the same immutable materials.
- Preserve shared resource namespace origins and the existing manifest 2,
  class/source indexes 2, build-chain 3 and source-scope 1 contracts. Use a
  compatible CodeCoverageServer and follow its offline maintenance guide.
- The runtime AAR is versioned 0.1.3. Collection and upload behavior are
  unchanged. Cross-launch merging remains disabled.
- macOS validated. Linux compatibility reviewed, pending a native Linux run.

## 0.1.2

- Export fixed `android-source-scope/1` evidence using public Gradle/AGP APIs,
  including effective App source roots, separate non-App components, source
  identities and explicit completeness limits. Observed compiler inputs remain
  distinct from component-model facts.
- Include source-scope evidence in build-chain schema 3. Prepare requires the
  matching server capability before creating a context; registration rechecks
  compatibility before uploading new-format artifacts. Deploy compatible
  CodeCoverageServer source first. Exact replay of registered old artifacts
  remains supported; never patch an existing APK or Build identity.
- Add fixed-head model-only export and restricted submission commands for MR
  classification without building an APK or running tests. The server validates
  evidence; it does not run Gradle. Submission does not create a Build or Run,
  advance the Cycle head or schedule analysis.
- Preserve App/test shared roots and App-remapped sources. Directory or file
  names such as thirdparty, debug, generated or Test do not authorize exclusion.
  Generated-source provider dependencies precede model reads.

The runtime AAR is versioned 0.1.2 with unchanged collection/upload behavior.
Cross-launch merging remains disabled; all 0.1.1 runtime scope and device
acceptance limits still apply. This release does not enable Release/R8, native,
secondary-process or dynamic-code coverage. The distribution contains the AAR,
source archive and SHA-256 checksums, without host APKs or private runtime data.

## 0.1.1

- Limit queue recovery, counts, upload and local retirement to the current package
  Cycle. Other Cycles remain untouched; older Builds in the current Cycle retain
  their original upload identity.
- Persist retryable and permanent upload failures. Require strict, durably saved
  receipts before retiring payloads, manifests and local directories; recover
  interrupted retirement without releasing required confirmation records early.
- Add the isolated JaCoCo exec merge engine, frozen source groups, resource and
  gzip savings checks, exact provenance, aggregate rejection memory and packaging
  capability checks. **Cross-launch merging remains disabled by the SDK acceptance
  gate pending renewed physical-device validation.** Package capabilities and the
  public switch cannot bypass that gate. Original gzip uploads remain available.
- Preserve unknown or oversized standalone receipts without blocking valid
  current-Cycle uploads. Bound engine structure residency and heap allocations;
  resource rejection preserves raw upload eligibility.
- Add console delivery/failure/cleanup feedback and executable recovery, resource,
  equivalence and artifact verification tools.

Collection remains foreground every 30 seconds with best-effort background capture
and `getExecutionData(false)`. Capture failure or a full queue still permits upload
of existing pending data. This release adds no automatic networking, cross-Build
merge, same-launch latest-only replacement or recursive aggregation.

The server companion adds optional schema-2 `android-run-aggregation/1` provenance
and capability support. Install compatible server source before distributing a
future merge-enabled package; never patch an already registered Build. Source
declarations create no virtual source Runs and authorize no server deletion.

Supported scope remains internal main-process Coverage Debug on Kotlin/Java, with
minSdk 21 compatibility checks. Release/R8 host instrumentation, native coverage,
secondary processes and dynamic code remain unsupported. Desktop recovery and
API21 D8 checks do not establish physical reboot durability or universal device
compatibility. Completed local retirement prevents retransmission from that device
and does not support downgrade to the old local queue implementation.

The GitHub release distributes a standalone AAR and source archive, with SHA-256
checksums. No real host APK, execution data, credentials or device logs are included.
