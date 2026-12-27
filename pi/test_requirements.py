"""The route tests must run: a missing package is an error, never a skip."""
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent


class Requirements(unittest.TestCase):
    def test_test_client_dependency_is_listed(self):
        names = [l.split("==")[0].strip() for l in (HERE / "requirements.txt").read_text("utf-8").splitlines()
                 if l.strip() and not l.startswith("#")]
        self.assertIn("httpx2", names)

    def test_no_module_skips_on_a_missing_package(self):
        marks = ("skipIf(" + "TestClient", "except " + "ImportError")
        bad = [p.name for p in HERE.glob("test_*.py") if any(m in p.read_text("utf-8") for m in marks)]
        self.assertEqual(bad, [])


if __name__ == "__main__":
    unittest.main()
