package platform.coverage.runtime;

import java.io.File;

/** Proven invalid immutable bytes/identity; distinct from transient read or preparation failures. */
final class OriginalDataFailure extends Exception {
    final File directory;
    OriginalDataFailure(File directory) {super("original_invalid");this.directory=directory;}
}
