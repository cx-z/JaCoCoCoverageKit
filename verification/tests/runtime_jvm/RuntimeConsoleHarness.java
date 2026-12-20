package platform.coverage.runtime;

import android.app.Application;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

/** Real runtime orchestration with temporary files and a loopback server; no Android durability claims. */
public final class RuntimeConsoleHarness {
    private static final byte[] EXEC = {1,(byte)0xc0,(byte)0xc0,0x10,7,0x10,0,1,115,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,2};
    private final String cycle=UUID.randomUUID().toString();
    private final File root;
    private final DurableQueue queue;
    private final HttpServer server;
    private final String origin;
    private final List<File> pending = new ArrayList<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> serverFailure = new AtomicReference<>();
    private final CountDownLatch firstRequest = new CountDownLatch(1);
    private final CountDownLatch secondRequest = new CountDownLatch(1);
    private final CountDownLatch releaseFirst = new CountDownLatch(1);
    private final CountDownLatch releaseSecond = new CountDownLatch(1);
    private final boolean countCase;
    private volatile int forcedStatus;
    private volatile boolean invalidEcho;

    private RuntimeConsoleHarness(boolean countCase, File root) throws Exception {
        this.countCase = countCase;
        this.root = root;
        Files.createDirectories(root.toPath());
        queue = new DurableQueue(new File(root, "coverage-v1"),cycle);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/v1/runs", exchange -> {
            try {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                try (GZIPInputStream input = new GZIPInputStream(exchange.getRequestBody())) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) body.write(buffer, 0, count);
                }
                String text = new String(body.toByteArray(), StandardCharsets.UTF_8);
                File match = null;
                List<File> candidates=queue.records();candidates.addAll(queue.aggregates());
                for (File file : candidates)
                    if (text.contains(queue.load(file).getJSONObject("metadata").getString("run_id"))) match = file;
                check(match != null, "unexpected Run identity");
                check(("Bearer "+queue.load(match).getJSONObject("connection").getString("run_upload_token")).equals(exchange.getRequestHeaders().getFirst("Authorization")), "token rebound");
                int index = requests.incrementAndGet();
                if (countCase && index == 1) { firstRequest.countDown(); check(releaseFirst.await(10, TimeUnit.SECONDS), "first release"); }
                if (countCase && index == 2) { secondRequest.countDown(); check(releaseSecond.await(10, TimeUnit.SECONDS), "second release"); }
                if(forcedStatus!=0) {exchange.sendResponseHeaders(forcedStatus,-1);return;}
                JSONObject echo=receipt(queue.load(match));if(invalidEcho) echo.put("metadata_sha256","invalid");
                byte[] response = echo.toString().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(201, response.length);
                exchange.getResponseBody().write(response);
            } catch (Throwable error) {
                serverFailure.set(error);
                exchange.sendResponseHeaders(500, -1);
            } finally { exchange.close(); }
        });
        server.start();
        JSONObject metadata = new JSONObject().put("schema_version", 2).put("platform", "android")
            .put("coverage_engine", "jacoco").put("jacoco_version", "0.8.16").put("process_scope", "main")
            .put("application_id", "fixture.runtime").put("build_id", UUID.randomUUID().toString())
            .put("cycle_id", cycle).put("variant", "debug")
            .put("server_url", origin).put("run_upload_token", "fixture-current-secret");
        File asset = new File(root, "coverage/build.json");
        asset.getParentFile().mkdirs();
        Files.write(asset.toPath(), metadata.toString().getBytes(StandardCharsets.UTF_8));
    }

    private File seed(boolean acknowledged) throws Exception {
        JSONObject metadata = new JSONObject().put("schema_version", 2).put("platform", "android")
            .put("profile_format", "jacoco_exec").put("run_id", UUID.randomUUID().toString())
            .put("build_id", UUID.randomUUID().toString()).put("cycle_id", cycle)
            .put("launch_id", UUID.randomUUID().toString()).put("device_id",UUID.randomUUID().toString())
            .put("application_id","fixture.runtime").put("variant","debug").put("jacoco_version","0.8.16")
            .put("process_id",1).put("captured_at","2026-01-01T00:00:00Z");
        queue.save(metadata, new JSONObject().put("server_url", origin).put("run_upload_token", "fixture-original-secret"), EXEC);
        File path = new File(root, "coverage-v1/" + metadata.getString("build_id") + "/main/" +
            metadata.getString("launch_id") + "/" + metadata.getString("run_id"));
        if (acknowledged) queue.acknowledge(path, queue.load(path), receipt(queue.load(path)));
        else pending.add(path);
        return path;
    }

    private static JSONObject receipt(JSONObject envelope) throws Exception {
        JSONObject result = new JSONObject().put("status", "accepted").put("run_state", "uploaded")
            .put("build_registered", true).put("analyzable", true).put("idempotent_replay", false).put("received_at", "fixture-time");
        for (String key : new String[]{"run_id", "cycle_id", "build_id", "profile_format"})
            result.put(key, envelope.getJSONObject("metadata").get(key));
        for (String key : new String[]{"sha256", "metadata_sha256", "size"}) result.put(key, envelope.get(key));
        return result;
    }

    private void recovery() throws Exception {
        File old = seed(false);
        byte[] original = Files.readAllBytes(new File(old, "envelope.json").toPath());
        CoverageRuntime runtime = CoverageRuntime.install(new Application(root));
        await(() -> runtime.consoleState().message.contains("运行状态：capture unavailable"));
        CoverageConsoleState state = runtime.consoleState();
        check(state.canConfigure && state.canRestoreDefault && state.canUploadProbe && state.canUploadCoverage, "capture disabled independent operations");
        runtime.saveServerURL("http://10.0.0.2:8765");
        await(() -> runtime.consoleState().userOverride);
        check(runtime.consoleState().tone == CoverageConsoleState.Tone.SUCCESS, "saved address has wrong presentation state");
        runtime.restoreServerURL();
        await(() -> !runtime.consoleState().userOverride);
        check(requests.get() == 0, "configuration unexpectedly contacted service");
        runtime.upload("http://127.0.0.1:1");
        await(() -> runtime.consoleState().message.contains("只允许私有 IPv4"));
        check(runtime.consoleState().tone == CoverageConsoleState.Tone.FAILURE, "validation failure has wrong presentation state");
        check(requests.get() == 0, "manual loopback edit bypassed LAN policy");
        runtime.upload(runtime.consoleState().serverURL);
        await(() -> runtime.status().startsWith("durable receipts: 1; retained failures: 0"));
        await(() -> !old.exists());
        check(!runtime.consoleState().message.contains("fixture-original-secret"), "credential in UI");
        check(serverFailure.get() == null, "HTTP assertion failed");
    }

    private void preparationFailure() throws Exception {
        Class.forName("org.jacoco.agent.rt.RT").getField("version").set(null, "0.8.16.202610240946");
        File damaged = seed(true);
        Files.write(new File(damaged, "receipt.json").toPath(), "fixture-private-error-marker".getBytes(StandardCharsets.UTF_8));
        CoverageRuntime runtime = CoverageRuntime.install(new Application(root));
        await(() -> runtime.consoleState().message.contains("运行状态：snapshot durable"));
        runtime.upload();
        await(() -> runtime.status().startsWith("operation failed; pending retained"));
        await(() -> runtime.consoleState().tone == CoverageConsoleState.Tone.FAILURE);
        check(!runtime.status().contains("fixture-private-error-marker"), "exception text leaked");
        check(requests.get() == 0, "failed preparation started networking");
    }

    private void snapshots() throws Exception {
        Class.forName("org.jacoco.agent.rt.RT").getField("version").set(null, "0.8.16.202610240946");
        CoverageRuntime runtime = CoverageRuntime.install(new Application(root));
        await(() -> runtime.consoleState().summary.contains("pending：1  uploaded：0"));
        runtime.onActivityStarted(new android.app.Activity());
        runtime.onActivityStopped(new android.app.Activity());
        await(() -> runtime.consoleState().summary.contains("pending：2  uploaded：0"));
        check(requests.get() == 0, "lifecycle snapshot uploaded automatically");
    }

    private void counts() throws Exception {
        File history = seed(true);
        for (int i = 1; i < 8; i++) seed(true);
        for (int i = 0; i < 3; i++) seed(false);
        CoverageRuntime runtime = CoverageRuntime.install(new Application(root));
        await(() -> runtime.consoleState().message.contains("运行状态：capture unavailable"));
        check(runtime.consoleState().summary.contains("pending：3  uploaded：0"), "initial receipt counts");
        runtime.upload(runtime.consoleState().serverURL);
        check(firstRequest.await(10, TimeUnit.SECONDS), "first request missing");
        await(() -> runtime.consoleState().tone == CoverageConsoleState.Tone.WORKING);
        // Alter an old receipt after batch preparation. A callback scan would now fail immediately.
        Files.write(new File(root, "coverage-v1/receipts/"+UUID.randomUUID()+".json").toPath(), "damaged-history".getBytes(StandardCharsets.UTF_8));
        releaseFirst.countDown();
        check(secondRequest.await(10, TimeUnit.SECONDS), "second request missing");
        await(() -> runtime.consoleState().summary.contains("pending：2  uploaded：1"));
        releaseSecond.countDown();
        await(() -> runtime.status().startsWith("durable receipts: 3; retained failures: 0"));
        await(() -> runtime.consoleState().summary.contains("pending：0"));
        check(serverFailure.get() == null, "HTTP assertion failed");
    }

    private void invalidMetadata() throws Exception {
        File old=seed(false);byte[] before=Files.readAllBytes(new File(old,"envelope.json").toPath());
        Files.write(new File(root,"coverage/build.json").toPath(),"{}".getBytes(StandardCharsets.UTF_8));
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));
        check(runtime.consoleState().canConfigure && !runtime.consoleState().canUploadCoverage,"invalid package took queue ownership");
        runtime.upload();await(()->runtime.consoleState().tone==CoverageConsoleState.Tone.FAILURE);
        check(requests.get()==0 && java.util.Arrays.equals(before,Files.readAllBytes(new File(old,"envelope.json").toPath())),"invalid metadata changed queue");
    }

    private void inflight() throws Exception {
        Class.forName("org.jacoco.agent.rt.RT").getField("version").set(null,"0.8.16.202610240946");
        seed(false);
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().summary.contains("pending：2"));
        runtime.upload();check(firstRequest.await(10,TimeUnit.SECONDS),"first request");
        runtime.onActivityStarted(new android.app.Activity());runtime.onActivityStopped(new android.app.Activity());
        await(()->runtime.consoleState().summary.contains("pending：4"));
        runtime.upload();runtime.setCrossLaunchMergeEnabled(false);
        check(requests.get()==1,"overlapping upload started");
        releaseFirst.countDown();check(secondRequest.await(10,TimeUnit.SECONDS),"second request");releaseSecond.countDown();
        await(()->runtime.status().startsWith("durable receipts: 3; retained failures: 0"));
        await(()->runtime.consoleState().summary.contains("pending：1"));
        check(requests.get()==3 && serverFailure.get()==null,"new lifecycle source joined frozen batch");
    }

    private void fullQueue() throws Exception {
        Class.forName("org.jacoco.agent.rt.RT").getField("version").set(null,"0.8.16.202610240946");
        seed(false);
        File unknown=new File(root,"coverage-v1/unknown-capacity");
        try(java.io.RandomAccessFile file=new java.io.RandomAccessFile(unknown,"rw")) {file.setLength(128L*1024*1024);}
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().canUploadCoverage && runtime.consoleState().message.contains("operation failed"));
        runtime.upload();await(()->runtime.status().startsWith("durable receipts: 1; retained failures: 0"));
        check(unknown.length()==128L*1024*1024,"capacity cleanup deleted unknown data");
        check(runtime.status().contains("current snapshot unavailable") && runtime.consoleState().summary.contains("存储额度不足"),"capture/capacity failure hidden");
    }

    private void failures(String mode) throws Exception {
        for(int i=0;i<3;i++) seed(false);
        forcedStatus=mode.equals("auth")?401:mode.equals("permanent")?409:mode.equals("retry")?503:0;
        invalidEcho=mode.equals("echo");
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));runtime.upload();
        int failed=mode.equals("auth")?1:3;
        await(()->runtime.status().startsWith("durable receipts: 0; retained failures: "+failed));
        await(()->!runtime.consoleState().busy);
        int expected=mode.equals("auth")?1:mode.equals("retry")?9:3;
        check(requests.get()==expected,"wrong retry/batch stop count");
        DurableQueue restart=new DurableQueue(new File(root,"coverage-v1"),cycle);restart.recover();
        boolean permanent=mode.equals("permanent") || mode.equals("echo");
        check(restart.pending().size()==(permanent?0:3),"failure state did not survive owner restart");
        forcedStatus=0;invalidEcho=false;runtime.upload();
        await(()->!runtime.consoleState().busy && runtime.status().startsWith("durable receipts: "+(permanent?0:3)+"; retained failures: 0"));
        check(requests.get()==expected+(permanent?0:3),"permanent run retried or auth did not recover");
    }

    private void localFailures(String mode) throws Exception {
        for(int i=0;i<3;i++) seed(false);
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));
        final boolean[] fired={false};
        QueueFiles.fault=(op,path)->{
            boolean match=mode.equals("commit") && op.equals("publish") && path.getParentFile().getName().equals("receipts") ||
                mode.equals("state") && op.equals("replace") && path.getName().equals("state.json") ||
                mode.equals("cleanup") && op.equals("delete") && path.getName().equals("payload.exec");
            if(match && !fired[0]) {fired[0]=true;throw new java.io.IOException("fixture-private-error");}
        };
        runtime.upload();
        int successes=mode.equals("cleanup")?3:0,failures=mode.equals("cleanup")?0:1;
        await(()->runtime.status().startsWith("durable receipts: "+successes+"; retained failures: "+failures));
        await(()->!runtime.consoleState().busy);
        check(fired[0],"fault not hit");
        check(!runtime.consoleState().message.contains("fixture-private-error"),"private failure leaked");
        check(requests.get()==(mode.equals("state")?0:mode.equals("commit")?1:3),"local failure did not stop batch");
        QueueFiles.fault=(op,path)->{};
        if(mode.equals("cleanup")) {
            check(runtime.consoleState().summary.contains("清理待重试"),"cleanup failure relabeled delivery");
            runtime.onActivityStarted(new android.app.Activity());
            await(()->runtime.consoleState().summary.contains("本地退役完成"));
            check(requests.get()==3,"cleanup triggered network");
        } else {
            check(queue.records().size()==3,"local failure prematurely retired responsibility");
            runtime.upload();await(()->runtime.status().startsWith("durable receipts: 3; retained failures: 0"));
        }
    }

    private void aggregateFlow(boolean reject) throws Exception {
        JSONObject asset=new JSONObject(new String(Files.readAllBytes(new File(root,"coverage/build.json").toPath()),StandardCharsets.UTF_8));
        asset.put("run_aggregation_contract","android-run-aggregation/1");
        Files.write(new File(root,"coverage/build.json").toPath(),asset.toString().getBytes(StandardCharsets.UTF_8));
        String build=UUID.randomUUID().toString(),device=UUID.randomUUID().toString();
        for(int i=0;i<8;i++) {
            JSONObject m=AlignmentHarness.metadata(cycle,build,UUID.randomUUID().toString(),device);
            queue.save(m,new JSONObject().put("server_url",origin).put("run_upload_token","fixture-original-secret"),AlignmentHarness.validExec("session-"+i));
        }
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));
        check(!runtime.consoleState().mergeAvailable && !runtime.consoleState().mergeEnabled,"unaccepted resource fix defaulted to merge");
        runtime.setCrossLaunchMergeEnabled(false);await(()->!runtime.consoleState().mergeEnabled);
        check(CoverageRuntime.install(new Application(root))==runtime && !runtime.consoleState().mergeEnabled,"repeated install reset explicit merge choice");
        // Fixture-only owner injection exercises gated code; it is not device/resource acceptance.
        java.lang.reflect.Field ownerField=CoverageRuntime.class.getDeclaredField("owner");ownerField.setAccessible(true);
        java.util.concurrent.ScheduledExecutorService owner=(java.util.concurrent.ScheduledExecutorService)ownerField.get(runtime);
        owner.submit(()->{
            try {
                java.lang.reflect.Field field=CoverageRuntime.class.getDeclaredField("mergeBudget");field.setAccessible(true);
                field.set(runtime,MergeBudget.unaccepted());
            }catch(Exception error) {throw new RuntimeException(error);}
        }).get(5,TimeUnit.SECONDS);
        runtime.setCrossLaunchMergeEnabled(true);await(()->!runtime.consoleState().mergeAvailable);
        check(!runtime.consoleState().mergeEnabled,"package capability bypassed an unaccepted policy");
        check(requests.get()==0,"install or switch triggered networking");
        owner.submit(()->{
            try {
                java.lang.reflect.Field field=CoverageRuntime.class.getDeclaredField("mergeBudget");field.setAccessible(true);
                field.set(runtime,new MergeBudget(true,200_000_000,50_000_000,5000,0,8*1024*1024,()->new long[]{10_000_000,15_000_000}));
            }catch(Exception error) {throw new RuntimeException(error);}
        }).get(5,TimeUnit.SECONDS);
        runtime.setCrossLaunchMergeEnabled(true);await(()->runtime.consoleState().mergeEnabled);
        check(CoverageRuntime.install(new Application(root))==runtime && runtime.consoleState().mergeEnabled,"repeated install reset explicit test choice");
        if(reject) forcedStatus=409;
        runtime.upload();
        await(()->runtime.status().startsWith("durable receipts: "+(reject?0:1)+"; retained failures: "+(reject?1:0)));
        await(()->!runtime.consoleState().busy);
        if(!reject) {
            check(requests.get()==1,"aggregate fell back after sending");
            check(runtime.consoleState().summary.contains("聚合完成来源：8"),"aggregate source count");
            await(()->runtime.consoleState().summary.contains("pending：0"));
        } else {
            check(requests.get()==1,"new permanent aggregate failed to stop");forcedStatus=0;
            File later=seed(false);runtime.upload();
            await(()->runtime.status().startsWith("durable receipts: 1; retained failures: 1"));
            await(()->!runtime.consoleState().busy);
            check(requests.get()==2 && !later.exists(),"historical rejection starved later Build or was resent");
            check(queue.aggregates().size()==1,"rejection object lost");
            runtime.setCrossLaunchMergeEnabled(false);await(()->!runtime.consoleState().mergeEnabled);runtime.upload();
            await(()->runtime.status().startsWith("durable receipts: 8; retained failures: 0"));
            await(()->!runtime.consoleState().busy);
            check(requests.get()==10 && queue.aggregates().isEmpty() && queue.records().isEmpty(),"raw/source/obsolete aggregate retirement incomplete");
        }
        check(serverFailure.get()==null,"aggregate HTTP assertions");
    }

    private void invalidOriginal() throws Exception {
        List<File> files=new ArrayList<>();for(int i=0;i<3;i++) files.add(seed(false));
        files.sort((a,b)->a.getPath().compareTo(b.getPath()));File bad=files.get(0);
        File payload=new File(bad,"payload.exec");byte[] changed=Files.readAllBytes(payload.toPath());changed[changed.length-1]^=1;Files.write(payload.toPath(),changed);
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));runtime.upload();
        await(()->runtime.status().startsWith("durable receipts: 0; retained failures: 1"));
        await(()->!runtime.consoleState().busy);
        check(requests.get()==0 && queue.state(bad).equals("failed_permanent"),"damaged original sent or not remembered");
        runtime.upload();await(()->runtime.status().startsWith("durable receipts: 2; retained failures: 0"));
        await(()->!runtime.consoleState().busy);
        check(requests.get()==2 && payload.exists(),"bad original retried/deleted or valid later sources blocked");
    }

    private void unknownReceipts() throws Exception {
        File original=seed(false),base=new File(queue.root,"receipts");QueueFiles.mkdir(base);
        File unknown=new File(base,UUID.randomUUID()+".json");
        byte[] bytes="{\"envelope\":{}}".getBytes(StandardCharsets.UTF_8);Files.write(unknown.toPath(),bytes);
        File oversized=new File(base,UUID.randomUUID()+".json");
        try(java.io.RandomAccessFile file=new java.io.RandomAccessFile(oversized,"rw")) {file.setLength(262145);}
        CoverageRuntime runtime=CoverageRuntime.install(new Application(root));
        await(()->runtime.consoleState().message.contains("capture unavailable"));
        check(requests.get()==0,"receipt recovery caused implicit request");
        runtime.upload();await(()->runtime.status().startsWith("durable receipts: 1; retained failures: 0"));
        await(()->!runtime.consoleState().busy);
        check(requests.get()==1 && !original.exists(),"unroutable receipts blocked actual upload/retirement");
        check(java.util.Arrays.equals(bytes,Files.readAllBytes(unknown.toPath())) && oversized.length()==262145,"unknown receipt changed");
        check(serverFailure.get()==null,"receipt-routing HTTP assertion");
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("runtime condition timed out");
            Thread.sleep(10);
        }
    }

    private static void check(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }

    public static void main(String[] args) {
        RuntimeConsoleHarness harness = null;
        try {
            harness = new RuntimeConsoleHarness((args[0].equals("counts") || args[0].equals("inflight")), new File(args[1]));
            if (args[0].equals("preparation")) harness.preparationFailure();
            else if (args[0].equals("counts")) harness.counts();
            else if (args[0].equals("snapshots")) harness.snapshots();
            else if (args[0].equals("invalid")) harness.invalidMetadata();
            else if (args[0].equals("inflight")) harness.inflight();
            else if (args[0].equals("full")) harness.fullQueue();
            else if (java.util.Arrays.asList("auth","permanent","retry","echo").contains(args[0])) harness.failures(args[0]);
            else if (java.util.Arrays.asList("commit","state","cleanup").contains(args[0])) harness.localFailures(args[0]);
            else if (args[0].equals("aggregate") || args[0].equals("aggregate-reject")) harness.aggregateFlow(args[0].equals("aggregate-reject"));
            else if (args[0].equals("invalid-original")) harness.invalidOriginal();
            else if (args[0].equals("unknown-receipts")) harness.unknownReceipts();
            else harness.recovery();
            harness.server.stop(0);
            System.out.println("PASS " + args[0]);
            System.exit(0); // Runtime executors are intentionally process-owned.
        } catch (Throwable error) {
            error.printStackTrace();
            if (harness != null) harness.server.stop(0);
            System.exit(1);
        }
    }
}
