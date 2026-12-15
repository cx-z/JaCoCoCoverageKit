"""The SDK checkout owns local paths even outside the platform directory layout."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


class RepositoryPathsTests(unittest.TestCase):
    """Run the real path module from renamed source and an unrelated cwd."""

    def test_copied_checkout_and_companion_override(self):
        """Relative overrides use the SDK root; no original parent name is needed."""
        source = Path(__file__).resolve().parents[1] / "coverage_android/paths.py"
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary).resolve()
            sdk = base / "renamed sdk"
            module = sdk / "build_tool/coverage_android/paths.py"
            module.parent.mkdir(parents=True)
            shutil.copyfile(source, module)
            script = (
                "import json,runpy,sys; m=runpy.run_path(sys.argv[1]); "
                "print(json.dumps([str(m['SDK_ROOT']),str(m['SERVER_ROOT']),"
                "str(m['EXTENSION_ROOT']),str(m['repository_path']('config.json'))]))"
            )
            result = subprocess.run([sys.executable, "-I", "-c", script, str(module)],
                cwd="/", env=dict(os.environ, COVERAGE_SERVER_ROOT="../renamed server",
                    COVERAGE_EXTENSION_ROOT="../extension"),
                check=True, capture_output=True, text=True)
            self.assertEqual(json.loads(result.stdout), [str(sdk), str(base / "renamed server"),
                str(base / "extension"), str(sdk / "config.json")])
