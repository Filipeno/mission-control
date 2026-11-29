import tempfile, unittest
from pathlib import Path
from todo_hub import TodoHub


class PcCloseTest(unittest.TestCase):
    def setUp(self):
        self.h = TodoHub(Path(tempfile.mkdtemp()))
        self.h.upload({"id": "20261101-000000-abcd", "title": "T", "steps": "1. x"})

    def test_close_open_item(self):
        self.assertEqual(self.h.pc_close("20261101-000000-abcd", "stale"), (True, True))
        i = self.h.items["20261101-000000-abcd"]
        self.assertEqual((i["status"], i["pc_ack"], i["note"]), ("done", True, "stale"))
        self.assertEqual(i["summary"], "Done (closed by Claude)")
        self.assertEqual(self.h.changes(), [])      # nothing is delivered back

    def test_closed_twice_and_unknown(self):
        self.h.pc_close("20261101-000000-abcd", "a")
        self.assertEqual(self.h.pc_close("20261101-000000-abcd", "b"), (True, False))
        self.assertEqual(self.h.items["20261101-000000-abcd"]["note"], "a")
        self.assertEqual(self.h.pc_close("nope", "x"), (False, False))


if __name__ == "__main__":
    unittest.main()
