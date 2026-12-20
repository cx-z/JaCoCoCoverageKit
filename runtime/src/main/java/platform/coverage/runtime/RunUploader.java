package platform.coverage.runtime;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import org.json.JSONObject;

/** No timers or automatic networking: invoked only by the user's upload operation. */
final class RunUploader {
    int attempts; // Confined to the network invocation; used only for bounded operation byte totals.
    JSONObject send(JSONObject envelope, byte[] payload) throws Exception {
        return send(envelope, payload, envelope.getJSONObject("connection").getString("server_url"));
    }

    /** The batch may override only the destination; the original envelope and token remain unchanged. */
    JSONObject send(JSONObject envelope, byte[] payload, String serverURL) throws Exception {
        PreparedRequest prepared;
        try {prepared=prepare(envelope,payload);} catch(Exception error) {throw new UploadFailure("encoding_failed",false,true);}
        return sendPrepared(envelope,prepared,serverURL);
    }

    /** Same deterministic bytes are used for benefit comparison and every actual attempt. */
    static PreparedRequest prepare(JSONObject envelope, byte[] payload) throws Exception {
        JSONObject metadata=envelope.getJSONObject("metadata");
        String boundary="coverage-"+metadata.getString("run_id");
        ByteArrayOutputStream multipart = new ByteArrayOutputStream();
        field(multipart,boundary,"metadata",QueueFiles.canonical(metadata),null);
        field(multipart,boundary,"sha256",envelope.getString("sha256").getBytes(StandardCharsets.UTF_8),null);
        field(multipart,boundary,"profile",payload,metadata.getString("run_id") + ".exec");
        multipart.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) { multipart.writeTo(gzip); }
        return new PreparedRequest(boundary,compressed.toByteArray());
    }

    JSONObject sendPrepared(JSONObject envelope, PreparedRequest prepared, String serverURL) throws Exception {
        URL origin=new URL(serverURL);
        if (!(origin.getProtocol().equals("http") || origin.getProtocol().equals("https")) || origin.getUserInfo()!=null ||
            origin.getQuery()!=null || origin.getRef()!=null || !(origin.getPath().equals("") || origin.getPath().equals("/")))
            throw new UploadFailure("invalid_origin",false,true);
        JSONObject connection=envelope.getJSONObject("connection");
        String boundary=prepared.boundary; byte[] body=prepared.body;
        Exception failure = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            attempts=attempt+1;
            HttpURLConnection request = (HttpURLConnection)new URL(origin,"/api/v1/runs").openConnection();
            try {
                request.setInstanceFollowRedirects(false);
                request.setConnectTimeout(15000);
                request.setReadTimeout(30000);
                request.setRequestMethod("POST");
                request.setDoOutput(true);
                request.setRequestProperty("Authorization","Bearer " + connection.getString("run_upload_token"));
                request.setRequestProperty("Content-Type","multipart/form-data; boundary=" + boundary);
                request.setRequestProperty("Content-Encoding","gzip");
                request.setFixedLengthStreamingMode(body.length);
                try (java.io.OutputStream output = request.getOutputStream()) { output.write(body); }
                int status = request.getResponseCode();
                if (status >= 500) { failure = new UploadFailure("server_unavailable",false,false); continue; }
                if (status==401 || status==403) throw new UploadFailure("authentication_failed",false,true);
                if (status != 200 && status != 201 && status != 202)
                    throw new UploadFailure("http_rejected",true,false);
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                try (InputStream input = request.getInputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        response.write(buffer,0,count);
                        if (response.size() > 65536) throw new UploadFailure("invalid_receipt",true,false);
                    }
                }
                JSONObject receipt;
                try {receipt = new JSONObject(new String(response.toByteArray(),StandardCharsets.UTF_8));}
                catch(org.json.JSONException error) {throw new UploadFailure("invalid_receipt",true,false);}
                return receipt;
            } catch (java.io.IOException error) {
                failure = new UploadFailure("transport_unavailable",false,false);
            } finally { request.disconnect(); }
        }
        throw failure == null ? new UploadFailure("transport_unavailable",false,false) : failure;
    }

    private static void field(ByteArrayOutputStream output, String boundary, String name, byte[] bytes, String filename) throws Exception {
        String disposition = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"";
        if (filename != null) disposition += "; filename=\"" + filename + "\"";
        output.write((disposition + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(bytes);
        output.write(new byte[]{13,10});
    }
}
