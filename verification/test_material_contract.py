"""Provider integration checks. Run with SDK build_tool and server on PYTHONPATH."""
import json
import unittest
import uuid
from ioscoverage.analysis.android.lines import normalize
from test_source_ownership import CompilerSourceOwnershipTests as Ownership


class ContractTests(Ownership):
    def test_bound_source_owns_green_lines(self):
        bundle = self.export()
        rows = normalize(bundle,self.fixture['rows'],self.fixture['metadata'],{})
        green = [row for row in rows if row['state']=='covered']
        self.assertTrue(green)
        self.assertTrue(all(row['path'].startswith('src/actual/') for row in green))
        self.assertFalse(any(row['path']=='src/fixture/History.kt' for row in rows))

    def test_frozen_apk_contract_is_not_a_build_manifest_field(self):
        """A06: production producer output must satisfy the server's unchanged Build grammar."""
        from coverage_android.bundle import registration_identity
        from ioscoverage.storage.android_contract import validate_manifest
        from ioscoverage.storage.validation import ValidationMixin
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
        self.assertEqual(validate_manifest(ValidationMixin(),manifest),manifest)
        self.assertEqual(metadata,original)
        self.assertEqual(metadata['run_aggregation_contract'],'android-run-aggregation/1')
