"""AAR namespace/license inventory and D8 minSdk-21 compatibility; no device claims."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
from zipfile import ZipFile
import io
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'build_tool'))
from coverage_android.paths import SDK_ROOT, repository_path


def verify(args):
    args.output.mkdir(mode=0o700,parents=True,exist_ok=False)
    with ZipFile(args.aar) as aar:
        classes=aar.read('classes.jar')
    with ZipFile(io.BytesIO(classes)) as jar:
        names=jar.namelist()
        if any(name.startswith(('org/jacoco/','org/objectweb/asm/')) for name in names): raise AssertionError('unrelocated/ASM dependency')
        vendor=[n for n in names if n.startswith('platform/coverage/runtime/internal/jacoco/') and n.endswith('.class')]
        if len(vendor)!=11: raise AssertionError('exec dependency closure differs')
        for name in ('LICENSE-EPL-2.0.txt','about.html','jacoco-exec.json'):
            expected=(SDK_ROOT/'runtime/vendor'/name).read_bytes()
            if jar.read('META-INF/coverage-jacoco/'+('upstream-about.txt' if name=='about.html' else name))!=expected: raise AssertionError('missing license/provenance')
    (args.output/'classes.jar').write_bytes(classes)
    dex=args.output/'dex';dex.mkdir()
    result=subprocess.run([str(args.java),'-cp',str(args.sdk/'build-tools/35.0.0/lib/d8.jar'),
        'com.android.tools.r8.D8','--min-api','21','--lib',str(args.sdk/'platforms/android-35/android.jar'),
        '--output',str(dex),str(args.output/'classes.jar')],capture_output=True,check=True,timeout=120)
    (args.output/'d8.stderr').write_bytes(result.stderr)
    if not (dex/'classes.dex').is_file(): raise AssertionError('no D8 output')
    (args.output/'result.json').write_text(json.dumps(dict(min_api=21,vendor_classes=vendor,aar_size=args.aar.stat().st_size,
        aar_sha256=hashlib.sha256(args.aar.read_bytes()).hexdigest(),dex_size=(dex/'classes.dex').stat().st_size),indent=2)+'\n')
    print('PASS: D8 min-api 21, isolated eleven-class exec slice and embedded upstream license/provenance.')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--aar',type=repository_path,required=True);parser.add_argument('--java',type=repository_path,required=True)
    parser.add_argument('--sdk',type=repository_path,required=True);parser.add_argument('--output',type=repository_path,required=True)
    verify(parser.parse_args())
