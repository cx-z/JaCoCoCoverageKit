package platform.coverage.runtime;

/** Immutable UI snapshot published by the runtime owner and read on the main thread. */
final class CoverageConsoleState {
    enum Tone { IDLE, WORKING, SUCCESS, FAILURE }

    final String serverURL;
    final boolean userOverride;
    final String summary;
    final String message;
    final boolean busy;
    final boolean canConfigure;
    final boolean canRestoreDefault;
    final boolean canUploadProbe;
    final boolean canUploadCoverage;
    final long configurationRevision;
    final Tone tone;
    final boolean mergeAvailable;
    final boolean mergeEnabled;

    CoverageConsoleState(String serverURL, boolean userOverride, String summary, String message,
                         boolean busy, boolean canConfigure, boolean canRestoreDefault,
                         boolean canUploadProbe, boolean canUploadCoverage, long configurationRevision, Tone tone) {
        this(serverURL,userOverride,summary,message,busy,canConfigure,canRestoreDefault,canUploadProbe,
            canUploadCoverage,configurationRevision,tone,false,false);
    }

    CoverageConsoleState(String serverURL, boolean userOverride, String summary, String message,
                         boolean busy, boolean canConfigure, boolean canRestoreDefault,
                         boolean canUploadProbe, boolean canUploadCoverage, long configurationRevision, Tone tone,
                         boolean mergeAvailable, boolean mergeEnabled) {
        this.mergeAvailable=mergeAvailable;this.mergeEnabled=mergeEnabled;
        this.serverURL = serverURL;
        this.userOverride = userOverride;
        this.summary = summary;
        this.message = message;
        this.busy = busy;
        this.canConfigure = canConfigure;
        this.canRestoreDefault = canRestoreDefault;
        this.canUploadProbe = canUploadProbe;
        this.canUploadCoverage = canUploadCoverage;
        this.configurationRevision = configurationRevision;
        this.tone = tone;
    }
}
