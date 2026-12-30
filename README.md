# JaCoCoCoverageKit

**English** | [简体中文](README.zh-CN.md)

JaCoCoCoverageKit is the Android runtime code coverage SDK, build tooling and JaCoCo analysis helper for [CodeCoverageHub](https://github.com/cx-z/CodeCoverageHub). It primarily targets Kotlin apps and also supports Java within the documented internal main-process Coverage Debug scope.

During real-device and manual QA testing, the SDK collects and persists JaCoCo exec data for explicit upload. [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer) invokes the matching helper and owns coverage analysis, Git diff coverage, historical mapping and reports. Build the runtime AAR and helper from source; Release / R8, Native, multiple processes and dynamic code are unsupported.

SDK version: **0.1.2**. The runtime AAR uses this project version; JaCoCo, AGP and other dependencies have independent versions. Source availability does not imply remote AAR publication or service deployment. Pin compatible revisions and follow the build steps below.

Download the AAR, source archive and SHA-256 checksums from [GitHub Releases](https://github.com/cx-z/JaCoCoCoverageKit/releases). See [the changelog](CHANGELOG.md) for the 0.1.2 source-scope contract and compatibility requirements. Cross-launch merging remains disabled.

## Relationship to Hub and the server

| Project | Responsibility |
| --- | --- |
| [CodeCoverageHub](https://github.com/cx-z/CodeCoverageHub/blob/main/README.md) | Platform architecture, repository navigation, and overall integration workflow |
| JaCoCoCoverageKit (this repository) | Build identity and analysis material export, local Android collection and uploads, JaCoCo helper |
| [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer/blob/main/README.md) | Project registration, Cycle / Build / Run receipt, trusted engine dispatch, analysis, historical mapping, and reports |
| [GitLabCoverageExtension](https://github.com/cx-z/GitLabCoverageExtension/blob/main/README.md) | Optional MR diff presentation using server results |
| [LLVMCoverageKit](https://github.com/cx-z/LLVMCoverageKit/blob/main/README.md) | Companion mobile collection component |

```mermaid
flowchart LR
    Build["Build tools + Gradle exporter"] -->|"Register Build and analysis materials"| Server["CodeCoverageServer"]
    Runtime["Android runtime AAR"] -->|"User-initiated exec Run upload"| Server
    Server --> Helper["Matching JaCoCo helper"]
    Helper --> Server
    Server --> Web["Web reports"]
    Server --> Extension["GitLabCoverageExtension"]
```

The SDK does not calculate MR diffs or historical inheritance. The server selects an analysis engine from registered project metadata and analyzes each Build independently. Android and iOS share a service address, Cycle pages, and browser extension, but every application project still needs registration, valid analysis dependencies, and real uploaded data.

## Repository components

| Entry point | Purpose |
| --- | --- |
| [build_tool/README.md](build_tool/README.md) | `prepare → build → register`, build contexts, and distribution verification |
| [gradle/coverage.init.gradle](gradle/coverage.init.gradle) | Opt-in Coverage Debug exporter using public AGP APIs to export analysis materials and inject runtime |
| [runtime/README.md](runtime/README.md) | Independent AAR, snapshot queue, receipt validation, and native console |
| [helper/README.md](helper/README.md) | Locked JaCoCo engine, installation verification, and server analysis kit |
| [verification/README.md](verification/README.md) | Verification tools and the scope of their evidence |

## Prerequisites

1. Deploy a compatible service using the [server guide](https://github.com/cx-z/CodeCoverageServer/blob/main/README.md), register the Android application project, and prepare read access to GitLab and application source.
2. Prepare matching JDK, Gradle, AGP, and Android SDK versions using the runtime / helper documentation. The current runtime documentation specifies AGP 8.10.1, JDK 21, and SDK 35; follow your selected version's build instructions for the complete host toolchain.
3. Build the independent runtime AAR and helper installation, then configure a valid Android analysis engine on the server. Missing installations or failed identity checks must remain explicitly unavailable.
4. Submit the registered project's MR in Web `/cycles/` to obtain a `cycle_id`.

Build tools reuse server Python analysis and validation modules. Set `COVERAGE_SERVER_ROOT` to locate CodeCoverageServer source. The server can use `COVERAGE_ANDROID_SDK_ROOT` to locate this SDK source. Relative overrides resolve from their respective owning repository roots; absolute paths are also supported, without depending on a particular parent directory name.

For real browser verification, `COVERAGE_EXTENSION_ROOT` resolves relative to this SDK repository root. Host apps do not package server or extension source. See the helper documentation and [Android protocol](https://github.com/cx-z/CodeCoverageServer/blob/main/docs/android_protocol.md) for server JDK, helper source materials, and installation identity requirements.

## Build runtime and helper from source

Use the documented toolchain: JDK 21, Gradle 8.13, AGP 8.10.1 and Android SDK 35. This repository does not include a Gradle wrapper; provide your installed Gradle executable. Ensure the Android SDK is configured for Gradle, then run from this repository root:

```bash
JAVA_HOME=/absolute/jdk-21 /absolute/gradle-8.13/bin/gradle -p runtime assembleDebug
JAVA_HOME=/absolute/jdk-21 /absolute/gradle-8.13/bin/gradle -p helper installDist
```

Expected outputs:

- `runtime/build/outputs/aar/coverage-runtime-debug.aar`: consumed by `coverage_android prepare/build`.
- `helper/build/install/android-coverage-helper/`: installed helper with `engine.json`, pinned jars and upstream lineage. Use this directory for the build tool's `--helper` argument.

The helper build verifies locked dependency/profile identities. Do not edit dependency hashes or generated manifests to bypass a mismatch. Keep source and installation together as described in [helper documentation](helper/README.md), and configure/verify the matching installation on the server before registering a real Build. Producing these files does not publish an AAR, deploy a server or validate a host APK.

## Build and test workflow

1. Pin a clean application source commit and create a private build context for a full Debug variant. Standard `debug` and complete flavored names can be selected as documented.
2. Supply distinct `COVERAGE_PACKAGING_TOKEN` and `COVERAGE_RUN_UPLOAD_TOKEN` credentials for building and uploading; never pass Tokens as command-line arguments.
3. Follow `prepare → build → register` in the build guide. From this repository root, inspect the command entry point with:

   ```bash
   PYTHONPATH=build_tool python3 -m coverage_android --help
   ```

4. Use the matching process-local `JAVA_HOME` for `build` and `register`. The helper's `--java` argument does not replace Java configuration for Gradle or apksigner.
5. Distribute only APKs that passed registration and artifact validation. Retry registration with the same frozen artifacts; rebuilding requires a new context.
6. Expose the console through the host Debug menu, run tests, explicitly upload, and inspect successful analysis for that Cycle on the server.

The host provides navigation; the SDK owns the page and collection logic:

```java
CoverageRuntime.install(application).openConsole(activity);
```

See runtime documentation for type references and initialization. The opt-in exporter injects the AAR and metadata only for Coverage Debug; ordinary Debug and Release must omit them.

## Collection, upload, and analysis boundaries

- Startup and lifecycle snapshots run locally. Only explicit upload, health, or probe actions access the network.
- Only the current package Cycle is recovered, counted, uploaded and retired; other Cycle files remain untouched. Current-Cycle old Builds retain original identities. Upload receipts require full validation; failed or unknown responses preserve the relevant data.
- Only the main process is currently supported. Native, Release / R8, dynamic code, and IPC are unsupported. Cross-launch exec merging is currently disabled pending renewed device acceptance of the internal memory guard; original gzip remains available. The frozen package contract cannot bypass this gate. There is no automatic background upload.
- The server merges matching original class / exec inputs only within one Build. Historical inheritance requires separate source and compiler evidence. Lines with partially hit instructions retain incomplete-coverage semantics.
- The engine uses the pinned `jacoco-0.8.16-asm-bounds-v1` derived core and integrity manifests; the device agent remains upstream 0.8.16. See helper documentation for provenance, budgets, and reproduction.
- The server owns retention rules for Android original inputs and completed evidence. LLVM compaction does not authorize Android deletion. Capacity planning must include analysis outputs and historical evidence, beyond exec bytes.

## Integration completion checks

- The correct project is registered and the Android engine is valid; a reachable `/health` is insufficient.
- The verified test APK has the expected Cycle / Build / variant.
- Testing produces pending data, and explicit uploads receive valid receipts.
- The server publishes applicable reports; if installed, the extension shows results from the same service in MR diffs.

Source tests, device lifecycle verification, SDK publication, and actual service activation are separate activities. A successful build does not prove sudden-power-loss safety, device resource budgets, or compatibility with every host.

## Development and troubleshooting

Run build tool unit tests from this repository root:

```bash
PYTHONPATH=build_tool python3 -m unittest discover -s build_tool/tests -q
```

Run runtime `assembleDebug`, `testDebugUnitTest`, `lintDebug`, and helper verification according to their READMEs. Keep runtime configuration, credentials, build contexts, and verification artifacts outside Git.

Report Android build, collection, or helper issues in [this repository's Issues](https://github.com/cx-z/JaCoCoCoverageKit/issues). For server registration, protocols, or reports, see [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer/blob/main/README.md). For overall integration, see the [Hub guide](https://github.com/cx-z/CodeCoverageHub/blob/main/docs/getting-started.en.md).

## License

Original content in this repository is licensed under the [Apache License 2.0](LICENSE). Third-party dependencies and derived components retain their own licenses and notices; this license does not replace those terms.
