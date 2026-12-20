"""Exercise real raw SDK failures against an explicitly authorized loopback pipeline.

Requires the isolated package to be installed and its SDK console already open.
Only the disposable server's response fault file changes; SDK files are read-only.
Real-device reboot, queue fabrication, production policy and deployments are excluded.
"""
import argparse
import json
from pathlib import Path
import sys
import subprocess
import uuid

sys.path[:0] = [str(Path(__file__).resolve().parent),
               str(Path(__file__).resolve().parents[1] / 'build_tool')]
from alignment_device import AlignmentDevice
from coverage_android.identity import durable_json


class DeviceFaultVerification:
    """Own sequential UI operations and exact-source assertions for one private service."""
    def __init__(self, args):
        self.pipeline = args.pipeline.resolve()
        self.service = (self.pipeline / 'runtime').resolve().parent
        self.output = args.output.resolve()
        self.output.mkdir(mode=0o700, parents=True, exist_ok=False)
        self.device = AlignmentDevice(args.adb, self.pipeline, self.output)
        ready = json.loads((self.pipeline / 'ready.json').read_bytes())
        actual = json.loads((self.service / 'ready.json').read_bytes())
        if actual['port'] != ready['port'] or actual['cycle_id'] != ready['cycle_id']:
            raise AssertionError('Build view does not belong to the isolated service')
        self.origin = 'http://127.0.0.1:' + str(ready['port'])
        self.port = 'tcp:' + str(ready['port'])
        if self.device.metadata['server_url'] != self.origin:
            raise AssertionError('pipeline is outside the authorized loopback destination')
        source = self.device.find(lambda n: n.get('text', '').startswith('地址来源：'), up=True)
        if source.get('text') != '地址来源：包内默认地址':
            raise AssertionError('restore the isolated package default before fault verification')
        self.device.find(lambda n: n.get('text') == self.origin, up=True)
        self.results = []
        self.held = set()

    def events(self, identifier):
        path = self.service / 'http-receipts.jsonl'
        return [json.loads(line) for line in path.read_text().splitlines()
                if json.loads(line)['id'] == identifier] if path.exists() else []

    def fault(self, mode, source=None):
        identifier = str(uuid.uuid4())
        command = dict(id=identifier, mode=mode)
        if source is not None:
            command['run_id'] = source['envelope']['metadata']['run_id']
        durable_json(self.service / 'fault.json', command)
        if mode == 'hold':
            self.held.add(identifier)
        return identifier

    def sources(self):
        objects = self.device.snapshot()
        for source in objects.values():
            if source['envelope']['connection']['server_url'] != self.origin:
                raise AssertionError('source destination is not authorized')
        return objects

    def candidate(self):
        def available():
            return next((s for s in self.sources().values()
                         if s['payload'] is not None and
                         (s['state'] or {}).get('status') != 'failed_permanent'), None)
        return self.device.wait(available, 45)

    def retained(self, source, expected=None):
        rid = source['envelope']['metadata']['run_id']
        current = self.sources()[rid]
        if current['payload'] != source['payload'] or current['envelope'] != source['envelope']:
            raise AssertionError('immutable source changed')
        if expected and current['state']['status'] != expected:
            raise AssertionError('incorrect persisted failure category')
        return current

    def retired(self, source):
        """Require full object/confirmation absence, not just an absent manifest."""
        rid = source['envelope']['metadata']['run_id']
        for path in (source['directory'], 'no_backup/coverage-v1/receipts/' + rid + '.json'):
            result = subprocess.run(
                self.device.command + ['shell', 'run-as', self.device.package, 'test', '-e', path],
                capture_output=True, timeout=20)
            if result.returncode != 1:
                raise AssertionError('confirmed local responsibility was not fully retired')

    def upload(self):
        self.device.upload()
        self.device.wait(self.device.finished, 180)

    def record(self, result):
        self.results.append(result)
        durable_json(self.output / 'progress.json', dict(results=self.results))
        print('Verified real-device case: ' + result['mode'], flush=True)

    def retryable(self, mode):
        source = self.candidate()
        identifier = self.fault(mode, source)
        before = set(self.sources())
        self.device.upload()
        self.device.wait(self.device.finished, 180)
        events = self.events(identifier)
        targeted = [e for e in events if e['mode'] == mode]
        if len(targeted) != 3 or len({(e['run_id'], e['size'], e['sha256'], e['metadata_sha256']) for e in targeted}) != 1:
            raise AssertionError('retry did not preserve the exact source for three attempts')
        self.retained(source, 'failed_retryable')
        concurrent = len(set(self.sources()) - before)
        if mode == 'hold' and not concurrent:
            raise AssertionError('periodic capture did not continue during real read timeouts')
        (self.service / ('release-' + identifier)).touch()
        self.fault('normal')
        self.upload()
        self.retired(source)
        self.record(dict(mode=mode, attempts=3, exact_source_retry=True,
                                 concurrent_snapshots=concurrent, recovered_and_retired=True))

    def permanent(self, mode):
        source = self.candidate()
        identifier = self.fault(mode, source)
        self.upload()
        self.retained(source, 'failed_permanent')
        if len([e for e in self.events(identifier) if e['mode'] == mode]) != 1:
            raise AssertionError('permanent failure retried')
        self.device.stop()
        self.device.start()
        self.device.debug()
        self.device.console()
        self.retained(source, 'failed_permanent')
        normal = self.fault('normal')
        self.upload()
        rid = source['envelope']['metadata']['run_id']
        if any(e['run_id'] == rid for e in self.events(normal)):
            raise AssertionError('permanent source was automatically retried after process restart')
        self.retained(source, 'failed_permanent')
        self.record(dict(mode=mode, persisted_across_process_restart=True,
                                 automatic_retry=False, original_retained=True))

    def interrupted(self):
        source = self.candidate()
        identifier = self.fault('hold', source)
        self.device.upload()
        self.device.wait(lambda: any(e['mode'] == 'hold' for e in self.events(identifier)), 60)
        self.retained(source, 'uploading')
        self.device.stop()
        (self.service / ('release-' + identifier)).touch()
        self.fault('normal')
        self.device.start()
        self.device.debug()
        self.device.console()
        self.retained(source)
        normal = self.fault('normal')
        self.upload()
        rid = source['envelope']['metadata']['run_id']
        replays = [e for e in self.events(normal) if e['run_id'] == rid]
        if len(replays) != 1 or not replays[0]['idempotent_replay']:
            raise AssertionError('response loss did not recover through an exact committed replay')
        self.retired(source)
        self.record(dict(mode='process_exit_before_receipt', exact_replay=True,
                                 recovered_and_retired=True, sudden_reboot=False))

    def disconnected(self):
        """Disconnect only the owned loopback tunnel, preserving the phone's network settings."""
        source = self.candidate()
        identifier = self.fault('normal')
        mappings = [line.split()[-2:] for line in self.device.call('reverse', '--list').decode().splitlines()]
        if [self.port, self.port] not in mappings:
            raise AssertionError('owned loopback tunnel is unavailable')
        self.device.call('reverse', '--remove', self.port)
        try:
            self.upload()
            self.retained(source, 'failed_retryable')
            if self.events(identifier):
                raise AssertionError('disconnected request reached the service')
        finally:
            self.device.call('reverse', self.port, self.port)
        self.upload()
        self.retired(source)
        self.record(dict(mode='loopback_tunnel_disconnected', original_retained=True,
                         recovered_and_retired=True, phone_network_settings_changed=False))

    def run(self):
        try:
            self.retryable('http_500')
            self.permanent('wrong_receipt')
            self.permanent('http_409')
            self.retryable('hold')
            self.interrupted()
            self.disconnected()
            durable_json(self.output / 'result.json', dict(results=self.results,
                         production_merge_enabled=False, sudden_reboot_verified=False))
            print('PASS: real-device raw retries, permanent retention and process-exit recovery.', flush=True)
        finally:
            # Release only this verifier's response holds, even when observation fails.
            for identifier in self.held:
                (self.service / ('release-' + identifier)).touch()
            self.fault('normal')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', type=Path, required=True)
    parser.add_argument('--pipeline', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    DeviceFaultVerification(parser.parse_args()).run()
