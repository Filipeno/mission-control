# pc/ - deprecated main loop, shared helpers still in use

Since 2026-12-09 the PC side of Mission Control is the Go daemon **mc-desk** (`D:\projekty\mc-desk`, `mcpi.mode=live`).
`mc-pc.ps1` and its scheduled task ("Mission Control PC helper") are **deprecated and disabled**; they stay only as a
rollback until the retirement gate in `docs/cutover-plan.md` is passed (about 14 days after the phone checklist).
Rollback: `mc-desk\scripts\mcpi-rollback.ps1`.

Do not delete the helpers next to it: mc-desk live mode still runs `mc_*.py`, `mc-type.ps1` and `mc-shot.py`.
The API mc-desk speaks is documented in `mc-desk/contract/mc-pi-api.md`.
