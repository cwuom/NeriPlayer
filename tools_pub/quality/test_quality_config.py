import json
from pathlib import Path
import tempfile
import unittest

from quality_config import load_list, load_scope


class QualityConfigTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def write(self, name, value):
        path = self.root / name
        path.write_text(json.dumps(value))
        return path

    def test_directory_merges_in_file_name_order_and_ignores_other_files(self):
        self.write("b.json", [{"name": "b"}])
        self.write("a.json", [{"name": "a1"}, {"name": "a2"}])
        (self.root / "README.md").write_text("ignored")
        self.assertEqual(["a1", "a2", "b"], [item["name"] for item in load_list(self.root)])

    def test_single_file_still_loads_for_generated_module_scopes(self):
        path = self.write("scope.json", {"source_patterns": ["a/*.kt"]})
        self.assertEqual({"source_patterns": ["a/*.kt"], "method_scopes": []}, load_scope(path))

    def test_scope_parts_merge_each_key(self):
        self.write("app.json", {"source_patterns": ["a/*.kt"], "method_scopes": [{"source": "a/A.kt"}]})
        self.write("lib.json", {"source_patterns": ["b/*.kt"]})
        scope = load_scope(self.root)
        self.assertEqual(["a/*.kt", "b/*.kt"], scope["source_patterns"])
        self.assertEqual([{"source": "a/A.kt"}], scope["method_scopes"])

    def test_rejects_empty_directories_and_unexpected_shapes(self):
        with self.assertRaises(ValueError):
            load_list(self.root)
        self.write("a.json", {"source_patterns": [], "extra": []})
        with self.assertRaises(ValueError):
            load_scope(self.root)
        with self.assertRaises(ValueError):
            load_list(self.root)


if __name__ == "__main__":
    unittest.main()
