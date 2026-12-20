package platform.coverage.runtime;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Fixed wire/local metadata grammar; local state and credentials never enter this identity. */
final class RunMetadata {
    private static final Set<String> REQUIRED=new HashSet<>(Arrays.asList("schema_version","platform","profile_format",
        "application_id","variant","jacoco_version","run_id","cycle_id","build_id","device_id","process_id","launch_id","captured_at"));
    static void validate(JSONObject metadata,String cycle) throws Exception {
        Set<String> fields=keys(metadata),allowed=new HashSet<>(REQUIRED);
        allowed.addAll(Arrays.asList("app_state","trigger_reason","aggregation"));
        if(!fields.containsAll(REQUIRED) || !allowed.containsAll(fields) || !(metadata.get("schema_version") instanceof Integer) ||
            metadata.getInt("schema_version")!=2 || !"android".equals(metadata.get("platform")) ||
            !"jacoco_exec".equals(metadata.get("profile_format")) || !"0.8.16".equals(metadata.get("jacoco_version")) ||
            !cycle.equals(metadata.get("cycle_id"))) throw new IllegalStateException("invalid Run metadata");
        for(String key:new String[]{"run_id","cycle_id","build_id","device_id","launch_id"}) DurableQueue.uuid(metadata.getString(key));
        positive(metadata,"process_id");timestamp(metadata);
        for(String key:new String[]{"application_id","variant","app_state","trigger_reason"})
            if(metadata.has(key) && (!(metadata.get(key) instanceof String) || metadata.getString(key).trim().isEmpty())) throw new IllegalStateException("invalid Run text");
        if(metadata.has("aggregation")) {
            if(!"cross_launch_merge".equals(metadata.optString("trigger_reason")) || !"unknown".equals(metadata.optString("app_state"))) throw new IllegalStateException("invalid aggregation context");
            JSONObject aggregation=metadata.getJSONObject("aggregation");
            if(!keys(aggregation).equals(new HashSet<>(Arrays.asList("schema_version","merger_version","sources"))) ||
                !(aggregation.get("schema_version") instanceof Integer) || aggregation.getInt("schema_version")!=1 ||
                aggregation.getString("merger_version").trim().isEmpty() || aggregation.getString("merger_version").getBytes(java.nio.charset.StandardCharsets.UTF_8).length>128)
                throw new IllegalStateException("invalid aggregation");
            JSONArray sources=aggregation.getJSONArray("sources");String previous="";Set<String> launches=new HashSet<>();
            if(sources.length()<2 || sources.length()>64) throw new IllegalStateException("invalid source count");
            for(int i=0;i<sources.length();i++) {
                JSONObject source=sources.getJSONObject(i);
                if(!keys(source).equals(new HashSet<>(Arrays.asList("run_id","launch_id","process_id","captured_at","size","sha256","metadata_sha256"))))
                    throw new IllegalStateException("invalid source fields");
                String id=source.getString("run_id");DurableQueue.uuid(id);DurableQueue.uuid(source.getString("launch_id"));
                if(id.compareTo(previous)<=0 || id.equals(metadata.getString("run_id"))) throw new IllegalStateException("invalid source order");
                previous=id;launches.add(source.getString("launch_id"));positive(source,"process_id");positive(source,"size");timestamp(source);
                for(String key:new String[]{"sha256","metadata_sha256"}) if(!source.getString(key).matches("[0-9a-f]{64}")) throw new IllegalStateException("invalid source digest");
            }
            if(launches.size()<2) throw new IllegalStateException("single-launch aggregation");
        }
        QueueFiles.canonical(metadata);
    }
    private static Set<String> keys(JSONObject object) {
        Set<String> result=new HashSet<>();java.util.Iterator<String> keys=object.keys();while(keys.hasNext()) result.add(keys.next());return result;
    }
    private static void positive(JSONObject object,String key) throws Exception {
        Object value=object.get(key);
        if(!(value instanceof Integer || value instanceof Long) || object.getLong(key)<=0) throw new IllegalStateException("invalid integer");
    }
    private static void timestamp(JSONObject object) throws Exception {
        if(!object.getString("captured_at").matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?(Z|[+-][0-9]{2}:[0-9]{2})"))
            throw new IllegalStateException("invalid captured time");
    }
}
