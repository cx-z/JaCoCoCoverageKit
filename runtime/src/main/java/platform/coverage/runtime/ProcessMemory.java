package platform.coverage.runtime;

import java.io.BufferedReader;
import java.io.FileReader;

/** Android/Linux process RSS and lifetime high-water mark; unavailable evidence disables merging. */
final class ProcessMemory {
    interface Reader {long[] read();}
    static long[] read() {
        long rss=-1,peak=-1;
        try(BufferedReader reader=new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;int count=0;
            while((line=reader.readLine())!=null && count++<128) {
                if(line.startsWith("VmRSS:")) rss=value(line);
                if(line.startsWith("VmHWM:")) peak=value(line);
            }
        } catch(Exception error) {return new long[]{-1,-1};}
        return new long[]{rss,peak};
    }
    private static long value(String line) {
        String[] fields=line.trim().split("\\s+");
        return fields.length==3 && fields[2].equals("kB")?Long.parseLong(fields[1])*1024:-1;
    }
}
