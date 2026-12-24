"""Who owns a doc when no session is recorded: a chat opened in a broad folder must never claim it (Filip's report 2026-12-24)."""
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from docs_hub import folder_owner, is_broad
try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover
    TestClient = None

CJL = r"D:\Škola\CJL\Zápisky\2026-12-15 - Psaní motivačního dopisu a pravidla slohu.md"
CJL_DIR = r"D:\Škola\CJL\Zápisky"
SID = "12345678-1234-1234-1234-123456789012"
STT = "aaaaaaaa-1234-1234-1234-123456789012"


def sess(sid, cwd, updated=100.0, title="STT repository review"):
    return {"id": sid, "title": title, "cwd": cwd, "state": "idle", "kind": "desktop", "local": True, "updated": updated}


class FolderOwner(unittest.TestCase):
    def owner(self, folder, *cwds):
        s = folder_owner([sess(str(i), c, 100.0 + i) for i, c in enumerate(cwds)], folder)
        return s and s["cwd"]

    def test_school_root_session_does_not_claim_a_subject_doc(self):
        self.assertIsNone(self.owner(CJL_DIR, "D:\\Škola"))

    def test_session_in_the_subject_or_project_folder_claims(self):
        self.assertEqual(self.owner(CJL_DIR, r"D:\Škola\CJL"), r"D:\Škola\CJL")
        self.assertEqual(self.owner(r"D:\projekty\mc-desk\docs", r"d:\Projekty\mc-desk" + "\\"), r"d:\Projekty\mc-desk" + "\\")
        self.assertEqual(self.owner(r"D:\projekty\mc-desk", "D:/projekty/mc-desk"), "D:/projekty/mc-desk")
        self.assertEqual(self.owner(r"D:\ai-hub\files\claude-tasks\docs-research", r"D:\ai-hub\files\claude-tasks\docs-research"),
                         r"D:\ai-hub\files\claude-tasks\docs-research")

    def test_broad_sessions_never_claim(self):
        for cwd, folder in (("D:\\", CJL_DIR), ("D:", CJL_DIR), (r"D:\projekty", r"D:\projekty\mc-desk"), (r"D:\ai-hub", r"D:\ai-hub\files\x"),
                            (r"D:\ai-hub", r"D:\ai-hub"), (r"D:\ai-hub\files", r"D:\ai-hub\files\x"),
                            (r"D:\ai-hub\files\claude-tasks", r"D:\ai-hub\files\claude-tasks\docs-research"),
                            (r"C:\Users", r"C:\Users\filip\x"), (r"C:\Users\filip", r"C:\Users\filip\Documents\x"),
                            (r"C:\Users\filip\.claude", r"C:\Users\filip\.claude\plans"), ("/home/filip", "/home/filip/a/b"), ("", CJL_DIR)):
            self.assertTrue(is_broad(cwd), cwd)
            self.assertIsNone(self.owner(folder, cwd), cwd)

    def test_neighbours_and_other_drives_do_not_match(self):
        self.assertIsNone(self.owner(CJL_DIR, r"D:\Škola\STT", r"D:\Škola\CJ", r"E:\Škola\CJL"))

    def test_the_deepest_folder_wins_and_a_tie_is_nobody(self):
        self.assertEqual(self.owner(CJL_DIR, r"D:\Škola\CJL", "D:\\Škola"), r"D:\Škola\CJL")
        self.assertEqual(self.owner(CJL_DIR, CJL_DIR, r"D:\Škola\CJL", r"D:\Škola\CJL"), CJL_DIR)
        self.assertIsNone(self.owner(CJL_DIR, r"D:\Škola\CJL", r"D:\Škola\CJL"))


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class DocOwnerHttp(unittest.TestCase):
    """The same through the endpoints the phone uses."""
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name)
        self.state = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-secret-token"))
        self.state.pcw_status = lambda fresh=False: {}
        self.c = TestClient(mcpi.make_app(self.state), headers={"Authorization": "Bearer " + self.state.add_token("test phone")})

    def tearDown(self):
        mcpi.STATE = self.old_state
        self.tmp.cleanup()

    def live(self, *sessions, at=None):
        self.state.sessions.snap = {"sessions": list(sessions), "gates": [], "proposals": [], "at": at or time.time()}

    def doc(self, owner=None):
        return self.state.docs.upload("skola", "CJL dopis", "# Dopis", owner=owner, source=CJL)["slug"]

    def owner(self, slug):
        one = self.c.get(f"/api/docs/{slug}").json()["owner"]
        self.assertIn(f'"title":"{one["title"]}"', self.c.get("/api/docs").text)      # the list says the same as the doc
        return one

    def test_school_root_session_is_not_the_owner_and_gets_no_comments(self):
        slug = self.doc()
        self.live(sess(STT, "D:\\Škola"))
        o = self.owner(slug)
        self.assertEqual((o["state"], o["sid"], o.get("by_folder")), ("none", "", None))
        self.assertEqual(self.c.post(f"/api/docs/{slug}/send").status_code, 409)

    def test_subject_session_is_found_by_folder(self):
        slug = self.doc()
        self.live(sess(STT, "D:\\Škola", 999.0), sess(SID, r"D:\Škola\CJL", title="CJL"))
        o = self.owner(slug)
        self.assertEqual((o["state"], o["sid"], o["by_folder"]), ("running", SID, True))

    def test_recorded_session_wins_also_from_a_broad_folder_and_when_ended(self):
        slug = self.doc({"sid": SID, "title": "Mine", "cwd": "D:\\Škola"})
        self.live(sess(SID, "D:\\Škola", title="Mine"), sess(STT, r"D:\Škola\CJL", 999.0))
        o = self.owner(slug)
        self.assertEqual((o["state"], o["sid"], o.get("by_folder")), ("running", SID, None))
        self.live(sess(STT, r"D:\Škola\CJL", 999.0))
        o = self.owner(slug)
        self.assertEqual((o["state"], o["sid"]), ("ended", SID))

    def test_no_guess_from_an_old_snapshot(self):
        slug = self.doc()
        self.live(sess(SID, r"D:\Škola\CJL"), at=1.0)
        self.assertEqual(self.owner(slug)["state"], "none")


if __name__ == "__main__":
    unittest.main()
