# Repository path ownership

- Read `README.md`, then the relevant build_tool/runtime/helper README before code.
- Anchor SDK files to this repository root, independent of cwd and parent directory names.
- `build_tool/coverage_android/paths.py` owns source checkout paths. `COVERAGE_SERVER_ROOT` and `COVERAGE_EXTENSION_ROOT` override companion locations; relative overrides use this repository root.
- External operator paths may be absolute. Server-side `COVERAGE_ANDROID_SDK_ROOT` uses the server's repository root.
- Keep machine configurations, runtime inputs and verification output untracked. Verify relocation without rewriting immutable evidence.
