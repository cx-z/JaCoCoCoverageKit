"""Failure gates use actual Git/disk state; HTTP identities are controlled per case."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import uuid

from coverage_android.identity import freeze_repository, verify_repository, durable_json, durable_copy
from coverage_android.__main__ import prepare, register, verify_frozen_contract
from coverage_android.transport import PackagingClient, PackagingUpgradeRequired


class PackagingGatesTests(unittest.TestCase):
    def setUp(self):
        engine = patch('coverage_android.__main__.installation', return_value={
            'engine_sha256': '1'*64, 'release_sha256': '2'*64})
        engine.start()
        self.addCleanup(engine.stop)
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "-q")
        (self.repo / "Source.java").write_text("class Source {}\n")
        self.git("add", ".")
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.test", "commit", "-qm", "fixture")

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.repo), *args], check=True, capture_output=True).stdout

    def test_zip_and_native_lfs_require_exact_materialization(self):
        import hashlib
        for suffix in ('.zip', '.so'):
            path = self.repo/('fixture'+suffix)
            raw = b'dependency'
            pointer = ('version https://git-lfs.github.com/spec/v1\noid sha256:' +
                       hashlib.sha256(raw).hexdigest() + '\nsize 10\n').encode()
            for data in (pointer, pointer.replace(b'size 10', b'size bad')):
                path.write_bytes(data)
                self.git('add', path.name)
                self.git('-c','user.name=Test','-c','user.email=test@example.test','commit','-qm','pointer')
                with self.assertRaises(ValueError):
                    freeze_repository(self.repo)
                self.git('update-index','--assume-unchanged',path.name)
                path.write_bytes(raw)
                if data == pointer:
                    self.assertEqual(freeze_repository(self.repo)['files'][path.name],hashlib.sha256(raw).hexdigest())
                else:
                    with self.assertRaises(ValueError):
                        freeze_repository(self.repo)
                self.git('update-index','--no-assume-unchanged',path.name)
            self.git('rm','-q','-f',path.name)
            self.git('-c','user.name=Test','-c','user.email=test@example.test','commit','-qm','next fixture')

    def test_checkout_and_head_changes_are_rejected(self):
        snapshot = freeze_repository(self.repo)
        verify_repository(snapshot)
        (self.repo / "Source.java").write_text("class Other {}\n")
        with self.assertRaises(ValueError):
            verify_repository(snapshot)

    def test_assume_unchanged_cannot_hide_stale_classes(self):
        self.git("update-index", "--assume-unchanged", "Source.java")
        (self.repo / "Source.java").write_text("class Wrong {}\n")
        self.assertEqual(b"", self.git("status", "--porcelain"))
        with self.assertRaises(ValueError):
            freeze_repository(self.repo)

    def test_untracked_source_is_not_silently_ignored(self):
        (self.repo / "Other.kt").write_text("class Other")
        with self.assertRaises(ValueError):
            freeze_repository(self.repo)

    def test_symlink_is_frozen_without_following_target(self):
        (self.repo / "link").symlink_to("Source.java")
        self.git("add", "link")
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.test", "commit", "-qm", "link")
        snapshot = freeze_repository(self.repo)
        self.assertTrue(snapshot["files"]["link"].startswith("symlink:"))
        (self.repo / "link").unlink()
        (self.repo / "link").symlink_to("/tmp")
        with self.assertRaises(ValueError):
            verify_repository(snapshot)

    def test_context_is_private_and_not_reusable(self):
        path = self.root / "private.json"
        durable_json(path, {"secret": "fixture"})
        self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        self.assertEqual(json.loads(path.read_bytes()), {"secret": "fixture"})

    def test_artifact_exact_recovery_and_conflict_are_immutable(self):
        source = self.root / 'source'
        source.write_bytes(b'original')
        target = self.root / 'artifact'
        durable_copy(source,target)
        durable_copy(source,target)
        self.assertEqual(target.read_bytes(),b'original')
        source.write_bytes(b'changed')
        with self.assertRaises(ValueError):
            durable_copy(source,target)
        self.assertEqual(target.read_bytes(),b'original')

    def test_prepare_requires_separate_credentials_and_exact_cycle_head(self):
        config = dict(repository=str(self.repo), server_url="http://localhost:1", cycle_id=str(uuid.uuid4()),
            target_ref="HEAD", app_project=":app", variant="primaryDebug", application_id="coverage.fixture",
            version_name="1", version_code=1, toolchain=dict(agp="8.10.1",gradle="8.13",kotlin="1.8.10",jdk="21"))
        config_path = self.root / "config.json"
        config_path.write_text(json.dumps(config))
        args = argparse.Namespace(config=config_path, work=self.root / "work")
        with patch.dict(os.environ, COVERAGE_PACKAGING_TOKEN="same", COVERAGE_RUN_UPLOAD_TOKEN="same"):
            with self.assertRaises(ValueError):
                prepare(args)
        with patch.dict(os.environ, COVERAGE_PACKAGING_TOKEN="packaging", COVERAGE_RUN_UPLOAD_TOKEN="run"), patch("coverage_android.__main__.client") as factory:
            transport = factory.return_value
            transport.request.side_effect = [dict(platforms=dict(android=dict(registration=True,build_schema=2,source_scope_contract="android-source-scope/1"))),
                                              dict(cycle=dict(head_sha="0"*40,status="active"))]
            with self.assertRaises(ValueError):
                prepare(args)
            self.assertFalse(args.work.exists())
            transport.request.side_effect = [dict(platforms=dict(android=dict(registration=True,build_schema=2,source_scope_contract="android-source-scope/1"))),
                dict(cycle=dict(head_sha=self.git("rev-parse","HEAD").decode().strip(),status="active",round_confirmation="frozen-new-round"))]
            prepare(args)
            self.assertNotIn(b"packaging", (args.work / "context.json").read_bytes())
            self.assertEqual(json.loads((args.work/"context.json").read_bytes())["round_confirmation"],"frozen-new-round")
            self.assertNotIn("round_confirmation",json.loads((args.work/"metadata.json").read_bytes()))
            with self.assertRaises(FileExistsError):
                args.work.mkdir(exist_ok=False)

    def test_old_server_is_rejected_before_creating_context(self):
        config = dict(repository=str(self.repo), server_url="http://localhost:1", cycle_id=str(uuid.uuid4()),
            target_ref="HEAD", app_project=":app", variant="debug", application_id="coverage.fixture",
            version_name="1", version_code=1, toolchain=dict(agp="8.10.1",gradle="8.13",kotlin="1.8.10",jdk="21"))
        config_path = self.root / "config.json"
        config_path.write_text(json.dumps(config))
        for contract in (None, "unknown"):
            args = argparse.Namespace(config=config_path, work=self.root / "unsupported-work")
            capability = dict(registration=True, build_schema=2)
            if contract is not None: capability["source_scope_contract"] = contract
            with patch.dict(os.environ, COVERAGE_PACKAGING_TOKEN="packaging", COVERAGE_RUN_UPLOAD_TOKEN="run"), patch("coverage_android.__main__.client") as factory:
                factory.return_value.request.return_value = dict(platforms=dict(android=capability))
                with self.assertRaises(PackagingUpgradeRequired): prepare(args)
                self.assertFalse(args.work.exists())
                self.assertEqual(factory.return_value.request.call_count, 1)

    def test_prepare_preserves_supported_jdk_and_rejects_unsupported_versions(self):
        config = dict(repository=str(self.repo), server_url="http://localhost:1", cycle_id=str(uuid.uuid4()),
            target_ref="HEAD", app_project=":app", variant="debug", application_id="coverage.fixture",
            version_name="1", version_code=1, toolchain=dict(agp="8.10.1", gradle="8.13", kotlin="1.8.10", jdk="17"))
        config_path = self.root / "config.json"
        for jdk in ("17", "21", "11", "16", "22"):
            with self.subTest(jdk=jdk):
                config["toolchain"]["jdk"] = jdk
                config_path.write_text(json.dumps(config))
                args = argparse.Namespace(config=config_path, work=self.root / ("work-" + jdk))
                with patch.dict(os.environ, COVERAGE_PACKAGING_TOKEN="packaging", COVERAGE_RUN_UPLOAD_TOKEN="run"), \
                        patch("coverage_android.__main__.client") as factory:
                    factory.return_value.request.side_effect = [
                        dict(platforms=dict(android=dict(registration=True, build_schema=2,
                            source_scope_contract="android-source-scope/1"))),
                        dict(cycle=dict(head_sha=self.git("rev-parse", "HEAD").decode().strip(), status="active"))]
                    if jdk in ("17", "21"):
                        prepare(args)
                        context = json.loads((args.work / "context.json").read_bytes())
                        self.assertEqual(context["toolchain"]["jdk"], jdk)
                    else:
                        with self.assertRaises(ValueError):
                            prepare(args)
                        factory.assert_not_called()
                        self.assertFalse(args.work.exists())

    def test_endpoint_cannot_redirect_credentials_via_url_fields(self):
        for url in ("http://user:password@host", "https://host/path", "https://host?token=x", "file:///tmp/test"):
            with self.assertRaises(ValueError):
                PackagingClient(url, "fixture")

    def test_prepare_accepts_unflavored_debug_and_keeps_release_rejected(self):
        """Exercise prepare's real gate without network or prebuilt SDK dependencies."""
        sdk = self.root/'sdk'
        for relative,raw in [('helper/engine-profile.json',b'{}'),
                ('runtime/build/outputs/aar/coverage-runtime-debug.aar',b'fixture-runtime'),
                ('gradle/coverage.init.gradle',b'fixture-plugin')]:
            path = sdk/relative
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_bytes(raw)
        config = dict(repository=str(self.repo),server_url='http://localhost:1',cycle_id=str(uuid.uuid4()),
            target_ref='HEAD',app_project=':app',variant='debug',application_id='coverage.fixture',
            version_name='1',version_code=1,toolchain=dict(agp='8.10.1',gradle='8.13',kotlin='1.8.10',jdk='21'))
        config_path = self.root/'config.json'
        for index,variant in enumerate(('debug','primaryDebug','release','primaryRelease','Debug','primarydebug','debug/../release')):
            with self.subTest(variant=variant), patch('coverage_android.__main__.SDK',sdk), patch.dict(
                    os.environ,COVERAGE_PACKAGING_TOKEN='packaging',COVERAGE_RUN_UPLOAD_TOKEN='run'), patch(
                    'coverage_android.__main__.client') as factory:
                config['variant'] = variant
                config_path.write_text(json.dumps(config))
                args = argparse.Namespace(config=config_path,work=self.root/('variant-work-'+str(index)))
                transport = factory.return_value
                transport.request.side_effect = [dict(platforms=dict(android=dict(registration=True,build_schema=2,source_scope_contract="android-source-scope/1"))),
                    dict(cycle=dict(head_sha=self.git('rev-parse','HEAD').decode().strip(),status='active'))]
                if variant in ('debug','primaryDebug'):
                    prepare(args)
                    self.assertEqual(json.loads((args.work/'metadata.json').read_bytes())['variant'],variant)
                else:
                    with self.assertRaisesRegex(ValueError,'Debug variant'):
                        prepare(args)
                    factory.assert_not_called()
                    self.assertFalse(args.work.exists())

    def test_aggregation_capability_is_frozen_and_cannot_be_upgraded(self):
        """V17: old/no/unknown capabilities stay raw; prepare context and asset must agree."""
        sdk = self.root / 'sdk'
        for relative, raw in [('helper/engine-profile.json', b'{}'),
                ('runtime/build/outputs/aar/coverage-runtime-debug.aar', b'fixture-runtime'),
                ('gradle/coverage.init.gradle', b'fixture-plugin')]:
            path = sdk / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(raw)
        config = dict(repository=str(self.repo), server_url='http://localhost:1', cycle_id=str(uuid.uuid4()),
            target_ref='HEAD', app_project=':app', variant='debug', application_id='coverage.fixture',
            version_name='1', version_code=1, toolchain=dict(agp='8.10.1', gradle='8.13', kotlin='1.8.10', jdk='21'))
        config_path = self.root / 'config.json'
        config_path.write_text(json.dumps(config))
        for index, contract in enumerate((None, 'unknown', 'android-run-aggregation/1')):
            with patch('coverage_android.__main__.SDK', sdk), patch.dict(os.environ,
                    COVERAGE_PACKAGING_TOKEN='packaging', COVERAGE_RUN_UPLOAD_TOKEN='run'), patch('coverage_android.__main__.client') as factory:
                capability = dict(registration=True, build_schema=2, source_scope_contract="android-source-scope/1")
                if contract is not None: capability['run_aggregation_contract'] = contract
                factory.return_value.request.side_effect = [dict(platforms=dict(android=capability)),
                    dict(cycle=dict(head_sha=self.git('rev-parse', 'HEAD').decode().strip(), status='active'))]
                args = argparse.Namespace(config=config_path, work=self.root / ('contract-' + str(index)))
                prepare(args)
                context = json.loads((args.work / 'context.json').read_bytes())
                expected = contract if contract == 'android-run-aggregation/1' else None
                self.assertEqual(context['metadata'].get('run_aggregation_contract'), expected)
                self.assertEqual(context['run_aggregation_contract'], expected)
                verify_frozen_contract(context, args.work)
                context['run_aggregation_contract'] = 'tampered'
                with self.assertRaises(ValueError): verify_frozen_contract(context, args.work)
        old = dict(metadata=dict(server_url='http://localhost:1'))
        work = self.root / 'old'; work.mkdir(); durable_json(work / 'metadata.json', old['metadata'])
        verify_frozen_contract(old, work)
        old['metadata']['run_aggregation_contract'] = 'android-run-aggregation/1'
        with self.assertRaises(ValueError): verify_frozen_contract(old, work)

    def test_frozen_apk_contract_is_not_a_build_manifest_field(self):
        """A06: production producer output must satisfy the server's unchanged Build grammar."""
        from coverage_android.bundle import registration_identity
        metadata = dict(schema_version=2, platform='android', coverage_engine='jacoco',
            build_id=str(uuid.uuid4()), cycle_id=str(uuid.uuid4()), git_sha='a'*40,
            target_sha_at_build='b'*40, merge_base_sha='c'*40, application_id='coverage.fixture',
            variant='debug', version_name='1', version_code=1, jacoco_version='0.8.16', process_scope='main',
            server_url='http://localhost:1', run_upload_token='fixture-run',
            run_aggregation_contract='android-run-aggregation/1')
        original = json.loads(json.dumps(metadata))
        manifest = registration_identity(metadata)
        manifest.update(scope_policy='all-packaged-v1',
            toolchain=dict(agp='8.10.1',gradle='8.13',kotlin='1.8.10',jdk='21'),
            artifacts={role:dict(filename=filename,size=1,sha256='0'*64) for role,filename in
                [('apk','app.apk'),('analysis_bundle','analysis_bundle.zip')]})
        self.assertFalse({'run_upload_token', 'server_url', 'run_aggregation_contract'} & manifest.keys())
        self.assertEqual(metadata,original)
        self.assertEqual(metadata['run_aggregation_contract'],'android-run-aggregation/1')

    def test_gradle_debug_guard_uses_public_build_type_without_name_suffix_gate(self):
        """Check the exported init script's selection contract without invoking Gradle."""
        plugin = Path(__file__).resolve().parents[2]/'gradle/coverage.init.gradle'
        source = plugin.read_text()
        self.assertIn("components.selector().withBuildType('debug')",source)
        self.assertIn("variant.buildType != 'debug'",source)
        self.assertNotIn("context.metadata.variant.endsWith('Debug')",source)

    def test_register_conflict_never_creates_distribution(self):
        work = self.root / "work"
        work.mkdir()
        context = dict(repository=freeze_repository(self.repo), metadata=dict(server_url="http://localhost:1"))
        durable_json(work / "context.json", context)
        durable_json(work / "metadata.json", context["metadata"])
        durable_json(work / "manifest.json", dict(build_id=str(uuid.uuid4()),cycle_id=str(uuid.uuid4()),artifacts={}))
        args = argparse.Namespace(work=work, distribution=self.root / "distribution", apksigner=Path("/missing"))
        with patch("coverage_android.__main__.client") as factory:
            factory.return_value.register.return_value = dict(artifact_state="ready",build_id="wrong")
            with self.assertRaises(ValueError):
                register(args)
            self.assertFalse(args.distribution.exists())


if __name__ == "__main__":
    unittest.main()
