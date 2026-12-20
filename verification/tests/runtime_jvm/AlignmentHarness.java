package platform.coverage.runtime;

import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Real disk fixtures with explicit fsync fault seam; not a filesystem power-loss model. */
public final class AlignmentHarness {
    static final byte[] EXEC={1,(byte)0xc0,(byte)0xc0,0x10,7,0x10,0,1,115,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,2};
    static String id() {return UUID.randomUUID().toString();}
    static void check(boolean value,String reason) {if(!value) throw new AssertionError(reason);}
    static DurableQueue queue(File root,String cycle) throws Exception {return new DurableQueue(root,cycle);}
    static JSONObject metadata(String cycle,String build,String launch,String device) throws Exception {
        return new JSONObject().put("schema_version",2).put("platform","android").put("profile_format","jacoco_exec")
            .put("run_id",id()).put("cycle_id",cycle).put("build_id",build).put("launch_id",launch).put("device_id",device)
            .put("application_id","fixture.runtime").put("variant","debug").put("jacoco_version","0.8.16")
            .put("process_id",7).put("captured_at","2026-01-01T00:00:00Z");
    }
    static JSONObject connection() throws Exception {return new JSONObject().put("server_url","http://127.0.0.1:1").put("run_upload_token","fixture-secret");}
    static File save(DurableQueue queue,JSONObject metadata) throws Exception {queue.save(metadata,connection(),EXEC);return queue.rawPath(metadata);}
    static JSONObject receipt(JSONObject envelope) throws Exception {
        JSONObject result=new JSONObject().put("status","accepted").put("run_state","pending_build")
            .put("build_registered",false).put("analyzable",false).put("idempotent_replay",false).put("received_at","fixture");
        for(String key:new String[]{"run_id","cycle_id","build_id","profile_format"}) result.put(key,envelope.getJSONObject("metadata").get(key));
        for(String key:new String[]{"size","sha256","metadata_sha256"}) result.put(key,envelope.get(key));
        return result;
    }
    static void confirm(DurableQueue queue,File file) throws Exception {JSONObject envelope=queue.load(file);queue.acknowledge(file,envelope,receipt(envelope));}
    static Map<String,String> tree(File root) throws Exception {
        Map<String,String> result=new TreeMap<>();
        try(java.util.stream.Stream<java.nio.file.Path> paths=Files.walk(root.toPath())) {
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.filter(Files::isRegularFile)::iterator)
                result.put(root.toPath().relativize(path).toString(),QueueFiles.sha(Files.readAllBytes(path)));
        }
        return result;
    }
    static void scope(File root) throws Exception {
        String cycle=id(); DurableQueue current=queue(root,cycle),old=queue(root,id());
        File oldFile=save(old,metadata(old.cycle,id(),id(),id()));
        File oldMissing=save(old,metadata(old.cycle,id(),id(),id()));new File(oldMissing,"payload.exec").delete();
        File oldTemp=save(old,metadata(old.cycle,id(),id(),id()));
        File temporary=new File(oldTemp.getParentFile(),".tmp-"+oldTemp.getName());check(oldTemp.renameTo(temporary),"rename");
        confirm(old,oldFile);
        Map<String,String> before=tree(root);
        File one=save(current,metadata(cycle,id(),id(),id())),two=save(current,metadata(cycle,id(),id(),id()));
        File unknown=new File(root,"unknown/.tmp-unattributed");QueueFiles.mkdir(unknown);Files.write(new File(unknown,"payload.exec").toPath(),EXEC);
        current.recover();current.retire();check(current.pending().size()==2,"scope counts");
        check(current.counts().pending==2,"scope summary");
        Map<String,String> after=tree(root);for(String name:before.keySet()) check(before.get(name).equals(after.get(name)),"old Cycle modified");
        check(temporary.exists() && unknown.exists(),"unknown restored");
        confirm(current,one);confirm(current,two);current.retire();check(current.pending().isEmpty(),"old pending leaked");
        System.out.println("V01 V02: old Cycle unchanged; two current Builds eligible");
    }
    static void states(File root) throws Exception {
        String cycle=id();DurableQueue queue=queue(root,cycle);
        File one=save(queue,metadata(cycle,id(),id(),id())),two=save(queue,metadata(cycle,id(),id(),id()));
        queue.state(one,"failed_permanent","http_rejected");queue.state(two,"uploading","prepared");
        DurableQueue restart=queue(root,cycle);restart.recover();check(restart.pending().equals(Collections.singletonList(two)),"permanent retried");
        queue.state(two,"failed_retryable","transport_unavailable");
        check(queue.counts().retryable==1 && queue.counts().permanent==1,"failure counters");
        confirm(queue,one);queue.retire();check(!one.exists() && two.exists(),"receipt did not override failure");
        System.out.println("V05 V06: durable failure eligibility and receipt precedence");
    }
    static void retirement(File root) throws Exception {
        // Record each actual delete/sync boundary, then replay with an interruption at every boundary.
        String cycle=id();DurableQueue control=queue(new File(root,"control"),cycle);File object=save(control,metadata(cycle,id(),id(),id()));confirm(control,object);
        List<String> operations=new ArrayList<>();QueueFiles.fault=(op,path)->{if(op.equals("delete") || op.equals("sync")) operations.add(op);};
        control.retire();QueueFiles.fault=(op,path)->{};
        for(int point=0;point<operations.size();point++) {
            File caseRoot=new File(root,"fault-"+point);DurableQueue q=queue(caseRoot,cycle);
            File file=save(q,metadata(cycle,id(),id(),id()));confirm(q,file);
            final int index=point;final int[] seen={0};
            QueueFiles.fault=(op,path)->{if((op.equals("delete")||op.equals("sync")) && seen[0]++==index) throw new java.io.IOException("injected");};
            try {q.retire();throw new AssertionError("fault not reached");} catch(java.io.IOException expected) {}
            QueueFiles.fault=(op,path)->{};
            DurableQueue restart=queue(caseRoot,cycle);restart.recover();check(restart.pending().isEmpty(),"confirmed reopened");restart.retire();
            check(!file.exists(),"partial object not retired at "+point);
            check(restart.counts().pending==0,"retired count");
        }
        System.out.println("V08: interrupted "+operations.size()+" actual delete/sync boundaries and recovered");
    }
    static JSONObject aggregate(DurableQueue q,List<File> sources) throws Exception {
        List<JSONObject> declarations=new ArrayList<>();JSONObject first=q.load(sources.get(0)),m=new JSONObject(first.getJSONObject("metadata").toString());
        m.put("run_id",id()).put("launch_id",id()).put("trigger_reason","cross_launch_merge").put("app_state","unknown");
        for(File source:sources) {
            JSONObject envelope=q.load(source),sm=envelope.getJSONObject("metadata"),d=new JSONObject();
            for(String key:new String[]{"run_id","launch_id","process_id","captured_at"}) d.put(key,sm.get(key));
            for(String key:new String[]{"size","sha256","metadata_sha256"}) d.put(key,envelope.get(key));
            declarations.add(d);
        }
        declarations.sort((a,b)->a.optString("run_id").compareTo(b.optString("run_id")));
        JSONArray array=new JSONArray();for(JSONObject d:declarations) array.put(d);
        m.put("aggregation",new JSONObject().put("schema_version",1).put("merger_version",ExecMergeEngine.VERSION).put("sources",array));
        return q.envelope(m,connection(),EXEC);
    }
    static void aggregates(File root) throws Exception {
        String cycle=id(),build=id(),device=id();DurableQueue q=queue(root,cycle);
        File a=save(q,metadata(cycle,build,id(),device)),b=save(q,metadata(cycle,build,id(),device));
        JSONObject old=aggregate(q,Arrays.asList(a,b));File failed=q.publishAggregate(old,EXEC);q.state(failed,"failed_permanent","http_rejected");
        JSONObject fresh=aggregate(q,Arrays.asList(a,b));check(q.rejected(fresh),"fresh envelope bypassed rejection");
        DurableQueue restart=queue(root,cycle);restart.recover();check(restart.rejected(fresh),"restart lost rejection");
        confirm(restart,a);restart.retire();check(failed.exists() && !a.exists(),"early obsolete retirement");
        confirm(restart,b);restart.retire();check(!failed.exists() && !b.exists(),"obsolete failed aggregate retained");
        File c=save(q,metadata(cycle,build,id(),device)),d=save(q,metadata(cycle,build,id(),device));
        JSONObject merged=aggregate(q,Arrays.asList(c,d));File agg=q.publishAggregate(merged,EXEC);confirm(q,agg);
        check(q.pending().isEmpty(),"aggregate sources still pending");
        q.retire();check(!c.exists() && !d.exists() && !agg.exists(),"aggregate retirement incomplete");
        System.out.println("V14 V15: exact rejection survives restart, source/obsolete retirement");
    }
    static void legacy(File root) throws Exception {
        String cycle=id();DurableQueue q=queue(root,cycle);File file=save(q,metadata(cycle,id(),id(),id()));
        JSONObject envelope=q.load(file);QueueFiles.publish(new File(file,"receipt.json"),receipt(envelope).toString().getBytes(StandardCharsets.UTF_8));
        new File(file,"payload.exec").delete();
        q.recover();check(q.pending().isEmpty(),"legacy receipt ignored");
        check(new File(root,"receipts/"+envelope.getJSONObject("metadata").getString("run_id")+".json").isFile(),"legacy not self-contained");
        q.retire();check(!file.exists(),"legacy not retired");
        File retained=save(q,metadata(cycle,id(),id(),id()));confirm(q,retained);
        File unknown=new File(retained,".tmp-anonymous");Files.write(unknown.toPath(),EXEC);
        try {q.retire();throw new AssertionError("anonymous deleted");}catch(IllegalStateException expected){}
        check(unknown.exists() && new File(retained,"envelope.json").exists(),"unknown lost ownership");
        File link=new File(root,"link");Files.createSymbolicLink(link.toPath(),retained.toPath());
        check(q.pending().isEmpty(),"unknown symlink entered batch");
        check(retained.exists(),"symlink target deleted");
        System.out.println("V08 V16: legacy upgrade, anonymous files and symlinks protected");
    }
    static byte[] validExec(String session) throws Exception {
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        platform.coverage.runtime.internal.jacoco.data.ExecutionDataWriter writer=new platform.coverage.runtime.internal.jacoco.data.ExecutionDataWriter(bytes);
        writer.visitSessionInfo(new platform.coverage.runtime.internal.jacoco.data.SessionInfo(session,1,2));
        boolean[] probes=new boolean[100000];Random random=new Random(42);for(int i=0;i<probes.length;i++) probes[i]=random.nextBoolean();
        writer.visitClassExecution(new platform.coverage.runtime.internal.jacoco.data.ExecutionData(1,"A",probes));writer.flush();return bytes.toByteArray();
    }
    static void preparation(File root) throws Exception {
        String cycle=id(),build=id(),device=id();DurableQueue q=queue(root,cycle);
        for(int i=0;i<8;i++) q.save(metadata(cycle,build,id(),device),connection(),validExec("session-"+i));
        List<UploadGroup> groups=UploadGroup.freeze(q,true);check(groups.size()==1 && groups.get(0).sources.size()==8,"cross-launch group");
        check(UploadGroup.freeze(q,false).size()==8,"raw switch/latest-only");
        MergeBudget accepted=new MergeBudget(true,200_000_000,50_000_000,5000,0,8*1024*1024,()->new long[]{10_000_000,15_000_000});
        BatchPreparation.Result result=BatchPreparation.prepare(groups.get(0),id(),1,accepted,root,System.nanoTime());
        check(result.aggregate && result.request!=null,"profitable aggregate failed: "+result.fallback);
        check(q.records().size()==8 && q.aggregates().isEmpty(),"worker mutated queue");
        JSONObject envelope=new JSONObject(result.envelope);
        check(envelope.getJSONObject("metadata").getJSONObject("aggregation").getJSONArray("sources").length()==8,"source list");
        BatchPreparation.Result unaccepted=BatchPreparation.prepare(groups.get(0),id(),1,MergeBudget.unaccepted(),root,System.nanoTime());
        check(unaccepted.fallback.equals("resource_budget"),"unaccepted device budget bypassed");
        java.util.concurrent.atomic.AtomicBoolean insideEngine=new java.util.concurrent.atomic.AtomicBoolean();
        MergeBudget growing=new MergeBudget(true,200_000_000,50_000_000,5000,0,8*1024*1024,()->{
            for(StackTraceElement frame:Thread.currentThread().getStackTrace())
                if(frame.getClassName().startsWith(ExecMergeEngine.class.getName()) && frame.getMethodName().equals("readBlock")) {
                    insideEngine.set(true);return new long[]{200_000_001,200_000_001};
                }
            return new long[]{10_000_000,15_000_000};
        });
        check(BatchPreparation.prepare(groups.get(0),id(),1,growing,root,System.nanoTime()).fallback.equals("resource_budget") && insideEngine.get(),"worker failed to enforce frozen RSS budget during upstream decode");
        MergeBudget small=new MergeBudget(true,200_000_000,50_000_000,5000,0,1,()->new long[]{10_000_000,15_000_000});
        check(BatchPreparation.prepare(groups.get(0),id(),1,small,root,System.nanoTime()).fallback.equals("resource_budget"),"request budget");
        java.util.concurrent.atomic.AtomicInteger budgetReads=new java.util.concurrent.atomic.AtomicInteger();
        MergeBudget interrupted=new MergeBudget(true,200_000_000,50_000_000,5000,0,8*1024*1024,()->{
            // Constructor baseline, initial check, one per source, then the final pre-engine check.
            if(budgetReads.incrementAndGet()==groups.get(0).sources.size()+3) Thread.currentThread().interrupt();
            return new long[]{10_000_000,15_000_000};
        });
        try {
            check(BatchPreparation.prepare(groups.get(0),id(),1,interrupted,root,System.nanoTime()).fallback.equals("resource_budget"),"engine interruption misclassified as unsupported format");
            check(Thread.currentThread().isInterrupted(),"engine interruption was not exercised");
        } finally {Thread.interrupted();}
        File extra=save(q,metadata(cycle,id(),id(),device));
        check(UploadGroup.freeze(q,true).size()==2,"Build crossed");
        JSONObject changed=q.load(extra).getJSONObject("metadata");
        check(groups.get(0).sources.size()==8,"frozen inputs changed");
        File directory=q.publishAggregate(envelope,result.payload);confirm(q,directory);q.retire();
        check(q.pending().equals(Collections.singletonList(extra)),"confirmed sources not exact");
        String zero="00000000-0000-0000-0000-000000000000";
        DurableQueue tiny=queue(new File(root,"tiny"),zero);
        for(int i=1;i<=2;i++) {
            String uuid="00000000-0000-0000-0000-00000000000"+i;
            JSONObject m=metadata(zero,zero,uuid,zero).put("run_id",uuid);
            tiny.save(m,connection(),EXEC);
        }
        BatchPreparation.Result noBenefit=BatchPreparation.prepare(UploadGroup.freeze(tiny,true).get(0),id(),1,accepted,tiny.root,System.nanoTime());
        check(noBenefit.fallback.equals("insufficient_savings"),"tiny no-benefit group did not fall back: "+noBenefit.fallback+" "+noBenefit.originalGzipBytes+" "+(noBenefit.request==null?0:noBenefit.request.body.length));
        DurableQueue limits=queue(new File(root,"limits"),cycle);
        for(int i=0;i<33;i++) save(limits,metadata(cycle,build,id(),device));
        List<UploadGroup> slices=UploadGroup.freeze(limits,true);
        check(slices.size()==2 && slices.get(0).sources.size()==32 && slices.get(1).sources.size()==1,"source budget slicing");
        for(String key:new String[]{"device_id","build_id","application_id","variant","connection","launch"}) {
            DurableQueue isolated=queue(new File(root,"group-"+key),cycle);
            JSONObject first=metadata(cycle,build,id(),device),second=metadata(cycle,build,id(),device);
            JSONObject conn=connection();
            if(key.equals("connection")) conn.put("run_upload_token","different-fixture");
            else if(key.equals("launch")) second.put("launch_id",first.get("launch_id"));
            else second.put(key,key.endsWith("_id") && !key.equals("application_id")?id():"different");
            isolated.save(first,connection(),EXEC);isolated.save(second,conn,EXEC);
            check(UploadGroup.freeze(isolated,true).size()==2,"incompatible or same-launch sources merged: "+key);
        }
        try {save(q,metadata(cycle,build,id(),device).put("jacoco_version","0.8.17"));throw new AssertionError("unsupported runtime accepted");}
        catch(IllegalStateException expected){}
        System.out.println("V04 V07 V13 V17: frozen identity grouping, 32+1 slicing, real engine/gzip benefit, budgets and no-benefit raw fallback");
    }

    static void echoes(File root) throws Exception {
        String cycle=id();DurableQueue q=queue(root,cycle);File file=save(q,metadata(cycle,id(),id(),id()));JSONObject envelope=q.load(file);
        String[] keys={"size","sha256","metadata_sha256","run_id","cycle_id","build_id","profile_format","status","run_state","build_registered","analyzable","idempotent_replay","received_at"};
        Object[] values={6.0,"bad","bad",id(),id(),id(),"raw","rejected","uploaded","false",true,0,7};
        for(int i=0;i<keys.length;i++) {
            JSONObject echo=receipt(envelope).put(keys[i],values[i]);
            try {q.acknowledge(file,envelope,echo);throw new AssertionError("invalid echo "+keys[i]);} catch(Exception expected){}
            check(q.pending().size()==1 && new File(file,"payload.exec").exists(),"bad echo completed source");
        }
        List<String> operations=new ArrayList<>();QueueFiles.fault=(op,path)->{if(op.equals("publish") || op.equals("sync")) operations.add(op);};
        confirm(q,file);QueueFiles.fault=(op,path)->{};
        for(int point=0;point<operations.size();point++) {
            File caseRoot=new File(root,"commit-"+point);DurableQueue queue=queue(caseRoot,cycle);File original=save(queue,metadata(cycle,id(),id(),id()));
            final int index=point;final int[] seen={0};QueueFiles.fault=(op,path)->{if((op.equals("publish")||op.equals("sync")) && seen[0]++==index) throw new java.io.IOException("injected");};
            try {confirm(queue,original);throw new AssertionError("commit fault missed");}catch(java.io.IOException expected){}
            QueueFiles.fault=(op,path)->{};DurableQueue restart=queue(caseRoot,cycle);restart.recover();
            if(restart.pending().size()==1) confirm(restart,original);
            restart.retire();check(!original.exists(),"commit recovery failed");
        }
        System.out.println("V05 V06: thirteen invalid echoes, "+operations.size()+" confirmation commit boundaries");
    }

    static void overlap(File root) throws Exception {
        String cycle=id(),build=id(),device=id();DurableQueue q=queue(root,cycle);
        File a=save(q,metadata(cycle,build,id(),device)),b=save(q,metadata(cycle,build,id(),device)),c=save(q,metadata(cycle,build,id(),device));
        File old=q.publishAggregate(aggregate(q,Arrays.asList(a,b,c)),EXEC);q.state(old,"failed_permanent","http_rejected");
        File first=q.publishAggregate(aggregate(q,Arrays.asList(a,b)),EXEC),second=q.publishAggregate(aggregate(q,Arrays.asList(b,c)),EXEC);
        confirm(q,first);q.retire();check(old.exists() && second.exists() && !a.exists() && !b.exists() && c.exists(),"overlap early cleanup");
        confirm(q,second);q.retire();check(q.records().isEmpty() && q.aggregates().isEmpty(),"overlap responsibilities retained");
        File[] receipts=new File(root,"receipts").listFiles();check(receipts!=null && receipts.length==0,"overlap completion evidence pinned forever");
        System.out.println("V15: overlapping aggregate receipts, partial source retirement and obsolete dependencies");
    }
    static final class Exit extends Error {}
    static void receiptRouting(File root) throws Exception {
        String cycle=id();DurableQueue q=queue(root,cycle);
        File pending=save(q,metadata(cycle,id(),id(),id()));
        File receipts=new File(root,"receipts");QueueFiles.mkdir(receipts);
        String[] unknown={"{\"envelope\":{}}","{}","{\"envelope\":{\"metadata\":null}}", "{broken",
            "{\"envelope\":{\"metadata\":{\"cycle_id\":\""+id()+"\"}}}"};
        for(String value:unknown) Files.write(new File(receipts,id()+".json").toPath(),value.getBytes(StandardCharsets.UTF_8));
        try(java.io.RandomAccessFile large=new java.io.RandomAccessFile(new File(receipts,id()+".json"),"rw")) {large.setLength(262145);}
        Map<String,String> before=tree(receipts);
        q.recover();q.retire();check(q.pending().equals(Collections.singletonList(pending)),"unknown receipt blocked current pending");
        confirm(q,pending);q.retire();check(!pending.exists(),"unknown receipt blocked current retirement");
        check(before.equals(tree(receipts)),"unknown/foreign receipt changed");
        // Once a record explicitly routes to this Cycle, strict validation must still fail closed.
        File damaged=new File(receipts,id()+".json");
        Files.write(damaged.toPath(),new JSONObject().put("envelope",new JSONObject().put("metadata",new JSONObject().put("cycle_id",cycle))).toString().getBytes(StandardCharsets.UTF_8));
        try {queue(root,cycle).recover();throw new AssertionError("routed corrupt receipt ignored");}catch(Exception expected){}
        Map<String,String> after=tree(receipts);after.remove(damaged.getName());
        check(damaged.exists() && before.equals(after),"corrupt receipt removed evidence");
        System.out.println("V02 V16: unknown/foreign/oversized receipts retained; current pending and strict confirmation unaffected");
    }

    /** Simulated abrupt exits bypass Exception compensation, including after object.json unlink. */
    static void obsoleteCrash(File root) throws Exception {
        String cycle=id();List<String> operations=new ArrayList<>();
        DurableQueue control=queue(new File(root,"control"),cycle);String build=id(),device=id();
        File a=save(control,metadata(cycle,build,id(),device)),b=save(control,metadata(cycle,build,id(),device));
        File obsolete=control.publishAggregate(aggregate(control,Arrays.asList(a,b)),EXEC);
        control.state(obsolete,"failed_permanent","http_rejected");confirm(control,a);confirm(control,b);
        QueueFiles.fault=(op,path)->{if(op.equals("delete") || op.equals("sync") || op.equals("publish")) operations.add(op);};
        control.retire();QueueFiles.fault=(op,path)->{};
        for(int kind=0;kind<2;kind++) for(int point=0;point<operations.size();point++) {
            DurableQueue q=queue(new File(root,"fault-"+kind+"-"+point),cycle);build=id();device=id();
            a=save(q,metadata(cycle,build,id(),device));b=save(q,metadata(cycle,build,id(),device));
            obsolete=q.publishAggregate(aggregate(q,Arrays.asList(a,b)),EXEC);q.state(obsolete,"failed_permanent","http_rejected");confirm(q,a);confirm(q,b);
            final int index=point,failureKind=kind;final int[] seen={0};
            QueueFiles.fault=(op,path)->{if((op.equals("delete") || op.equals("sync") || op.equals("publish")) && seen[0]++==index) {
                if(failureKind==0) throw new Exit();else throw new java.io.IOException("injected");
            }};
            try {q.retire();throw new AssertionError("obsolete exit missed");}catch(Exit | java.io.IOException expected){} finally {QueueFiles.fault=(op,path)->{};}
            DurableQueue restart=queue(q.root,cycle);restart.recover();restart.retire();
            check(!a.exists() && !b.exists() && !obsolete.exists(),"obsolete aggregate orphan at boundary "+point);
            check(tree(q.root).isEmpty(),"obsolete identity/confirmation leaked at boundary "+point);
        }
        System.out.println("V08 V15 V16: "+operations.size()+" obsolete aggregate boundaries, both abrupt exits and I/O failures without own receipt recovered");
    }

    static void obsoleteSafety(File root) throws Exception {
        String cycle=id(),build=id(),device=id();DurableQueue q=queue(root,cycle);
        File a=save(q,metadata(cycle,build,id(),device)),b=save(q,metadata(cycle,build,id(),device));
        JSONObject identity=aggregate(q,Arrays.asList(a,b));File aggregate=q.publishAggregate(identity,EXEC);
        q.state(aggregate,"failed_permanent","http_rejected");confirm(q,a);confirm(q,b);
        QueueFiles.fault=(op,path)->{if(op.equals("delete") && path.equals(aggregate)) throw new Exit();};
        try {q.retire();throw new AssertionError("manifest unlink stop missed");}catch(Exit expected){} finally {QueueFiles.fault=(op,path)->{};}
        File marker=new File(root,"retirements/"+aggregate.getName()+".json");
        check(marker.isFile() && !new File(aggregate,"object.json").exists(),"no independent ownership after unlink");
        check(!new String(Files.readAllBytes(marker.toPath()),StandardCharsets.UTF_8).contains("fixture-secret"),"retirement marker leaked credential");
        File unknown=new File(aggregate,"anonymous");Files.write(unknown.toPath(),EXEC);
        Map<String,String> receipts=tree(new File(root,"receipts"));
        try {queue(root,cycle).retire();throw new AssertionError("unknown obsolete bytes deleted");}catch(IllegalStateException expected){}
        check(marker.isFile() && unknown.isFile() && receipts.equals(tree(new File(root,"receipts"))),"obsolete failure released completion evidence");
        byte[] original=Files.readAllBytes(marker.toPath());JSONObject corrupt=DurableQueue.json(marker);
        corrupt.getJSONObject("envelope").put("sha256","bad");Files.write(marker.toPath(),corrupt.toString().getBytes(StandardCharsets.UTF_8));
        try {queue(root,cycle).retire();throw new AssertionError("invalid current retirement accepted");}catch(IllegalStateException expected){}
        check(receipts.equals(tree(new File(root,"receipts"))) && unknown.exists(),"invalid retirement deleted dependencies");
        Files.write(marker.toPath(),original);Files.delete(unknown.toPath());
        DurableQueue restart=queue(root,cycle);restart.recover();restart.retire();check(tree(root).isEmpty(),"protected obsolete retirement never recovered");
        System.out.println("V15 V16: independent obsolete identity contains no token; unknown bytes/corrupt ownership pin source confirmations");
    }

    /** A missing marker is not a durable unlink: repeated fsync failures must pin source receipts. */
    static void markerSync(File root) throws Exception {
        for(boolean resurrect:new boolean[]{false,true}) {
            File caseRoot=new File(root,resurrect?"reappearing-marker":"absent-marker");
            String cycle=id(),build=id(),device=id();DurableQueue q=queue(caseRoot,cycle);
            File a=save(q,metadata(cycle,build,id(),device)),b=save(q,metadata(cycle,build,id(),device));
            File aggregate=q.publishAggregate(aggregate(q,Arrays.asList(a,b)),EXEC);
            q.state(aggregate,"failed_permanent","http_rejected");confirm(q,a);confirm(q,b);
            File base=new File(caseRoot,"retirements"),marker=new File(base,aggregate.getName()+".json");
            File receipts=new File(caseRoot,"receipts");Map<String,String> before=tree(receipts);
            final boolean[] deleted={false},fail={true},synced={false};
            final byte[][] markerBytes={null};final int[] failures={0},released={0};
            QueueFiles.fault=(op,path)->{
                if(op.equals("delete") && path.equals(marker)) {
                    markerBytes[0]=Files.readAllBytes(marker.toPath());deleted[0]=true;synced[0]=false;
                }
                if(op.equals("sync") && path.equals(base) && deleted[0]) {
                    if(fail[0]) {
                        check(!marker.exists(),"injection did not reach marker unlink");
                        failures[0]++;throw new java.io.IOException("marker_namespace_sync");
                    }
                    synced[0]=true;
                }
                if(op.equals("delete") && path.getParentFile().equals(receipts)) {
                    check(synced[0] && !fail[0],"source receipt released before marker namespace sync recovered");
                    released[0]++;
                }
            };
            try {
                try {q.retire();throw new AssertionError("marker unlink fsync failure missed");}
                catch(java.io.IOException expected) {check(expected.getMessage().equals("marker_namespace_sync"),"unexpected first failure");}
                check(!marker.exists() && !aggregate.exists() && before.equals(tree(receipts)),"unlink failure lost ownership evidence");
                // The same owner and a new owner must both retry the empty namespace and abort again.
                for(int attempt=0;attempt<2;attempt++) {
                    DurableQueue retry=attempt==0?q:queue(caseRoot,cycle);int prior=failures[0];
                    try {retry.retire();throw new AssertionError("maintenance ignored pending namespace sync");}
                    catch(java.io.IOException expected) {check(expected.getMessage().equals("marker_namespace_sync"),"unexpected retry failure");}
                    check(failures[0]==prior+1 && released[0]==0 && before.equals(tree(receipts)),"repeated failure released source confirmations");
                }
                // Explicit crash-model fixture: emulate an uncommitted unlink reappearing on restart.
                if(resurrect) Files.write(marker.toPath(),markerBytes[0]);
                fail[0]=false;
                DurableQueue restart=queue(caseRoot,cycle);restart.recover();restart.retire();
                check(synced[0] && released[0]==2 && tree(caseRoot).isEmpty(),"namespace recovery did not finish safely");
            } finally {QueueFiles.fault=(op,path)->{};}
        }
        System.out.println("V08 V15 V16: marker unlink followed by three persistent fsync failures pins both source receipts; successful sync precedes release with marker absent or reappearing");
    }
    static void aggregateCrash(File root) throws Exception {
        String cycle=id();List<String> operations=new ArrayList<>();
        DurableQueue control=queue(new File(root,"control"),cycle);String build=id(),device=id();
        File a=save(control,metadata(cycle,build,id(),device)),b=save(control,metadata(cycle,build,id(),device));
        File aggregate=control.publishAggregate(aggregate(control,Arrays.asList(a,b)),EXEC);confirm(control,aggregate);
        QueueFiles.fault=(op,path)->{if(op.equals("delete") || op.equals("sync")) operations.add(op);};control.retire();QueueFiles.fault=(op,path)->{};
        for(int point=0;point<operations.size();point++) {
            DurableQueue q=queue(new File(root,"crash-"+point),cycle);build=id();device=id();
            a=save(q,metadata(cycle,build,id(),device));b=save(q,metadata(cycle,build,id(),device));
            aggregate=q.publishAggregate(aggregate(q,Arrays.asList(a,b)),EXEC);confirm(q,aggregate);
            final int index=point;final int[] seen={0};QueueFiles.fault=(op,path)->{if((op.equals("delete")||op.equals("sync")) && seen[0]++==index) throw new Exit();};
            try {q.retire();throw new AssertionError("exit boundary missed");}catch(Exit expected){}
            QueueFiles.fault=(op,path)->{};DurableQueue restart=queue(q.root,cycle);restart.recover();restart.retire();
            check(!a.exists() && !b.exists() && !aggregate.exists() && restart.pending().isEmpty(),"aggregate partial crash at "+point);
        }
        System.out.println("V08 V15 V16: "+operations.size()+" aggregate process-exit boundaries (no exception compensation) recovered");
    }
    static void mismatch(File root) throws Exception {
        String cycle=id(),build=id(),device=id();DurableQueue q=queue(root,cycle);
        File a=save(q,metadata(cycle,build,id(),device)),b=save(q,metadata(cycle,build,id(),device));
        JSONObject combined=aggregate(q,Arrays.asList(a,b));File aggregate=q.publishAggregate(combined,EXEC);confirm(q,aggregate);
        File manifest=new File(a,"envelope.json");JSONObject changed=q.load(a);changed.getJSONObject("metadata").put("variant","drift");
        changed.put("metadata_sha256",QueueFiles.sha(QueueFiles.canonical(changed.getJSONObject("metadata"))));
        Files.write(manifest.toPath(),changed.toString().getBytes(StandardCharsets.UTF_8));
        try {q.retire();throw new AssertionError("source mismatch ignored");}catch(IllegalStateException expected){}
        check(manifest.exists() && new File(a,"payload.exec").exists(),"mismatching source deleted");
        File receipt=new File(root,"receipts/"+combined.getJSONObject("metadata").getString("run_id")+".json");
        JSONObject damaged=DurableQueue.json(receipt);damaged.getJSONObject("echo").put("sha256","bad");Files.write(receipt.toPath(),damaged.toString().getBytes(StandardCharsets.UTF_8));
        try {queue(root,cycle).recover();throw new AssertionError("damaged current receipt accepted");}catch(IllegalStateException expected){}
        check(new File(a,"payload.exec").exists(),"damaged receipt authorized deletion");
        System.out.println("V16: surviving source identity drift and corrupted strict confirmation retained");
    }

    public static void main(String[] args) throws Exception {
        File root=new File(args[1]);String mode=args[0];
        if(mode.equals("scope")) scope(root);
        else if(mode.equals("states")) states(root);
        else if(mode.equals("retirement")) retirement(root);
        else if(mode.equals("aggregates")) aggregates(root);
        else if(mode.equals("legacy")) legacy(root);
        else if(mode.equals("preparation")) preparation(root);
        else if(mode.equals("echoes")) echoes(root);
        else if(mode.equals("overlap")) overlap(root);
        else if(mode.equals("aggregate-crash")) aggregateCrash(root);
        else if(mode.equals("mismatch")) mismatch(root);
        else if(mode.equals("receipt-routing")) receiptRouting(root);
        else if(mode.equals("obsolete-crash")) obsoleteCrash(root);
        else if(mode.equals("obsolete-safety")) obsoleteSafety(root);
        else if(mode.equals("marker-sync")) markerSync(root);
        else if(mode.equals("canonical")) {
            JSONObject input=new JSONObject(new String(Files.readAllBytes(new File(root,"input.json").toPath()),StandardCharsets.UTF_8));
            Files.write(new File(root,"canonical.json").toPath(),QueueFiles.canonical(input));
        }
        else throw new AssertionError("unknown case");
    }
}
