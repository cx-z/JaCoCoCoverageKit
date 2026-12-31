"""Prepare/build/register/verify gates for an explicitly selected Coverage Debug APK."""

import argparse
import json
import os
from pathlib import Path
import re
import http.client
from zipfile import BadZipFile
import subprocess
import uuid

from .identity import file_digest, durable_json, durable_copy, encoded, digest, freeze_repository, git, verify_repository
from .transport import PackagingClient, PackagingUpgradeRequired
from .paths import SDK_ROOT, repository_path
from .installation import ENGINE

SDK = SDK_ROOT
SOURCE_SCOPE_CONTRACT = 'android-source-scope/1'


def require_scope_server(capability):
    """Reject version mismatch before a Build context or artifact upload is created."""
    if capability.get('source_scope_contract')!=SOURCE_SCOPE_CONTRACT:
        raise PackagingUpgradeRequired('The server does not support android-source-scope/1. Deploy and verify the compatible server before preparing or registering a new-format Build.')


def client(endpoint):
    return PackagingClient(endpoint, os.environ.get("COVERAGE_PACKAGING_TOKEN"))


def installation(home):
    from .installation import verify_engine
    verify_engine(home)
    return dict(engine_sha256=file_digest(home / 'engine.json'),
                release_sha256=file_digest(SDK / 'release.json'))


def check_installation(args, context):
    args.phase = 'KIT'
    if context.get('installation') != installation(args.helper):
        raise ValueError('prepared kit identity differs')


def prepare(args):
    """Freeze a clean actual checkout and server Cycle before creating dynamic assets."""
    args.phase = "PREPARE"
    config = json.loads(args.config.read_bytes())
    allowed = {"repository", "server_url", "cycle_id", "target_ref", "app_project", "variant",
               "application_id", "version_name", "version_code", "toolchain"}
    if set(config) != allowed:
        raise ValueError("configuration fields do not match Coverage Debug schema")
    if not re.fullmatch(r"debug|[A-Za-z][A-Za-z0-9]*Debug", config["variant"]):
        raise ValueError("select a full Debug variant")
    if not re.fullmatch(r"(?::[A-Za-z0-9_-]+)+", config["app_project"]):
        raise ValueError("invalid app project path")
    if type(config["version_code"]) is not int or config["version_code"] <= 0:
        raise ValueError("invalid version code")
    if not any(config["toolchain"] == dict(agp="8.10.1", gradle="8.13", kotlin="1.8.10", jdk=jdk)
               for jdk in ("17", "21")):
        raise ValueError("only the validated toolchain is supported")
    for field in ("cycle_id",):
        if str(uuid.UUID(config[field])) != config[field]:
            raise ValueError("noncanonical UUID")
    run_token = os.environ.get("COVERAGE_RUN_UPLOAD_TOKEN")
    if not run_token or run_token == os.environ.get("COVERAGE_PACKAGING_TOKEN"):
        raise ValueError("a distinct restricted Run credential is required")
    args.phase = "GIT"
    repository = freeze_repository(str(repository_path(config["repository"])))
    if args.work.resolve().is_relative_to(Path(repository["root"])):
        raise ValueError("prepared context must be outside the source checkout")
    args.phase = "CYCLE"
    transport = client(config["server_url"])
    capabilities = transport.request("GET", "/api/v1/capabilities")
    capability = capabilities.get("platforms", {}).get("android", {})
    if capability.get("registration") is not True or capability.get("build_schema") != 2:
        raise ValueError("Android registration unavailable")
    require_scope_server(capability)
    cycle = transport.request("GET", "/api/v1/cycles/" + config["cycle_id"])["cycle"]
    if cycle["head_sha"] != repository["commit"] or cycle["status"] != "active" or cycle.get("lifecycle", "active") != "active":
        raise ValueError("Cycle head differs from clean checkout or Cycle is inactive")
    target_ref = config["target_ref"]
    if not isinstance(target_ref, str) or target_ref.startswith("-"):
        raise ValueError("invalid target ref")
    target = git(repository["root"], "rev-parse", "--verify", target_ref + "^{commit}").decode().strip()
    base = git(repository["root"], "merge-base", repository["commit"], target).decode().strip()
    metadata = dict(schema_version=2, platform="android", coverage_engine="jacoco", build_id=str(uuid.uuid4()),
        cycle_id=config["cycle_id"], git_sha=repository["commit"], target_sha_at_build=target, merge_base_sha=base,
        application_id=config["application_id"], variant=config["variant"], version_name=config["version_name"],
        version_code=config["version_code"], jacoco_version="0.8.16", process_scope="main",
        server_url=config["server_url"], run_upload_token=run_token)
    if capability.get("run_aggregation_contract") == "android-run-aggregation/1":
        metadata["run_aggregation_contract"] = "android-run-aggregation/1"
    args.phase = "KIT"
    frozen = installation(ENGINE)
    args.phase = "PREPARE"
    args.work.mkdir(mode=0o700, parents=True, exist_ok=False)
    durable_json(args.work / "metadata.json", metadata)
    from .source_scope import exporter_identity
    durable_json(args.work / "context.json", dict(schema_version=1, repository=repository, installation=frozen,
        metadata=metadata, run_aggregation_contract=metadata.get("run_aggregation_contract"), round_confirmation=cycle.get("round_confirmation"), app_project=config["app_project"], toolchain=config["toolchain"],
        engine_profile=json.loads((SDK / 'helper/engine-profile.json').read_bytes()),
        runtime_aar_sha256=digest((SDK / "runtime/build/outputs/aar/coverage-runtime-debug.aar").read_bytes()),
        plugin_sha256=digest((SDK / "gradle/coverage.init.gradle").read_bytes()),
        source_scope_exporter=exporter_identity(),source_scope_contract=SOURCE_SCOPE_CONTRACT))


def verify_frozen_contract(context, work):
    """Never upgrade an old context or patch an APK after prepare has frozen its contract."""
    frozen = context.get("run_aggregation_contract")
    if frozen not in (None, "android-run-aggregation/1") or context["metadata"].get("run_aggregation_contract") != frozen:
        raise ValueError("frozen aggregation contract mismatch")
    if json.loads((work / "metadata.json").read_bytes()) != context["metadata"]:
        raise ValueError("prepared metadata changed")


def build(args):
    """Execute the public artifact exporter with real compiler work, then assemble ZIP."""
    from .bundle import assemble
    from .installation import verify_engine
    context = json.loads((args.work / "context.json").read_bytes())
    verify_frozen_contract(context, args.work)
    if context.get('source_scope_contract')!=SOURCE_SCOPE_CONTRACT:
        raise PackagingUpgradeRequired('This context predates source-scope support; prepare a fresh Build with a compatible server.')
    check_installation(args, context)
    args.phase = "GIT"
    verify_repository(context["repository"])
    args.phase = "BUILD"
    plugin = SDK / "gradle/coverage.init.gradle"
    if digest(plugin.read_bytes()) != context["plugin_sha256"]:
        raise ValueError("build plugin changed since prepare")
    runtime = SDK / "runtime/build/outputs/aar/coverage-runtime-debug.aar"
    if digest(runtime.read_bytes()) != context["runtime_aar_sha256"]:
        raise ValueError("runtime AAR changed since prepare")
    if (args.work / "gradle-inputs.json").exists() or (args.work / "build.started").exists():
        raise ValueError("build context already used; prepare a fresh Build")
    from .source_scope import SCRIPT, exporter_identity
    if context.get('source_scope_exporter') != exporter_identity():
        raise ValueError('scope exporter changed or context requires upgrade; prepare a fresh Build')
    durable_json(args.work/'scope-request.json', dict(app_project=context['app_project'],
        variant=context['metadata']['variant'], output=str((args.work/'gradle-source-scope.json').resolve())))
    engine = verify_engine(args.helper)
    if engine['profile'] != context['engine_profile']:
        raise ValueError('engine profile changed since prepare')
    (args.work / "build.started").touch(mode=0o600, exist_ok=False)
    environment = {k: v for k, v in os.environ.items() if k not in
                   ("COVERAGE_PACKAGING_TOKEN", "COVERAGE_RUN_UPLOAD_TOKEN")}
    subprocess.run([str(args.gradle.resolve()), "--quiet", "--no-configuration-cache", "--no-build-cache", "--rerun-tasks",
        "-I", str(plugin), "-Dcoverage.context=" + str((args.work / "context.json").resolve()),
        "-I", str(SCRIPT), "-Dcoverage.scope.request="+str((args.work/'scope-request.json').resolve()),
        "-Dcoverage.runtime.aar=" + str(runtime),
        "-Dcoverage.engine.home=" + str(args.helper.resolve()),
        "-Dcoverage.engine.manifest.sha256=" + digest((args.helper / 'engine.json').read_bytes()),
        context["app_project"] + ":coverageExport", ':coverageScopeExport'], cwd=context["repository"]["root"], check=True, env=environment,
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    args.phase = "FINALIZE"
    finalize(args)


def finalize(args):
    """Resume only post-build validation of frozen, identity-bound outputs; never rebuild."""
    from .bundle import assemble
    from .installation import verify_engine
    context = json.loads((args.work / "context.json").read_bytes())
    if (args.work / 'manifest.json').exists():
        raise ValueError('Build is already finalized')
    verify_frozen_contract(context, args.work)
    if context.get('source_scope_contract')!=SOURCE_SCOPE_CONTRACT:
        raise PackagingUpgradeRequired('This context predates source-scope support; prepare a fresh Build with a compatible server.')
    check_installation(args, context)
    args.phase = 'FINALIZE'
    verify_repository(context['repository'])
    from .source_scope import exporter_identity
    if context.get('source_scope_exporter') != exporter_identity():
        raise ValueError('scope exporter changed since prepare')
    if digest((SDK / 'gradle/coverage.init.gradle').read_bytes()) != context['plugin_sha256']:
        raise ValueError('build exporter changed after prepare')
    if digest((SDK / 'runtime/build/outputs/aar/coverage-runtime-debug.aar').read_bytes()) != context['runtime_aar_sha256']:
        raise ValueError('runtime AAR changed during or after the build')
    engine = verify_engine(args.helper)
    export = json.loads((args.work / 'gradle-inputs.json').read_bytes())
    if engine['profile'] != context['engine_profile'] or export['engine_manifest_sha256'] != digest((args.helper / 'engine.json').read_bytes()):
        raise ValueError('engine installation changed during or after the build')
    result = subprocess.run([str(args.java.resolve()), "-Xmx512m", "-cp", str(args.helper.resolve() / "lib/*"),
        "platform.coverage.ClassInventory", str(args.work / "classes")], capture_output=True, check=True, timeout=120)
    probes = {}
    for line in result.stdout.decode().splitlines():
        name, class_id, count = line.split("\t")
        if name in probes:
            raise ValueError("duplicate helper class identity")
        probes[name] = (class_id, int(count))
    manifest, artifacts = assemble(context, args.work, probes)
    # Copy the exact APK, never repackage or resign after the metadata gate.
    durable_copy(artifacts["apk"], args.work / "app.apk")
    durable_json(args.work / "manifest.json", manifest)


def register(args):
    """GET-recheck exact persisted identity, then atomically publish a private distribution."""
    args.phase = "MATERIAL"
    context = json.loads((args.work / "context.json").read_bytes())
    verify_frozen_contract(context, args.work)
    manifest = json.loads((args.work / "manifest.json").read_bytes())
    if set(manifest['artifacts']) != {'apk','analysis_bundle'} or manifest['artifacts']['apk']['filename'] != 'app.apk' or manifest['artifacts']['analysis_bundle']['filename'] != 'analysis_bundle.zip':
        raise ValueError('unexpected Build artifact roles or filenames')
    artifacts = {role: args.work / descriptor["filename"] for role, descriptor in manifest["artifacts"].items()}
    for role, path in artifacts.items():
        descriptor = manifest["artifacts"][role]
        if path.is_symlink() or path.stat().st_size != descriptor["size"] or file_digest(path) != descriptor["sha256"]:
            raise ValueError("built artifact changed before registration")
    args.phase = "POST"
    transport = client(context["metadata"]["server_url"])
    if context.get('source_scope_exporter') is not None:
        require_scope_server(transport.request('GET','/api/v1/capabilities').get('platforms',{}).get('android',{}))
    receipt = transport.register(manifest, artifacts, **({"round_confirmation":context["round_confirmation"]} if context.get("round_confirmation") is not None else {}))
    if any(receipt.get(k) != manifest[k] for k in ("build_id", "cycle_id")) or receipt.get("artifact_state") != "ready":
        raise ValueError("registration receipt identity mismatch")
    args.phase = "GET_READY"
    persisted = transport.request("GET", "/api/v1/builds/" + manifest["build_id"])["build"]
    if persisted.get("manifest") != manifest or persisted.get("artifact_state") != "ready":
        raise ValueError("GET verification differs from registered Build")
    args.phase = "APK"
    from zipfile import ZipFile
    with ZipFile(artifacts["apk"]) as apk:
        if json.loads(apk.read("assets/coverage/build.json")) != context["metadata"]:
            raise ValueError("final APK metadata mismatch")
    args.phase = "SIGNATURE"
    subprocess.run([str(args.apksigner.resolve()), "verify", str(artifacts["apk"])], check=True, capture_output=True, timeout=60)
    verify_frozen_contract(context, args.work)
    args.phase = "DISTRIBUTION"
    publish_distribution(args.distribution, artifacts["apk"], manifest)


def sync_directory(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def publish_distribution(destination, apk, manifest):
    """Recover even if rename succeeded but the directory sync did not."""
    if destination.is_symlink():
        raise ValueError('unsafe destination')
    expected = dict(build_id=manifest['build_id'], apk=manifest['artifacts']['apk'],
                    manifest_sha256=digest(encoded(manifest)))
    if not destination.exists():
        staging = destination.parent / ('.coverage-' + uuid.uuid4().hex)
        staging.mkdir(mode=0o700)
        durable_copy(apk, staging / 'app.apk')
        if file_digest(staging / 'app.apk') != expected['apk']['sha256']:
            raise ValueError('distribution APK bytes changed')
        durable_json(staging / 'verified.json', expected)
        if destination.is_symlink() or destination.exists():
            raise ValueError('distribution appeared during publication')
        os.rename(staging, destination)
    if (destination.is_symlink() or not destination.is_dir() or destination.stat().st_mode & 0o077
            or {f.name for f in destination.iterdir()} != {'app.apk', 'verified.json'}):
        raise ValueError('conflicting distribution directory')
    for path in (destination / 'app.apk', destination / 'verified.json'):
        if (path.is_symlink() or not path.is_file() or path.stat().st_mode & 0o077
                or path.stat().st_nlink != 1):
            raise ValueError('unsafe distribution file')
        if path.name == 'verified.json':
            if path.stat().st_size != len(encoded(expected)) or path.read_bytes() != encoded(expected):
                raise ValueError('conflicting receipt')
        elif path.stat().st_size != expected['apk']['size'] or file_digest(path) != expected['apk']['sha256']:
            raise ValueError('conflicting APK')
        with path.open('rb') as stream:
            os.fsync(stream.fileno())
    sync_directory(destination)
    sync_directory(destination.parent)


def distribution_path(value):
    path = SDK / Path(value).expanduser()
    if path.name in ('', '.', '..') or path.is_symlink():
        raise argparse.ArgumentTypeError('unsafe distribution path')
    return path.parent.resolve() / path.name


def export_scope(args):
    """Export a fixed head model independently of APK construction or credentials."""
    from .source_scope import export
    export(args.repository, app_project=args.app_project, variant=args.variant,
           gradle=args.gradle, work=args.work, expected_commit=args.git_sha)


def submit_scope(args):
    """Submit a fixed model with packaging credentials, without preparing an APK."""
    from android_materials.android_source_scope import MAX_BYTES,validate
    if str(uuid.UUID(args.cycle_id))!=args.cycle_id:
        raise ValueError('scope Cycle ID must be canonical')
    path=args.work/'source-scope.json'
    if path.is_symlink() or path.stat().st_size>MAX_BYTES:
        raise ValueError('scope model is missing or exceeds its limit')
    model=json.loads(path.read_bytes())
    validate(model,git_sha=model['git_sha'])
    if model['compiler_inputs']:
        raise ValueError('model-only submission cannot claim compilation')
    receipt=client(args.server_url).request('POST','/api/v1/cycles/'+args.cycle_id+'/source-scope',encoded(model))
    if receipt.get('status')!='registered' or not re.fullmatch('[0-9a-f]{64}',receipt.get('context_sha256','')):
        raise ValueError('source scope receipt is invalid')
    directory=args.work/'scope-receipts';directory.mkdir(mode=0o700,exist_ok=True)
    destination=directory/(receipt['context_sha256']+'.json')
    if destination.exists() and json.loads(destination.read_bytes())!=receipt:
        raise ValueError('source scope receipt conflicts')
    durable_json(destination,receipt)


def package(args):
    """A registration retry consumes only already frozen bytes, never Gradle."""
    args.phase = "PREPARE"
    if not args.resume:
        args.java = Path(os.environ["JAVA_HOME"]).resolve() / "bin/java"
    args.helper = ENGINE
    if args.resume:
        if args.config:
            raise ValueError("an existing context cannot be reconfigured")
    else:
        if not args.config:
            raise ValueError("a fresh Build requires a config")
        prepare(args)
        repo = json.loads((args.work / "context.json").read_bytes())["repository"]["root"]
        args.gradle = args.gradle or Path(repo) / "gradlew"
        build(args)
    register(args)
    print("Coverage Debug ready", args.distribution / "app.apk")


def failure(args):
    phase = getattr(args, 'phase', args.command.upper())
    hints = {
        'KIT': 'Restore the exact provider release used at prepare. Ask the provider to verify the kit.',
        'GIT': 'Check the clean checkout, submodules and materialized LFS dependencies.',
        'PREPARE': 'Check config, credentials and JAVA_HOME. Use a new work directory.',
        'CYCLE': 'Check connectivity, permissions, Cycle head and active round before preparing again.',
        'BUILD': 'Gradle did not complete. Use a fresh work directory and a new Build ID.',
        'FINALIZE': 'Preserve frozen exports and retry finalize with the same kit and checkout.',
        'MATERIAL': 'Restore the original immutable files before retrying. Never edit the manifest.',
    }
    if phase == 'FINALIZE' and (args.work/'manifest.json').is_file():
        phase = 'MATERIAL'
    if phase == 'MATERIAL' and not (args.work/'manifest.json').exists():
        if (args.work/'gradle-inputs.json').is_file() and (args.work/'gradle-source-scope.json').is_file():
            phase = 'FINALIZE'
        else:
            phase = 'BUILD'
    hint = hints.get(phase, 'Correct the failure and retry the same operation.')
    if phase in ('MATERIAL','POST','GET_READY','APK','SIGNATURE','DISTRIBUTION'):
        hint += ' Keep the original work directory and retry package --resume.'
    return 'COVERAGE_' + phase + ' ' + hint + '\n'


def main():
    """Parse repository-relative operator paths and run the selected packaging gate."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=repository_path, required=True)
    commands = parser.add_subparsers(dest="command", required=True)
    pkg = commands.add_parser("package")
    mode = pkg.add_mutually_exclusive_group(required=True)
    mode.add_argument("--config", type=repository_path)
    mode.add_argument("--resume", action="store_true")
    pkg.add_argument("--gradle", type=repository_path)
    pkg.add_argument("--apksigner", type=repository_path, required=True)
    pkg.add_argument("--distribution", type=distribution_path, required=True)
    p = commands.add_parser("prepare")
    p.add_argument("--config", type=repository_path, required=True)
    b = commands.add_parser("build")
    b.add_argument("--gradle", type=repository_path, required=True)
    b.add_argument("--java", type=repository_path, required=True)
    b.add_argument("--helper", type=repository_path, default=ENGINE)
    f = commands.add_parser("finalize")
    f.add_argument("--java",type=repository_path,required=True)
    f.add_argument("--helper",type=repository_path,default=ENGINE)
    r = commands.add_parser("register")
    r.add_argument("--apksigner", type=repository_path, required=True)
    r.add_argument("--distribution", type=distribution_path, required=True)
    s = commands.add_parser('export_scope')
    s.add_argument('--repository', type=repository_path, required=True)
    s.add_argument('--app-project', required=True)
    s.add_argument('--variant', required=True)
    s.add_argument('--git-sha', required=True)
    s.add_argument('--gradle', type=repository_path, required=True)
    i = commands.add_parser('submit_scope')
    i.add_argument('--server-url', required=True)
    i.add_argument('--cycle-id', required=True)
    args = parser.parse_args()
    args.work = args.work.resolve()
    try:
        globals()[args.command](args)
    except PackagingUpgradeRequired as error:
        parser.exit(1, 'COVERAGE_CONTRACT ' + str(error) + '\n')
    except (ValueError, OSError, subprocess.SubprocessError, KeyError, TypeError, AttributeError,
            http.client.HTTPException, BadZipFile, KeyboardInterrupt):
        parser.exit(1, failure(args))


if __name__ == "__main__":
    main()
