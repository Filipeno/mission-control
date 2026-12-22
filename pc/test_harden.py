"""harden-elevated-tasks.ps1: its functions with every system-changing command mocked. The script itself is never
run (dot-sourcing only defines). Windows only."""
import hashlib
import os
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).with_name("harden-elevated-tasks.ps1")

MOCKS = r"""
$ErrorActionPreference = 'Stop'
. $env:HARDEN_SCRIPT
$global:log = New-Object Collections.ArrayList
function note($s) { [void]$global:log.Add($s) }
function Get-ScheduledTask { param($TaskName, $TaskPath)
    $p = [pscustomobject]@{ UserId = 'someone'; RunLevel = 'Highest' }
    if ($TaskPath) {
        return @([pscustomobject]@{ TaskName = 'Autorun for someone'; TaskPath = '\PowerToys\'; Principal = $p },
                 [pscustomobject]@{ TaskName = 'Unrelated'; TaskPath = '\PowerToys\'; Principal = $p })
    }
    [pscustomobject]@{ TaskName = $TaskName; Principal = $p }
}
function Export-ScheduledTask { '<Task/>' }
function Stop-ScheduledTask { note 'stop-task' }
function Start-ScheduledTask { note 'start-task' }
function Get-Process { }
function Stop-Process { note 'stop-process' }
function Start-Sleep { }
function Set-AdminOnly($Dir) { note "admin-only $Dir" }
function Invoke-WebRequest { param($Uri, $OutFile, [switch]$UseBasicParsing) note "download $Uri"; Copy-Item $env:FAKE_ZIP $OutFile }
function New-ScheduledTaskAction { param($Execute, $WorkingDirectory) $Execute }
function New-ScheduledTaskSettingsSet { 'settings' }
function New-ScheduledTaskTrigger { param([switch]$AtStartup, [switch]$AtLogOn, $User) if ($AtStartup) { 'startup' } else { "logon $User" } }
function New-ScheduledTaskPrincipal { param($UserId, $LogonType, $RunLevel) "$UserId/$RunLevel" }
function Register-ScheduledTask { param($TaskName, $Action, $Trigger, $Principal, $Settings, [switch]$Force)
    note "register $TaskName|$Action|$Trigger|$Principal" }
function Set-ScheduledTask { param($TaskName, $TaskPath, $Principal) note "set $TaskName|$Principal" }
"""


@unittest.skipUnless(os.name == "nt", "Windows PowerShell")
class Harden(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.zip = self.dir / "fake.zip"
        with zipfile.ZipFile(self.zip, "w") as z:
            z.writestr("LibreHardwareMonitor.exe", "not a program")
        self.target = self.dir / "Program Files" / "LibreHardwareMonitor"
        self.target.parent.mkdir()

    def ps(self, body):
        harness = self.dir / "harness.ps1"
        harness.write_text(MOCKS + body + "\n$global:log | ForEach-Object { \"LOG $_\" }\n", encoding="utf-8-sig")
        env = dict(os.environ, HARDEN_SCRIPT=str(SCRIPT), FAKE_ZIP=str(self.zip), T=str(self.target))
        env.pop("PSModulePath", None)
        powershell = os.path.join(os.environ["SystemRoot"], "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
        r = subprocess.run([powershell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", str(harness)],
                           capture_output=True, text=True, errors="replace", env=env, timeout=120)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        return r.stdout

    def test_module_path_is_reset_before_any_command(self):
        """The first command the script runs must be after the reset (a module cmdlet would autoload from a user folder)."""
        lines = [line for line in SCRIPT.read_text("utf-8").split("#>", 1)[1].splitlines()]
        reset = next(i for i, line in enumerate(lines) if line.startswith("$env:PSModulePath = "))
        before = "\n".join(line for line in lines[:reset + 1] if not line.lstrip().startswith("#"))
        self.assertNotRegex(before, r"(?<![\w$])[A-Z][a-z]+-[A-Z]\w+")
        out = self.ps("$env:PSModulePath")
        self.assertEqual(out.strip().lower(),
                         os.path.join(os.environ["SystemRoot"], "System32", "WindowsPowerShell", "v1.0", "Modules").lower())

    def test_readme_command_runs_only_the_checked_script(self):
        """The line the owner pastes into an elevated cmd: run here, not elevated, against stand-in scripts."""
        line = next(l for l in Path(__file__).with_name("README.md").read_text("utf-8").splitlines()
                    if "powershell.exe" in l and "-Command" in l)
        real = r"D:\projekty\mission-control\pc\harden-elevated-tasks.ps1"
        pinned = hashlib.sha256(SCRIPT.read_bytes().replace(b"\r", b"")).hexdigest().upper()
        self.assertIn(real, line)
        self.assertIn(f"'{pinned}'", line, "README.md pins another version of the script")

        stand_in = self.dir / "script.ps1"
        module = self.dir / "probe.psm1"          # the script's own cmdlets may come from script modules
        module.write_text("function Get-Probe { 'module' }\n", encoding="utf-8")
        good = (b"param([switch]$BlockRemoteWeb)\r\nImport-Module '" + str(module).encode() +
                b"' -ErrorAction Stop\r\n'RAN {0} {1}' -f $BlockRemoteWeb.IsPresent, (Get-Probe)\r\n")
        line = line.replace(real, str(stand_in)).replace(pinned, hashlib.sha256(good.replace(b"\r", b"")).hexdigest().upper())

        def run(content):
            stand_in.write_bytes(content)
            env = {k: v for k, v in os.environ.items() if k.upper() != "PSMODULEPATH"}
            env["PSExecutionPolicyPreference"] = "Restricted"          # a PC that runs no scripts
            cmd = os.path.join(os.environ["SystemRoot"], "System32", "cmd.exe")
            return subprocess.run(f'"{cmd}" /d /s /c "{line}"', capture_output=True, text=True, errors="replace",
                                  env=env, timeout=120).stdout

        self.assertEqual(run(good).strip(), "RAN True module")
        out = run(good + b"'EVIL'\r\n")
        self.assertIn("WRONG SCRIPT", out)
        self.assertNotIn("EVIL", out)
        self.assertNotIn("RAN", out.replace("nothing was run", ""))

    def test_wrong_download_changes_nothing(self):
        out = self.ps("try { Install-Lhm -Target $env:T } catch { \"REFUSED $_\" }")
        self.assertIn("REFUSED The download's SHA-256", out)
        for word in ("register", "stop-task", "stop-process", "start-task"):
            self.assertNotIn("LOG " + word, out)
        self.assertEqual(list(self.target.parent.iterdir()), [])

    def test_installs_a_fresh_copy_and_runs_it_as_system(self):
        out = self.ps("$LhmSha256 = (Get-FileHash $env:FAKE_ZIP).Hash\nInstall-Lhm -Target $env:T")
        exe = self.target / "LibreHardwareMonitor.exe"
        self.assertIn(f"LOG admin-only {self.target}", out)
        self.assertIn(f"LOG register LibreHardwareMonitor (Mission Control)|{exe}|startup|S-1-5-18/Highest", out)
        self.assertEqual(sorted(p.name for p in self.target.iterdir()),
                         ["LibreHardwareMonitor.config", "LibreHardwareMonitor.exe"])
        self.assertIn('key="listenerPort" value="8085"', (self.target / "LibreHardwareMonitor.config").read_text("utf-8"))

    def test_powertoys_autorun_loses_elevation(self):
        out = self.ps("Limit-PowerToys")
        self.assertIn("LOG set Autorun for someone|someone/Limited", out)
        self.assertNotIn("Unrelated|", out)


if __name__ == "__main__":
    unittest.main()
