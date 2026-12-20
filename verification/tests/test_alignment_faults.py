"""Destination preflight checks; no device, sockets or real signing input."""
import argparse
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_alignment_faults as verification


class FaultDestinationTest(unittest.TestCase):
    def construct(self, origin='http://127.0.0.1:8765', override=False, visible=None):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'runtime').mkdir()
            (root / 'ready.json').write_text(json.dumps(dict(port=8765, cycle_id='fixture-cycle')))

            class ObservedDevice:
                def __init__(self, *args):
                    self.metadata = dict(server_url=origin)

                def find(self, predicate, up):
                    for text in ('地址来源：用户覆盖地址' if override else '地址来源：包内默认地址',
                                 visible or origin):
                        node = ET.Element('node', text=text)
                        if predicate(node):
                            return node
                    raise AssertionError('expected authorized destination is not visible')

            with patch.object(verification, 'AlignmentDevice', ObservedDevice):
                return verification.DeviceFaultVerification(argparse.Namespace(
                    adb=Path('/fixture/adb'), pipeline=root, output=root / 'evidence'))

    def test_exact_visible_package_default_is_accepted(self):
        self.assertEqual(self.construct().origin, 'http://127.0.0.1:8765')

    def test_non_loopback_package_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, 'authorized loopback'):
            self.construct(origin='https://service.example.test')

    def test_user_override_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, 'package default'):
            self.construct(override=True)

    def test_different_effective_origin_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, 'not visible'):
            self.construct(visible='http://127.0.0.1:9999')


if __name__ == '__main__':
    unittest.main()
