package platform.coverage.runtime;

import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.json.JSONObject;
import org.json.JSONArray;

/** Private disk primitives. All callers are confined to the runtime's serial owner. */
final class QueueFiles {
    static byte[] read(File file) throws Exception {
        safe(file);
        if (file.length() > 32 * 1024 * 1024) throw new IllegalStateException("queue file exceeds limit");
        try (FileInputStream stream = new FileInputStream(file);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                if (output.size() > 32 * 1024 * 1024) throw new IllegalStateException("queue file exceeds limit");
            }
            return output.toByteArray();
        }
    }

    static String sha(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) result.append(String.format(java.util.Locale.ROOT,"%02x", b & 255));
        return result.toString();
    }

    /** Sorted UTF-8 JSON for the fixed metadata/provenance structure, never arbitrary Java objects. */
    static byte[] canonical(JSONObject object) throws Exception {
        String json = encode(object, 0);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65536) throw new IllegalStateException("metadata exceeds limit");
        return bytes;
    }

    private static String encode(Object value, int depth) throws Exception {
        if (depth > 6) throw new IllegalArgumentException("metadata depth exceeded");
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject)value;
            List<String> keys = new ArrayList<>();
            Iterator<String> iterator = object.keys();
            while (iterator.hasNext()) keys.add(iterator.next());
            Collections.sort(keys);
            StringBuilder json = new StringBuilder("{");
            for (String key : keys) {
                if (json.length() > 1) json.append(',');
                json.append(quote(key)).append(':').append(encode(object.get(key), depth + 1));
            }
            return json.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray)value;
            if (array.length() > 64) throw new IllegalArgumentException("metadata array exceeded");
            StringBuilder json = new StringBuilder("[");
            for (int i=0;i<array.length();i++) {
                if (i>0) json.append(',');
                json.append(encode(array.get(i),depth+1));
            }
            return json.append(']').toString();
        }
        if (value instanceof String) return quote((String)value);
        if (value instanceof Integer || value instanceof Long || value instanceof Boolean) return value.toString();
        throw new IllegalArgumentException("unsupported metadata type");
    }

    // JSONObject.quote escapes '/' on some Android versions; Python canonical JSON does not.
    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if (c=='"' || c=='\\') out.append('\\').append(c);
            else if (c=='\b') out.append("\\b");
            else if (c=='\f') out.append("\\f");
            else if (c=='\n') out.append("\\n");
            else if (c=='\r') out.append("\\r");
            else if (c=='\t') out.append("\\t");
            else if (c<32) out.append(String.format(java.util.Locale.ROOT,"\\u%04x",(int)c));
            else if(Character.isHighSurrogate(c)) {
                if(i+1>=value.length() || !Character.isLowSurrogate(value.charAt(i+1))) throw new IllegalArgumentException("invalid Unicode");
                out.append(c).append(value.charAt(++i));
            } else if(Character.isLowSurrogate(c)) throw new IllegalArgumentException("invalid Unicode");
            else out.append(c);
        }
        return out.append('"').toString();
    }

    /** Refuse links in every SDK-owned component, including missing leaf paths. */
    static void safe(File file) throws Exception {
        File absolute=file.getAbsoluteFile();
        if (!absolute.getCanonicalFile().equals(absolute)) throw new IllegalStateException("unsafe queue path");
    }

    /** Streaming identity check used by retirement; memory does not grow with payload size. */
    static void verify(File file, long size, String digest) throws Exception {
        safe(file);
        if (!file.isFile() || file.length()!=size) throw new IllegalStateException("payload size mismatch");
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try (FileInputStream input=new FileInputStream(file)) {
            byte[] buffer=new byte[65536]; int n;
            while ((n=input.read(buffer))!=-1) sha.update(buffer,0,n);
        }
        StringBuilder actual=new StringBuilder();
        for(byte b:sha.digest()) actual.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        if (!actual.toString().equals(digest)) throw new IllegalStateException("payload digest mismatch");
    }

    interface Fault { void check(String operation, File path) throws Exception; }
    // Only test fixtures replace this seam; production access stays on the serial owner.
    static Fault fault = (operation,path) -> {};

    static void remove(File file) throws Exception {
        safe(file);
        fault.check("delete",file);
        if (file.exists() && !file.delete()) throw new IllegalStateException("queue delete failed");
        sync(file.getParentFile());
    }

    static void removeFile(File file) throws Exception {
        safe(file);
        if(file.exists() && !file.isFile()) throw new IllegalStateException("unexpected queue file type");
        remove(file);
    }

    static void resync(File file, File anchor) throws Exception {
        safe(file);
        if (file.isFile()) try(FileOutputStream out=new FileOutputStream(file,true)) {out.getFD().sync();}
        File directory=file.isDirectory()?file:file.getParentFile();
        while(directory!=null) {
            sync(directory);
            if(directory.equals(anchor)) return;
            directory=directory.getParentFile();
        }
        throw new IllegalStateException("queue anchor mismatch");
    }

    /** Re-sync the nearest surviving namespace after an earlier unlink/rmdir interrupted its sync. */
    static void resyncNamespace(File path, File anchor) throws Exception {
        safe(path);
        File surviving=path;
        while(!surviving.exists() && !surviving.equals(anchor)) surviving=surviving.getParentFile();
        resync(surviving,anchor);
    }

    /** Atomic owner-local mutable state; original envelopes remain immutable. */
    static void replace(File target, byte[] bytes) throws Exception {
        safe(target);
        fault.check("replace",target);
        File temporary=new File(target.getParentFile(),".tmp-"+java.util.UUID.randomUUID());
        try(FileOutputStream out=new FileOutputStream(temporary)) {out.write(bytes);out.getFD().sync();}
        if(!temporary.renameTo(target)) throw new IllegalStateException("state publish failed");
        sync(target.getParentFile());
    }

    static void sync(File directory) throws Exception {
        safe(directory);
        fault.check("sync",directory);
        if (!directory.isDirectory()) throw new IllegalStateException("directory unavailable");
        FileDescriptor descriptor = Os.open(directory.getAbsolutePath(), OsConstants.O_RDONLY, 0);
        try { Os.fsync(descriptor); } finally { Os.close(descriptor); }
    }

    static void mkdir(File directory) throws Exception {
        safe(directory);
        if (directory.exists() && !directory.isDirectory()) throw new IllegalStateException("unexpected queue type");
        if (directory.isDirectory()) return;
        File parent = directory.getParentFile();
        if (parent != null && !parent.isDirectory()) mkdir(parent);
        if (!directory.mkdir() && !directory.isDirectory()) throw new IllegalStateException("queue directory unavailable");
        sync(directory);
        if (parent != null) sync(parent);
    }

    /** New immutable file: write, fsync, validate, rename, directory fsync. */
    static void publish(File target, byte[] bytes) throws Exception {
        safe(target);
        fault.check("publish",target);
        if (target.exists()) throw new IllegalStateException("immutable queue file already exists");
        File temporary = new File(target.getParentFile(), ".tmp-" + java.util.UUID.randomUUID());
        try (FileOutputStream stream = new FileOutputStream(temporary)) {
            stream.write(bytes);
            stream.getFD().sync();
        }
        if (!sha(bytes).equals(sha(read(temporary)))) throw new IllegalStateException("queue write verification failed");
        if (!temporary.renameTo(target)) throw new IllegalStateException("queue rename failed");
        sync(target.getParentFile());
    }
}
