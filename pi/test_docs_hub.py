import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from docs_hub import slugify, parse, clean_owner, quote_line, title_of


class DocsHubTests(unittest.TestCase):
    def test_slugify_basic(self):
        self.assertEqual(slugify("hello world"), "hello-world")

    def test_slugify_with_extension(self):
        self.assertEqual(slugify("document.md"), "document")

    def test_slugify_unicode_normalization(self):
        # Test Czech characters normalization
        self.assertEqual(slugify("český čaj"), "cesky-caj")

    def test_slugify_empty_and_special_chars(self):
        self.assertEqual(slugify("  spaces  "), "spaces")
        self.assertEqual(slugify("a!@#$%^&*()b"), "a-b")
        with self.assertRaises(ValueError):
            slugify("")

    def test_parse_checklist_items(self):
        text = """- [ ] Item 1
- [x] Item 2
- [X] Item 3"""
        result = parse(text)
        self.assertEqual(len(result), 3)
        self.assertEqual(result[0]["t"], "item")
        self.assertEqual(result[0]["text"], "Item 1")
        self.assertEqual(result[1]["t"], "item")
        self.assertEqual(result[1]["text"], "Item 2")

    def test_parse_headings(self):
        text = """# Heading 1
## Heading 2
Some text"""
        result = parse(text)
        self.assertEqual(len(result), 3)
        self.assertEqual(result[0]["t"], "h")
        self.assertEqual(result[0]["level"], 1)
        self.assertEqual(result[0]["text"], "Heading 1")
        self.assertEqual(result[1]["t"], "h")
        self.assertEqual(result[1]["level"], 2)
        self.assertEqual(result[1]["text"], "Heading 2")

    def test_parse_paragraphs(self):
        text = """Line 1
Line 2

Line 3"""
        result = parse(text)
        self.assertEqual(len(result), 2)
        self.assertEqual(result[0]["t"], "p")
        self.assertEqual(result[0]["text"], "Line 1 Line 2")
        self.assertEqual(result[1]["t"], "p")
        self.assertEqual(result[1]["text"], "Line 3")

    def test_clean_owner_valid(self):
        owner = {"sid": "12345678-1234-1234-1234-123456789012", "title": "Test Session", "cwd": "/test/path"}
        result = clean_owner(owner)
        self.assertEqual(result["sid"], "12345678-1234-1234-1234-123456789012")
        self.assertEqual(result["title"], "Test Session")
        self.assertEqual(result["cwd"], "/test/path")

    def test_clean_owner_invalid_sid(self):
        owner = {"sid": "invalid-sid", "title": "Test Session"}
        result = clean_owner(owner)
        self.assertEqual(result["sid"], "")
        self.assertEqual(result["title"], "Test Session")

    def test_clean_owner_empty_dict(self):
        result = clean_owner({})
        self.assertEqual(result["sid"], "")
        self.assertEqual(result["title"], "")
        self.assertEqual(result["cwd"], "")

    def test_quote_line_valid(self):
        text = "Line 1\nLine 2\nLine 3"
        self.assertEqual(quote_line(text, 1), "Line 2")

    def test_quote_line_invalid_line(self):
        text = "Line 1\nLine 2"
        self.assertEqual(quote_line(text, 5), "")
        self.assertEqual(quote_line(text, -1), "")

    def test_title_of_basic(self):
        text = """# My Document Title
Some content"""
        self.assertEqual(title_of(text, "default"), "My Document Title")

    def test_title_of_no_heading(self):
        text = """Some content
More content"""
        self.assertEqual(title_of(text, "default"), "default")


if __name__ == "__main__":
    unittest.main()