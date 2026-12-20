package platform.coverage.verification;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

/** Test APK only: real host exec -> production engine/gzip, with no queue writes or network. */
public final class DeviceMergeInstrumentation extends Instrumentation {
    private Bundle arguments;
    private long longest;
    private final List<JSONObject> samples=new ArrayList<>();

    @Override public void onCreate(Bundle arguments) {super.onCreate(arguments);this.arguments=arguments;start();}

    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            JSONObject evidence=verify();result.putString("evidence",evidence.toString());
            finish(Activity.RESULT_OK,result);
        } catch(Throwable failure) {
            Throwable cause=failure instanceof InvocationTargetException?((InvocationTargetException)failure).getTargetException():failure;
            result.putString("failure_type",cause.getClass().getSimpleName());
            String code=cause.getMessage();
            result.putString("failure_code",code!=null && code.matches("[a-z_]{1,64}")?code:"device_merge_failed");
            finish(Activity.RESULT_CANCELED,result);
        }
    }

    private JSONObject verify() throws Exception {
        Context context=getTargetContext();ClassLoader loader=context.getClassLoader();
        File queue=new File(context.getNoBackupFilesDir(),"coverage-v1").getCanonicalFile();
        JSONObject packageMetadata=new JSONObject(new String(read(context.getAssets().open("coverage/build.json"),65536),StandardCharsets.UTF_8));
        JSONArray paths=new JSONArray(arguments.getString("sources","[]"));
        if(paths.length()<2 || paths.length()>32) throw new IOException("source_count");
        File output=new File(context.getCacheDir(),"coverage-alignment/"+UUID.randomUUID());
        if(!output.mkdirs()) throw new IOException("output_unavailable");
        Method canonical=method(loader,"QueueFiles","canonical",JSONObject.class);
        Method prepare=method(loader,"RunUploader","prepare",JSONObject.class,byte[].class);
        Method merge=method(loader,"ExecMergeEngine","merge",List.class,long.class);
        long started=System.nanoTime();long baseline=sample("start");long inputBytes=0,rawGzipBytes=0,largest=0;
        List<byte[]> inputs=new ArrayList<>();List<JSONObject> envelopes=new ArrayList<>();
        Set<String> launches=new HashSet<>();
        for(int i=0;i<paths.length();i++) {
            File directory=new File(queue,paths.getString(i)).getCanonicalFile();
            if(!directory.getPath().startsWith(queue.getPath()+File.separator)) throw new IOException("unsafe_source");
            JSONObject envelope=new JSONObject(new String(read(new FileInputStream(new File(directory,"envelope.json")),262144),StandardCharsets.UTF_8));
            JSONObject metadata=envelope.getJSONObject("metadata");
            for(String key:new String[]{"cycle_id","build_id","application_id","variant","jacoco_version"})
                if(!metadata.get(key).equals(packageMetadata.get(key))) throw new IOException("source_identity");
            if(i>0 && !metadata.get("device_id").equals(envelopes.get(0).getJSONObject("metadata").get("device_id"))) throw new IOException("source_device");
            if(i>0) for(String key:new String[]{"server_url","run_upload_token"})
                if(!envelope.getJSONObject("connection").get(key).equals(envelopes.get(0).getJSONObject("connection").get(key))) throw new IOException("source_connection");
            if(metadata.has("aggregation")) throw new IOException("recursive_aggregate");
            if(!sha((byte[])canonical.invoke(null,metadata)).equals(envelope.getString("metadata_sha256"))) throw new IOException("metadata_digest");
            long operation=System.nanoTime();byte[] payload=read(new FileInputStream(new File(directory,"payload.exec")),32*1024*1024);mark(operation);
            if(payload.length!=envelope.getLong("size") || !sha(payload).equals(envelope.getString("sha256"))) throw new IOException("payload_digest");
            inputBytes+=payload.length;if(inputBytes>32L*1024*1024) throw new IOException("input_budget");
            inputs.add(payload);envelopes.add(envelope);launches.add(metadata.getString("launch_id"));
        }
        if(launches.size()<2) throw new IOException("cross_launch_required");
        sample("inputs");long operation=System.nanoTime();
        byte[] merged=(byte[])merge.invoke(null,inputs,started+5_000_000_000L);mark(operation);
        long mergeNanos=System.nanoTime()-operation;sample("merged");
        for(int i=0;i<inputs.size();i++) {
            operation=System.nanoTime();Object request=prepare.invoke(null,envelopes.get(i),inputs.get(i));
            long bytes=body(request).length;rawGzipBytes+=bytes;largest=Math.max(largest,bytes);mark(operation);sample("raw_gzip_"+i);
        }
        JSONObject metadata=new JSONObject(envelopes.get(0).getJSONObject("metadata").toString());
        SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);date.setTimeZone(TimeZone.getTimeZone("UTC"));
        metadata.put("run_id",UUID.randomUUID().toString()).put("launch_id",UUID.randomUUID().toString()).put("process_id",Process.myPid())
            .put("captured_at",date.format(new Date())).put("trigger_reason","cross_launch_merge").put("app_state","unknown");
        List<JSONObject> declarations=new ArrayList<>();
        for(JSONObject envelope:envelopes) {
            JSONObject source=new JSONObject();
            for(String key:new String[]{"run_id","launch_id","process_id","captured_at"}) source.put(key,envelope.getJSONObject("metadata").get(key));
            for(String key:new String[]{"size","sha256","metadata_sha256"}) source.put(key,envelope.get(key));
            declarations.add(source);
        }
        Collections.sort(declarations,(a,b)->a.optString("run_id").compareTo(b.optString("run_id")));
        JSONArray sources=new JSONArray();for(JSONObject source:declarations) sources.put(source);
        metadata.put("aggregation",new JSONObject().put("schema_version",1).put("merger_version","jacoco-exec-0.8.16/1").put("sources",sources));
        JSONObject aggregate=new JSONObject().put("metadata",metadata).put("size",merged.length).put("sha256",sha(merged))
            .put("metadata_sha256",sha((byte[])canonical.invoke(null,metadata))).put("connection",envelopes.get(0).getJSONObject("connection"));
        operation=System.nanoTime();long aggregateGzip=body(prepare.invoke(null,aggregate,merged)).length;mark(operation);sample("aggregate_gzip");
        write(new File(output,"merged.exec"),merged);write(new File(output,"metadata.json"),(byte[])canonical.invoke(null,metadata));
        long elapsed=System.nanoTime()-started,peak=0;JSONArray measurements=new JSONArray();
        for(JSONObject sample:samples) {measurements.put(sample);peak=Math.max(peak,sample.getLong("peak_rss_bytes"));}
        long saved=rawGzipBytes-aggregateGzip;
        JSONObject result=new JSONObject().put("schema_version",1).put("scope","device_offline_engine_only")
            .put("output",output.getAbsolutePath()).put("sources",paths.length()).put("launches",launches.size())
            .put("input_bytes",inputBytes).put("output_bytes",merged.length).put("output_sha256",sha(merged))
            .put("raw_gzip_bytes",rawGzipBytes).put("largest_raw_gzip_bytes",largest).put("aggregate_gzip_bytes",aggregateGzip)
            .put("savings_bytes",saved).put("elapsed_ns",elapsed).put("merge_ns",mergeNanos).put("longest_operation_ns",longest)
            .put("baseline_rss_bytes",baseline).put("peak_rss_bytes",peak).put("conservative_increment_bytes",Math.max(0,peak-baseline))
            .put("samples",measurements).put("experimental_time_pass",elapsed<=5_000_000_000L)
            .put("experimental_request_pass",aggregateGzip<=8L*1024*1024 && aggregateGzip<=8*largest)
            .put("experimental_savings_pass",saved>=128 && saved*100>=rawGzipBytes*5)
            .put("production_budget_approved",false).put("network_requests",0);
        write(new File(output,"result.json"),result.toString().getBytes(StandardCharsets.UTF_8));return result;
    }

    private Method method(ClassLoader loader,String name,String method,Class<?>...types) throws Exception {
        Method value=Class.forName("platform.coverage.runtime."+name,true,loader).getDeclaredMethod(method,types);value.setAccessible(true);return value;
    }
    private byte[] body(Object request) throws Exception {Field body=request.getClass().getDeclaredField("body");body.setAccessible(true);return (byte[])body.get(request);}
    private void mark(long start) {longest=Math.max(longest,System.nanoTime()-start);}
    private long sample(String phase) throws Exception {
        long rss=-1,peak=-1;
        try(BufferedReader input=new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;while((line=input.readLine())!=null) {
                if(line.startsWith("VmRSS:")) rss=Long.parseLong(line.trim().split("\\s+")[1])*1024;
                if(line.startsWith("VmHWM:")) peak=Long.parseLong(line.trim().split("\\s+")[1])*1024;
            }
        }
        samples.add(new JSONObject().put("phase",phase).put("rss_bytes",rss).put("peak_rss_bytes",peak));return rss;
    }
    private byte[] read(InputStream source,int maximum) throws Exception {
        try(InputStream input=source;ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[65536];int count;
            while((count=input.read(buffer))!=-1) {out.write(buffer,0,count);if(out.size()>maximum) throw new IOException("input_budget");}
            return out.toByteArray();
        }
    }
    private String sha(byte[] bytes) throws Exception {StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes)) out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}
    private void write(File file,byte[] bytes) throws Exception {try(FileOutputStream out=new FileOutputStream(file)) {out.write(bytes);out.getFD().sync();}}
}
