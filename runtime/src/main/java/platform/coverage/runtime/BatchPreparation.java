package platform.coverage.runtime;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure offline worker. It never mutates queue, receipts, states or owner batches. */
final class BatchPreparation {
    static final class Result {
        final String envelope;
        final byte[] payload;
        final PreparedRequest request;
        final boolean aggregate;
        final String fallback;
        final long started;
        final long originalGzipBytes;
        final long largestOriginal;
        final long elapsedNanos;
        final long processPeakBytes;
        Result(JSONObject envelope, byte[] payload, PreparedRequest request, boolean aggregate, String fallback, long started, long originalGzipBytes, long largestOriginal) {
            this.envelope=envelope.toString();this.payload=payload;this.request=request;
            this.aggregate=aggregate;this.fallback=fallback;this.started=started;
            this.originalGzipBytes=originalGzipBytes;this.largestOriginal=largestOriginal;
            this.elapsedNanos=System.nanoTime()-started;this.processPeakBytes=ProcessMemory.read()[1];
        }
    }

    static Result prepare(UploadGroup group, String launch, int process, MergeBudget budget, File root, long started) throws Exception {
        if(group.sources.size()>1 && !budget.permits(root,started)) return fallback("resource_budget",started);
        List<byte[]> inputs=new ArrayList<>(); long originals=0,largest=0;
        for(UploadGroup.Source source:group.sources) {
            JSONObject envelope=source.decode(); File payload=new File(source.directory,"payload.exec");
            try {QueueFiles.verify(payload,envelope.getLong("size"),envelope.getString("sha256"));}
            catch(IllegalStateException invalid) {throw new OriginalDataFailure(source.directory);}
            byte[] bytes=QueueFiles.read(payload);
            try {ExecFraming.validate(bytes);} catch(java.io.IOException invalid) {throw new OriginalDataFailure(source.directory);}
            inputs.add(bytes);
            if(group.sources.size()>1) {
                PreparedRequest raw=RunUploader.prepare(envelope,bytes);
                originals+=raw.body.length;largest=Math.max(largest,raw.body.length);
                if(!budget.permits(root,started)) return fallback("resource_budget",started);
            }
        }
        if(group.sources.size()==1) {
            JSONObject envelope=group.sources.get(0).decode(); byte[] bytes=inputs.get(0);
            PreparedRequest request=RunUploader.prepare(envelope,bytes);
            return new Result(envelope,bytes,request,false,"",started,request.body.length,request.body.length);
        }
        if(!budget.permits(root,started)) return fallback("resource_budget",started);
        ExecMergeEngine.BudgetCheck check=()->{
            if(!budget.permits(root,started)) throw new java.io.IOException("preparation_budget");
        };
        for(int index=0;index<inputs.size();index++) {
            try {ExecMergeEngine.merge(java.util.Collections.singletonList(inputs.get(index)),started+budget.maxMillis*1_000_000L,check);}
            catch(Exception error) {
                if("exec_identity_conflict".equals(error.getMessage())) throw new OriginalDataFailure(group.sources.get(index).directory);
                return fallback(mergeFailureReason(error),started);
            }
        }
        try {
            byte[] merged=ExecMergeEngine.merge(inputs,started+budget.maxMillis*1_000_000L,check);
            JSONObject first=group.sources.get(0).decode(),metadata=new JSONObject(first.getJSONObject("metadata").toString());
            metadata.put("run_id",java.util.UUID.randomUUID().toString()).put("launch_id",launch).put("process_id",process)
                .put("captured_at",timestamp()).put("trigger_reason","cross_launch_merge").put("app_state","unknown");
            List<JSONObject> sources=new ArrayList<>();
            for(UploadGroup.Source source:group.sources) {
                JSONObject original=source.decode(), declaration=new JSONObject(),m=original.getJSONObject("metadata");
                for(String key:new String[]{"run_id","launch_id","process_id","captured_at"}) declaration.put(key,m.get(key));
                for(String key:new String[]{"size","sha256","metadata_sha256"}) declaration.put(key,original.get(key));
                sources.add(declaration);
            }
            java.util.Collections.sort(sources,(a,b)->a.optString("run_id").compareTo(b.optString("run_id")));
            JSONArray declarations=new JSONArray(); for(JSONObject source:sources) declarations.put(source);
            metadata.put("aggregation",new JSONObject().put("schema_version",1).put("merger_version",ExecMergeEngine.VERSION).put("sources",declarations));
            JSONObject envelope=new JSONObject().put("metadata",metadata).put("connection",first.getJSONObject("connection"))
                .put("size",merged.length).put("sha256",QueueFiles.sha(merged)).put("metadata_sha256",QueueFiles.sha(QueueFiles.canonical(metadata)));
            PreparedRequest request=RunUploader.prepare(envelope,merged);
            long saved=originals-request.body.length;
            if(!budget.permits(root,started) || request.body.length>budget.maxRequestBytes || request.body.length>8*largest)
                return fallback("resource_budget",started);
            if(saved<128 || saved*100<originals*5) return fallback("insufficient_savings",started);
            return new Result(envelope,merged,request,true,"",started,originals,largest);
        } catch(Exception error) {return fallback(mergeFailureReason(error),started);}
    }

    /** Engine traversal deadlines/interruption are resource fallback, not unsupported exec format. */
    private static String mergeFailureReason(Exception error) {
        return "preparation_budget".equals(error.getMessage())?"resource_budget":"merge_unsupported";
    }

    private static Result fallback(String reason,long started) {return new Result(new JSONObject(),new byte[0],null,false,reason,started,0,0);}

    static String timestamp() {
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",java.util.Locale.ROOT);
        format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));return format.format(new java.util.Date());
    }
}
