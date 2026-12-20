package platform.coverage.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import platform.coverage.runtime.internal.jacoco.data.ExecutionData;
import platform.coverage.runtime.internal.jacoco.data.ExecutionDataReader;
import platform.coverage.runtime.internal.jacoco.data.ExecutionDataStore;
import platform.coverage.runtime.internal.jacoco.data.ExecutionDataWriter;
import platform.coverage.runtime.internal.jacoco.data.SessionInfo;

/** Worker-confined bounded validation around the unmodified, relocated upstream exec engine. */
final class ExecMergeEngine {
    static final String VERSION="jacoco-exec-0.8.16/1";
    static final int MAX_BYTES=32*1024*1024, MAX_ENTRIES=2_000_000;
    static final int MAX_PROBES=8_000_000, MAX_SESSIONS=4096, MAX_UTF=4096;

    // Conservative accounting for strings, boxed keys, three indexes, upstream stores,
    // arrays and transient decoding. This is an additional ceiling, never an RSS substitute.
    static final long MAX_STRUCTURE_BYTES=32L*1024*1024, HEAP_RESERVE=16L*1024*1024;
    interface BudgetCheck { void check() throws IOException; }

    /** One worker owns this guard; sample RSS periodically and check heap before every decode. */
    private static final class Guard {
        final long deadline;
        final BudgetCheck budget;
        long retained;
        int steps;
        Guard(long deadline, BudgetCheck budget) {this.deadline=deadline;this.budget=budget;}
        void step() throws IOException {
            deadline(deadline);
            if((steps++ & 127)==0) budget.check();
        }
        void heap(long allocation) throws IOException {
            Runtime runtime=Runtime.getRuntime();
            long available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory());
            if(available<HEAP_RESERVE+allocation) throw new IOException("preparation_budget");
        }
        void retain(long amount) {
            if(amount>MAX_STRUCTURE_BYTES-retained) throw new IllegalStateException("preparation_budget");
            retained+=amount;
        }
    }

    private static long entryBytes(int utf, long probes) {return 512L+6L*utf+2L*probes;}

    /** Guard the unmodified upstream reader at each block, before its string/probe allocations. */
    private static ExecutionDataReader reader(byte[] bytes, Guard guard) {
        return new ExecutionDataReader(new ByteArrayInputStream(bytes)) {
            int blocks;
            @Override protected boolean readBlock(byte type) throws IOException {
                if((blocks++ & 127)==0) guard.budget.check();
                guard.step();guard.heap(MAX_PROBES+6L*MAX_UTF+512);
                return super.readBlock(type);
            }
        };
    }

    /** Bound output growth before ByteArrayOutputStream allocates a replacement buffer. */
    private static final class Output extends ByteArrayOutputStream {
        final Guard guard;
        int writes;
        Output(Guard guard) {this.guard=guard;}
        private void reserve(int length) {
            if(length>MAX_BYTES-count) throw new IllegalStateException("preparation_budget");
            try {
                if((writes++ & 8191)==0) {deadline(guard.deadline);guard.budget.check();}
                if(count+length>buf.length) {
                    guard.budget.check();guard.heap(Math.max(2L*buf.length,(long)count+length));
                }
            }
            catch(IOException failure) {throw new IllegalStateException("preparation_budget",failure);}
        }
        @Override public synchronized void write(int value) {reserve(1);super.write(value);}
        @Override public synchronized void write(byte[] bytes,int offset,int length) {reserve(length);super.write(bytes,offset,length);}
    }

    static void deadline(long deadline) throws IOException {
        if(System.nanoTime()>deadline || Thread.currentThread().isInterrupted()) throw new IOException("preparation_budget");
    }

    /** Inspect lengths before upstream reader allocation; this parser never computes probe facts or OR. */
    private static void preflight(byte[] bytes, Guard guard) throws Exception {
        if(bytes.length<5 || bytes.length>MAX_BYTES) throw new IOException("exec_bytes");
        DataInputStream input=new DataInputStream(new ByteArrayInputStream(bytes));
        if(input.readUnsignedByte()!=1 || input.readUnsignedShort()!=0xc0c0 || input.readUnsignedShort()!=0x1007) throw new IOException("exec_header");
        int entries=0,sessions=0; long probes=0,structure=0;
        while(input.available()>0) {
            guard.step();
            int block=input.readUnsignedByte();
            if(block==1) {
                if(input.readUnsignedShort()!=0xc0c0 || input.readUnsignedShort()!=0x1007) throw new IOException("exec_header");
            } else if(block==0x10) {
                if(++sessions>MAX_SESSIONS) throw new IOException("exec_sessions");
                structure+=entryBytes(utf(input),0); long start=input.readLong(), end=input.readLong();
                if(start<0 || end<start) throw new IOException("exec_session_time");
            } else if(block==0x11) {
                if(++entries>MAX_ENTRIES) throw new IOException("exec_entries");
                input.readLong(); int nameBytes=utf(input);
                long count=0; int shift=0,value;
                do {
                    if(shift>=35) throw new IOException("exec_varint");
                    value=input.readUnsignedByte();count|=(long)(value&127)<<shift;shift+=7;
                } while((value&128)!=0);
                probes+=count;
                if(count>MAX_PROBES || probes>MAX_PROBES) throw new IOException("exec_probes");
                structure+=entryBytes(nameBytes,count);
                int skip=(int)((count+7)/8);
                if(input.skipBytes(skip)!=skip) throw new IOException("exec_truncated");
            } else throw new IOException("exec_block");
            if(structure>MAX_STRUCTURE_BYTES) throw new IOException("preparation_budget");
        }
        if(sessions==0) throw new IOException("exec_session_missing");
        guard.heap(structure);
    }

    private static int utf(DataInputStream input) throws Exception {
        int length=input.readUnsignedShort();
        if(length==0 || length>MAX_UTF || input.skipBytes(length)!=length) throw new IOException("exec_utf");
        return length;
    }

    static byte[] merge(List<byte[]> inputs, long deadline) throws Exception {
        return merge(inputs,deadline,()->{});
    }

    static byte[] merge(List<byte[]> inputs, long deadline, BudgetCheck budget) throws Exception {
        Guard guard=new Guard(deadline,budget);guard.step();guard.heap(MAX_STRUCTURE_BYTES);
        if(inputs.size()<1 || inputs.size()>32) throw new IOException("exec_sources");
        ExecutionDataStore store=new ExecutionDataStore();
        Map<String,Long> names=new TreeMap<>(); Map<Long,ExecutionData> identities=new TreeMap<>();
        Map<String,SessionInfo> sessions=new TreeMap<>();
        long bytes=0,probes=0; int entries=0;
        for(byte[] input:inputs) {
            bytes+=input.length;if(bytes>MAX_BYTES) throw new IOException("exec_total_bytes");
            preflight(input,guard);
            final long[] totals={probes,entries};
            ExecutionDataReader reader=reader(input,guard);
            reader.setSessionInfoVisitor(info->{
                String key=info.getId()+"\u0000"+info.getStartTimeStamp()+"\u0000"+info.getDumpTimeStamp();
                if(!sessions.containsKey(key)) guard.retain(entryBytes(info.getId().length(),0));
                sessions.put(key,info);
                if(sessions.size()>MAX_SESSIONS) throw new IllegalStateException("exec_sessions");
            });
            reader.setExecutionDataVisitor(data->{
                // Validate EACH entry before a store can swallow a conflicting duplicate.
                ExecutionData prior=identities.get(data.getId()); Long priorId=names.get(data.getName());
                if(priorId!=null && priorId.longValue()!=data.getId() || prior!=null &&
                    (!prior.getName().equals(data.getName()) || prior.getProbes().length!=data.getProbes().length))
                    throw new IllegalStateException("exec_identity_conflict");
                if(prior==null) {
                    totals[0]+=data.getProbes().length; totals[1]++;
                    if(totals[0]>MAX_PROBES || totals[1]>MAX_ENTRIES) throw new IllegalStateException("exec_total_limit");
                    guard.retain(entryBytes(data.getName().length(),data.getProbes().length));
                    identities.put(data.getId(),data);names.put(data.getName(),data.getId());
                }
                store.put(data); // Upstream owns all OR behavior.
                if(System.nanoTime()>deadline) throw new IllegalStateException("preparation_budget");
            });
            reader.read();probes=totals[0];entries=(int)totals[1];deadline(deadline);
        }
        ByteArrayOutputStream output=new Output(guard);
        ExecutionDataWriter writer=new ExecutionDataWriter(output);
        for(SessionInfo info:sessions.values()) {guard.step();writer.visitSessionInfo(info);}
        for(Long id:identities.keySet()) {guard.step();writer.visitClassExecution(store.get(id));}
        writer.flush(); deadline(deadline);
        guard.heap(output.size());byte[] result=output.toByteArray(); preflight(result,guard);
        ExecutionDataReader reread=reader(result,guard);
        reread.setSessionInfoVisitor(info->{});reread.setExecutionDataVisitor(data->{});reread.read();
        guard.step();budget.check();
        return result;
    }
}
