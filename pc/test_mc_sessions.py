import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parent))
import mc_sessions as ms

class Sessions(unittest.TestCase):
    def test_cut_function(self):
        # Test normal case
        self.assertEqual(ms.cut("hello world", 10), "hello wor…")

        # Test when string is shorter than limit
        self.assertEqual(ms.cut("short", 10), "short")

        # Test when string exactly matches limit
        self.assertEqual(ms.cut("1234567890", 10), "1234567890")

        # Test with empty string
        self.assertEqual(ms.cut("", 10), "")

        # Test with None
        self.assertEqual(ms.cut(None, 10), "")

        # Test with whitespace only
        self.assertEqual(ms.cut("   ", 10), "")

        # Test with multiple spaces (should be collapsed)
        self.assertEqual(ms.cut("hello    world", 15), "hello world")

        # Test with long string that gets truncated
        self.assertEqual(ms.cut("this is a very long string that should be truncated", 20), "this is a very long…")

    def test_text_of_function(self):
        # Test with string content
        self.assertEqual(ms.text_of("hello world"), "hello world")

        # Test with list of dicts containing text
        content = [{"type": "text", "text": "hello"}, {"type": "text", "text": "world"}]
        self.assertEqual(ms.text_of(content), "hello\nworld")

        # Test with list containing non-text items
        content = [{"type": "image", "url": "test.jpg"}, {"type": "text", "text": "hello"}]
        self.assertEqual(ms.text_of(content), "hello")

        # Test with dict content (should return empty string)
        self.assertEqual(ms.text_of({"some": "dict"}), "")

        # Test with None
        self.assertEqual(ms.text_of(None), "")

    def test_tool_summary_function(self):
        # Test Bash tool with command
        inp = {"command": "ls -la"}
        self.assertEqual(ms.tool_summary("Bash", inp), "Bash: ls -la")

        # Test PowerShell tool with command
        inp = {"command": "dir"}
        self.assertEqual(ms.tool_summary("PowerShell", inp), "PowerShell: dir")

        # Test Read tool with file path
        inp = {"file_path": "/path/to/file.txt"}
        self.assertEqual(ms.tool_summary("Read", inp), "Read: file.txt")

        # Test Grep tool with pattern
        inp = {"pattern": "hello.*world"}
        self.assertEqual(ms.tool_summary("Grep", inp), "Grep: hello.*world")

        # Test generic tool name (should be capitalized)
        self.assertEqual(ms.tool_summary("SomeTool", {}), "Sometool")

    def test_slugs_in_function(self):
        # Test with empty list
        self.assertEqual(ms.slugs_in([]), [])

        # Test with entries that have slugs
        entries = [
            {"slug": "test-slug-1"},
            {"slug": "test-slug-2"},
            {"slug": "test-slug-1"}  # Duplicate should move to end
        ]
        self.assertEqual(ms.slugs_in(entries), ["test-slug-2", "test-slug-1"])

        # Test with invalid slug formats
        entries = [
            {"slug": "invalid_slug"},  # Invalid character
            {"slug": "a"},              # Too short
            {"slug": "valid-slug"}      # Valid
        ]
        self.assertEqual(ms.slugs_in(entries), ["valid-slug"])

        # Test with mixed valid/invalid entries
        entries = [
            {"slug": "valid-1"},
            {"other": "data"},
            {"slug": "valid-2"}
        ]
        self.assertEqual(ms.slugs_in(entries), ["valid-1", "valid-2"])

    def test_plan_doc_slug_function(self):
        # Test basic slug conversion
        self.assertEqual(ms.plan_doc_slug("test-slug"), "plan-test-slug")

        # Test with special characters that should be normalized
        self.assertEqual(ms.plan_doc_slug("test.slug"), "plan-test-slug")
        self.assertEqual(ms.plan_doc_slug("test_slug"), "plan-test-slug")

        # Test with long slug (should be truncated)
        long_slug = "a" * 70  # This will get truncated to 60 chars
        result = ms.plan_doc_slug(long_slug)
        self.assertLessEqual(len(result), 60)

        # Test with empty string
        self.assertEqual(ms.plan_doc_slug(""), "plan")


if __name__ == "__main__":
    unittest.main()
