# Upstream exec slice

JaCoCo 0.8.16, Eclipse Public License 2.0. `jacoco-exec.json` pins the Maven
source archive and every original/relocated source. The only source transformation
is package/import relocation from `org.jacoco.core` to
`platform.coverage.runtime.internal.jacoco`. No OR, reader, writer or session
logic is patched. The eleven classes form a Java-only closure; report, ASM,
class analysis and the device agent are excluded.

`verifyExecVendor` verifies the maintained source hashes and closed inventory
before each runtime build. The AAR embeds the license, upstream notice and
provenance under `META-INF/coverage-jacoco` in classes.jar. The bounded preflight
and semantic per-entry checks live outside upstream code in `ExecMergeEngine`.
A dependency update requires fresh provenance, equivalence and Android checks;
never edit checksums to accept an unexplained mismatch.
