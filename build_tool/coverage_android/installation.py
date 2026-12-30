"""Verify the provider's build-only distribution independently of any analysis tools."""

import json
from pathlib import Path
from zipfile import ZipFile
import xml.etree.ElementTree as ET

from .identity import file_digest
from .paths import SDK_ROOT

VERSION = "android-build-kit/1"
ENGINE = SDK_ROOT / "inventory"
PROFILE = "helper/engine-profile.json"
SOURCES = ("inventory/build.gradle", "inventory/settings.gradle", "inventory/gradle.lockfile",
           "inventory/gradle/verification-metadata.xml", PROFILE,
           "helper/src/main/java/platform/coverage/ClassInventory.java",
           "helper/src/main/java/platform/coverage/EngineBudgetPatch.java")


def hashes(root, names):
    result = {}
    for name in names:
        path = root / name
        if path.resolve() != path or not path.is_file():
            raise ValueError("unsafe installation entry")
        result[name] = file_digest(path)
    return result


def inspect_engine(root, home):
    profile = json.loads((root / PROFILE).read_bytes())
    upstream = home / 'upstream/org.jacoco.core-0.8.16.jar'
    if upstream.resolve() != upstream or file_digest(upstream) != profile['upstream_core_sha256']:
        raise ValueError("wrong upstream core")
    core = profile["patched_core_filename"]
    expected = {core: profile["patched_core_sha256"]}
    metadata = ET.parse(root / "inventory/gradle/verification-metadata.xml")
    for name in ("asm", "asm-commons", "asm-tree"):
        filename = name + "-" + profile["asm_version"] + ".jar"
        expected[filename] = metadata.find(".//{*}artifact[@name='" + filename + "']/{*}sha256").attrib["value"]
    lib = home / "lib"
    jars = hashes(lib, [p.name for p in lib.iterdir()])
    if jars.keys() != expected.keys() | {"coverage-inventory.jar"} or any(
            jars[k] != v for k, v in expected.items()):
        raise ValueError("invalid build classpath")
    with ZipFile(lib / "coverage-inventory.jar") as jar:
        if [n for n in jar.namelist() if n.endswith(".class")] != ["platform/coverage/ClassInventory.class"]:
            raise ValueError("unexpected inventory implementation")
    return dict(schema_version=1, component=VERSION, jacoco_version="0.8.16",
                sources=hashes(root, SOURCES), profile=profile, jars=jars)


def verify_engine(home):
    home = Path(home).resolve()
    manifest = inspect_engine(SDK_ROOT, home)
    if json.loads((home / "engine.json").read_bytes()) != manifest:
        raise ValueError("build inventory changed")
    return manifest
