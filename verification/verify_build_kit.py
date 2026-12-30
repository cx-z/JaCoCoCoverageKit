"""Provider checks against trusted SDK sources, service lock and relocated release."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify(kit, materials):
    sdk = Path(__file__).resolve().parents[1]
    sources = sdk/'build_tool/android_materials'
    pinned = json.loads((materials/'distribution.json').read_bytes())
    for directory in (materials, sources, kit/'build_tool/android_materials'):
        if {f.name:digest(f) for f in directory.glob('*.py')} != pinned:
            raise ValueError("contract distribution differs")
    release = json.loads((kit/'release.json').read_bytes())
    for name, expected in release['files'].items():
        if name == 'inventory/engine.json':
            continue
        source = sdk/name
        if name.startswith(('inventory/lib/', 'inventory/upstream/')):
            source = sdk/'inventory/build/stage'/Path(name).relative_to('inventory')
        if digest(source) != expected:
            raise ValueError("provider source differs")
    with tempfile.TemporaryDirectory(prefix='relocated kit ') as tmp:
        root = Path(tmp)
        local = root/'independent kit'
        shutil.copytree(kit, local)
        env = dict(PATH=os.environ['PATH'], HOME=tmp, PYTHONPATH=str(root/'missing'))
        def check(expect, engine=True):
            command = [str(local/'coverage-debug'), '--help']
            if engine:
                command = [sys.executable, '-I', '-B', '-c', """
import sys
sys.path.insert(0,sys.argv[1])
from coverage_android.installation import verify_engine,ENGINE
verify_engine(ENGINE)
""", str(local/'build_tool')]
            result = subprocess.run(command, cwd=root, env=env, capture_output=True)
            if (result.returncode == 0) != expect:
                raise ValueError("release gate failed")
        check(True, False)
        check(True)
        for file in (local/'inventory/lib/coverage-inventory.jar', local/'inventory/engine.json',
                     local/'gradle/coverage.init.gradle', local/'build_tool/android_materials/android_bundle.py'):
            data = file.read_bytes()
            file.write_bytes(data+b'x')
            check(False, False)
            if 'inventory' in file.parts:
                check(False)
            file.write_bytes(data)
        extra = local/'inventory/lib/extra.jar'
        extra.write_bytes(b'unexpected')
        check(False, False)
        check(False)
        extra.unlink()
        # Simulate a valid second distribution with the same profile and an
        # independently updated Inventory. The prepared identity must still win.
        inventory = local/'inventory/lib/coverage-inventory.jar'
        with ZipFile(inventory, 'a') as jar:
            jar.writestr('META-INF/build-revision', 'second')
        engine = local/'inventory/engine.json'
        second = json.loads(engine.read_bytes())
        second['jars'][inventory.name] = digest(inventory)
        engine.write_text(json.dumps(second))
        for file in (engine, inventory):
            release['files'][file.relative_to(local).as_posix()] = digest(file)
        (local/'release.json').write_text(json.dumps(release))
        check(True, False)
        check(True)
        work = root/'frozen'
        work.mkdir()
        (work/'metadata.json').write_text('{}')
        (work/'context.json').write_text(json.dumps(dict(metadata={},source_scope_contract='android-source-scope/1',
            installation=dict(engine_sha256=digest(kit/'inventory/engine.json'),
                              release_sha256=digest(kit/'release.json')))))
        for cmd in (['build','--gradle','unused'], ['finalize']):
            result = subprocess.run([str(local/'coverage-debug'),'--work',str(work),*cmd,'--java','unused'],
                                    cwd=root, env=env, capture_output=True)
            if result.returncode == 0 or b'COVERAGE_KIT' not in result.stderr:
                raise ValueError('mixed installations were not rejected at the expected gate')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('kit',type=Path)
    parser.add_argument('materials',type=Path)
    args = parser.parse_args()
    verify(args.kit, args.materials)
