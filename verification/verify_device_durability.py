"""Prepare/read exact boundaries for separately authorized manual forced restarts.

This program never issues reboot, power, uninstall or app-data-clear commands.
Stage commands wait while the user operates physical hardware. All uploads are
restricted to the same explicitly authorized private loopback pipeline.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'build_tool'))
from coverage_android.identity import durable_json


def verify(args):
    pipeline = args.pipeline.resolve()
    ready = json.loads((pipeline / 'ready.json').read_bytes())
    metadata = json.loads((pipeline / 'work/metadata.json').read_bytes())
    origin = 'http://127.0.0.1:' + str(ready['port'])
    if origin != metadata['server_url']:
        raise AssertionError('only the authorized private pipeline origin is allowed')
    if str(uuid.UUID(args.test_id)) != args.test_id:
        raise AssertionError('canonical test id required')
    args.output.mkdir(mode=0o700, parents=True, exist_ok=False)
    command = [str(args.adb)]
    package = metadata['application_id']

    def adb(*values, timeout=30):
        result = subprocess.run(command + list(values), capture_output=True, timeout=timeout)
        if result.returncode:
            raise RuntimeError('device unavailable; all evidence retained')
        return result.stdout

    installed = adb('shell', 'pm', 'path', 'platform.coverage.verification').decode().strip()
    if not installed.startswith('package:') or '\n' in installed:
        raise AssertionError('unexpected installed verification APK')
    raw = adb('exec-out', 'cat', installed[len('package:'):])
    if hashlib.sha256(raw).digest() != hashlib.sha256(args.instrumentation_apk.read_bytes()).digest():
        raise AssertionError('installed durability driver bytes differ')
    boot = adb('shell', 'cat', '/proc/sys/kernel/random/boot_id').decode().strip()
    uptime = adb('shell', 'cat', '/proc/uptime').decode().strip()
    boot_reason = {key: adb('shell', 'getprop', key).decode().strip()
                   for key in ('ro.boot.bootreason', 'sys.boot.reason')}
    boundary = 'no_backup/coverage-verification/' + args.test_id + '/boundary.json'
    info = dict(action=args.action, test_id=args.test_id, boot_id=boot,
                uptime=uptime, boot_reason=boot_reason, reboot_command_issued=False)
    if args.previous_stage:
        previous = json.loads(args.previous_stage.read_bytes())
        if previous['test_id'] != args.test_id or previous['boot_id'] == boot:
            raise AssertionError('actual intervening device reboot required')
    if args.action == 'stage_receipt':
        port = 'tcp:' + str(ready['port'])
        mappings = [line.split()[-2:] for line in adb('reverse', '--list').decode().splitlines()]
        if [port, port] not in mappings:
            if any(port in pair for pair in mappings):
                raise AssertionError('conflicting USB tunnel; not replacing it')
            adb('reverse', port, port)
            info['owned_usb_mapping_created'] = port
    args_command = command + ['shell', 'am', 'instrument', '-w', '-r',
        '-e', 'allowed_origin', origin, '-e', 'test_id', args.test_id,
        '-e', 'action', args.action,
        'platform.coverage.verification/platform.coverage.verification.DeviceDurabilityInstrumentation']
    with (args.output / 'instrumentation.log').open('wb') as log:
        process = subprocess.Popen(args_command, stdout=log, stderr=subprocess.STDOUT)
        if args.action.startswith('stage_'):
            expected = 'snapshot_durable' if args.action == 'stage_snapshot' else 'receipt_durable_before_retirement'
            end = time.monotonic() + 90
            while time.monotonic() < end:
                if process.poll() is not None:
                    raise AssertionError('stage driver failed before durable boundary')
                value = subprocess.run(command + ['exec-out', 'run-as', package, 'cat', boundary],
                                       capture_output=True, timeout=15)
                if value.returncode == 0:
                    try:
                        current = json.loads(value.stdout)
                    except (json.JSONDecodeError, UnicodeDecodeError):
                        # adb exec-out may report zero while run-as has no file yet.
                        time.sleep(.5)
                        continue
                    if current.get('stage') == expected:
                        info['boundary'] = current
                        durable_json(args.output / 'ready.json', info)
                        print('READY: ' + expected + '; waiting for separately authorized physical forced restart.', flush=True)
                        break
                time.sleep(.5)
            else:
                raise AssertionError('durable stage boundary not reached')
            # Do not issue force-stop or normal shutdown: those invalidate this evidence.
            try:
                process.wait(timeout=950)
            except subprocess.TimeoutExpired:
                raise AssertionError('manual forced restart not completed during the bounded test window')
            durable_json(args.output / 'stage-process-ended.json', dict(
                adb_exit=process.returncode, manual_reboot_must_be_verified_on_recovery=True))
        else:
            process.wait(timeout=180)
            raw = (args.output / 'instrumentation.log').read_bytes()
            match = re.search(rb'INSTRUMENTATION_RESULT: evidence=(\{[^\n]+\})', raw)
            if process.returncode or not match:
                raise AssertionError('durability recovery failed; inspect private log')
            info['boundary'] = json.loads(match.group(1))
            required = 'snapshot_recovered' if args.action == 'recover_snapshot' else 'receipt_recovered_and_retired'
            if not info['boundary'].get(required):
                raise AssertionError('expected recovery outcome missing')
            (args.output / 'test-queue.tar').write_bytes(adb('exec-out', 'run-as', package, 'tar', '-cf', '-',
                'no_backup/coverage-verification/' + args.test_id))
            durable_json(args.output / 'result.json', info)
            print('PASS: ' + args.action + '; actual boot identity changed.', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', type=Path, required=True)
    parser.add_argument('--pipeline', type=Path, required=True)
    parser.add_argument('--instrumentation-apk', type=Path, required=True)
    parser.add_argument('--test-id', required=True)
    parser.add_argument('--action', choices=('stage_snapshot', 'recover_snapshot', 'stage_receipt', 'recover_receipt'), required=True)
    parser.add_argument('--previous-stage', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    arguments = parser.parse_args()
    if arguments.action.startswith('recover_') and not arguments.previous_stage:
        parser.error('recovery requires the exact previous stage ready.json')
    verify(arguments)
