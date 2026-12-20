package platform.coverage.verification;

import java.io.File;
import java.util.*;
import org.jacoco.core.tools.ExecFileLoader;
import org.jacoco.core.data.*;

/** Independent upstream reader/store on the installed server-helper classpath. */
public final class ReferenceExecFacts {
    public static void main(String[] args) throws Exception {
        ExecFileLoader loader=new ExecFileLoader();for(String arg:args) loader.load(new File(arg));
        SortedSet<String> facts=new TreeSet<>();
        for(ExecutionData data:loader.getExecutionDataStore().getContents())
            if(data.hasHits()) facts.add("class\t"+data.getId()+"\t"+data.getName()+"\t"+Arrays.toString(data.getProbes()));
        for(SessionInfo info:loader.getSessionInfoStore().getInfos())
            facts.add("session\t"+info.getId()+"\t"+info.getStartTimeStamp()+"\t"+info.getDumpTimeStamp());
        for(String fact:facts) System.out.println(fact);
    }
}
