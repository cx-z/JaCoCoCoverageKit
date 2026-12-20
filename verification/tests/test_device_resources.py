"""Resource-driver source binding guards; never installs or contacts a device."""
import hashlib
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_device_resources import load_sources


class ResourceSourceTest(unittest.TestCase):
    def load(self, mutation=None):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            payload = b'opaque test bytes; source-binding tests do not decode exec'
            envelopes = []
            for i in range(2):
                metadata = dict(cycle_id='fixture-cycle', build_id='fixture-build',
                                device_id='fixture-device', application_id='fixture.app',
                                variant='debug', jacoco_version='0.8.16',
                                run_id='run-' + str(i), launch_id='launch-' + str(i))
                canonical = json.dumps(metadata, sort_keys=True, separators=(',', ':')).encode()
                envelopes.append(dict(metadata=metadata, size=len(payload),
                    sha256=hashlib.sha256(payload).hexdigest(),
                    metadata_sha256=hashlib.sha256(canonical).hexdigest(),
                    connection=dict(server_url='http://127.0.0.1:8765', run_upload_token='fixture')))
            if mutation:
                mutation(envelopes)
            sources = root / 'sources.tar'
            with tarfile.open(sources, 'w') as archive:
                for i, envelope in enumerate(envelopes):
                    for name, data in [('envelope.json', json.dumps(envelope).encode()),
                                       ('payload.exec', payload)]:
                        member = tarfile.TarInfo('no_backup/coverage-v1/source-' + str(i) + '/' + name)
                        member.size = len(data);archive.addfile(member, io.BytesIO(data))
            selection = root / 'selection.json'
            selection.write_text(json.dumps(dict(paths=['source-0', 'source-1'])))
            return load_sources(sources, selection, dict(cycle_id='fixture-cycle'),
                                'http://127.0.0.1:8765', 2)

    def test_exact_cross_launch_sources(self):
        self.assertEqual(len(self.load()), 2)

    def test_payload_digest_mismatch(self):
        with self.assertRaisesRegex(AssertionError, 'source changed'):
            self.load(lambda e: e[1].update(sha256='0' * 64))

    def test_metadata_digest_mismatch(self):
        with self.assertRaisesRegex(AssertionError, 'metadata binding'):
            self.load(lambda e: e[1].update(metadata_sha256='0' * 64))

    def test_other_destination(self):
        with self.assertRaisesRegex(AssertionError, 'destination'):
            self.load(lambda e: e[1]['connection'].update(server_url='https://example.test'))

    def test_duplicate_source(self):
        with self.assertRaisesRegex(AssertionError, 'duplicate'):
            self.load(lambda e: e.__setitem__(1, e[0]))

    def test_different_build_does_not_establish_one_maximum_group(self):
        with self.assertRaisesRegex(AssertionError, 'one exact source group'):
            self.load(lambda e: e[1]['metadata'].update(build_id='another-build'))


if __name__ == '__main__':
    unittest.main()
