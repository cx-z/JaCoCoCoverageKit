package platform.coverage.runtime;

import java.nio.file.*;
import java.util.*;

/** Desktop driver calls the actual production merger without Android queue or networking. */
public final class ExecMergeVerification {
    public static void main(String[] args) throws Exception {
        List<byte[]> inputs=new ArrayList<>();for(int i=1;i<args.length;i++) inputs.add(Files.readAllBytes(Paths.get(args[i])));
        Files.write(Paths.get(args[0]),ExecMergeEngine.merge(inputs,System.nanoTime()+5_000_000_000L));
    }
}
