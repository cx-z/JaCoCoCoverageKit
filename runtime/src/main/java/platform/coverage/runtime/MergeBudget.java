package platform.coverage.runtime;

/** Immutable per-batch resource policy. Device acceptance must precede a production approved policy. */
final class MergeBudget {
    final boolean accepted;
    final long maxProcessBytes;
    final long maxIncrementBytes;
    final long maxMillis;
    final long reserveBytes;
    final int maxRequestBytes;
    private final long baseline;
    private final ProcessMemory.Reader memory;

    MergeBudget(boolean accepted, long maxProcessBytes, long maxIncrementBytes, long maxMillis,
                long reserveBytes, int maxRequestBytes, ProcessMemory.Reader memory) {
        this.accepted=accepted;this.maxProcessBytes=maxProcessBytes;this.maxIncrementBytes=maxIncrementBytes;
        this.maxMillis=maxMillis;this.reserveBytes=reserveBytes;this.maxRequestBytes=maxRequestBytes;
        this.memory=memory;this.baseline=accepted?memory.read()[0]:-1;
    }

    static MergeBudget unaccepted() {return new MergeBudget(false,0,0,5000,256L*1024*1024,8*1024*1024,ProcessMemory::read);}

    /** Keep frozen ceilings, but require renewed device acceptance of the resident-structure guard. */
    static MergeBudget production() {
        return new MergeBudget(false,512L*1024*1024,128L*1024*1024,5000,
            256L*1024*1024,8*1024*1024,ProcessMemory::read);
    }

    MergeBudget freeze() {return new MergeBudget(accepted,maxProcessBytes,maxIncrementBytes,maxMillis,reserveBytes,maxRequestBytes,memory);}

    boolean permits(java.io.File root, long started) {
        long[] sample=memory.read();
        return accepted && baseline>0 && maxProcessBytes>0 && maxIncrementBytes>0 && sample[0]>0 && sample[1]>=sample[0] &&
            sample[1]<=maxProcessBytes && sample[1]-baseline<=maxIncrementBytes &&
            root.getUsableSpace()>=reserveBytes && System.nanoTime()-started<=maxMillis*1_000_000L;
    }
}
