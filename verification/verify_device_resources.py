"""Run authorized physical-device resource comparisons on copied real SDK sources.

Uses the installed APK's actual executors, preparation, transport and retirement.
The production policy/queue stay separate; all requests target the exact supplied
private pipeline's loopback origin. No reboot, data clearing or deployment.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'build_tool'))
from coverage_android.identity import durable_json


def load_sources(sources_tar, sources_list, metadata, origin, minimum):
    """Validate immutable bindings before installing or operating a device."""
    selection = json.loads(sources_list.read_bytes())['paths']
    selected = []
    seen = set()
    group_identity = None
    with tarfile.open(sources_tar) as archive:
        for relative in selection:
            path = 'no_backup/coverage-v1/' + relative
            envelope_bytes = archive.extractfile(path + '/envelope.json').read()
            envelope = json.loads(envelope_bytes)
            payload = archive.extractfile(path + '/payload.exec').read()
            identity = envelope['metadata']
            if identity['cycle_id'] != metadata['cycle_id'] or envelope['connection']['server_url'] != origin:
                raise AssertionError('source identity/destination differs')
            if identity['run_id'] in seen:
                raise AssertionError('duplicate source cannot establish a maximum group')
            seen.add(identity['run_id'])
            key = tuple(identity[name] for name in ('cycle_id', 'build_id', 'device_id',
                        'application_id', 'variant', 'jacoco_version')) + (envelope['connection']['run_upload_token'],)
            if group_identity is not None and key != group_identity:
                raise AssertionError('resource comparison requires one exact source group')
            group_identity = key
            if len(payload) != envelope['size'] or hashlib.sha256(payload).hexdigest() != envelope['sha256']:
                raise AssertionError('original source changed')
            canonical = json.dumps(identity, ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()
            if hashlib.sha256(canonical).hexdigest() != envelope['metadata_sha256']:
                raise AssertionError('original metadata binding changed')
            selected.append((envelope_bytes, payload, identity))
    if len(selected) < minimum:
        raise AssertionError('insufficient distinct sources for the selected boundary')
    other = next((i for i, (_, _, m) in enumerate(selected)
                  if m['launch_id'] != selected[0][2]['launch_id']), None)
    if other is None:
        raise AssertionError('cross-launch sources required')
    selected[1], selected[other] = selected[other], selected[1]
    return selected


def verify(args):
    pipeline = args.pipeline.resolve()
    ready = json.loads((pipeline / 'ready.json').read_bytes())
    metadata = json.loads((pipeline / 'work/metadata.json').read_bytes())
    origin = 'http://127.0.0.1:' + str(ready['port'])
    if metadata['server_url'] != origin:
        raise AssertionError('only the exact authorized loopback origin is allowed')
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    command = [str(args.adb)]
    package = metadata['application_id']

    def adb(*values, data=None, timeout=180):
        result = subprocess.run(command + list(values), input=data, capture_output=True, timeout=timeout)
        if result.returncode:
            (args.output / 'adb-failure.log').write_bytes(result.stdout + result.stderr)
            raise RuntimeError('adb failed; inspect private evidence')
        return result.stdout

    source_metadata = dict(metadata)
    if args.offline_fixture:
        source_metadata['cycle_id'] = '00000000-0000-0000-0000-000000000000'
    selected = load_sources(args.sources_tar, args.sources_list, source_metadata, origin,
                            2 if args.offline_fixture else 33)
    content = io.BytesIO()
    with tarfile.open(fileobj=content, mode='w') as archive:
        entries = []
        for i, (envelope, payload, identity) in enumerate(selected[:33]):
            directory = 'source-' + str(i)
            entries.append(directory)
            for name, data in [('envelope.json', envelope), ('payload.exec', payload)]:
                member = tarfile.TarInfo(directory + '/' + name)
                member.size = len(data)
                member.mode = 0o600
                archive.addfile(member, io.BytesIO(data))
        data = json.dumps(dict(sources=entries)).encode()
        member = tarfile.TarInfo('inputs.json');member.size = len(data);member.mode = 0o600
        archive.addfile(member, io.BytesIO(data))
    fixture = 'cache/coverage-resources/' + str(uuid.uuid4())
    # Existing test helper was installed by this validation session; replace only it.
    if not args.skip_install:
        (args.output / 'install-driver.log').write_bytes(adb('install', '-r', str(args.instrumentation_apk), timeout=300))
    installed = adb('shell', 'pm', 'path', 'platform.coverage.verification').decode().strip().splitlines()
    if len(installed) != 1 or not installed[0].startswith('package:'):
        raise AssertionError('expected one installed verification APK')
    installed_bytes = adb('exec-out', 'cat', installed[0][len('package:'):])
    if hashlib.sha256(installed_bytes).digest() != hashlib.sha256(args.instrumentation_apk.read_bytes()).digest():
        raise AssertionError('installed driver bytes differ from the requested test artifact')
    adb('shell', 'run-as', package, 'mkdir', '-p', fixture)
    adb('exec-in', 'run-as', package, 'tar', '-xf', '-', '-C', fixture, data=content.getvalue())
    port = 'tcp:' + str(ready['port'])
    before = adb('reverse', '--list')
    (args.output / 'adb-reverse-before.txt').write_bytes(before)
    mappings = [line.split()[-2:] for line in before.decode().splitlines()]
    if any(port in pair and pair != [port,port] for pair in mappings):
        raise AssertionError('conflicting test port; do not replace an unrelated mapping')
    created_reverse = [port,port] not in mappings
    if created_reverse:
        adb('reverse', port, port)
    durable_json(pipeline / 'fault.json', dict(id=str(uuid.uuid4()), mode='normal'))
    cases = [('raw', 2, 'normal', True), ('merge', 2, 'normal', True),
             ('raw', 32, 'normal', True), ('merge', 32, 'normal', True),
             ('merge', 33, 'normal', True)]
    for limit in ('deadline_1', 'deadline_20', 'deadline_100'):
        cases.extend([('merge', 32, limit, False)] * 3)
    cases.extend(('merge', 32, limit, False) for limit in
                 ('memory_reject', 'disk_reject', 'request_reject', 'unaccepted'))
    if args.offline_fixture:
        cases = [('merge', 2, 'normal', False)]
    elif args.extended:
        cases = [('raw', 2, 'normal', True), ('merge', 2, 'normal', True),
                 ('raw', 32, 'normal', True), ('merge', 32, 'normal', True),
                 ('merge', 33, 'normal', True)]
        for limit in ('deadline_1000', 'deadline_2000', 'deadline_3000', 'deadline_4000'):
            cases.extend([('merge', 32, limit, False)] * 3)
        cases.append(('operations', 32, 'normal', False))
    elif args.smoke:
        cases = [('raw', 2, 'normal', False), ('merge', 2, 'normal', False)]
    results = []
    try:
        for index, (mode, count, limit, send) in enumerate(cases):
            adb('shell', 'am', 'force-stop', package)
            raw = adb('shell', 'am', 'instrument', '-w', '-r',
                      '-e', 'fixture_dir', '/data/user/0/' + package + '/' + fixture,
                      '-e', 'allowed_origin', origin, '-e', 'mode', mode,
                      '-e', 'count', str(count), '-e', 'limit', limit,
                      '-e', 'allow_network', str(send).lower(),
                      '-e', 'offline_fixture', str(args.offline_fixture).lower(),
                      'platform.coverage.verification/platform.coverage.verification.DeviceResourceInstrumentation')
            (args.output / ('case-' + str(index) + '.log')).write_bytes(raw)
            match = re.search(rb'INSTRUMENTATION_RESULT: evidence=(\{[^\n]+\})', raw)
            if not match:
                raise AssertionError('device case failed; inspect preserved instrumentation output')
            value = json.loads(match.group(1))
            value['input_kind'] = 'offline_negative_fixture' if args.offline_fixture else 'actual_host_snapshots'
            if args.offline_fixture and (value['received_objects'] or value['network_explicitly_authorized']):
                raise AssertionError('offline fixtures must never be uploaded')
            if not value['production_policy_unchanged'] or mode != 'operations' and value['concurrent_captures'] < 1:
                raise AssertionError('production policy or comparison concurrency changed')
            adb('shell', 'am', 'force-stop', package)
            relative_output = value['output'].split('/' + package + '/', 1)[1]
            (args.output / ('case-' + str(index) + '-queue.tar')).write_bytes(
                adb('exec-out', 'run-as', package, 'tar', '-cf', '-', relative_output))
            results.append(value)
            durable_json(args.output / 'progress.json', dict(results=results, approved=False))
            if mode == 'operations':
                print('Device unchecked calls/deadlines measured; max_call_ms=',
                      round(value['maximum_observed_unchecked_call_ns'] / 1e6, 3), flush=True)
            else:
                print('Device resource case:', mode, count, limit,
                      'prepare_s=', round(value['prepare_ns'] / 1e9, 3),
                      'peak_MiB=', round(value['process_peak_bytes'] / 1048576, 1),
                      'fallbacks=', [o['fallback'] for o in value['outcomes']], flush=True)
        durable_json(args.output / 'result.json', dict(results=results, approved=False,
                     physical_device=True, production_merge_enabled=results[0].get('production_merge_enabled_before',False),
                     experimental_process_bytes=512 * 1024 * 1024,
                     experimental_increment_bytes=128 * 1024 * 1024))
    finally:
        adb('shell', 'am', 'force-stop', package)
        if created_reverse:
            adb('reverse', '--remove', port)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', type=Path, required=True)
    parser.add_argument('--pipeline', type=Path, required=True)
    parser.add_argument('--sources-tar', type=Path, required=True)
    parser.add_argument('--sources-list', type=Path, required=True)
    parser.add_argument('--instrumentation-apk', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--skip-install', action='store_true', help='Require exact installed APK bytes instead of installing again')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--offline-fixture', action='store_true', help='Only two-source offline negative fixture; forcibly excludes all network cases')
    mode.add_argument('--extended', action='store_true', help='Repeat normal comparison, late preparation deadlines and offline atomic-call measurements')
    mode.add_argument('--smoke', action='store_true', help='Offline two-source raw/merge preparation check that leaves the current production policy untouched')
    verify(parser.parse_args())
