# pc/ - deprecated main loop, shared helpers still in use

Since 2026-12-09 the PC side of Mission Control is the Go daemon **mc-desk** (`D:\projekty\mc-desk`, `mcpi.mode=live`).
`mc-pc.ps1` and its scheduled task ("Mission Control PC helper") are **deprecated and disabled**; they stay only as a
rollback until the retirement gate in `docs/cutover-plan.md` is passed (about 14 days after the phone checklist).
Rollback: `mc-desk\scripts\mcpi-rollback.ps1`.

Do not delete the helpers next to it: mc-desk live mode still runs `mc_*.py`, `mc-type.ps1` and `mc-shot.py`.
The API mc-desk speaks is documented in `mc-desk/contract/mc-pi-api.md`.

## harden-elevated-tasks.ps1 (run once, by you)

Turn off PowerToys > General > "Always run as administrator" first. Then press Win+R, type
`C:\Windows\System32\cmd.exe /d`, press Ctrl+Shift+Enter, accept UAC, and paste this one line into that window.
It checks the script and runs exactly the bytes it checked:

```cmd
C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $env:PSModulePath=[IO.Path]::Combine([Environment]::SystemDirectory,'WindowsPowerShell\v1.0\Modules'); $l=[Text.Encoding]::GetEncoding(28591); $b=$l.GetBytes($l.GetString([IO.File]::ReadAllBytes('D:\projekty\mission-control\pc\harden-elevated-tasks.ps1')).Replace([string][char]13,'')); if([BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($b)).Replace('-','') -ne 'D06425FA27025AA123AF902450BFB8370BA40EAC3A1CE4526501294E9D6E1A38'){'WRONG SCRIPT: nothing was run'; exit 1}; & ([ScriptBlock]::Create([Text.Encoding]::UTF8.GetString($b))) -BlockRemoteWeb"
```

`-BlockRemoteWeb` closes LibreHardwareMonitor's password-less web page to other machines; delete it from the end
of the line if another machine reads port 8085. Add `-AsUser` there if the CPU temperature goes missing.
After changing the script, put its new SHA-256 into the line (`pc/test_harden.py` fails until you do).
