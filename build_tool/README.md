# Coverage Debug build gates (T08)

This production build path is separate from the P0 snapshot JSON and P1 APK
repacking adapter. It exports all supported packaged classes from public APIs,
including source, generated inputs and precompiled artifacts. Read the tasks
development status for the actual device/report gate; registration alone does
not prove runtime acceptance.

## One command from the provider kit

Use the provider's unpacked `android-build-kit/1` on macOS or Linux. Keep the kit
read-only and separate from private configuration, work and output. Its scripts,
JARs and AAR are portable. Install Python 3.9+ (standard library), Git, JDK 17 or 21,
Android SDK 35 and build-tools 35.0.0 for the machine's OS and CPU. Use the
project Gradle 8.13 wrapper, AGP 8.10.1 and Kotlin 1.8.10. The ordinary Debug
project must build with its normal dependencies and signing configuration.
Include initialized gitlinks and materialized LFS .so and .zip dependencies. Use a
clean checkout, with executable gradlew and a filesystem supporting hard links,
atomic rename and directory fsync. Set JAVA_HOME and ANDROID_HOME locally.
The service origin must be reachable from the packager and the phone. It may
run on a different host and OS. No service checkout, data directory, analysis
installation, Xcode, shell profile change or Python package installation is needed.

The build-only inventory is compiled with Java `--release 17`, even when the
provider uses JDK 21. Prepare records the host's actual JDK; compiler and
source-scope exports must still match it. JDK 11 is not supported by the current
AGP. The service helper has independent runtime requirements.

Supply distinct COVERAGE_PACKAGING_TOKEN and COVERAGE_RUN_UPLOAD_TOKEN through
the CI secret environment. Only the restricted Run token enters the private
context and APK. Keep the kit and credentials on a trusted build machine.
Use absolute paths outside the kit and source checkout. Create the parent
of the private output in advance. For each fresh Build choose a new work and
distribution directory. The following runs the whole gate.

```sh
"$KIT/coverage-debug" --work "$WORK" package --config "$CONFIG" \
  --apksigner "$ANDROID_HOME/build-tools/35.0.0/apksigner" --distribution "$DIST"
```

The default executable is the business project's gradlew. An explicit
`--gradle /absolute/path/to/gradle` selects the same pinned Gradle version.
Only a zero exit and the published `$DIST/app.apk` with `verified.json` count
as success. Ordinary Gradle builds do not use the opt-in scripts.

If registration, GET or signing verification failed after manifest.json was
frozen, keep the original private work tree. Retry without rebuilding, editing
the server URL or supplying another config.

```sh
"$KIT/coverage-debug" --work "$WORK" package --resume \
  --apksigner "$ANDROID_HOME/build-tools/35.0.0/apksigner" --distribution "$DIST"
```

A new compile always needs a new work directory and Build. An incomplete kit
or failed installation check goes to the provider. Do not edit its manifests.

The prepare config has exactly these fields:

Select the complete variant name: standard `debug` and flavored names such as
`googleDebug` are supported. The Gradle exporter selects the public AGP
`buildType == 'debug'`; Release variants remain unavailable.

```json
{
  "repository": "../ExampleApp",
  "server_url": "http://coverage-host:port",
  "cycle_id": "canonical-uuid",
  "target_ref": "registered-target-ref",
  "app_project": ":app",
  "variant": "googleDebug",
  "application_id": "host.application.id",
  "version_name": "host-version",
  "version_code": 1,
  "toolchain": {"agp":"8.10.1","gradle":"8.13","kotlin":"1.8.10","jdk":"21"}
}
```

## Recovery

| Diagnostic | Action |
| --- | --- |
| COVERAGE_KIT | The provider restores the original trusted kit. Keep that exact release for a staged build. |
| COVERAGE_PREPARE, COVERAGE_GIT, COVERAGE_CYCLE | Check configuration, clean Git and LFS state, credentials, active round and checkout head. Use a fresh work path for a new prepare. |
| COVERAGE_BUILD | After an interrupted Gradle invocation, create a new Build and work path. Keep the original attempt private. |
| COVERAGE_FINALIZE | Preserve completed exports and the unchanged checkout. Retry `finalize --java "$JAVA_HOME/bin/java"` using the original kit, then `package --resume`. |
| COVERAGE_MATERIAL, COVERAGE_APK | Check the original manifest, metadata and artifacts. Never patch or re-sign an APK. |
| COVERAGE_POST, COVERAGE_GET_READY, COVERAGE_SIGNATURE, COVERAGE_DISTRIBUTION | Correct connectivity, signing tools or destination permissions and use `package --resume`. |
| COVERAGE_CONTRACT | Follow the printed round or upgrade guidance. Preserve conflicting identities for operator review. |

The registration socket timeout is 900 seconds to allow server validation of
large APKs and bundles with tens of thousands of classes. Other requests use
120 seconds. A timeout can occur after acceptance. Keep the original Build ID.
Retries recheck POST and GET ready, metadata and signature. An existing private
distribution is accepted only if its exact two regular files match the receipt
and APK. A retry syncs both files, the directory and its parent again after an
interrupted rename. A conflicting output is never reused.

## Provider diagnostics

For separate gates from an unpacked kit, run the corresponding subcommands in order.

```sh
"$KIT/coverage-debug" --work "$WORK" prepare --config /private/config.json
"$KIT/coverage-debug" --work "$WORK" build --gradle /absolute/gradle --java /absolute/jdk/bin/java
"$KIT/coverage-debug" --work "$WORK" register --apksigner /absolute/build-tools/apksigner --distribution /private/new-distribution
```

Build contexts are single-use; retry registration with the same immutable products, or prepare
a new identity to rebuild. Source changes require a new clean fixed commit;
the tool does not commit, stage, stash, switch refs, or hide modifications.

`../gradle/coverage.init.gradle` is opt-in Coverage Debug mode. Ordinary invocations
without this init script inject no metadata. Only the full selected Debug variant
receives generated assets through the public variant sources API. Class input
uses public ALL ScopedArtifact.CLASSES, APK selection uses public SingleArtifact.APK
and BuiltArtifactsLoader. No production intermediates path is guessed. All
compiler executions bind Build identity as an input, disable cache reuse, and
record actual before/after source inputs and destination directories. Generated source roots bind executed generator/compiler inputs and exact output SHA maps. Ambiguous or missing business source bindings fail explicitly. Independent Git roots and nested gitlinks retain their own immutable identities.

AGP-generated R classes can combine several external AARs with the same resource
namespace. Their generated/no_source record uses the first sorted component as
its stable key and retains every contributor in artifact_origins. Only intrinsic
AGP COPY classes qualify; conflicting project ownership still rejects.

For each SourceFile, ownership must match both the compiler task's frozen source
inventory and the source's lexical package declaration. Kotlin source directories
need not mirror packages; a matching directory never overrides a conflicting
declaration or chooses between two same-package candidates. Comments and literal
payload cannot declare a package. Default packages are supported; unsupported or
ambiguous package syntax fails closed. Exact SMAP alias proof remains available
for inline-generated classes.

Java package ownership translates Unicode escapes before recognizing comments
and tokens, following [JLS 3.3](https://docs.oracle.com/javase/specs/jls/se21/html/jls-3.html#jls-3.3).
Backslash eligibility and repeated `u` markers are observed, translated characters
are not recursively decoded, and malformed eligible escapes reject ownership.
This translation applies only to package binding. Source-line nonmeasurement
continues to decline original Java files containing Unicode escape spellings;
logical translated lines never replace physical coverage coordinates.

Registration checks artifact bytes, POST receipt, GET manifest, APK metadata and
APK signature before publishing a private directory with `app.apk` and
`verified.json`. A raw build-directory APK is not a verified distribution.

Provider tests run from the SDK root with `PYTHONPATH=build_tool python3 -m unittest discover -s build_tool/tests -q`.
Real HTTP verification: `../verification/verify_build_registration.py` consumes a
fresh disposable fixture context without repacking its APK.

`finalize --java ...` may resume only post-build validation of frozen
outputs after a validation interruption. It rechecks plugin/AAR/source/compiler
identities and never recompiles under an old Build ID. Exact existing artifact
bytes may be recovered; conflicts stop distribution. A rebuild requires prepare.

Variant selection is a build-context input, not an SDK flavor switch. The
opt-in plugin uses the common SHA-pinned `jacoco-0.8.16-asm-bounds-v1` derived
core described in `../helper/README.md` for AGP native instrumentation. The build-only installation runs ClassInventory and verifies only the inventory,
profile and instrumentation dependencies. The service owns its report installation.
Prepare binds the profile and exact engine.json and release.json digests.
Build/export/finalize verify the installation manifest
SHA and record it in build-chain plugin proof. Replacing an engine requires a
new context/Build, never rebinding an old APK. No module exclusion or selective
instrumentation fallback hides a resource-limit failure. Consumer acceptance
results and remaining limits are recorded in the task development status.

## Filesystem paths

`coverage_android` resolves relative CLI filesystem arguments and the prepare
configuration's `repository` against this SDK Git repository root, regardless of
cwd or the config file's location. Absolute operator paths remain supported.
Only provider verification tools use `companion_paths.py` to locate service and
extension sources. Relative SDK paths are anchored to the distribution root.
Keep a prepared checkout fixed through finalization. Registration retries check
the frozen material itself and do not require the original checkout.

## Provider release

Run `python3 build_tool/release.py --gradle "$GRADLE" --output "$KIT"`
from this SDK checkout with the pinned JDK and Android toolchain. Publish
the entire new directory with executable permissions and its release.json
SHA-256 over a trusted channel. Do not place work, configuration or additional
files in it. The provider checks that SHA before delivery. The launcher checks
the file set and bytes on each invocation. Its local manifest detects damage,
not replacement of the entire distribution by an attacker.

`inventory/` is an independent Gradle project with its own lock and verification
metadata. It compiles only the two named Java inputs, retains upstream lineage
outside lib, and publishes ClassInventory, derived core and three ASM JARs.
The service helper retains its own installDist. No report, history, ASM-analysis
or service Python modules are shipped to a packager. Keep release metadata
and source provenance for each Build. The same profile ID does not imply an
identical engine.json. `build_tool/android_materials` owns the standalone
standard-library contract release. Update the service pin with its provider
script and run the cross-repository checks documented in verification.

## Ended MR rounds

Prepare freezes the Cycle's optional `round_confirmation` in the private context;
register sends it as a separate multipart field, outside the immutable manifest
and APK metadata. A reopened MR requires a fresh prepare/build/register and a new
Build. Missing/stale confirmation or an ended round returns HTTP 409 with a
specific packaging error; never rebind an old package to a newer round. Original
Run receipts and APK verification keep their existing identities. Archived MR
viewing survives retirement of the original Build inputs, but full formal Build
reports and analysis of old Builds are no longer available. See the server's
[final archive contract](../../server/docs/mr_final_archive.md).

## Frozen Run aggregation contract

Prepare queries capabilities using only the packaging credential and records
`android-run-aggregation/1` in both context and metadata only on an exact match.
Absent/unknown capability and old contexts keep the raw path. Build, the opt-in
Gradle asset generator, finalize and register verify the frozen field and unchanged
metadata.json; APK byte/asset equality remains mandatory. A server change or console
URL override cannot upgrade an existing package's identity or capabilities.
Deploy compatible server support before building/distributing a fresh package;
never recompile, patch assets or replace bytes under a registered Build. The
runtime requires an accepted SDK-owned resource policy in addition to the frozen
contract. The current candidate keeps that gate closed pending renewed device
validation of its internal memory guard and uses original gzip. Capability metadata never supplies or
expands the SDK budget, and future policy changes require their own acceptance. Ordinary Debug/Release injection boundaries
are unchanged. Registration still retains real APK/bundle inputs and no source
Run declaration authorizes server deletion.

## Fixed source-scope evidence

New prepare requires the server capability `source_scope_contract` to equal
`android-source-scope/1`. Deploy and verify the compatible server first; old
servers reject before a new context is created. Build/finalize require that
frozen contract, and new-format register rechecks before artifact upload. Old
registered artifacts can still be exactly replayed; never patch an old APK.

The public AGP exporter records effective App JVM/assets/resources/res roots and
separate non-App JVM components. Necessary generated-source dependencies precede
provider reads. It never runs tests or builds an APK for scope-only export.
Actual observed compiler inputs remain separate. Unknown/dynamic source sets
produce explicit limitations instead of authorizing negative classification.

To export only a fixed head, use a clean trusted checkout and private work path:

```sh
"$KIT/coverage-debug" --work /private/scope export_scope \
  --repository /absolute/app --app-project :app --variant debug \
  --git-sha <full-commit> --gradle /absolute/gradle
"$KIT/coverage-debug" --work /private/scope submit_scope \
  --server-url https://coverage.example.test --cycle-id <cycle-uuid>
```

Supply `COVERAGE_PACKAGING_TOKEN` privately. Submission adds validated scope only;
it does not register a Build, change head, create a Run or schedule analysis.
A future head requires its own fixed model. App/test shared roots remain App;
thirdparty/debug/generated/Test names never authorize exclusion. Protocol and
offline migration are documented by the server's `docs/android_measurability.md`.


## Provider acceptance

Verify the source release from the same SDK checkout used to stage it. Keep
the trusted release digest outside the kit. Confirm the configured Gradle
repositories or internal mirrors supply the pinned AGP and JaCoCo agent.

```sh
python3 verification/verify_build_kit.py "$KIT" "$SERVER/ioscoverage/android_materials"
PYTHONPATH="build_tool:build_tool/tests:$SERVER" python3 -m unittest verification.test_material_contract -q
python3 verification/verify_p3_pipeline.py --kit "$KIT" --output "$NEW_FIXTURE" \
  --java "$JAVA_HOME/bin/java" --gradle "$GRADLE" --apksigner "$APKSIGNER"
```

The provider P3 fixture uses a fresh direct child of /private/tmp on macOS,
an isolated report helper installation and the fixture JVM exec helper.
Both APKs use the same absolute kit. Direct host and history verification also
require `--kit`. These dependencies apply only to provider integration tests.
