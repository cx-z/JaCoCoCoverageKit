# JaCoCoCoverageKit agent routing

This [CodeCoverageHub](https://github.com/cx-z/CodeCoverageHub) component owns Android main-process Coverage Debug collection, build tools, the standalone android_materials contract, build inventory and the service JaCoCo helper. The server owns Git diff analysis and report publication. Source implementation, device validation, AAR publication and actual deployment are separate states.

## Repository path ownership

- Read `README.md`, then the relevant build_tool/runtime/helper README before code.
- Anchor SDK files to this repository root, independent of cwd and parent directory names.
- `build_tool/coverage_android/paths.py` owns source checkout paths. `build_tool/companion_paths.py` owns provider-only `COVERAGE_SERVER_ROOT` and `COVERAGE_EXTENSION_ROOT` overrides; relative overrides use this repository root.
- External operator paths may be absolute. Server-side `COVERAGE_ANDROID_SDK_ROOT` uses the server's repository root.
- Keep machine configurations, runtime inputs and verification output untracked. Verify relocation without rewriting immutable evidence.
