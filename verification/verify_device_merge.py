"""Compare real-device engine output with the installed helper on exact host originals.

No network, database writes, device actions or production-budget approval.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'build_tool'))
from coverage_android.paths import SDK_ROOT, SERVER_ROOT, repository_path
sys.path.insert(0,str(SERVER_ROOT))
from coverage_android.identity import file_digest
from ioscoverage.analysis.android.toolchain import verify_helper
from verify_exec_merge import canonical_xml


def verify(args):
    args.output.mkdir(mode=0o700,parents=True,exist_ok=False)
    manifest=json.loads((args.pipeline/'work/manifest.json').read_bytes())
    for role,descriptor in manifest['artifacts'].items():
        path=args.pipeline/'work'/descriptor['filename']
        if path.stat().st_size!=descriptor['size'] or file_digest(path)!=descriptor['sha256']:
            raise ValueError('frozen host artifact changed')
    sources=json.loads((args.device_output/'sources.json').read_bytes())
    metadata=json.loads((args.device_output/'metadata.json').read_bytes())
    for source in sources:
        for key in ('build_id','cycle_id','application_id','variant','jacoco_version'):
            if source['metadata'][key]!=manifest[key] or metadata[key]!=manifest[key]:raise ValueError('different immutable host identity')
        payload=args.device_output/source['path']
        if payload.stat().st_size!=source['size'] or file_digest(payload)!=source['sha256']:raise ValueError('original device source changed')
    engine=verify_helper(args.helper)
    with ZipFile(args.pipeline/'work/analysis_bundle.zip') as bundle:
        index=json.loads(bundle.read('class-index.json'))['classes']
        chain=json.loads(bundle.read('build-chain.json'))
    originals=args.pipeline/'work/classes'
    for item in index:
        path=originals/(item['name']+'.class')
        if not path.is_file() or file_digest(path)!=item['sha256']:raise ValueError('original class binding changed')
    selection=args.output/'analysis-classes.txt'
    selection.write_text('\n'.join(sorted(item['name'] for item in index
        if item['source_status'] in ('bound','inline/no_source') and item['name'] not in chain['instrumentation_exclusions']))+'\n')
    def run(label,command):
        result=subprocess.run([str(x) for x in command],capture_output=True,timeout=120)
        (args.output/(label+'.stdout')).write_bytes(result.stdout);(args.output/(label+'.stderr')).write_bytes(result.stderr)
        if result.returncode:raise RuntimeError('locked helper failed: '+label)
        return result.stdout
    driver=args.output/'driver'
    run('compile-facts',[args.java.with_name('javac'),'-cp',str(args.helper/'lib/*'),'-d',driver,SDK_ROOT/'verification/java/ReferenceExecFacts.java'])
    profiles=[args.device_output/source['path'] for source in sources];merged=args.device_output/'merged.exec'
    classpath=str(driver)+os.pathsep+str(args.helper/'lib/*')
    raw_facts=run('original-facts',[args.java,'-Xmx512m','-cp',classpath,'platform.coverage.verification.ReferenceExecFacts',*profiles])
    merged_facts=run('merged-facts',[args.java,'-Xmx512m','-cp',classpath,'platform.coverage.verification.ReferenceExecFacts',merged])
    if raw_facts!=merged_facts:raise AssertionError('complete probe/session facts differ')
    outputs=[]
    for label,inputs in [('originals',profiles),('merged',[merged]),('first-source',profiles[:1])]:
        print('Running unchanged full same-Build helper:',label,flush=True)
        output=args.output/label;outputs.append(output)
        run(label,[args.java,'-Xmx512m','-XX:ActiveProcessorCount=2','-cp',str(args.helper/'lib/*'),
            'platform.coverage.SameBuildReport',originals,output,'--analysis-classes',selection,*inputs])
    for name in ('method-lines.tsv','class-metadata.tsv'):
        if (outputs[0]/name).read_bytes()!=(outputs[1]/name).read_bytes():raise AssertionError(name+' differs')
    if canonical_xml(outputs[0]/'jacoco.xml')!=canonical_xml(outputs[1]/'jacoco.xml'):
        raise AssertionError('full class/method/line instruction/branch counters differ')
    result=dict(actual_device_engine=True,exact_host_originals=len(index),analysis_classes=len(selection.read_text().splitlines()),
        sources=len(profiles),probe_session_facts_sha256=hashlib.sha256(raw_facts).hexdigest(),full_xml_equal=True,
        method_lines_equal=True,engine=engine,production_budget_approved=False)
    (args.output/'result.json').write_text(json.dumps(result,indent=2)+'\n')
    print('PASS: real-device merged exec equals original host sources for complete probes/sessions and helper counters.',flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pipeline',type=repository_path,required=True);parser.add_argument('--device-output',type=repository_path,required=True)
    parser.add_argument('--output',type=repository_path,required=True);parser.add_argument('--java',type=repository_path,required=True)
    parser.add_argument('--helper',type=repository_path,required=True)
    verify(parser.parse_args())
