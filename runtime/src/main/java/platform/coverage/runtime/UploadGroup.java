package platform.coverage.runtime;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Frozen original records. Strings prevent mutable JSON from crossing the owner/worker boundary. */
final class UploadGroup {
    static final class Source {
        final File directory;
        final String envelope;
        Source(File directory, JSONObject envelope) {this.directory=directory;this.envelope=envelope.toString();}
        JSONObject decode() throws Exception {return new JSONObject(envelope);}
    }
    final List<Source> sources;
    UploadGroup(List<Source> sources) {this.sources=Collections.unmodifiableList(new ArrayList<>(sources));}

    /** Owner checks the worker's exact declaration against its own frozen sources before publication. */
    boolean matches(JSONObject aggregate) throws Exception {
        JSONObject metadata=aggregate.getJSONObject("metadata");
        org.json.JSONArray declared=metadata.getJSONObject("aggregation").getJSONArray("sources");
        if(declared.length()!=sources.size()) return false;
        for(Source source:sources) {
            JSONObject envelope=source.decode();boolean found=false;
            for(int i=0;i<declared.length();i++) found|=QueueRetirement.sourceMatches(metadata,declared.getJSONObject(i),envelope);
            if(!found) return false;
        }
        return true;
    }

    static List<UploadGroup> freeze(DurableQueue queue, boolean merge) throws Exception {
        java.util.Map<String,List<Source>> groups=new java.util.LinkedHashMap<>();
        for(File directory:queue.pending()) {
            JSONObject envelope=queue.load(directory), metadata=envelope.getJSONObject("metadata");
            JSONObject key=new JSONObject();
            for(String name:new String[]{"cycle_id","build_id","device_id","application_id","variant","jacoco_version"}) key.put(name,metadata.get(name));
            key.put("connection",envelope.getJSONObject("connection"));
            String identity=new String(QueueFiles.canonical(key),java.nio.charset.StandardCharsets.UTF_8);
            if(!groups.containsKey(identity)) groups.put(identity,new ArrayList<>());
            groups.get(identity).add(new Source(directory,envelope));
        }
        List<UploadGroup> result=new ArrayList<>();
        for(List<Source> sources:groups.values()) {
            Collections.sort(sources,(a,b)->{
                try {
                    JSONObject am=a.decode().getJSONObject("metadata"),bm=b.decode().getJSONObject("metadata");
                    int order=am.getString("captured_at").compareTo(bm.getString("captured_at"));
                    return order!=0?order:am.getString("run_id").compareTo(bm.getString("run_id"));
                } catch(Exception error) {throw new IllegalStateException("invalid frozen source");}
            });
            List<Source> slice=new ArrayList<>(); long bytes=0;
            for(Source source:sources) {
                long size=source.decode().getLong("size");
                if(!slice.isEmpty() && (!merge || slice.size()==32 || bytes+size>ExecMergeEngine.MAX_BYTES)) {
                    append(result,slice,merge);slice=new ArrayList<>();bytes=0;
                }
                slice.add(source);bytes+=size;
            }
            append(result,slice,merge);
        }
        return Collections.unmodifiableList(result);
    }

    private static void append(List<UploadGroup> groups, List<Source> sources, boolean merge) throws Exception {
        java.util.Set<String> launches=new java.util.HashSet<>();
        for(Source source:sources) launches.add(source.decode().getJSONObject("metadata").getString("launch_id"));
        if(merge && launches.size()>=2) groups.add(new UploadGroup(sources));
        else for(Source source:sources) groups.add(new UploadGroup(Collections.singletonList(source)));
    }
}
