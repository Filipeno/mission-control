"""An unchanged file sent again is not a new version, whatever its line endings are (Filip's Q28, 2026-12-24).

mc-desk sends every plan again after each of its restarts. A plan with Windows line endings then counted as changed
every time, because the stored text is read back with plain newlines: about 213 versions, and each one archived the comments.
"""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from docs_hub import DocsHub

LF = "# Plan\n\nStep one\nStep two\n"
CRLF = LF.replace("\n", "\r\n")
SLUG = "plan-x"


class UnchangedUpload(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.hub = DocsHub(self.root)

    def send(self, text):
        return self.hub.upload("plan", SLUG, text, source=r"C:\Users\filip\.claude\plans\x.md")

    def restart(self):
        self.hub = DocsHub(self.root)

    def archived(self):
        return sorted(p.name for p in (self.root / "docs" / "old").iterdir())

    def test_same_text_again_keeps_the_version_and_the_comments(self):
        for text in (LF, CRLF, LF.replace("\n", "\r")):
            with self.subTest(text=text):
                self.setUp()
                first = dict(self.send(text))
                self.hub.comment(SLUG, "why this step?", line=2)
                for _ in range(3):
                    self.restart()
                    self.send(text)
                got = self.hub.get(SLUG)
                self.assertEqual((got["version"], got["updated"], self.archived()), (1, first["updated"], []))
                self.assertEqual([c["text"] for c in got["comments"]], ["why this step?"])
                self.assertEqual(self.hub.batch(SLUG)[0], 'Line 3 ("Step one"): why this step?')

    def test_only_the_line_endings_changed(self):
        self.send(LF)
        self.assertEqual((self.send(CRLF)["version"], self.archived()), (1, []))

    def test_file_stored_with_windows_line_endings_by_the_old_code(self):
        self.send(LF)
        (self.root / "docs" / f"{SLUG}.md").write_bytes(CRLF.encode())      # what the Pi has on disk today
        self.restart()
        self.assertEqual((self.send(CRLF)["version"], self.archived()), (1, []))

    def test_changed_text_is_a_new_version(self):
        for text in (LF, CRLF):
            with self.subTest(text=text):
                self.setUp()
                self.send(text)
                self.hub.comment(SLUG, "why this step?", line=2)
                self.assertEqual(self.send(text.replace("two", "three"))["version"], 2)
                self.assertIn("Step three", self.hub.get(SLUG)["text"])
                self.assertEqual(self.archived(), [f"{SLUG}.v1.data.json", f"{SLUG}.v1.md"])
                self.assertIn("Step two", (self.root / "docs" / "old" / f"{SLUG}.v1.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
