package platform.coverage.runtime;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/** Self-contained strict confirmations and ordered retirement. Serial-owner only. */
final class QueueRetirement {
    private final DurableQueue queue;
    private final Map<String,JSONObject> confirmations=new LinkedHashMap<>();
    private final Map<String,JSONObject> obsolete=new LinkedHashMap<>();

    QueueRetirement(DurableQueue queue) {this.queue=queue;}

    private File receiptPath(JSONObject envelope) throws Exception {
        return new File(queue.root,"receipts/"+envelope.getJSONObject("metadata").getString("run_id")+".json");
    }

    /** Credential-free complete identity remains sufficient after payload/manifests disappear. */
    static JSONObject identity(JSONObject envelope) throws Exception {
        JSONObject result=new JSONObject();
        for(String key:new String[]{"metadata","size","sha256","metadata_sha256"}) result.put(key,envelope.get(key));
        return result;
    }

    void confirm(JSONObject envelope, JSONObject echo) throws Exception {
        queue.verifyReceipt(null,envelope,echo);
        JSONObject strictEcho=new JSONObject();
        for(String key:new String[]{"status","run_state","build_registered","analyzable","idempotent_replay","received_at",
            "run_id","cycle_id","build_id","profile_format","size","sha256","metadata_sha256"}) strictEcho.put(key,echo.get(key));
        JSONObject record=new JSONObject().put("schema_version",1).put("kind",envelope.getJSONObject("metadata").has("aggregation")?"aggregate":"raw")
            .put("envelope",identity(envelope)).put("echo",strictEcho);
        File target=receiptPath(envelope); QueueFiles.mkdir(target.getParentFile());
        if(target.exists()) {
            JSONObject existing=DurableQueue.json(target);
            verify(existing);
            if(!same(existing.getJSONObject("envelope"),envelope)) throw new IllegalStateException("confirmation conflict");
        } else QueueFiles.publish(target,record.toString().getBytes(StandardCharsets.UTF_8));
        QueueFiles.resync(target,queue.root.getParentFile());
        confirmations.put(envelope.getJSONObject("metadata").getString("run_id"),record);
    }

    private void verify(JSONObject record) throws Exception {
        if(record.length()!=4 || !(record.get("schema_version") instanceof Integer) || record.getInt("schema_version")!=1 || record.getJSONObject("echo").length()!=13) throw new IllegalStateException("invalid confirmation");
        JSONObject envelope=record.getJSONObject("envelope");
        if(envelope.length()!=4) throw new IllegalStateException("invalid confirmation envelope");
        String kind=envelope.getJSONObject("metadata").has("aggregation")?"aggregate":"raw";
        if(!record.getString("kind").equals(kind)) throw new IllegalStateException("invalid confirmation kind");
        queue.verifyReceipt(null,envelope,record.getJSONObject("echo"));
    }

    static boolean same(JSONObject expected, JSONObject actual) throws Exception {
        for(String key:new String[]{"size","sha256","metadata_sha256"}) if(!expected.get(key).equals(actual.get(key))) return false;
        return java.util.Arrays.equals(QueueFiles.canonical(expected.getJSONObject("metadata")),QueueFiles.canonical(actual.getJSONObject("metadata")));
    }

    /** All inherited and explicit source fields bind delivery; Run ID alone is never sufficient. */
    static boolean sourceMatches(JSONObject outer, JSONObject source, JSONObject envelope) throws Exception {
        JSONObject metadata=envelope.getJSONObject("metadata");
        if(metadata.has("aggregation")) return false;
        for(String key:new String[]{"cycle_id","build_id","device_id","application_id","variant","jacoco_version"})
            if(!outer.get(key).equals(metadata.get(key))) return false;
        for(String key:new String[]{"run_id","launch_id","process_id","captured_at"})
            if(!source.get(key).equals(metadata.get(key))) return false;
        for(String key:new String[]{"size","sha256","metadata_sha256"})
            if(!source.get(key).equals(envelope.get(key))) return false;
        return true;
    }

    boolean direct(JSONObject envelope) throws Exception {
        JSONObject record=confirmations.get(envelope.getJSONObject("metadata").getString("run_id"));
        return record!=null && same(record.getJSONObject("envelope"),envelope);
    }

    boolean delivered(JSONObject envelope) throws Exception {
        String id=envelope.getJSONObject("metadata").getString("run_id");
        JSONObject own=confirmations.get(id);
        if(own!=null) {
            if(!same(own.getJSONObject("envelope"),envelope)) throw new IllegalStateException("confirmed identity changed");
            return true;
        }
        for(JSONObject record:confirmations.values()) {
            JSONObject confirmed=record.getJSONObject("envelope"), metadata=confirmed.getJSONObject("metadata");
            if(metadata.getString("run_id").equals(id)) {
                if(!same(confirmed,envelope)) throw new IllegalStateException("confirmed identity changed");
                return true;
            }
            if(metadata.has("aggregation")) {
                org.json.JSONArray sources=metadata.getJSONObject("aggregation").getJSONArray("sources");
                for(int i=0;i<sources.length();i++) {
                    JSONObject source=sources.getJSONObject(i);
                    if(source.getString("run_id").equals(id)) {
                        if(!sourceMatches(metadata,source,envelope)) throw new IllegalStateException("confirmed source changed");
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Re-establish the disk boundary before considering any saved acknowledgement delivered. */
    void recover() throws Exception {
        confirmations.clear();
        File receipts=new File(queue.root,"receipts");
        QueueFiles.safe(receipts);
        if(receipts.exists()) {
            File[] files=receipts.listFiles();
            if(files==null) throw new IllegalStateException("receipt enumeration failed");
            for(File file:files) {
                try {QueueFiles.safe(file);} catch(IllegalStateException unsafe) {continue;}
                if(!file.getName().endsWith(".json") || !file.isFile()) continue;
                JSONObject record=queue.current(file,"envelope");
                if(record==null) continue;
                JSONObject envelope=record.getJSONObject("envelope");
                verify(record);
                if(!file.equals(receiptPath(envelope))) throw new IllegalStateException("receipt path mismatch");
                QueueFiles.resync(file,queue.root.getParentFile());
                confirmations.put(envelope.getJSONObject("metadata").getString("run_id"),record);
            }
        }
        // Compatibility is limited to complete 0.1.0 receipt + envelope pairs.
        for(File directory:queue.records()) {
            File old=new File(directory,"receipt.json");
            if(old.exists()) {
                JSONObject envelope=queue.load(directory);
                confirm(envelope,DurableQueue.json(old));
            }
        }
        recoverObsolete();
    }

    private File obsoletePath(JSONObject envelope) throws Exception {
        return new File(queue.root,"retirements/"+envelope.getJSONObject("metadata").getString("run_id")+".json");
    }

    /** This is deletion ownership, never a receipt or evidence that the aggregate was uploaded. */
    private void recoverObsolete() throws Exception {
        obsolete.clear();File base=new File(queue.root,"retirements");QueueFiles.safe(base);
        // An unlinked marker can be invisible after its directory fsync failed.
        // Rebuild that boundary even when empty/missing before source receipts may release.
        QueueFiles.resyncNamespace(base,queue.root.getParentFile());
        if(!base.exists()) return;
        File[] files=base.listFiles();if(files==null) throw new IllegalStateException("retirement enumeration failed");
        for(File file:files) {
            try {QueueFiles.safe(file);} catch(IllegalStateException unsafe) {continue;}
            if(!file.getName().endsWith(".json")) continue;
            JSONObject record=queue.current(file,"envelope");if(record==null) continue;
            if(record.length()!=2 || !(record.get("schema_version") instanceof Integer) || record.getInt("schema_version")!=1)
                throw new IllegalStateException("invalid retirement identity");
            JSONObject envelope=record.getJSONObject("envelope");queue.validate(envelope);
            if(envelope.length()!=4 || !envelope.getJSONObject("metadata").has("aggregation") || !file.equals(obsoletePath(envelope)))
                throw new IllegalStateException("invalid obsolete aggregate identity");
            QueueFiles.resync(file,queue.root.getParentFile());
            obsolete.put(envelope.getJSONObject("metadata").getString("run_id"),envelope);
        }
    }

    /** Publish credential-free identity before unlinking the last manifest of an unacknowledged aggregate. */
    private void retireObsolete(File directory,JSONObject envelope) throws Exception {
        File marker=obsoletePath(envelope);
        if(marker.exists()) {
            JSONObject retained=obsolete.get(envelope.getJSONObject("metadata").getString("run_id"));
            if(retained==null || !same(retained,envelope)) throw new IllegalStateException("retirement identity conflict");
        } else {
            QueueFiles.mkdir(marker.getParentFile());
            QueueFiles.publish(marker,new JSONObject().put("schema_version",1).put("envelope",identity(envelope)).toString().getBytes(StandardCharsets.UTF_8));
        }
        QueueFiles.resync(marker,queue.root.getParentFile());
        QueueFiles.resyncNamespace(directory,queue.root.getParentFile());
        if(directory.exists()) {
            File manifest=new File(directory,"object.json");QueueFiles.safe(manifest);
            if(manifest.exists() && !same(envelope,queue.load(directory))) throw new IllegalStateException("obsolete aggregate identity changed");
            retireObject(directory,envelope);
        }
        // Also covers an earlier rmdir whose parent sync never returned.
        QueueFiles.resyncNamespace(directory,queue.root.getParentFile());
        File parent=directory.getParentFile();
        while(!parent.exists() && !parent.equals(queue.root)) parent=parent.getParentFile();
        prune(parent);
        QueueFiles.removeFile(marker);
        obsolete.remove(envelope.getJSONObject("metadata").getString("run_id"));
    }

    /** A receipt still owns a source path after its envelope has been unlinked. */
    private void sourceRemainder(JSONObject outer,JSONObject source) throws Exception {
        File directory=new File(queue.root,outer.getString("build_id")+"/main/"+source.getString("launch_id")+"/"+source.getString("run_id"));
        QueueFiles.safe(directory);QueueFiles.resyncNamespace(directory,queue.root.getParentFile());
        if(!directory.exists()) return;
        if(!directory.isDirectory()) throw new IllegalStateException("confirmed source path type changed");
        File envelope=new File(directory,"envelope.json");
        if(envelope.exists()) {
            if(!queue.current(envelope) || !sourceMatches(outer,source,queue.load(directory))) throw new IllegalStateException("confirmed source identity changed");
            return; // The ordinary record pass handles complete surviving envelopes.
        }
        File[] files=directory.listFiles();if(files==null) throw new IllegalStateException("source remainder enumeration failed");
        for(File file:files) if(!file.getName().equals("payload.exec")) throw new IllegalStateException("unowned source remainder retained");
        File payload=new File(directory,"payload.exec");
        if(payload.exists()) QueueFiles.verify(payload,source.getLong("size"),source.getString("sha256"));
        QueueFiles.removeFile(payload);QueueFiles.remove(directory);prune(directory.getParentFile());
    }

    /** Payload first, manifests next, completion evidence last. Never recurse through unknown files. */
    void retire() throws Exception {
        recover();
        for(JSONObject envelope:new java.util.ArrayList<>(obsolete.values())) {
            if(!sourcesDelivered(envelope)) throw new IllegalStateException("obsolete source confirmation unavailable");
            retireObsolete(queue.aggregatePath(envelope),envelope);
        }
        java.util.List<File> records=queue.aggregates();
        records.addAll(queue.records());
        // A process may exit after unlinking its manifest. The self-contained receipt
        // still owns that exact path and permits finishing an empty/partial directory.
        for(JSONObject record:confirmations.values()) {
            JSONObject envelope=record.getJSONObject("envelope");
            JSONObject metadata=envelope.getJSONObject("metadata");
            if(metadata.has("aggregation")) {
                org.json.JSONArray sources=metadata.getJSONObject("aggregation").getJSONArray("sources");
                for(int i=0;i<sources.length();i++) sourceRemainder(metadata,sources.getJSONObject(i));
            }
            File directory=envelope.getJSONObject("metadata").has("aggregation")?queue.aggregatePath(envelope):queue.rawPath(envelope.getJSONObject("metadata"));
            QueueFiles.safe(directory);
            QueueFiles.resyncNamespace(directory,queue.root.getParentFile());
            if(directory.exists() && !records.contains(directory)) {
                if(!directory.isDirectory()) throw new IllegalStateException("confirmed path type changed");
                retireObject(directory,envelope);
            }
        }
        // Failed/obsolete aggregates retire only if every exact source has independent confirmation.
        for(File directory:records) {
            JSONObject envelope=queue.load(directory);
            boolean completed=delivered(envelope);
            if(!completed && envelope.getJSONObject("metadata").has("aggregation") && sourcesDelivered(envelope)) {
                retireObsolete(directory,envelope);
                continue;
            }
            if(!completed) continue;
            retireObject(directory,envelope);
        }
        // A receipt is pinned only by remaining matching raw/aggregate responsibilities.
        java.util.List<File> remaining=queue.records(); remaining.addAll(queue.aggregates());
        for(JSONObject record:new java.util.ArrayList<>(confirmations.values())) {
            JSONObject envelope=record.getJSONObject("envelope");
            boolean pinned=false;
            for(File directory:remaining) {
                JSONObject other=queue.load(directory);
                if(same(envelope,other) || receiptNeeded(record,other)) {pinned=true;break;}
            }
            if(pinned) continue;
            File file=receiptPath(envelope);
            QueueFiles.resync(file,queue.root.getParentFile());
            try {QueueFiles.removeFile(file);}
            catch(Exception failure) {
                if(!file.exists()) QueueFiles.publish(file,record.toString().getBytes(StandardCharsets.UTF_8));
                throw failure;
            }
            confirmations.remove(envelope.getJSONObject("metadata").getString("run_id"));
        }
    }

    private boolean receiptNeeded(JSONObject record, JSONObject other) throws Exception {
        JSONObject metadata=record.getJSONObject("envelope").getJSONObject("metadata");
        JSONObject otherMetadata=other.getJSONObject("metadata");
        if(metadata.has("aggregation")) {
            org.json.JSONArray sources=metadata.getJSONObject("aggregation").getJSONArray("sources");
            for(int i=0;i<sources.length();i++) if(sourceMatches(metadata,sources.getJSONObject(i),other)) return true;
        }
        if(otherMetadata.has("aggregation")) {
            org.json.JSONArray sources=otherMetadata.getJSONObject("aggregation").getJSONArray("sources");
            for(int i=0;i<sources.length();i++) {
                JSONObject source=sources.getJSONObject(i);
                if(sourceMatches(otherMetadata,source,record.getJSONObject("envelope"))) return true;
                if(metadata.has("aggregation")) {
                    org.json.JSONArray completed=metadata.getJSONObject("aggregation").getJSONArray("sources");
                    for(int j=0;j<completed.length();j++)
                        if(java.util.Arrays.equals(QueueFiles.canonical(source),QueueFiles.canonical(completed.getJSONObject(j))) &&
                            sameGroup(metadata,otherMetadata)) return true;
                }
            }
        }
        return false;
    }

    private boolean sameGroup(JSONObject a, JSONObject b) throws Exception {
        for(String key:new String[]{"cycle_id","build_id","device_id","application_id","variant","jacoco_version"})
            if(!a.get(key).equals(b.get(key))) return false;
        return true;
    }

    private boolean sourcesDelivered(JSONObject envelope) throws Exception {
        JSONObject metadata=envelope.getJSONObject("metadata");
        org.json.JSONArray sources=metadata.getJSONObject("aggregation").getJSONArray("sources");
        for(int i=0;i<sources.length();i++) {
            JSONObject source=sources.getJSONObject(i); boolean found=false;
            for(JSONObject record:confirmations.values()) {
                JSONObject completed=record.getJSONObject("envelope"), cm=completed.getJSONObject("metadata");
                if(!cm.has("aggregation")) found|=sourceMatches(metadata,source,completed);
                else if(sameGroup(metadata,cm)) {
                    org.json.JSONArray cs=cm.getJSONObject("aggregation").getJSONArray("sources");
                    for(int j=0;j<cs.length();j++) found|=java.util.Arrays.equals(QueueFiles.canonical(source),QueueFiles.canonical(cs.getJSONObject(j)));
                }
            }
            if(!found) return false;
        }
        return true;
    }

    private void retireObject(File directory, JSONObject envelope) throws Exception {
        QueueFiles.resync(directory,queue.root.getParentFile());
        File payload=new File(directory,"payload.exec");
        if(payload.exists()) QueueFiles.verify(payload,envelope.getLong("size"),envelope.getString("sha256"));
        QueueFiles.removeFile(payload); // Sync the namespace even when a prior unlink already happened.
        for(String name:new String[]{"state.json","receipt.json"}) QueueFiles.removeFile(new File(directory,name));
        String manifest=envelope.getJSONObject("metadata").has("aggregation")?"object.json":"envelope.json";
        // Unknown temporary files pin the manifest and receipt rather than losing ownership evidence.
        File[] files=directory.listFiles();
        if(files==null) throw new IllegalStateException("retirement enumeration failed");
        for(File file:files) if(!file.getName().equals(manifest)) throw new IllegalStateException("unowned local material retained");
        File object=new File(directory,manifest);
        try {
            QueueFiles.removeFile(object);
            QueueFiles.remove(directory);
        } catch(Exception failure) {
            // Keep identity available for obsolete aggregates without their own receipt.
            if(directory.exists() && !object.exists()) QueueFiles.publish(object,envelope.toString().getBytes(StandardCharsets.UTF_8));
            throw failure;
        }
        prune(directory.getParentFile());
    }

    private void prune(File parent) throws Exception {
        while(!parent.equals(queue.root)) {
            QueueFiles.safe(parent);
            File[] children=parent.listFiles();
            if(children==null || children.length!=0) break;
            File next=parent.getParentFile(); QueueFiles.remove(parent); parent=next;
        }
    }
}
