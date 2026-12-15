"""Repository-owned paths and explicit locations of companion source checkouts."""

import os
from pathlib import Path


SDK_ROOT = Path(__file__).resolve().parents[2]


def repository_path(value):
    """Resolve relative operator input against this checkout instead of cwd."""
    path = Path(value).expanduser()
    return (SDK_ROOT / path).resolve()


SERVER_ROOT = repository_path(os.environ.get("COVERAGE_SERVER_ROOT", "../server"))
EXTENSION_ROOT = repository_path(os.environ.get(
    "COVERAGE_EXTENSION_ROOT", "../chrome_plugins/GitLabCoverageExtension"))
