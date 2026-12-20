package platform.coverage.runtime;

/** Package-private transport result; never carries server bodies, credentials or exception text. */
final class UploadFailure extends Exception {
    final boolean permanent;
    final boolean stop;
    final String code;
    UploadFailure(String code, boolean permanent, boolean stop) {
        super(code); this.code=code; this.permanent=permanent; this.stop=stop;
    }
}
