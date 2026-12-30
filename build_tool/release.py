"""Provider-only preparation of the relocatable Coverage Debug kit."""

import argparse
from pathlib import Path
import shutil
import subprocess

from coverage_android.identity import durable_json, file_digest
from coverage_android.installation import SOURCES, VERSION, inspect_engine
from coverage_android.paths import SDK_ROOT as ROOT


def release(target, gradle):
    for project, task in [('inventory', 'stage'), ('runtime', 'assembleDebug')]:
        subprocess.run([str(gradle), '-p', str(ROOT / project), task], check=True, cwd=ROOT)
    target.mkdir(mode=0o700, exist_ok=False)
    files = list(SOURCES) + ["LICENSE", "coverage-debug", "gradle/coverage.init.gradle",
                             "gradle/source_scope.init.gradle",
                             "runtime/build/outputs/aar/coverage-runtime-debug.aar"]
    for package in ("coverage_android", "android_materials"):
        files.extend(p.relative_to(ROOT) for p in (ROOT / "build_tool" / package).glob("*.py"))
    for name in files:
        path = target / name
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / name, path)
    home = target / "inventory"
    for folder in ("lib", "upstream"):
        shutil.copytree(ROOT / "inventory/build/stage" / folder, home / folder)
    durable_json(home / "engine.json", inspect_engine(target, home))
    durable_json(target / "release.json", dict(component=VERSION, files={
        p.relative_to(target).as_posix(): file_digest(p) for p in target.rglob("*") if p.is_file()}))
    print("release.json SHA-256", file_digest(target / "release.json"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--gradle", type=Path, required=True)
    args = parser.parse_args()
    release(args.output.resolve(), args.gradle.resolve())
