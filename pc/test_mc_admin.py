"""mc-pc.ps1 carries an admin card to the Pi and the phone's signature back (audit S9). Runs the two real functions
in Windows PowerShell 5.1 against a throwaway hub folder."""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent / "mc-pc.ps1"
PS = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsPowerShell" / "v1.0" / "powershell.exe"
AID = "20261222-120000-ab12"
COMMAND = "Write-Output \"Škola <&> 'x'\"\nRestart-Service spooler"

HARNESS = r"""
$ErrorActionPreference = 'Stop'
$ast = [System.Management.Automation.Language.Parser]::ParseFile('__SCRIPT__', [ref]$null, [ref]$null)
foreach ($name in 'ReadJson', 'Pending-Approvals', 'Handle-Item') {
    $f = $ast.FindAll({ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name }, $true)[0]
    Invoke-Expression $f.Extent.Text
}
$Hub = '__HUB__'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$script:uploaded = @{}
function Write-Log($m) { }
function Send-Result($k, $ok, $d) { }
function Write-InboxMessage($slug, $text) { }
__BODY__
"""


@unittest.skipUnless(PS.exists(), "Windows PowerShell only")
class McPcAdmin(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.hub = Path(self.tmp)
        for d in ("approvals/pending", "inbox/claude"):
            (self.hub / d).mkdir(parents=True)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_ps(self, body):
        script = self.hub / "t.ps1"
        script.write_text(HARNESS.replace("__SCRIPT__", str(SCRIPT)).replace("__HUB__", str(self.hub))
                          .replace("__BODY__", body), encoding="utf-8-sig")
        r = subprocess.run([str(PS), "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(script)],
                           capture_output=True, text=True, timeout=120)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stderr.strip(), "")

    def card(self, admin):
        card = {"id": AID, "type": "question", "title": "Admin command from x", "text": "t", "options": ["Run", "Deny"],
                "pictures": [], "session": "", "created": 1900000000}
        if admin:
            card["admin"] = admin
        (self.hub / "approvals" / "pending" / f"{AID}.json").write_text(json.dumps(card), encoding="utf-8")
        self.run_ps("$l = Pending-Approvals\n[IO.File]::WriteAllText(\"$Hub\\out.json\", "
                    "(ConvertTo-Json @{ approvals = @($l) } -Depth 8), $utf8)")
        return json.loads((self.hub / "out.json").read_text(encoding="utf-8"))["approvals"][0]

    def test_admin_fields_reach_the_pi_unchanged(self):
        admin = {"pc": "TEST-PC", "challenge": "0" * 32, "expiry": 1900000000, "timeout": 120, "command": COMMAND,
                 "command_bytes": len(COMMAND.encode()), "reason": "r"}
        self.assertEqual(self.card(admin)["admin"], admin)

    def test_ordinary_card_has_no_admin(self):
        self.assertNotIn("admin", self.card(None))

    def test_signature_is_written_into_the_answer(self):
        self.run_ps("Handle-Item (ConvertFrom-Json '{\"kind\":\"answer\",\"key\":\"k\",\"id\":\"" + AID +
                    "\",\"decision\":\"option\",\"option\":\"Run\",\"text\":\"\",\"title\":\"a\",\"at\":1,"
                    "\"admin_sig\":\"MEUCIQ+/abc=\"}')")
        ans = json.loads((self.hub / "approvals" / "answered" / f"{AID}.json").read_text(encoding="utf-8"))
        self.assertEqual((ans["admin_sig"], ans["option"]), ("MEUCIQ+/abc=", "Run"))


if __name__ == "__main__":
    sys.exit(unittest.main())
