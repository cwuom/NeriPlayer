"""Load quality configuration that is split into one JSON file per module."""

import json
from pathlib import Path


SCOPE_KEYS = ("source_patterns", "method_scopes")


def json_parts(path):
    """Return (file, value) pairs; a directory is read in file name order so merges stay deterministic."""
    path = Path(path)
    if path.is_dir():
        files = sorted(path.glob("*.json"))
        if not files:
            raise ValueError(f"No JSON configuration in {path}")
    else:
        files = [path]
    return [(file, json.loads(file.read_text(encoding="utf-8"))) for file in files]


def load_list(path):
    merged = []
    for file, part in json_parts(path):
        if not isinstance(part, list):
            raise ValueError(f"{file}: expected a JSON list")
        merged.extend(part)
    return merged


def load_scope(path):
    merged = {key: [] for key in SCOPE_KEYS}
    for file, part in json_parts(path):
        if (not isinstance(part, dict) or set(part) - set(SCOPE_KEYS)
                or not all(isinstance(value, list) for value in part.values())):
            raise ValueError(f"{file}: expected lists under {', '.join(SCOPE_KEYS)}")
        for key, values in part.items():
            merged[key].extend(values)
    return merged
