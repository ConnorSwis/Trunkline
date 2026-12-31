---
paths:
  - "common/src/client/**"
  - "common/src/main/java/dev/trunkline/mod/gui/**"
  - "common/src/clientshots/**"
---
# Screens

- Read `docs/UI_KIT.md` first; `RouterGui` and `RouterScreen` are the example to copy. owo-ui, client source set only.
- The server builds a view record and carries out action records. A view with `manage` false holds nothing private.
- Never rebuild an open screen on an update: controls have stable ids so that focus and scroll stay.
- Device screens fit without scrolling at the smallest window. One short sentence says what to do next. No log lists.
- Every word goes through the language file. Buttons, tabs and switches are spoken by the narrator.
- Logic (views, rights, actions) is proved by `screengametests` without a window. How it looks:
  `scripts/verify.py screens --loader fabric` opens a real game window, so ask first; pictures land in
  `reports/client/`. Open them and look, "no error" says nothing about looks.
