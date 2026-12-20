"""V09: Java/Kotlin complete probe, session and helper XML/method/line equivalence.

Desktop evidence only. No device, deployment, mutable helper install or real identity inputs.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"build_tool"))
from coverage_android.paths import SDK_ROOT, SERVER_ROOT, repository_path

SDK = SDK_ROOT
CACHE = Path.home() / '.gradle/caches/modules-2/files-2.1'


def dependency(group, artifact, version, suffix=''):
    paths = list((CACHE / group / artifact / version).glob('*/' + artifact + '-' + version + suffix + '.jar'))
    if len(paths) != 1: raise ValueError('missing or ambiguous locked dependency: ' + artifact)
    return str(paths[0])


def canonical_xml(path):
    def node(element):
        return element.tag, sorted(element.attrib.items()), sorted({json.dumps(node(child), sort_keys=True) for child in element})
    return node(ET.parse(path).getroot())


def verify(args):
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    def run(*command):
        result = subprocess.run([str(part) for part in command], check=True, capture_output=True, timeout=120)
        return result.stdout
    java = args.java.resolve(); javac = java.with_name('javac')
    helper = args.helper.resolve()
    # Verify without writing or rebuilding the existing installed helper.
    sys.path.insert(0,str(SERVER_ROOT))
    from ioscoverage.analysis.android.toolchain import verify_helper
    engine=verify_helper(helper)
    runtime=SDK/'runtime/src/main/java/platform/coverage/runtime'
    driver=args.output/'driver'
    run(javac,'--release','8','-d',driver,runtime/'ExecMergeEngine.java',
        *sorted((runtime/'internal').rglob('*.java')),SDK/'verification/java/ExecMergeVerification.java')
    run(javac,'-cp',str(helper/'lib/*'),'-d',driver,SDK/'verification/java/ReferenceExecFacts.java')
    kotlin = os.pathsep.join(dependency(*coordinate) for coordinate in [
        ('org.jetbrains.kotlin','kotlin-compiler-embeddable','1.8.10'),('org.jetbrains.kotlin','kotlin-stdlib','1.8.10'),
        ('org.jetbrains.kotlin','kotlin-script-runtime','1.8.10'),('org.jetbrains.kotlin','kotlin-reflect','1.6.10'),
        ('org.jetbrains.kotlin','kotlin-daemon-embeddable','1.8.10'),('org.jetbrains.intellij.deps','trove4j','1.0.20200330'),
        ('org.jetbrains','annotations','13.0')])
    agent = dependency('org.jacoco','org.jacoco.agent','0.8.16','-runtime')
    results = []
    for language in ('java','kotlin'):
        root=args.output/language;root.mkdir();classes=root/'classes'
        if language=='java':
            source=root/'Paths.java'
            source.write_text('''package fixture;
public class Paths {
 public static int path(int x) { if(x>0) return 10; else return 20; }
 public static void main(String[] args) { System.out.println(path(Integer.parseInt(args[0]))); }
}
class NeverLoaded { int never(int x) { return x>0?3:4; } }
''')
            run(javac,'--release','8','-g','-d',classes,source)
        else:
            source=root/'Paths.kt'
            source.write_text('''package fixture
object Paths {
 @JvmStatic fun path(x: Int): Int { return if(x>0) 10 else 20 }
 @JvmStatic fun main(args: Array<String>) { println(path(args[0].toInt())) }
}
class NeverLoaded { fun never(x: Int): Int { return if(x>0) 3 else 4 } }
''')
            run(java,'-cp',kotlin,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
                '-jvm-target','1.8','-classpath',kotlin,'-d',classes,source)
        inputs=[]
        for index,value in enumerate(('1','-1')):
            execution=root/('launch-'+str(index)+'.exec');inputs.append(execution)
            run(java,'-javaagent:'+agent+'=destfile='+str(execution)+',sessionid=launch-'+str(index)+',includes=fixture.*',
                '-cp',str(classes)+os.pathsep+kotlin,'fixture.Paths',value)
        merged=root/'client.exec';duplicate=root/'duplicate.exec'
        run(java,'-cp',driver,'platform.coverage.runtime.ExecMergeVerification',merged,*inputs)
        run(java,'-cp',driver,'platform.coverage.runtime.ExecMergeVerification',duplicate,inputs[1],inputs[0],inputs[0])
        if merged.read_bytes()!=duplicate.read_bytes(): raise AssertionError('not deterministic/idempotent')
        classpath=str(driver)+os.pathsep+str(helper/'lib/*')
        facts=run(java,'-cp',classpath,'platform.coverage.verification.ReferenceExecFacts',*inputs)
        if facts!=run(java,'-cp',classpath,'platform.coverage.verification.ReferenceExecFacts',merged):
            raise AssertionError('complete class/probe/session facts differ')
        outputs=[]
        for name,profiles in [('originals',inputs),('client',[merged])]:
            output=root/name;outputs.append(output)
            run(java,'-Xmx512m','-cp',str(helper/'lib/*'),'platform.coverage.SameBuildReport',classes,output,'--skip-method-structure',*profiles)
        for name in ('method-lines.tsv','class-metadata.tsv'):
            if (outputs[0]/name).read_bytes()!=(outputs[1]/name).read_bytes(): raise AssertionError(name+' differs')
        if canonical_xml(outputs[0]/'jacoco.xml')!=canonical_xml(outputs[1]/'jacoco.xml'):
            raise AssertionError('full class/method/line instruction/branch counters differ')
        # The first launch must remain partial; NeverLoaded remains missed in the union.
        partial=root/'partial';run(java,'-Xmx512m','-cp',str(helper/'lib/*'),'platform.coverage.SameBuildReport',classes,partial,'--skip-method-structure',inputs[0])
        xml=ET.parse(partial/'jacoco.xml')
        if not any(int(c.attrib['missed']) and int(c.attrib['covered']) for c in xml.findall('.//counter[@type="BRANCH"]')):
            raise AssertionError('partial fixture lacks mixed branches')
        never=ET.parse(outputs[1]/'jacoco.xml').find('.//class[@name="fixture/NeverLoaded"]/counter[@type="INSTRUCTION"]')
        if never is None or int(never.attrib['covered'])!=0 or int(never.attrib['missed'])==0: raise AssertionError('unloaded class changed')
        results.append(dict(language=language,complete_facts_sha256=hashlib.sha256(facts).hexdigest(),input_sizes=[p.stat().st_size for p in inputs],output_size=merged.stat().st_size,full_xml_equal=True,partial_preserved=True,unloaded_missed=True))
    (args.output/'result.json').write_text(json.dumps(dict(java=subprocess.run([str(java),'-version'],capture_output=True,check=True).stderr.decode(),engine=engine,results=results),indent=2)+'\n')
    print('V09 PASS: Java/Kotlin probes, sessions, full XML counters and method/line facts; duplicate/order idempotence.')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java',type=repository_path,required=True);parser.add_argument('--helper',type=repository_path,required=True);parser.add_argument('--output',type=repository_path,required=True)
    verify(parser.parse_args())
