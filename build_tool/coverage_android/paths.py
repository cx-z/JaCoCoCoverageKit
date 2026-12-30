"""Repository-owned paths."""

from pathlib import Path


SDK_ROOT = Path(__file__).resolve().parents[2]


def repository_path(value):
    """Resolve relative operator input against this checkout instead of cwd."""
    path = Path(value).expanduser()
    return (SDK_ROOT / path).resolve()
