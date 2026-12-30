"""Exercise the public entry, portable paths, and registration without a server checkout."""

import argparse
import ast
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from coverage_android.__main__ import package, register
from coverage_android.identity import durable_json, encoded, file_digest


class IndependentTests(unittest.TestCase):
    def test_dependency_boundary(self):
        root = Path(__file__).resolve().parents[1]
        for package_path in ('android_materials', 'coverage_android'):
            for file in (root/package_path).glob('*.py'):
                source = file.read_text()
                for node in ast.walk(ast.parse(source)):
                    if isinstance(node, ast.Import):
                        names = [alias.name for alias in node.names]
                    elif isinstance(node, ast.ImportFrom):
                        names = [node.module or '']
                    else:
                        continue
                    for name in names:
                        self.assertNotIn(name.split('.')[0], ('ioscoverage', 'companion_paths'))
                        if package_path == 'android_materials':
                            self.assertNotEqual(name.split('.')[0], 'coverage_android')
                for marker in ('COVERAGE_SERVER_ROOT', '/Applications/', '/private/tmp', 'xcrun', 'sys.path'):
                    self.assertNotIn(marker, source)

    def test_resume_only_accepts_frozen_objects_and_get_ready(self):
        with tempfile.TemporaryDirectory(prefix="kit with spaces ") as tmp:
            root = Path(tmp).resolve()
            meta = dict(build_id="one", cycle_id="cycle", server_url="http://localhost:1")
            durable_json(root/'context.json', dict(metadata=meta))
            durable_json(root/'metadata.json', meta)
            with ZipFile(root/'app.apk', 'w') as apk:
                apk.writestr('assets/coverage/build.json', encoded(meta))
            (root/'analysis_bundle.zip').write_bytes(b'frozen')
            fields = {}
            for key, name in [('apk','app.apk'), ('analysis_bundle','analysis_bundle.zip')]:
                path = root/name
                fields[key] = dict(filename=name, sha256=file_digest(path), size=path.stat().st_size)
            manifest = dict(build_id="one", cycle_id="cycle", artifacts=fields)
            durable_json(root/'manifest.json', manifest)
            args = argparse.Namespace(work=root, distribution=root/'out', apksigner=root/'bin/apksigner',
                                      resume=True, config=None)
            with patch('coverage_android.__main__.client') as factory, patch('subprocess.run') as run:
                client = factory.return_value
                client.register.return_value = dict(build_id="one", cycle_id="cycle", artifact_state="ready")
                client.register.side_effect = TimeoutError('lost response')
                with self.assertRaises(TimeoutError):
                    package(args)
                self.assertEqual(args.phase, 'POST')
                self.assertFalse(args.distribution.exists())
                client.register.side_effect = None
                client.request.return_value = dict(build=dict(manifest=manifest,artifact_state='invalid'))
                with self.assertRaises(ValueError):
                    register(args)
                self.assertFalse(args.distribution.exists())
                run.assert_not_called()
                client.request.return_value['build']['artifact_state'] = 'ready'
                run.side_effect = OSError('signer unavailable')
                with self.assertRaises(OSError):
                    package(args)
                self.assertEqual(args.phase, 'SIGNATURE')
                self.assertFalse(args.distribution.exists())
                run.reset_mock(side_effect=True)
                with patch.dict(os.environ, JAVA_HOME=str(root)), patch('builtins.print') as output:
                    package(args)
                run.assert_called_once_with([str(args.apksigner),'verify',str(root/'app.apk')],
                                            capture_output=True, check=True, timeout=60)
                self.assertEqual((root/'out/app.apk').read_bytes(), (root/'app.apk').read_bytes())
                self.assertTrue((root/'out/verified.json').is_file())
                output.assert_called_once()
                (root/'analysis_bundle.zip').write_bytes(b'edited')
                with self.assertRaises(ValueError):
                    register(args)
                self.assertEqual(client.register.call_count, 4)

    def test_distribution_rename_sync_failure_and_conflicts(self):
        from coverage_android.__main__ import publish_distribution, sync_directory
        with tempfile.TemporaryDirectory() as base:
            root = Path(base).resolve()
            apk = root/'original'
            apk.write_bytes(b'original')
            dest = root/'dist'
            manifest = dict(build_id='test', artifacts=dict(apk=dict(size=8, sha256=file_digest(apk))))
            def lose_ack(path):
                if path == root:
                    raise OSError('interrupted')
                sync_directory(path)
            with patch('coverage_android.__main__.sync_directory', side_effect=lose_ack), self.assertRaises(OSError):
                publish_distribution(dest, apk, manifest)
            original = (dest/'app.apk').stat().st_ino
            publish_distribution(dest, apk, manifest)
            self.assertEqual(original, (dest/'app.apk').stat().st_ino)
            link = root/'alias'
            link.symlink_to(dest)
            with self.assertRaises(ValueError):
                publish_distribution(link, apk, manifest)
            with self.assertRaises(ValueError):
                publish_distribution(dest, apk, dict(manifest, build_id='different'))
            (dest/'app.apk').write_bytes(b'conflict')
            with self.assertRaises(ValueError):
                publish_distribution(dest, apk, manifest)
            self.assertEqual((dest/'app.apk').read_bytes(), b'conflict')

    def test_recovery_codes(self):
        from coverage_android.__main__ import failure
        with tempfile.TemporaryDirectory() as tmp:
            args = argparse.Namespace(command='package', work=Path(tmp))
            for phase, token in [('KIT','provider'),('GIT','clean'),('BUILD','new Build ID'),
                                 ('FINALIZE','finalize'),('POST','--resume'),('SIGNATURE','--resume'),
                                 ('GET_READY','--resume'),('DISTRIBUTION','--resume')]:
                args.phase = phase
                self.assertIn(token, failure(args))
            (args.work/'manifest.json').touch()
            args.phase = 'FINALIZE'
            self.assertIn('--resume', failure(args))

    def test_build_and_finalize_refuse_substitution_before_checkout(self):
        from coverage_android.__main__ import build, finalize, SOURCE_SCOPE_CONTRACT
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            args = argparse.Namespace(work=work, helper=work/'inventory')
            frozen = dict(engine_sha256='1'*64, release_sha256='2'*64)
            durable_json(work/'metadata.json', {})
            durable_json(work/'context.json', dict(metadata={}, source_scope_contract=SOURCE_SCOPE_CONTRACT,
                                                   installation=frozen))
            for gate in [build, finalize]:
                for key in frozen:
                    with patch('coverage_android.__main__.installation', return_value=dict(frozen, **{key:'a'*64})), \
                            patch('coverage_android.__main__.verify_repository') as checkout, self.assertRaises(ValueError):
                        gate(args)
                    checkout.assert_not_called()
