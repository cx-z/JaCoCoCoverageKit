"""V01/V02/V05/V06/V08/V14/V15/V16: current-Cycle real-file recovery and retirement."""
import json
import os
import subprocess
import unittest
import test_runtime_console as fixtures


class AlignmentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        fixtures.RuntimeConsoleTest.setUpClass.__func__(cls)

    @classmethod
    def tearDownClass(cls):
        fixtures.RuntimeConsoleTest.tearDownClass.__func__(cls)

    def case(self, mode):
        result = subprocess.run([self.java, '-cp', os.pathsep.join((str(self.classes), self.jar)),
            'platform.coverage.runtime.AlignmentHarness', mode, str(self.root / mode)], capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        print(result.stdout.strip())

    def test_cycle_scope(self): self.case('scope')
    def test_failure_states(self): self.case('states')
    def test_each_retirement_fault(self): self.case('retirement')
    def test_aggregate_dependencies(self): self.case('aggregates')
    def test_legacy_and_unknown(self): self.case('legacy')

    def test_preparation_and_budgets(self): self.case('preparation')

    def test_echo_and_confirmation_faults(self): self.case('echoes')

    def test_canonical_cross_language(self):
        root=self.root/'canonical';root.mkdir()
        value={'variant':'中文/é/😀', 'size':9223372036854775807, 'aggregation':{'schema_version':1,
            'merger_version':'quotes"\\\n\t', 'sources':[{'run_id':'a','process_id':1},{'run_id':'b','process_id':2}]}}
        (root/'input.json').write_text(json.dumps(value,ensure_ascii=False))
        self.case('canonical')
        self.assertEqual((root/'canonical.json').read_bytes(),json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode())

    def test_overlapping_receipts(self): self.case('overlap')
    def test_aggregate_process_exit_boundaries(self): self.case('aggregate-crash')
    def test_source_drift_and_damaged_confirmation(self): self.case('mismatch')
    def test_unknown_receipts_preserved_and_current_receipts_strict(self): self.case('receipt-routing')
    def test_obsolete_aggregate_without_own_receipt_exit_boundaries(self): self.case('obsolete-crash')
    def test_obsolete_retirement_identity_and_unknown_bytes_protected(self): self.case('obsolete-safety')
    def test_marker_unlink_sync_failure_pins_receipts_across_maintenance(self): self.case('marker-sync')

    def test_dense_exec_resource_fallback_under_256m_heap(self):
        result = subprocess.run([self.java, '-Xmx256m', '-cp', os.pathsep.join((str(self.classes), self.jar)),
            'platform.coverage.runtime.EngineResourceHarness', str(self.root / 'dense-engine')], capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        print(result.stdout.strip())
