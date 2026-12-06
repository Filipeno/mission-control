# Phone test: auto mode + model list (0.22.0)

1. Open Mission Control, System tab, PC card. Scroll to "PC mode".
2. Check the AI model chips show all 7 models (untuned ones say "(untuned)").
3. Switch PC to AI, then tap another model chip. Expect the progress bar, then "AI (<model>)".
4. Under "Auto mode" turn the switch on. Expect "saving..." then the switch stays on after a refresh.
5. Tap the "5 min" idle chip. It stays selected after a refresh.
6. Add an app (e.g. `WindowsTerminal.exe`) with Add; remove one with its x chip. List survives a refresh.
7. Set PC to Normal, leave it idle (no mouse/keys) for 5 min. Expect it to switch to "AI" by itself.
8. Open Claude / a terminal (listed apps) and stay idle. AI stays on.
9. Open a normal app (e.g. a browser, not in the list). Expect the PC to return to Normal.
10. Start a game. Expect "Gaming (auto)"; close it and it goes back.
