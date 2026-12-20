# Changelog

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
