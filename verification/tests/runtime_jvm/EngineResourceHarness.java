package platform.coverage.runtime;

import java.io.*;
import java.nio.file.Files;
import java.util.Collections;

/** Low-heap structural negative, including the real worker's raw fallback; no Android claims. */
public final class EngineResourceHarness {
    public static void main(String[] args) throws Exception {
        File root=new File(args[0]);QueueFiles.mkdir(root);
        File input=new File(root,"dense.exec");
        try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(input)))) {
            out.write(new byte[]{1,(byte)0xc0,(byte)0xc0,0x10,7});
            out.writeByte(0x10);out.writeUTF("s");out.writeLong(1);out.writeLong(2);
            for(int i=0;i<1_000_000;i++) {
                String hex=Integer.toHexString(i);
                out.writeByte(0x11);out.writeLong(i);out.writeUTF("00000000".substring(hex.length())+hex);
                out.writeByte(1);out.writeByte(1);
            }
        }
        byte[] bytes=Files.readAllBytes(input.toPath());
        AlignmentHarness.check(bytes.length==21_000_025,"review input shape changed");
        ExecFraming.validate(bytes); // Valid raw framing, below every existing wire limit.
        try {
            ExecMergeEngine.merge(Collections.singletonList(bytes),System.nanoTime()+5_000_000_000L);
            throw new AssertionError("dense input was decoded into unbounded indexes");
        } catch(IOException expected) {AlignmentHarness.check("preparation_budget".equals(expected.getMessage()),"wrong rejection reason");}
        String cycle=AlignmentHarness.id(),build=AlignmentHarness.id(),device=AlignmentHarness.id();
        DurableQueue q=new DurableQueue(new File(root,"queue"),cycle);
        q.save(AlignmentHarness.metadata(cycle,build,AlignmentHarness.id(),device),AlignmentHarness.connection(),bytes);
        q.save(AlignmentHarness.metadata(cycle,build,AlignmentHarness.id(),device),AlignmentHarness.connection(),AlignmentHarness.EXEC);
        bytes=null;
        MergeBudget budget=new MergeBudget(true,512L*1024*1024,128L*1024*1024,5000,0,8*1024*1024,()->new long[]{10_000_000,15_000_000});
        BatchPreparation.Result result=BatchPreparation.prepare(UploadGroup.freeze(q,true).get(0),AlignmentHarness.id(),1,budget,q.root,System.nanoTime());
        AlignmentHarness.check(!result.aggregate && result.request==null && result.fallback.equals("resource_budget"),"worker did not return safe raw fallback");
        for(UploadGroup raw:UploadGroup.freeze(q,false)) {
            BatchPreparation.Result prepared=BatchPreparation.prepare(raw,AlignmentHarness.id(),1,budget,q.root,System.nanoTime());
            AlignmentHarness.check(!prepared.aggregate && prepared.request!=null,"valid raw became unavailable");
        }
        AlignmentHarness.check(q.pending().size()==2 && q.aggregates().isEmpty(),"resource failure changed queue");
        System.out.println("V10 V13: 21,000,025 bytes / 1,000,000 entries; 256 MiB heap, bounded rejection, raw preparation preserved");
    }
}
