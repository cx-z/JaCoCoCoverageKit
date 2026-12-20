package platform.coverage.runtime;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;
import platform.coverage.runtime.internal.jacoco.data.*;

/** V09/V10: upstream OR, deterministic sessions, per-entry conflicts and bounded framing. */
public class ExecMergeEngineTest {
    private byte[] exec(long id,String name,int count,int hit,String session) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ExecutionDataWriter writer=new ExecutionDataWriter(bytes);
        writer.visitSessionInfo(new SessionInfo(session,1,2));boolean[] probes=new boolean[count];probes[hit]=true;
        writer.visitClassExecution(new ExecutionData(id,name,probes));writer.flush();return bytes.toByteArray();
    }
    private byte[] merge(byte[]...inputs) throws Exception {return ExecMergeEngine.merge(Arrays.asList(inputs),System.nanoTime()+5_000_000_000L);}
    @Test public void deterministicOrAndDuplicateInput() throws Exception {
        byte[] a=exec(1,"A",10,2,"a"),b=exec(1,"A",10,8,"b");
        byte[] merged=merge(a,b);assertArrayEquals(merged,merge(b,a,a));
        ExecutionDataReader reader=new ExecutionDataReader(new java.io.ByteArrayInputStream(merged));
        int[] sessions={0};reader.setSessionInfoVisitor(info->sessions[0]++);
        reader.setExecutionDataVisitor(data->{assertEquals(10,data.getProbes().length);assertTrue(data.getProbes()[2]);assertTrue(data.getProbes()[8]);});
        reader.read();assertEquals(2,sessions[0]);
    }
    @Test public void rejectsCrossSourceAndWithinSourceIdentityConflicts() throws Exception {
        byte[] a=exec(1,"A",2,0,"a");
        for(byte[] b:new byte[][]{exec(1,"B",2,0,"b"),exec(2,"A",2,0,"b"),exec(1,"A",3,0,"b")}) {
            try {merge(a,b);fail("cross-source conflict");}catch(IllegalStateException expected){}
            byte[] concatenated=new byte[a.length+b.length];System.arraycopy(a,0,concatenated,0,a.length);System.arraycopy(b,0,concatenated,a.length,b.length);
            try {merge(concatenated);fail("within-source conflict");}catch(IllegalStateException expected){}
        }
    }
    @Test public void rejectsTruncationUnknownBlockMissingSessionAndAllocationBomb() throws Exception {
        byte[] valid=exec(1,"A",2,0,"a");
        for(byte[] bad:new byte[][]{Arrays.copyOf(valid,valid.length-1),new byte[]{1,(byte)0xc0,(byte)0xc0,0x10,7,0},ExecutionDataWriter.getFileHeader(),
            // Session followed by entry with an oversized varint, rejected before boolean[] allocation.
            concat(Arrays.copyOf(valid,valid.length-2),new byte[]{(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,0x7f})}) {
            try {merge(bad);fail("invalid framing accepted");}catch(Exception expected){}
        }
        try {ExecMergeEngine.merge(Collections.singletonList(valid),0);fail("deadline ignored");}catch(java.io.IOException expected){}
    }
    private byte[] concat(byte[] a,byte[] b) {byte[] r=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,r,a.length,b.length);return r;}

    private byte[] entries(int count,int offset) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ExecutionDataWriter writer=new ExecutionDataWriter(bytes);
        writer.visitSessionInfo(new SessionInfo("s",1,2));
        for(int i=0;i<count;i++) writer.visitClassExecution(new ExecutionData(i+offset,"C"+(i+offset),new boolean[]{true}));
        writer.flush();return bytes.toByteArray();
    }

    @Test public void boundsResidentIndexesAcrossDisjointSources() throws Exception {
        byte[] first=entries(40000,0),second=entries(40000,40000);
        assertTrue(merge(first).length>0);assertTrue(merge(second).length>0);
        try {merge(first,second);fail("union resident structure budget ignored");}
        catch(IllegalStateException expected) {assertEquals("preparation_budget",expected.getMessage());}
    }

    @Test public void frozenMemoryBudgetIsCheckedInsideOfficialDecodeAndReread() throws Exception {
        byte[] input=entries(512,0);
        for(String method:new String[]{"readBlock","reserve"}) {
            java.util.concurrent.atomic.AtomicBoolean reached=new java.util.concurrent.atomic.AtomicBoolean();
            try {
                ExecMergeEngine.merge(Collections.singletonList(input),System.nanoTime()+5_000_000_000L,()->{
                    for(StackTraceElement frame:Thread.currentThread().getStackTrace())
                        if(frame.getClassName().startsWith(ExecMergeEngine.class.getName()) && frame.getMethodName().equals(method)) {
                            reached.set(true);throw new java.io.IOException("preparation_budget");
                        }
                });
                fail("frozen budget was not checked inside "+method);
            } catch(java.io.IOException | IllegalStateException expected) {assertEquals("preparation_budget",expected.getMessage());}
            assertTrue(reached.get());
        }
        java.util.concurrent.atomic.AtomicBoolean wrote=new java.util.concurrent.atomic.AtomicBoolean(),reread=new java.util.concurrent.atomic.AtomicBoolean();
        try {
            ExecMergeEngine.merge(Collections.singletonList(input),System.nanoTime()+5_000_000_000L,()->{
                for(StackTraceElement frame:Thread.currentThread().getStackTrace())
                    if(frame.getClassName().startsWith(ExecMergeEngine.class.getName())) {
                        if(frame.getMethodName().equals("reserve")) wrote.set(true);
                        if(frame.getMethodName().equals("readBlock") && wrote.get()) {
                            reread.set(true);throw new java.io.IOException("preparation_budget");
                        }
                    }
            });fail("output reread did not check budget");
        } catch(java.io.IOException expected) {assertEquals("preparation_budget",expected.getMessage());}
        assertTrue(reread.get());
    }
    @Test public void boundsBeforeUpstreamProbeSessionAndUtfAllocation() throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ExecutionDataWriter writer=new ExecutionDataWriter(bytes);
        writer.visitSessionInfo(new SessionInfo("s",1,2));writer.flush();
        java.io.DataOutputStream data=new java.io.DataOutputStream(bytes);data.writeByte(0x11);data.writeLong(1);data.writeUTF("A");
        data.write(new byte[]{(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,7});
        try {merge(bytes.toByteArray());fail("probe allocation bomb accepted");}catch(java.io.IOException expected){}
        bytes.reset();writer=new ExecutionDataWriter(bytes);
        for(int i=0;i<4097;i++) writer.visitSessionInfo(new SessionInfo("s",1,2));writer.flush();
        try {merge(bytes.toByteArray());fail("session limit");}catch(java.io.IOException expected){}
        bytes.reset();writer=new ExecutionDataWriter(bytes);writer.flush();data=new java.io.DataOutputStream(bytes);
        data.writeByte(0x10);data.writeShort(4097);
        try {merge(bytes.toByteArray());fail("UTF allocation bomb accepted");}catch(java.io.IOException expected){}
        try {ExecMergeEngine.merge(java.util.Collections.nCopies(33,exec(1,"A",2,0,"s")),System.nanoTime()+5_000_000_000L);fail("source limit");}
        catch(java.io.IOException expected){}
    }

    @Test public void canonicalNestedUtf8MatchesPythonGolden() throws Exception {
        org.json.JSONObject value=new org.json.JSONObject("{\"z\":9223372036854775807,\"a\":{\"sources\":[{\"text\":\"中文/é\\n\\t\\\"\\\\\",\"size\":7}],\"schema_version\":1}}");
        String expected="{\"a\":{\"schema_version\":1,\"sources\":[{\"size\":7,\"text\":\"中文/é\\n\\t\\\"\\\\\"}]},\"z\":9223372036854775807}";
        assertEquals(expected,new String(QueueFiles.canonical(value),java.nio.charset.StandardCharsets.UTF_8));
    }
}
