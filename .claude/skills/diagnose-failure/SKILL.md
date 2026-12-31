---
name: diagnose-failure
description: Find why a check of scripts/verify.py, a GameTest, a Lua suite, a server story or a browser test failed, and prove the fix. Use when any test here is red or flaky.
---
# A check failed

1. Read what `verify.py` printed: test, message, `at` (our code), `again` (repeats only that test). All of it is also in
   `reports/verify/summary.json`; the whole log is `reports/verify/<target>.log`. Do not run the full set again to look.
2. Repeat it with the `again` command. If it passes alone, suspect order, time or a stale world before the code.
3. Look where the target leaves its evidence:

| Target | Evidence |
|---|---|
| core, luabridge, common, lua | `<module>/build/test-results/test/*.xml`: the failure with its trace, and what was printed |
| fabric, neoforge | `<loader>/build/test-results/gametest/junit.xml`, `<loader>/run/gametest/logs/latest.log` |
| e2e | the log's `FAIL:` lines; below `.work/server-test/<loader>`: `logs/latest.log`, `crash-reports/` |
| web | `reports/web/FAILED-<test>.png`: open it; `reports/services/*.log` for the servers |
| screens | pictures and `results.txt` below `reports/client/` or `reports/neoforge/client/` |

4. Known false alarms:
   - "address already in use", port 24454: another Minecraft server runs. `lsof -nP -iUDP:24454`; stop it only if you started it.
   - Lua tests which time out only while other heavy work runs: they are in real time. Run the class alone, then judge.
   - `compileJava` errors in files you did not touch after switching branches: `./gradlew --stop`, once more.
   - "not run": a tool or the EULA is missing. Not a failure and not a pass. `scripts/doctor.py`.
5. In the game itself, a computer's `diagnose` program and `/trunkline diagnose` say why traffic is lost. In a core test,
   each dropped packet is counted under its `DropReason`.
6. Find the cause before changing anything. Write the smallest test which fails for that reason, at the lowest level that can
   show it (core before GameTest before server story). Then fix it, then run `scripts/verify.py --changed`.

Do not raise a time limit, retry, or loosen an expected value to get a pass, unless you can say why the old one was wrong.
