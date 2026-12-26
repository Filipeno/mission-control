"""The to-do screen on the PC (/api/pc/todos/ui/...): same data as the phone, PC token only.
Needs fastapi + httpx, like test_usage_http.py: skipped otherwise."""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover
    TestClient = None

LAN = ("10.1.0.29", 50000)
TID = "20261101-000000-abcd"
JPG = b"\xff\xd8\xff\xe0test"
BASE = "/api/pc/todos/ui/item/" + TID


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class TodoPcUi(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name)
        self.state = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-secret-token"))
        self.state.pcw_status = lambda fresh=False: {}
        self.c = TestClient(mcpi.make_app(self.state), client=LAN)
        self.phone = {"Authorization": "Bearer " + self.state.add_token("test phone")}
        self.pc = {"Authorization": "Bearer pc-secret-token"}

    def tearDown(self):
        mcpi.STATE = self.old_state
        self.tmp.cleanup()

    def upload(self, checklist=False):
        d = {"id": TID, "title": "T", "steps": "1. x"}
        if checklist:
            d["checklist"] = {"name": "todo-" + TID + ".md", "text": "- [ ] first\n- [ ] second\n"}
        r = self.c.post("/api/pc/todos/upload", json=d, headers=self.pc)
        self.assertEqual(r.status_code, 200, r.text)

    def test_only_the_pc_token(self):
        self.upload()
        for h in ({}, self.phone):
            self.assertEqual(self.c.get("/api/pc/todos/ui/list", headers=h).status_code, 401)
            self.assertEqual(self.c.post(BASE + "/result", json={"status": "done"}, headers=h).status_code, 401)
        self.assertEqual(self.state.todos.open_count(), 1)

    def test_note_photo_done_reaches_the_pc_queue_and_phone(self):
        self.upload()
        self.assertEqual(self.c.post(BASE + "/note", json={"note": "hi"}, headers=self.pc).status_code, 200)
        name = self.c.post(BASE + "/photo", content=JPG, headers=self.pc).json()["file"]
        self.assertEqual(self.c.get(f"/api/pc/todos/photo/{TID}/{name}", headers=self.pc).content, JPG)
        r = self.c.post(BASE + "/result", json={"status": "done"}, headers=self.pc).json()
        self.assertEqual((r["status"], r["changed"]), ("done", True))
        ch = self.c.get("/api/pc/todos/changes", headers=self.pc).json()["changes"]
        self.assertEqual((ch[0]["note"], ch[0]["photos"]), ("hi", [name]))
        v = self.c.get("/api/todos", headers=self.phone).json()
        self.assertEqual((v["open_count"], v["done"][0]["id"]), (0, TID))
        self.assertEqual(self.c.post(BASE + "/reopen", headers=self.pc).status_code, 200)
        self.assertEqual(self.c.get("/api/pc/todos/ui/list", headers=self.pc).json()["open_count"], 1)

    def test_checklist_mark_shot_finish(self):
        self.upload(checklist=True)
        cl = self.c.get(BASE + "/checklist", headers=self.pc).json()
        ids = [b["id"] for b in cl["blocks"] if b["t"] == "item"]
        self.assertEqual(len(ids), 2)
        r = self.c.post(f"{BASE}/checklist/{ids[0]}", json={"status": "fail", "note": "bad"}, headers=self.pc)
        self.assertEqual(r.status_code, 200, r.text)
        shot = self.c.post(f"{BASE}/checklist/{ids[0]}/shot", content=JPG, headers=self.pc).json()["file"]
        self.assertEqual(self.c.get(f"{BASE}/shot/{shot}", headers=self.pc).content, JPG)
        self.assertEqual(self.c.post(BASE + "/finish", headers=self.pc).status_code, 200)
        item = self.c.get(BASE, headers=self.pc).json()
        self.assertEqual((item["status"], item["summary"]), ("done", "Done, 1 failed, 1 not checked"))
        # a closed item's checklist can no longer be changed from the PC
        self.assertEqual(self.c.post(f"{BASE}/checklist/{ids[1]}", json={"status": "pass"}, headers=self.pc).status_code, 400)

    def test_no_checklist_and_unknown_item(self):
        self.upload()
        self.assertEqual(self.c.get(BASE + "/checklist", headers=self.pc).status_code, 404)
        self.assertEqual(self.c.get("/api/pc/todos/ui/item/nope", headers=self.pc).status_code, 404)


if __name__ == "__main__":
    unittest.main()
