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
import org.json.*;

/** Manual forced-reboot boundaries on a dedicated no-backup test queue; never reboots a device. */
public final class DeviceDurabilityInstrumentation extends Instrumentation {
    private Bundle arguments;
    private ClassLoader loader;
    private ExecutorService owner,network;
    private Object runtime,queue;
    private File directory,root;

    @Override public void onCreate(Bundle args) {super.onCreate(args);arguments=args;start();}
    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            JSONObject value=verify();result.putString("evidence",value.toString());
            finish(Activity.RESULT_OK,result);
        } catch(Throwable error) {
            while((error instanceof InvocationTargetException || error instanceof ExecutionException) && error.getCause()!=null)error=error.getCause();
            result.putString("failure_type",error.getClass().getSimpleName());
            String message=error.getMessage();result.putString("failure_code",message!=null && message.matches("[a-z_]{1,64}")?message:"device_durability_failed");
            finish(Activity.RESULT_CANCELED,result);
        }
    }

    private JSONObject verify() throws Exception {
        Context context=getTargetContext();loader=context.getClassLoader();
        JSONObject actual=json(context.getAssets().open("coverage/build.json"));
        String origin=arguments.getString("allowed_origin","");
        if(!origin.equals(actual.getString("server_url")) || !origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}"))throw new IOException("unauthorized_origin");
        String id=arguments.getString("test_id","");if(!UUID.fromString(id).toString().equals(id))throw new IOException("invalid_test_id");
        String action=arguments.getString("action","");
        runtime=type("CoverageRuntime").getDeclaredMethod("install",android.app.Application.class).invoke(null,context.getApplicationContext());
        owner=(ExecutorService)field(runtime,"owner");network=(ExecutorService)field(runtime,"network");on(owner,()->null);
        // Android can expose /data/user/0 as an alias of /data/data. SDK primitives
        // deliberately reject aliases; canonicalize only our newly owned test root.
        File anchor=new File(context.getNoBackupFilesDir(),"coverage-verification").getCanonicalFile();
        directory=new File(anchor,id);root=new File(directory,"queue");
        if(action.equals("stage_snapshot")) {
            if(directory.exists() || !directory.mkdirs())throw new IOException("test_directory_exists");
        } else if(!directory.isDirectory())throw new IOException("test_directory_missing");
        queue=on(owner,()->construct("DurableQueue",new Class<?>[]{File.class,String.class},root,actual.getString("cycle_id")));
        File bound=new File(directory,"boundary.json");
        JSONObject boundary;
        if(action.equals("stage_snapshot")) {
            Object agent=field(runtime,"agent");Method capture=(Method)field(runtime,"capture");byte[] payload=(byte[])capture.invoke(agent,false);
            JSONObject run=new JSONObject().put("schema_version",2).put("platform","android").put("profile_format","jacoco_exec")
                .put("run_id",UUID.randomUUID().toString()).put("launch_id",UUID.randomUUID().toString()).put("process_id",Process.myPid())
                .put("device_id",on(owner,()->invoke(queue,"DurableQueue","installation",new Class<?>[]{})))
                .put("captured_at",invoke(null,"BatchPreparation","timestamp",new Class<?>[]{})).put("trigger_reason","user_upload").put("app_state","unknown");
            for(String key:new String[]{"cycle_id","build_id","application_id","variant","jacoco_version"})run.put(key,actual.get(key));
            JSONObject connection=new JSONObject();for(String key:new String[]{"server_url","run_upload_token"})connection.put(key,actual.get(key));
            on(owner,()->{invoke(queue,"DurableQueue","save",new Class<?>[]{JSONObject.class,JSONObject.class,byte[].class},run,connection,payload);return null;});
            boundary=new JSONObject().put("test_id",id).put("stage","snapshot_durable").put("metadata",run)
                .put("size",payload.length).put("sha256",invoke(null,"QueueFiles","sha",new Class<?>[]{byte[].class},payload)).put("boot_id",boot());
            publish(bound,boundary);return hold(boundary);
        }
        boundary=json(new FileInputStream(bound));
        if(!id.equals(boundary.getString("test_id")))throw new IOException("test_identity");
        JSONObject run=boundary.getJSONObject("metadata");
        final File source=on(owner,()->(File)invoke(queue,"DurableQueue","rawPath",new Class<?>[]{JSONObject.class},run));
        if(action.equals("recover_snapshot")) {
            if(!boundary.getString("stage").equals("snapshot_durable") || boot().equals(boundary.getString("boot_id")))throw new IOException("actual_reboot_required");
            on(owner,()->{invoke(queue,"DurableQueue","recover",new Class<?>[]{});return null;});
            JSONObject envelope=on(owner,()->(JSONObject)invoke(queue,"DurableQueue","load",new Class<?>[]{File.class},source));
            byte[] payload=on(owner,()->(byte[])invoke(queue,"DurableQueue","payload",new Class<?>[]{File.class,JSONObject.class},source,envelope));
            if(payload.length!=boundary.getLong("size") || !boundary.getString("sha256").equals(invoke(null,"QueueFiles","sha",new Class<?>[]{byte[].class},payload)))throw new IOException("snapshot_changed");
            if(((List<?>)on(owner,()->invoke(queue,"DurableQueue","pending",new Class<?>[]{}))).size()!=1)throw new IOException("snapshot_responsibility_changed");
            boundary.put("snapshot_recovered",true).put("snapshot_recovery_boot_id",boot());publish(bound,boundary);return boundary;
        }
        if(action.equals("stage_receipt")) {
            if(!boundary.optBoolean("snapshot_recovered"))throw new IOException("snapshot_recovery_required");
            JSONObject envelope=on(owner,()->(JSONObject)invoke(queue,"DurableQueue","load",new Class<?>[]{File.class},source));
            byte[] payload=on(owner,()->(byte[])invoke(queue,"DurableQueue","payload",new Class<?>[]{File.class,JSONObject.class},source,envelope));
            JSONObject receipt=on(network,()->(JSONObject)invoke(construct("RunUploader",new Class<?>[]{}),"RunUploader","send",new Class<?>[]{JSONObject.class,byte[].class,String.class},envelope,payload,origin));
            on(owner,()->{invoke(queue,"DurableQueue","verifyReceipt",new Class<?>[]{File.class,JSONObject.class,JSONObject.class},source,envelope,receipt);invoke(queue,"DurableQueue","acknowledge",new Class<?>[]{File.class,JSONObject.class,JSONObject.class},source,envelope,receipt);return null;});
            if(!source.isDirectory() || !new File(source,"payload.exec").isFile() || !new File(root,"receipts/"+run.getString("run_id")+".json").isFile())throw new IOException("receipt_boundary_missing");
            boundary.put("stage","receipt_durable_before_retirement").put("receipt_boot_id",boot()).put("strict_receipt",receipt);
            publish(bound,boundary);return hold(boundary);
        }
        if(action.equals("recover_receipt")) {
            if(!boundary.getString("stage").equals("receipt_durable_before_retirement") || boot().equals(boundary.getString("receipt_boot_id")))throw new IOException("actual_reboot_required");
            on(owner,()->{invoke(queue,"DurableQueue","recover",new Class<?>[]{});invoke(queue,"DurableQueue","retire",new Class<?>[]{});return null;});
            if(source.exists() || new File(root,"receipts/"+run.getString("run_id")+".json").exists() || !((List<?>)on(owner,()->invoke(queue,"DurableQueue","pending",new Class<?>[]{}))).isEmpty())throw new IOException("retirement_incomplete");
            boundary.put("receipt_recovered_and_retired",true).put("receipt_recovery_boot_id",boot());publish(bound,boundary);return boundary;
        }
        throw new IOException("invalid_action");
    }

    private JSONObject hold(JSONObject boundary) throws Exception {
        Bundle status=new Bundle();status.putString("ready_boundary",boundary.toString());sendStatus(1,status);
        // Deliberately no recovery/retirement/finally cleanup: a real hardware restart must interrupt this process.
        long deadline=System.nanoTime()+15L*60*1_000_000_000L;
        while(System.nanoTime()<deadline)Thread.sleep(250);
        throw new IOException("manual_reboot_not_observed");
    }
    private void publish(File file,JSONObject value) throws Exception {on(owner,()->{invoke(null,"QueueFiles",file.exists()?"replace":"publish",new Class<?>[]{File.class,byte[].class},file,value.toString().getBytes(StandardCharsets.UTF_8));return null;});}
    private String boot() throws Exception {
        int count=android.provider.Settings.Global.getInt(getTargetContext().getContentResolver(),"boot_count",-1);
        if(count<0)throw new IOException("boot_counter_unavailable");return "android_boot_count:"+count;
    }
    private Class<?> type(String name) throws Exception {return Class.forName("platform.coverage.runtime."+name,true,loader);}
    private Object construct(String name,Class<?>[] signature,Object...args) throws Exception {Constructor<?> constructor=type(name).getDeclaredConstructor(signature);constructor.setAccessible(true);return constructor.newInstance(args);}
    private Object invoke(Object target,String name,String method,Class<?>[] signature,Object...args) throws Exception {Method value=type(name).getDeclaredMethod(method,signature);value.setAccessible(true);return value.invoke(target,args);}
    private Object field(Object target,String name) throws Exception {Field value=target.getClass().getDeclaredField(name);value.setAccessible(true);return value.get(target);}
    private <T>T on(ExecutorService executor,Callable<T> action) throws Exception {return executor.submit(action).get(120,TimeUnit.SECONDS);}
    private JSONObject json(InputStream source) throws Exception {try(InputStream input=source;ByteArrayOutputStream output=new ByteArrayOutputStream()) {byte[] buffer=new byte[4096];int count;while((count=input.read(buffer))!=-1){if(output.size()+count>262144)throw new IOException("metadata_limit");output.write(buffer,0,count);}return new JSONObject(new String(output.toByteArray(),StandardCharsets.UTF_8));}}
}
