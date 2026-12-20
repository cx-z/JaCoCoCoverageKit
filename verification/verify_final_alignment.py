"""Installed final host: default merge, real receipts/retirement and explicit raw switch.

Requires separate installation authorization and an exact already installed APK.
Only the supplied private loopback pipeline receives real Run uploads. This tool
never installs, reboots, clears data, changes production budgets or injects exec.
"""
import argparse
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import time
import uuid

sys.path[:0] = [str(Path(__file__).resolve().parent),
               str(Path(__file__).resolve().parents[1] / 'build_tool')]
from alignment_device import AlignmentDevice
from coverage_android.identity import durable_json
from coverage_android.paths import SERVER_ROOT
sys.path.insert(0, str(SERVER_ROOT))
from ioscoverage.runtime import RuntimePaths


def verify(args):
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    d = AlignmentDevice(args.adb, args.pipeline, args.output)
    ready = json.loads((args.pipeline / 'ready.json').read_bytes())
    origin = 'http://127.0.0.1:' + str(ready['port'])
    if origin != d.metadata['server_url']:
        raise AssertionError('only the exact authorized loopback origin is allowed')
    service = (args.pipeline / 'runtime').resolve().parent
    paths = RuntimePaths.from_root(service / 'runtime')
    installed = d.call('shell', 'pm', 'path', d.package).decode().strip()
    if not installed.startswith('package:') or '\n' in installed:
        raise AssertionError('unexpected target APK layout')
    actual = d.call('exec-out', 'cat', installed[len('package:'):], timeout=90)
    if hashlib.sha256(actual).digest() != hashlib.sha256(Path(ready['apk']).read_bytes()).digest():
        raise AssertionError('installed final APK differs from registered artifact')
    del actual

    def runs():
        with sqlite3.connect(paths.database) as db:
            return {row[0]: json.loads(row[1]) for row in db.execute('SELECT id,metadata_json FROM runs')}

    def merge_switch(expected):
        node = d.find(lambda n: n.get('text') == '同 Build 跨启动合并（影响下次上传）', up=True)
        if node.get('enabled') != 'true' or (node.get('checked') == 'true') != expected:
            raise AssertionError('real console merge policy differs from the validated default/choice')
        return node

    def open_console():
        d.debug();d.console()
        source = d.find(lambda n: n.get('text', '').startswith('地址来源：'), up=True)
        if source.get('text') != '地址来源：包内默认地址':
            raise AssertionError('a user override must not redirect isolated uploads')
        d.find(lambda n: n.get('text') == origin, up=True)

    def retired(source):
        rid = source['envelope']['metadata']['run_id']
        for name in (source['directory'], 'no_backup/coverage-v1/receipts/' + rid + '.json'):
            result = subprocess.run(d.command + ['shell', 'run-as', d.package, 'test', '-e', name],
                                    capture_output=True, timeout=20)
            if result.returncode != 1:
                raise AssertionError('strictly confirmed local object was not completely retired')

    def verify_delivery(sources, accepted):
        declarations = {}
        for metadata in accepted.values():
            for source in metadata.get('aggregation', {}).get('sources', []):
                declarations[source['run_id']] = source
        for rid, source in sources.items():
            envelope = source['envelope'];m = envelope['metadata']
            if rid in accepted:
                if accepted[rid] != m:
                    raise AssertionError('direct source metadata was rebound')
                payload = paths.data_dir / 'cycles' / d.cycle / 'runs' / rid / 'payload.exec'
                if payload.read_bytes() != source['payload']:
                    raise AssertionError('direct server bytes differ from original')
            else:
                declared = declarations[rid]
                for key in ('run_id', 'launch_id', 'process_id', 'captured_at'):
                    if declared[key] != m[key]:
                        raise AssertionError('aggregate source identity changed')
                for key in ('size', 'sha256', 'metadata_sha256'):
                    if declared[key] != envelope[key]:
                        raise AssertionError('aggregate source binding changed')
            retired(source)

    port = 'tcp:' + str(ready['port'])
    mappings = [line.split()[-2:] for line in d.call('reverse', '--list').decode().splitlines()]
    if any(port in pair and pair != [port, port] for pair in mappings):
        raise AssertionError('conflicting USB mapping')
    if [port, port] not in mappings:
        d.call('reverse', port, port)
    durable_json(service / 'fault.json', dict(id='final-alignment-normal', mode='normal'))
    before = runs()
    if args.existing_execution:
        # A previous real UI batch may hit the lifetime RSS guard. Do not raise
        # it or revive confirmed sources: retain only genuine later pending.
        d.stop();first = d.snapshot(label='preserved-real-pending')
        if not first:
            raise AssertionError('preserved actual execution sources required')
        d.start()
    else:
        d.start();d.debug()
        for text in ('验收 Java A', '验收 Kotlin A', '验收 JVM'):
            d.tap_text(text)
        d.call('shell', 'input', 'keyevent', '3');time.sleep(1);d.stop()
        first = d.snapshot(label='final-first-launch')
        if not first:
            raise AssertionError('first real initialization/background source missing')
        d.start();d.debug()
        for text in ('验收 Java B', '验收 Kotlin B', '验收 JVM'):
            d.tap_text(text)
    open_console();merge_switch(True)
    if runs() != before:
        raise AssertionError('launch/navigation/default merge switch performed implicit upload')
    frozen = d.snapshot(label='final-before-merge-upload')
    pid = d.call('shell', 'pidof', d.package).decode().strip()
    if not pid.isdigit():
        raise AssertionError('expected one actual main process')
    (args.output / 'before-upload-process-memory.txt').write_bytes(
        d.call('exec-out', 'run-as', d.package, 'cat', '/proc/' + pid + '/status'))
    if len({s['envelope']['metadata']['launch_id'] for s in frozen.values()}) < 2:
        raise AssertionError('real cross-launch sources missing')
    # Hold only this new Build's first response after actual server commit. Pull
    # the exact frozen originals before strict confirmation retires them.
    hold_id = str(uuid.uuid4())
    durable_json(service / 'fault.json', dict(id=hold_id, mode='hold', build_id=d.build))
    d.upload()
    def held():
        event = service / 'fault-event.json'
        if event.exists():
            value = json.loads(event.read_bytes())
            if value['id'] == hold_id and value['mode'] == 'hold' and value['build_id'] == d.build:
                return value
    try:
        event = d.wait(held, 180)
        current = runs()[event['run_id']]
        if 'aggregation' not in current:
            raise AssertionError('actual final SDK used raw fallback; inspect preserved UI/resource evidence')
        exact = d.snapshot(label='inflight-exact-aggregate-sources')
        frozen.update(exact)
        comparison = args.output / 'actual-aggregate'
        comparison.mkdir(mode=0o700)
        descriptors = []
        for index, declared in enumerate(current['aggregation']['sources']):
            source = exact[declared['run_id']]
            name = 'source-' + str(index) + '.exec'
            (comparison / name).write_bytes(source['payload'])
            envelope = source['envelope']
            descriptors.append(dict(path=name, metadata=envelope['metadata'], size=envelope['size'],
                                    sha256=envelope['sha256'], metadata_sha256=envelope['metadata_sha256']))
        (comparison / 'sources.json').write_text(json.dumps(descriptors))
        (comparison / 'metadata.json').write_text(json.dumps(current))
        stored = paths.data_dir / 'cycles' / d.cycle / 'runs' / event['run_id'] / 'payload.exec'
        (comparison / 'merged.exec').write_bytes(stored.read_bytes())
        # Only declared frozen sources belong to this batch; later periodic captures do not.
        declared_ids = {s['run_id'] for s in current['aggregation']['sources']}
        frozen = {rid: source for rid, source in frozen.items() if rid in declared_ids}
    finally:
        (service / ('release-' + hold_id)).touch()
        durable_json(service / 'fault.json', dict(id='final-alignment-normal', mode='normal'))
    d.wait(d.finished, 240)
    status = d.status();(args.output / 'merge-status.txt').write_text(status)
    accepted = runs()
    if any(accepted.get(rid) != m for rid, m in before.items()):
        raise AssertionError('a prior server Run identity changed')
    aggregates = [m for rid, m in accepted.items() if rid not in before and
                  m['build_id'] == d.build and 'aggregation' in m]
    if not aggregates:
        raise AssertionError('final runtime did not submit an actual aggregate; inspect budget/fallback evidence')
    verify_delivery(frozen, accepted)
    node = merge_switch(True);d.tap_node(node)
    d.wait(lambda: d.find(lambda n: n.get('text') == '同 Build 跨启动合并（影响下次上传）', up=True).get('checked') == 'false')
    before_raw = runs()
    if before_raw != accepted:
        raise AssertionError('turning merge off sent a request')
    d.upload();d.wait(d.finished, 180)
    raw = {rid: m for rid, m in runs().items() if rid not in before_raw}
    if not raw or any('aggregation' in m for m in raw.values()):
        raise AssertionError('explicit merge-off operation did not use original Runs')
    (args.output / 'raw-status.txt').write_text(d.status())
    merge_switch(False)
    after_raw = runs();d.stop();d.start();open_console();merge_switch(True)
    if runs() != after_raw:
        raise AssertionError('new process default performed implicit upload')
    d.stop()
    result = dict(exact_registered_apk_installed=True, normal_activity_launch=True,
        real_cross_launch_sources=True, executed_fixture_buttons=not args.existing_execution,
        preserved_real_execution_sources=args.existing_execution, new_process_default_merge_enabled=True,
        no_implicit_uploads=True, real_runtime_aggregate_receipts=len(aggregates),
        original_sources_confirmed_and_fully_retired=len(frozen),
        explicit_merge_off_raw_objects=len(raw), switch_did_not_network=True,
        new_process_restored_default=True, app_left_stopped=True,
        production_budget_overridden=False, old_builds_and_permanent_sources_not_rebound=True)
    durable_json(args.output / 'result.json', result)
    print('PASS: actual final SDK default aggregate upload, exact-source retirement and explicit raw switch.', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', type=Path, required=True)
    parser.add_argument('--pipeline', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--existing-execution', action='store_true', help='Keep genuine later pending and use a fresh App process after an observed RSS fallback')
    verify(parser.parse_args())
