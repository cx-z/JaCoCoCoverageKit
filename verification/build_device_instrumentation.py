"""Build a separately signed instrumentation driver for an authorized host.

This never modifies the runtime AAR or enables its production merge policy.
Signing configuration is owner-only private input and never enters source/logs.
"""
import argparse
import json
import os
from pathlib import Path
import re
import stat
import subprocess
from zipfile import ZipFile, ZIP_DEFLATED
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'build_tool'))
from coverage_android.paths import SDK_ROOT, repository_path


def build(args):
    if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+',args.target_application):
        raise ValueError('invalid target application')
    if stat.S_IMODE(args.signing_json.stat().st_mode)&0o077:
        raise ValueError('signing configuration must be owner-only')
    signing=json.loads(args.signing_json.read_bytes())
    args.output.mkdir(mode=0o700,parents=True,exist_ok=False)
    def run(command,env=None):
        result=subprocess.run([str(value) for value in command],env=env,capture_output=True,timeout=120)
        with (args.output/'tools.log').open('ab') as log:log.write(result.stdout+result.stderr)
        if result.returncode:raise RuntimeError('instrumentation build failed; inspect private tools.log')
    java=args.java.resolve();tools=args.sdk/'build-tools/35.0.0';android=args.sdk/'platforms/android-35/android.jar'
    classes=args.output/'classes'
    kind=getattr(args,'kind','engine')
    drivers={'engine':'DeviceMergeInstrumentation','resources':'DeviceResourceInstrumentation','durability':'DeviceDurabilityInstrumentation'}
    driver=drivers[kind]
    sources=[SDK_ROOT/('verification/android/'+name+'.java') for name in drivers.values()]
    run([java.with_name('javac'),'--release','8','-cp',android,'-d',classes,*sources])
    jar=args.output/'driver.jar'
    with ZipFile(jar,'w',ZIP_DEFLATED) as archive:
        for source in sorted(classes.rglob('*.class')):archive.write(source,source.relative_to(classes).as_posix())
    dex=args.output/'dex';dex.mkdir()
    run([java,'-cp',tools/'lib/d8.jar','com.android.tools.r8.D8','--min-api','21','--lib',android,'--output',dex,jar])
    manifest=args.output/'AndroidManifest.xml'
    manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="platform.coverage.verification">
<uses-sdk android:minSdkVersion="21" android:targetSdkVersion="35" />
<application android:label="Coverage offline verification" android:debuggable="true" />
'''+''.join('<instrumentation android:name="platform.coverage.verification.'+name+'" android:targetPackage="'+args.target_application+'" android:targetProcesses="'+args.target_application+'" />\n' for name in drivers.values())+'''</manifest>''')
    unsigned=args.output/'unsigned.apk'
    run([tools/'aapt2','link','--manifest',manifest,'-I',android,'-o',unsigned])
    with ZipFile(unsigned,'a',ZIP_DEFLATED) as archive:archive.write(dex/'classes.dex','classes.dex')
    aligned=args.output/'aligned.apk';run([tools/'zipalign','-f','4',unsigned,aligned])
    env=os.environ.copy();env['JAVA_HOME']=str(java.parent.parent)
    env['COVERAGE_TEST_STORE_PASS']=signing['storePassword'];env['COVERAGE_TEST_KEY_PASS']=signing['keyPassword']
    signed=args.output/'device-verification.apk'
    command=[tools/'apksigner','sign','--ks',signing['storeFile'],'--ks-key-alias',signing['keyAlias'],
        '--ks-pass','env:COVERAGE_TEST_STORE_PASS','--key-pass','env:COVERAGE_TEST_KEY_PASS','--out',signed,aligned]
    if signing.get('storeType'):command[2:2]=['--ks-type',signing['storeType']]
    run(command,env);run([tools/'apksigner','verify',signed],env)
    print('Instrumentation APK built and signature-verified; no production policy changed.')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java',type=repository_path,required=True);parser.add_argument('--sdk',type=repository_path,required=True)
    parser.add_argument('--signing-json',type=repository_path,required=True);parser.add_argument('--output',type=repository_path,required=True)
    parser.add_argument('--target-application',required=True)
    parser.add_argument('--kind',choices=('engine','resources','durability'),default='engine')
    build(parser.parse_args())
