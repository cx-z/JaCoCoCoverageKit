package platform.coverage.verification;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

/** Test APK only: production preparation/transport/retirement on copied, private test queues. */
public final class DeviceResourceInstrumentation extends Instrumentation {
    private Bundle arguments;
    private ClassLoader loader;
    private ExecutorService owner, preparation, network;
    private Object runtime;
    private boolean policyMergeBefore,policyAcceptedBefore;
    private File output, root;
    private final AtomicLong peak=new AtomicLong(), rssPeak=new AtomicLong();
    private final AtomicLong diskPeak=new AtomicLong(), allocatedPeak=new AtomicLong();
    private final AtomicReference<Throwable> captureFailure=new AtomicReference<>();
    private final AtomicInteger captures=new AtomicInteger();
    private final AtomicLong captureNanos=new AtomicLong();
    private long longest, baseline, prepareNanos, networkNanos, confirmNanos, retireNanos, publishNanos, wireBytes;

    @Override public void onCreate(Bundle args) {super.onCreate(args);arguments=args;start();}

    @Override public void onStart() {
        Bundle result=new Bundle();
        try {result.putString("evidence",verify().toString());finish(Activity.RESULT_OK,result);}
        catch(Throwable failure) {
            Throwable cause=unwrap(failure);result.putString("failure_type",cause.getClass().getSimpleName());
            result.putString("failure_code",safe(cause.getMessage()));finish(Activity.RESULT_CANCELED,result);
        }
    }

    private JSONObject verify() throws Exception {
        Context context=getTargetContext();loader=context.getClassLoader();
        File anchor=new File(context.getCacheDir(),"coverage-resources").getCanonicalFile();
        File fixture=new File(arguments.getString("fixture_dir","")).getCanonicalFile();
        if(!fixture.getPath().startsWith(anchor.getPath()+File.separator)) throw new IOException("unsafe_fixture");
        JSONObject packageMetadata=json(context.getAssets().open("coverage/build.json"));
        String origin=arguments.getString("allowed_origin","");
        if(!origin.equals(packageMetadata.getString("server_url")) || !origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}")) throw new IOException("unauthorized_origin");
        boolean send=arguments.getString("allow_network","false").equals("true");
        boolean offlineFixture=arguments.getString("offline_fixture","false").equals("true");
        if(offlineFixture) {
            if(send)throw new IOException("offline_fixture_network_forbidden");
            // Explicit negative fixtures have a reserved identity only in their isolated test queue.
            packageMetadata.put("cycle_id","00000000-0000-0000-0000-000000000000");
        }
        String mode=arguments.getString("mode","raw"), limit=arguments.getString("limit","normal");
        if(!mode.equals("raw") && !mode.equals("merge") && !mode.equals("operations")) throw new IOException("invalid_mode");
        int count=Integer.parseInt(arguments.getString("count","2"));
        if(count<1 || count>33) throw new IOException("source_count");
        JSONArray entries=json(new FileInputStream(new File(fixture,"inputs.json"))).getJSONArray("sources");
        if(entries.length()<count) throw new IOException("source_count");
        runtime=type("CoverageRuntime").getDeclaredMethod("install",android.app.Application.class).invoke(null,context.getApplicationContext());
        owner=(ExecutorService)field(runtime,"owner");preparation=(ExecutorService)field(runtime,"preparation");network=(ExecutorService)field(runtime,"network");
        on(owner,()->null); // Drain normal initialization before the measured baseline.
        policyMergeBefore=on(owner,()->(Boolean)field(runtime,"mergeEnabled"));
        policyAcceptedBefore=on(owner,()->(Boolean)field(field(runtime,"mergeBudget"),"accepted"));
        output=new File(fixture,"result-"+UUID.randomUUID());if(!output.mkdir()) throw new IOException("output_unavailable");
        root=new File(output,"queue");
        final Object queue=on(owner,()->construct(type("DurableQueue"),new Class<?>[]{File.class,String.class},root,packageMetadata.getString("cycle_id")));
        long inputBytes=0;
        for(int i=0;i<count;i++) {
            String relative=entries.getString(i);File directory=new File(fixture,relative).getCanonicalFile();
            if(!directory.getPath().startsWith(fixture.getPath()+File.separator)) throw new IOException("unsafe_source");
            JSONObject envelope=json(new FileInputStream(new File(directory,"envelope.json"))),metadata=envelope.getJSONObject("metadata");
            for(String key:new String[]{"cycle_id","application_id","variant","jacoco_version"})
                if(!metadata.get(key).equals(packageMetadata.get(key))) throw new IOException("source_identity");
            if(metadata.has("aggregation") || !envelope.getJSONObject("connection").getString("server_url").equals(origin)) throw new IOException("source_identity");
            byte[] payload=read(new FileInputStream(new File(directory,"payload.exec")),32*1024*1024);inputBytes+=payload.length;
            if(payload.length!=envelope.getLong("size") || !envelope.getString("sha256").equals(invoke(null,"QueueFiles","sha",new Class<?>[]{byte[].class},payload))) throw new IOException("source_digest");
            on(owner,()->{invoke(queue,"DurableQueue","save",new Class<?>[]{JSONObject.class,JSONObject.class,byte[].class},metadata,envelope.getJSONObject("connection"),payload);return null;});
        }
        if(mode.equals("operations"))return operationProbe(queue,inputBytes,count);
        long[] initial=memory();baseline=initial[0];peak.set(initial[1]);rssPeak.set(initial[0]);
        long freezeStarted=System.nanoTime();
        final List<?> groups=on(owner,()->(List<?>)invoke(null,"UploadGroup","freeze",new Class<?>[]{type("DurableQueue"),boolean.class},queue,mode.equals("merge")));
        long freezeNanos=System.nanoTime()-freezeStarted;
        final JSONObject template=packageMetadata;
        final Object captureQueue=on(owner,()->construct(type("DurableQueue"),new Class<?>[]{File.class,String.class},new File(output,"concurrent-captures"),template.getString("cycle_id")));
        long initialDisk=bytes(root),initialAllocated=allocated(root),freeBefore=root.getUsableSpace();diskPeak.set(initialDisk);allocatedPeak.set(initialAllocated);
        ScheduledExecutorService sampler=Executors.newSingleThreadScheduledExecutor();
        ScheduledFuture<?> sampling=sampler.scheduleAtFixedRate(()->{long[] sample=memory();maximum(peak,sample[1]);maximum(rssPeak,sample[0]);},0,5,TimeUnit.MILLISECONDS);
        ScheduledFuture<?> diskSampling=sampler.scheduleAtFixedRate(()->{try {maximum(diskPeak,bytes(root));maximum(allocatedPeak,allocated(root));}catch(Exception ignored) {}},0,50,TimeUnit.MILLISECONDS);
        // Identical start-boundary capture plus the unchanged 30-second cadence in both modes.
        ScheduledFuture<?> concurrent=((ScheduledExecutorService)owner).scheduleWithFixedDelay(()->{
            long begin=System.nanoTime();
            try {
                Object agent=field(runtime,"agent");Method capture=(Method)field(runtime,"capture");
                byte[] exec=(byte[])capture.invoke(agent,false);
                JSONObject metadata=new JSONObject().put("schema_version",2).put("platform","android").put("profile_format","jacoco_exec")
                    .put("run_id",UUID.randomUUID().toString()).put("launch_id",UUID.randomUUID().toString()).put("process_id",Process.myPid())
                    .put("captured_at",invoke(null,"BatchPreparation","timestamp",new Class<?>[]{})).put("device_id",invoke(captureQueue,"DurableQueue","installation",new Class<?>[]{}))
                    .put("trigger_reason","foreground_periodic").put("app_state","foreground");
                for(String key:new String[]{"cycle_id","build_id","application_id","variant","jacoco_version"}) metadata.put(key,template.get(key));
                JSONObject connection=new JSONObject();for(String key:new String[]{"server_url","run_upload_token"}) connection.put(key,template.get(key));
                invoke(captureQueue,"DurableQueue","save",new Class<?>[]{JSONObject.class,JSONObject.class,byte[].class},metadata,connection,exec);captures.incrementAndGet();
            } catch(Throwable error) {captureFailure.compareAndSet(null,unwrap(error));}
            finally {captureNanos.addAndGet(System.nanoTime()-begin);}
        },0,30,TimeUnit.SECONDS);
        JSONArray outcomes=new JSONArray();int objects=0,aggregateSources=0;long started=System.nanoTime();
        try {
            for(Object group:groups) {
                final long begin=System.nanoTime();
                final Object budget=budget(limit,root);
                Object prepared=on(preparation,()->invoke(null,"BatchPreparation","prepare",new Class<?>[]{type("UploadGroup"),String.class,int.class,type("MergeBudget"),File.class,long.class},group,UUID.randomUUID().toString(),Process.myPid(),budget,root,begin));
                long elapsed=System.nanoTime()-begin;prepareNanos+=elapsed;longest=Math.max(longest,elapsed);
                String fallback=(String)field(prepared,"fallback");
                JSONObject outcome=new JSONObject().put("fallback",fallback).put("elapsed_ns",elapsed)
                    .put("deadline_ms",field(budget,"maxMillis")).put("budget_overrun_ns",Math.max(0,elapsed-(Long)field(budget,"maxMillis")*1_000_000L));
                outcomes.put(outcome);
                if(!fallback.isEmpty()) continue;
                boolean aggregate=(Boolean)field(prepared,"aggregate");
                JSONObject envelope=new JSONObject((String)field(prepared,"envelope"));
                byte[] payload=(byte[])field(prepared,"payload");Object request=field(prepared,"request");
                wireBytes+=((byte[])field(request,"body")).length;
                outcome.put("aggregate",aggregate).put("raw_gzip_bytes",field(prepared,"originalGzipBytes")).put("request_bytes",((byte[])field(request,"body")).length);
                long publication=System.nanoTime();
                final File directory=on(owner,()->aggregate?(File)invoke(queue,"DurableQueue","publishAggregate",new Class<?>[]{JSONObject.class,byte[].class},envelope,payload):(File)invoke(queue,"DurableQueue","rawPath",new Class<?>[]{JSONObject.class},envelope.getJSONObject("metadata")));
                publication=System.nanoTime()-publication;publishNanos+=publication;outcome.put("publication_ns",publication);
                if(send) {
                    long net=System.nanoTime();
                    JSONObject receipt=on(network,()->(JSONObject)invoke(construct(type("RunUploader"),new Class<?>[]{}),"RunUploader","sendPrepared",new Class<?>[]{JSONObject.class,type("PreparedRequest"),String.class},envelope,request,origin));
                    networkNanos+=System.nanoTime()-net;long confirm=System.nanoTime();
                    on(owner,()->{invoke(queue,"DurableQueue","verifyReceipt",new Class<?>[]{File.class,JSONObject.class,JSONObject.class},directory,envelope,receipt);invoke(queue,"DurableQueue","acknowledge",new Class<?>[]{File.class,JSONObject.class,JSONObject.class},directory,envelope,receipt);return null;});
                    confirmNanos+=System.nanoTime()-confirm;objects++;
                    if(aggregate) aggregateSources+=envelope.getJSONObject("metadata").getJSONObject("aggregation").getJSONArray("sources").length();
                }
            }
            long retire=System.nanoTime();if(send) on(owner,()->{invoke(queue,"DurableQueue","retire",new Class<?>[]{});return null;});retireNanos=System.nanoTime()-retire;
        } finally {concurrent.cancel(false);on(owner,()->null);long[] sample=memory();maximum(peak,sample[1]);maximum(rssPeak,sample[0]);sampling.cancel(false);diskSampling.cancel(false);sampler.shutdownNow();}
        if(captureFailure.get()!=null) throw new IOException("concurrent_capture_failed");
        long total=System.nanoTime()-started;int pending=on(owner,()->((List<?>)invoke(queue,"DurableQueue","pending",new Class<?>[]{})).size());
        boolean unchanged=on(owner,()->policyMergeBefore==(Boolean)field(runtime,"mergeEnabled") && policyAcceptedBefore==(Boolean)field(field(runtime,"mergeBudget"),"accepted"));
        if(!unchanged) throw new IOException("production_policy_changed");
        JSONObject result=new JSONObject().put("schema_version",1).put("scope","copied_real_sources_actual_apk_private_queue")
            .put("output",output.getAbsolutePath()).put("mode",mode).put("limit",limit).put("sources",count).put("groups",groups.size()).put("input_bytes",inputBytes)
            .put("baseline_rss_bytes",baseline).put("sampled_rss_peak_bytes",rssPeak.get()).put("process_peak_bytes",peak.get()).put("conservative_increment_bytes",Math.max(0,peak.get()-baseline))
            .put("freeze_ns",freezeNanos).put("prepare_ns",prepareNanos).put("publication_ns",publishNanos).put("network_ns",networkNanos).put("confirmation_ns",confirmNanos).put("retirement_ns",retireNanos).put("total_ns",total+freezeNanos)
            .put("whole_prepare_upper_bound_operation_ns",longest).put("concurrent_captures",captures.get()).put("concurrent_capture_ns",captureNanos.get())
            .put("initial_queue_bytes",initialDisk).put("sampled_peak_queue_bytes",diskPeak.get()).put("final_queue_bytes",bytes(root))
            .put("initial_allocated_bytes",initialAllocated).put("sampled_peak_allocated_bytes",allocatedPeak.get()).put("final_allocated_bytes",allocated(root))
            .put("free_bytes_before",freeBefore).put("free_bytes_after",root.getUsableSpace())
            .put("wire_gzip_bytes",wireBytes).put("received_objects",objects).put("aggregate_sources",aggregateSources).put("remaining_pending",pending).put("outcomes",outcomes)
            .put("network_explicitly_authorized",send).put("production_budget_approved",policyAcceptedBefore).put("production_merge_enabled_before",policyMergeBefore)
            .put("test_budget_approved_by_driver",false).put("production_policy_unchanged",unchanged)
            .put("experimental_process_limit_bytes",512L*1024*1024).put("experimental_increment_limit_bytes",128L*1024*1024);
        write(new File(output,"result.json"),result.toString().getBytes(StandardCharsets.UTF_8));return result;
    }

    private Object budget(String limit,File directory) throws Exception {
        long process=512L*1024*1024,increment=128L*1024*1024,millis=5000,reserve=256L*1024*1024;int request=8*1024*1024;boolean accepted=true;
        if(limit.startsWith("deadline_")) {millis=Long.parseLong(limit.substring(9));if(millis<1 || millis>5000)throw new IOException("invalid_limit");}
        else if(limit.equals("memory_reject")) process=1;
        else if(limit.equals("request_reject")) request=1;
        else if(limit.equals("disk_reject")) reserve=directory.getUsableSpace()+1;
        else if(limit.equals("unaccepted")) accepted=false;
        else if(!limit.equals("normal")) throw new IOException("invalid_limit");
        Class<?> reader=type("ProcessMemory$Reader");
        Object memory=Proxy.newProxyInstance(loader,new Class<?>[]{reader},(proxy,method,args)->DeviceResourceInstrumentation.this.memory());
        return construct(type("MergeBudget"),new Class<?>[]{boolean.class,long.class,long.class,long.class,long.class,int.class,reader},accepted,process,increment,millis,reserve,request,memory);
    }

    /** Measure the actual calls without internal budget checks, separately from checked engine traversals. */
    private JSONObject operationProbe(Object queue,long inputBytes,int count) throws Exception {
        JSONArray measurements=new JSONArray(),deadlines=new JSONArray();List<byte[]> inputs=new ArrayList<>();
        List<?> records=on(owner,()->(List<?>)invoke(queue,"DurableQueue","records",new Class<?>[]{}));
        long maximum=0;
        for(Object item:records) {
            File directory=(File)item;JSONObject envelope=on(owner,()->(JSONObject)invoke(queue,"DurableQueue","load",new Class<?>[]{File.class},directory));
            File file=new File(directory,"payload.exec");long started=System.nanoTime();
            invoke(null,"QueueFiles","verify",new Class<?>[]{File.class,long.class,String.class},file,envelope.getLong("size"),envelope.getString("sha256"));
            maximum=Math.max(maximum,measure(measurements,"stream_sha_verify",started));started=System.nanoTime();
            byte[] payload=(byte[])invoke(null,"QueueFiles","read",new Class<?>[]{File.class},file);
            maximum=Math.max(maximum,measure(measurements,"full_file_read",started));inputs.add(payload);started=System.nanoTime();
            invoke(null,"ExecFraming","validate",new Class<?>[]{byte[].class},payload);
            maximum=Math.max(maximum,measure(measurements,"raw_framing",started));started=System.nanoTime();
            invoke(null,"RunUploader","prepare",new Class<?>[]{JSONObject.class,byte[].class},envelope,payload);
            maximum=Math.max(maximum,measure(measurements,"multipart_gzip",started));
        }
        for(int millis:new int[]{1,20,100,250,500,750,1000}) {
            final long start=System.nanoTime();String error="";
            try {on(preparation,()->invoke(null,"ExecMergeEngine","merge",new Class<?>[]{List.class,long.class},inputs,start+millis*1_000_000L));}
            catch(Exception failure) {Throwable cause=unwrap(failure);error=safe(cause.getMessage());if(!error.equals("preparation_budget"))throw failure;}
            long elapsed=System.nanoTime()-start;
            deadlines.put(new JSONObject().put("deadline_ms",millis).put("elapsed_ns",elapsed).put("overrun_ns",Math.max(0,elapsed-millis*1_000_000L)).put("failure",error));
        }
        byte[] merged=(byte[])on(preparation,()->invoke(null,"ExecMergeEngine","merge",new Class<?>[]{List.class,long.class},inputs,System.nanoTime()+5_000_000_000L));
        Class<?> reader=Class.forName("platform.coverage.runtime.internal.jacoco.data.ExecutionDataReader",true,loader);
        Object decoding=construct(reader,new Class<?>[]{InputStream.class},new ByteArrayInputStream(merged));
        for(String suffix:new String[]{"SessionInfo","ExecutionData"}) {
            Class<?> visitor=Class.forName("platform.coverage.runtime.internal.jacoco.data.I"+suffix+"Visitor",true,loader);
            reader.getMethod("set"+suffix+"Visitor",visitor).invoke(decoding,Proxy.newProxyInstance(loader,new Class<?>[]{visitor},(proxy,method,args)->null));
        }
        long readStart=System.nanoTime();reader.getMethod("read").invoke(decoding);
        maximum=Math.max(maximum,measure(measurements,"full_output_reread_without_budget_callback",readStart));
        JSONObject result=new JSONObject().put("schema_version",1).put("mode","operations").put("scope","actual_apk_offline_atomic_calls")
            .put("output",output.getAbsolutePath()).put("sources",count).put("input_bytes",inputBytes).put("operations",measurements).put("engine_deadlines",deadlines)
            .put("maximum_observed_unchecked_call_ns",maximum).put("network_explicitly_authorized",false).put("received_objects",0)
            .put("concurrent_captures",0).put("production_policy_unchanged",on(owner,()->policyMergeBefore==(Boolean)field(runtime,"mergeEnabled") && policyAcceptedBefore==(Boolean)field(field(runtime,"mergeBudget"),"accepted")))
            .put("production_merge_enabled_before",policyMergeBefore).put("production_budget_approved",policyAcceptedBefore).put("test_budget_approved_by_driver",false);
        write(new File(output,"result.json"),result.toString().getBytes(StandardCharsets.UTF_8));return result;
    }
    private long measure(JSONArray results,String name,long start) throws Exception {long elapsed=System.nanoTime()-start;results.put(new JSONObject().put("operation",name).put("elapsed_ns",elapsed));return elapsed;}

    private <T>T on(ExecutorService executor,Callable<T> task) throws Exception {return executor.submit(task).get(180,TimeUnit.SECONDS);}
    private Class<?> type(String name) throws Exception {return Class.forName("platform.coverage.runtime."+name,true,loader);}
    private Object construct(Class<?> type,Class<?>[] signature,Object...args) throws Exception {Constructor<?> ctor=type.getDeclaredConstructor(signature);ctor.setAccessible(true);return ctor.newInstance(args);}
    private Object invoke(Object target,String type,String name,Class<?>[] signature,Object...args) throws Exception {Method method=this.type(type).getDeclaredMethod(name,signature);method.setAccessible(true);return method.invoke(target,args);}
    private Object field(Object target,String name) throws Exception {Field value=target.getClass().getDeclaredField(name);value.setAccessible(true);return value.get(target);}
    private Throwable unwrap(Throwable error) {while((error instanceof InvocationTargetException || error instanceof ExecutionException) && error.getCause()!=null) error=error.getCause();return error;}
    private String safe(String value) {return value!=null && value.matches("[a-z_]{1,64}")?value:"device_resource_failed";}
    private void maximum(AtomicLong value,long sample) {long old;do {old=value.get();if(sample<=old)return;} while(!value.compareAndSet(old,sample));}
    private long[] memory() {
        long rss=-1,hwm=-1;
        try(BufferedReader input=new BufferedReader(new FileReader("/proc/self/status"))) {String line;while((line=input.readLine())!=null) {if(line.startsWith("VmRSS:"))rss=Long.parseLong(line.trim().split("\\s+")[1])*1024;if(line.startsWith("VmHWM:"))hwm=Long.parseLong(line.trim().split("\\s+")[1])*1024;}}
        catch(Exception ignored) {return new long[]{-1,-1};}return new long[]{rss,hwm};
    }
    private long bytes(File file) throws Exception {if(!file.isDirectory())return file.length();long size=0;File[] children=file.listFiles();if(children==null)throw new IOException("test_queue_unreadable");for(File child:children)size+=bytes(child);return size;}
    private long allocated(File file) throws Exception {long size=android.system.Os.lstat(file.getPath()).st_blocks*512;if(file.isDirectory()) {File[] children=file.listFiles();if(children==null)return size;for(File child:children)if(child.exists())size+=allocated(child);}return size;}
    private JSONObject json(InputStream input) throws Exception {return new JSONObject(new String(read(input,262144),StandardCharsets.UTF_8));}
    private byte[] read(InputStream source,int maximum) throws Exception {try(InputStream input=source;ByteArrayOutputStream out=new ByteArrayOutputStream()) {byte[] buffer=new byte[65536];int count;while((count=input.read(buffer))!=-1) {if(out.size()+count>maximum)throw new IOException("input_budget");out.write(buffer,0,count);}return out.toByteArray();}}
    private void write(File file,byte[] data) throws Exception {try(FileOutputStream stream=new FileOutputStream(file)) {stream.write(data);stream.getFD().sync();}}
}
