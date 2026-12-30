"""Provider integration tools only. Excluded from build releases."""

import os
from coverage_android.paths import SDK_ROOT, repository_path

SERVER_ROOT = repository_path(os.environ.get("COVERAGE_SERVER_ROOT", "../server"))
EXTENSION_ROOT = repository_path(os.environ.get(
    "COVERAGE_EXTENSION_ROOT", "../chrome_plugins/GitLabCoverageExtension"))
