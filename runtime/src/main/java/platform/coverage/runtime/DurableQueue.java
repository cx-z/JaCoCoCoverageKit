package platform.coverage.runtime;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.json.JSONObject;

/** Current-Cycle disk state, confined to CoverageRuntime's serial owner. */
final class DurableQueue {
    final File root;
    final String cycle;
    private static final long MAX_BYTES = 128L * 1024 * 1024;
    private final QueueRetirement retirement;

    DurableQueue(File root, String currentCycle) throws Exception {
        uuid(currentCycle);
        File anchor=root.getAbsoluteFile().getParentFile().getCanonicalFile();
        this.root = new File(anchor,root.getName());
        QueueFiles.safe(this.root);
        this.cycle = currentCycle;
        QueueFiles.mkdir(this.root);
        retirement = new QueueRetirement(this);
    }

    static void uuid(String value) {
        if (!UUID.fromString(value).toString().equals(value)) throw new IllegalStateException("invalid queue identity");
    }

    /** Unknown/other-Cycle routing is read-only; only routed objects may be fully validated. */
    boolean current(File envelope) throws Exception {
        return current(envelope,null)!=null;
    }

    /** Bounded, tolerant routing only. Unknown materials are retained, never decoded as current. */
    JSONObject current(File file, String wrapper) throws Exception {
        QueueFiles.safe(file);
        if (!file.isFile() || file.length()>262144) return null;
        try {
            JSONObject record=json(file),envelope=wrapper==null?record:record.optJSONObject(wrapper);
            JSONObject metadata=envelope==null?null:envelope.optJSONObject("metadata");
            return metadata!=null && cycle.equals(metadata.opt("cycle_id"))?record:null;
        } catch (org.json.JSONException error) {return null;}
    }

    static JSONObject json(File file) throws Exception {
        if(file.length()>262144) throw new IllegalStateException("queue JSON exceeds limit");
        return new JSONObject(new String(QueueFiles.read(file),StandardCharsets.UTF_8));
    }

    /** Recover only explicit current-Cycle raw temporary objects, never anonymous bytes. */
    void recover() throws Exception {
        walk(root, new ArrayList<>(), true);
        retirement.recover();
        List<File> interrupted=records();
        for(File file:interrupted) {
            JSONObject envelope=load(file);
            if(!retirement.delivered(envelope)) {
                File payload=new File(file,"payload.exec");QueueFiles.safe(payload);
                if(!payload.isFile() || payload.length()!=envelope.getLong("size")) throw new IllegalStateException("current payload unavailable");
            }
        }
        interrupted.addAll(aggregates());
        for(File file:interrupted) if(state(file).equals("uploading")) state(file,"failed_retryable","interrupted");
    }

    private void walk(File directory, List<File> records, boolean recover) throws Exception {
        QueueFiles.safe(directory);
        File[] children=directory.listFiles();
        if(children==null) throw new IllegalStateException("queue enumeration failed");
        int depth=0;for(File parent=directory;!parent.equals(root);parent=parent.getParentFile()) depth++;
        for(File child:children) {
            // Only known raw layout participates; unrelated names are retained without descent.
            if(depth==0 && !canonicalUUID(child.getName()) || depth==1 && !child.getName().equals("main") ||
                depth==2 && !canonicalUUID(child.getName()) || depth==3 &&
                !canonicalUUID(child.getName()) && !(child.getName().startsWith(".tmp-") && canonicalUUID(child.getName().substring(5)))) continue;
            if(directory.equals(root) && (child.getName().equals("receipts") || child.getName().equals("aggregates"))) continue;
            try {QueueFiles.safe(child);} catch(IllegalStateException unsafe) {continue;}
            if(!child.isDirectory()) continue;
            File manifest=new File(child,"envelope.json");
            if(manifest.exists()) {
                if(!current(manifest)) continue;
                JSONObject envelope=load(child);
                boolean temporary=child.getName().startsWith(".tmp-");
                if(temporary) {
                    if(!recover) continue;
                    if(!new File(child,"payload.exec").isFile()) throw new IllegalStateException("current temporary payload unavailable");
                    QueueFiles.verify(new File(child,"payload.exec"),envelope.getLong("size"),envelope.getString("sha256"));
                    File target=rawPath(envelope.getJSONObject("metadata"));
                    if(!child.getParentFile().equals(target.getParentFile()) || target.exists())
                        throw new IllegalStateException("recovery identity conflict");
                    QueueFiles.resync(manifest,root.getParentFile());
                    QueueFiles.resync(new File(child,"payload.exec"),root.getParentFile());
                    if(!child.renameTo(target)) throw new IllegalStateException("recovery rename failed");
                    QueueFiles.sync(target.getParentFile());
                } else {
                    if(!child.equals(rawPath(envelope.getJSONObject("metadata")))) throw new IllegalStateException("queue path mismatch");
                    if(recover) {
                        QueueFiles.resync(manifest,root.getParentFile());
                        File payload=new File(child,"payload.exec");
                        if(payload.exists()) QueueFiles.resync(payload,root.getParentFile());
                    }
                    records.add(child);
                }
            } else if(depth<3 && !child.getName().startsWith(".tmp-")) walk(child,records,recover);
        }
    }

    private static boolean canonicalUUID(String value) {
        try {uuid(value);return true;} catch(IllegalArgumentException | IllegalStateException error) {return false;}
    }

    List<File> records() throws Exception {
        List<File> records=new ArrayList<>(); walk(root,records,false); return records;
    }

    File rawPath(JSONObject metadata) throws Exception {
        for(String key:new String[]{"build_id","launch_id","run_id"}) uuid(metadata.getString(key));
        return new File(root,metadata.getString("build_id")+"/main/"+metadata.getString("launch_id")+"/"+metadata.getString("run_id"));
    }

    String installation() throws Exception {
        File identity=new File(root,"installation");
        if(!identity.exists()) QueueFiles.publish(identity,UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        String value=new String(QueueFiles.read(identity),StandardCharsets.UTF_8); uuid(value); return value;
    }

    private long size(File file) throws Exception {
        QueueFiles.safe(file);
        if(!file.isDirectory()) return file.length();
        long total=0; File[] files=file.listFiles();
        if(files==null) throw new IllegalStateException("queue unreadable");
        for(File child:files) total+=size(child);
        return total;
    }

    void save(JSONObject metadata, JSONObject connection, byte[] execution) throws Exception {
        if(execution.length<5 || execution[0]!=1 || (execution[1]&255)!=0xc0 || (execution[2]&255)!=0xc0 || execution[3]!=0x10 || execution[4]!=7)
            throw new IllegalStateException("runtime returned invalid exec");
        JSONObject envelope=envelope(metadata,connection,execution);
        byte[] bytes=envelope.toString().getBytes(StandardCharsets.UTF_8);
        capacity(execution.length+bytes.length);
        File complete=rawPath(metadata), parent=complete.getParentFile();
        QueueFiles.mkdir(parent);
        File staging=new File(parent,".tmp-"+metadata.getString("run_id")); QueueFiles.mkdir(staging);
        QueueFiles.publish(new File(staging,"payload.exec"),execution);
        QueueFiles.publish(new File(staging,"envelope.json"),bytes);
        if(complete.exists() || !staging.renameTo(complete)) throw new IllegalStateException("snapshot publish failed");
        QueueFiles.sync(parent);
    }

    void capacity(long added) throws Exception {
        if(size(root)+added>MAX_BYTES) throw new QueueCapacityException();
    }

    JSONObject envelope(JSONObject metadata, JSONObject connection, byte[] payload) throws Exception {
        JSONObject result=new JSONObject().put("metadata",metadata).put("connection",connection)
            .put("size",payload.length).put("sha256",QueueFiles.sha(payload))
            .put("metadata_sha256",QueueFiles.sha(QueueFiles.canonical(metadata)));
        validate(result); return result;
    }

    void validate(JSONObject envelope) throws Exception {
        JSONObject metadata=envelope.getJSONObject("metadata");
        RunMetadata.validate(metadata,cycle);
        if(envelope.has("connection")) {
            JSONObject connection=envelope.getJSONObject("connection");
            if(connection.length()!=2 || connection.getString("server_url").isEmpty() || connection.getString("run_upload_token").isEmpty() ||
                connection.getString("run_upload_token").contains("\r") || connection.getString("run_upload_token").contains("\n"))
                throw new IllegalStateException("invalid original connection");
        }
        if(envelope.length()!=(envelope.has("connection")?5:4) || !(envelope.get("size") instanceof Integer || envelope.get("size") instanceof Long)) throw new IllegalStateException("invalid envelope fields");
        if(!cycle.equals(metadata.getString("cycle_id"))) throw new IllegalStateException("Cycle mismatch");
        for(String key:new String[]{"cycle_id","build_id","launch_id","run_id"}) uuid(metadata.getString(key));
        if(!QueueFiles.sha(QueueFiles.canonical(metadata)).equals(envelope.getString("metadata_sha256")) ||
            !envelope.getString("sha256").matches("[0-9a-f]{64}") || envelope.getLong("size")<=0 || envelope.getLong("size")>32L*1024*1024)
            throw new IllegalStateException("envelope identity mismatch");
    }

    /** Aggregates are never included in the raw pending scan or recursively merged. */
    List<File> aggregates() throws Exception {
        List<File> result=new ArrayList<>(); File base=new File(root,"aggregates"); QueueFiles.safe(base);
        if(!base.exists()) return result;
        File[] builds=base.listFiles(); if(builds==null) throw new IllegalStateException("aggregate enumeration failed");
        for(File build:builds) {
            QueueFiles.safe(build); if(!build.isDirectory()) continue;
            File[] objects=build.listFiles(); if(objects==null) throw new IllegalStateException("aggregate enumeration failed");
            for(File object:objects) {
                QueueFiles.safe(object); File manifest=new File(object,"object.json");
                if(!current(manifest)) continue;
                JSONObject envelope=load(object);
                if(!object.equals(aggregatePath(envelope))) throw new IllegalStateException("aggregate path mismatch");
                result.add(object);
            }
        }
        return result;
    }

    File aggregatePath(JSONObject envelope) throws Exception {
        validate(envelope); JSONObject metadata=envelope.getJSONObject("metadata");
        return new File(root,"aggregates/"+metadata.getString("build_id")+"/"+metadata.getString("run_id"));
    }

    File publishAggregate(JSONObject envelope, byte[] payload) throws Exception {
        validate(envelope);
        if(payload.length!=envelope.getLong("size") || !QueueFiles.sha(payload).equals(envelope.getString("sha256"))) throw new IllegalStateException("aggregate payload changed");
        capacity(payload.length+envelope.toString().getBytes(StandardCharsets.UTF_8).length);
        File directory=aggregatePath(envelope); QueueFiles.mkdir(directory);
        QueueFiles.publish(new File(directory,"payload.exec"),payload);
        QueueFiles.publish(new File(directory,"object.json"),envelope.toString().getBytes(StandardCharsets.UTF_8));
        return directory;
    }

    /** Rejection identity excludes the fresh aggregate envelope, includes exact output and source bindings. */
    boolean rejected(JSONObject candidate) throws Exception {
        JSONObject metadata=candidate.getJSONObject("metadata");
        for(File directory:aggregates()) {
            if(!state(directory).equals("failed_permanent")) continue;
            JSONObject old=load(directory), om=old.getJSONObject("metadata");
            boolean match=old.get("size").equals(candidate.get("size")) && old.get("sha256").equals(candidate.get("sha256"));
            for(String key:new String[]{"cycle_id","build_id","device_id","application_id","variant","jacoco_version"})
                match &= om.get(key).equals(metadata.get(key));
            match &= java.util.Arrays.equals(QueueFiles.canonical(new JSONObject().put("sources",om.getJSONObject("aggregation").getJSONArray("sources"))),QueueFiles.canonical(new JSONObject().put("sources",metadata.getJSONObject("aggregation").getJSONArray("sources"))));
            if(match) return true;
        }
        return false;
    }

    List<File> pending() throws Exception {
        List<File> result=new ArrayList<>();
        for(File file:records()) {
            JSONObject envelope=load(file);
            if(!retirement.delivered(envelope) && !state(file).equals("failed_permanent")) {
                File payload=new File(file,"payload.exec");QueueFiles.safe(payload);
                if(!payload.isFile() || payload.length()!=envelope.getLong("size")) throw new IllegalStateException("pending payload unavailable");
                result.add(file);
            }
        }
        Collections.sort(result,(a,b)->a.getPath().compareTo(b.getPath()));
        return result;
    }

    static final class Counts { int pending; int uploaded; int retryable; int permanent; int aggregateDelivered; }

    /** Read-only boundary check; no cleanup or re-sync from UI polling. */
    Counts counts() throws Exception {
        Counts counts=new Counts();
        for(File file:records()) {
            JSONObject envelope=load(file);
            if(retirement.delivered(envelope)) {if(retirement.direct(envelope)) counts.uploaded++;else counts.aggregateDelivered++;}
            else if(state(file).equals("failed_permanent")) counts.permanent++;
            else {counts.pending++; if(state(file).equals("failed_retryable")) counts.retryable++;}
        }
        return counts;
    }

    String state(File directory) throws Exception {
        File file=new File(directory,"state.json");
        if(!file.exists()) return "pending";
        JSONObject state=json(file);
        if(state.getInt("schema_version")!=1 || state.length()!=5 || !state.getString("code").matches("[a-z_]{1,64}") || !(state.get("attempts") instanceof Integer) || state.getInt("attempts")<0 || !(state.get("last_attempt") instanceof String))
            throw new IllegalStateException("invalid local state");
        String value=state.getString("status");
        if(!value.equals("pending") && !value.equals("uploading") && !value.equals("failed_retryable") && !value.equals("failed_permanent"))
            throw new IllegalStateException("invalid local state");
        return value;
    }

    void state(File directory, String status, String code) throws Exception {
        load(directory);
        File existing=new File(directory,"state.json");
        int attempts=existing.exists()?json(existing).getInt("attempts"):0;
        if(status.equals("uploading")) attempts++;
        QueueFiles.replace(existing,new JSONObject().put("schema_version",1).put("attempts",attempts).put("last_attempt",BatchPreparation.timestamp())
            .put("status",status).put("code",code).toString().getBytes(StandardCharsets.UTF_8));
    }

    JSONObject load(File directory) throws Exception {
        JSONObject envelope=json(new File(directory,directory.getParentFile().getParentFile().getName().equals("aggregates")?"object.json":"envelope.json"));
        validate(envelope); return envelope;
    }

    byte[] payload(File directory, JSONObject envelope) throws Exception {
        validate(envelope);
        QueueFiles.verify(new File(directory,"payload.exec"),envelope.getLong("size"),envelope.getString("sha256"));
        return QueueFiles.read(new File(directory,"payload.exec"));
    }

    void verifyReceipt(File directory, JSONObject envelope, JSONObject receipt) throws Exception {
        validate(envelope);
        JSONObject metadata = envelope.getJSONObject("metadata");
        for (String key : new String[]{"run_id","cycle_id","build_id","profile_format"})
            if (!metadata.get(key).equals(receipt.get(key))) throw new IllegalStateException("receipt identity mismatch");
        for (String key : new String[]{"sha256","metadata_sha256"})
            if (!envelope.get(key).equals(receipt.get(key))) throw new IllegalStateException("receipt digest mismatch");
        for (String key : new String[]{"build_registered","analyzable","idempotent_replay"})
            if (!(receipt.get(key) instanceof Boolean)) throw new IllegalStateException("invalid receipt boolean");
        boolean uploaded = receipt.getString("run_state").equals("uploaded");
        Object size = receipt.get("size");
        if (receipt.getBoolean("build_registered") != uploaded || receipt.getBoolean("analyzable") != uploaded ||
            !(size instanceof Integer || size instanceof Long) || !(receipt.get("received_at") instanceof String) || receipt.getString("received_at").isEmpty())
            throw new IllegalStateException("inconsistent receipt");
        if (receipt.getLong("size") != envelope.getLong("size") || !receipt.getString("status").equals("accepted") ||
            !(receipt.getString("run_state").equals("uploaded") || receipt.getString("run_state").equals("pending_build")))
            throw new IllegalStateException("receipt state mismatch");
    }

    void acknowledge(File directory, JSONObject envelope, JSONObject receipt) throws Exception {
        verifyReceipt(directory,envelope,receipt);
        File expected=envelope.getJSONObject("metadata").has("aggregation")?aggregatePath(envelope):rawPath(envelope.getJSONObject("metadata"));
        if(!directory.equals(expected) || !QueueRetirement.same(load(directory),envelope)) throw new IllegalStateException("confirmation path mismatch");
        QueueFiles.verify(new File(directory,"payload.exec"),envelope.getLong("size"),envelope.getString("sha256"));
        retirement.confirm(envelope,receipt);
    }

    /** Idle boundaries only; an active batch must never call this method. */
    void retire() throws Exception { retirement.retire(); }
}
