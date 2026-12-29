# Next to Xiaomi Home

Both on the same Galaxy S24 Ultra, on the same day (December 29, 2026):

| | Xiaomi Home 11.10.702 | Bloody Vacuum 0.1.0 |
|---|---|---|
| App package | 229 MB | **0.5 MB** |
| Permissions it asks for | 86 | **5** |
| Memory while closed | 220 MB, 2 processes | **0** (\*) |
| Processor, per minute on screen | 0.49 mAh | **0.03 mAh** |
| Processor and radios while not on screen, that day | 2.9 mAh | **0.08 mAh** (\*) |

(\*) Measured before the notices existed. With them on, the app wakes for a moment about every 15 minutes, and about every 3 while the robot cleans. We have not measured that yet; you can turn it off.

**The five permissions:** internet, network state, notifications, starting its job after a restart, and the camera, which it uses only to scan the pairing code.

**How it was measured.** Sizes and permissions come from the installed packages, and the energy from Android's own battery record, without the screen. It is a day of normal use, not a laboratory test: Xiaomi Home was driving the real robot for 3 min 26 s and stayed in memory for 3 h 27 min; Bloody Vacuum was driving a simulated one for 1 min 48 s and stayed for 14 min. Take the last two rows as an idea of the size of the difference.

**What Xiaomi Home does and this does not.** It runs thousands of devices, needs no computer at home, gets its notifications at once, sets the robot up, edits the map, draws zones and updates the robot. Bloody Vacuum is for one model and needs a small server at home.
