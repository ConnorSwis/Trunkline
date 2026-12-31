---
paths:
  - "wiki/**"
  - "site/**"
  - "deploy/**"
  - "testing/web/**"
---
# Wiki, website, documentation server

- `wiki/README.md` has the page format. Facts the generator knows (names, recipes, counts, methods) are never typed.
- At most 16 guides, each thing explained once. A sentence stays only if a player would do something differently because
  of it. Plain words, no slogans, no filler. Code on a page is tested (`WikiGuideTest`, `WikiNetTest`, `TutorialTest`).
- The website is built by `scripts/site.py` from `site/` and `gradle.properties` (addresses, version, download ids).
  The Content-Security-Policy in `deploy/site/_headers` allows nothing from other hosts and no inline script or style.
- `site/scene/` is the 3D route (three.js), bundled by its npm build into `site/scene/out/`: change the source, build, commit both.
- `deploy/mcp/` answers coding assistants from the wiki's text; no state, no secrets.

Check: `scripts/verify.py docs mcp web`. `web` runs all three as deployed on this machine and opens them in Chromium;
look at the pictures in `reports/web/`. By hand: `scripts/services.py up`, `status`, `down`.
Deploying (`scripts/deploy_sites.sh all`) changes the live sites: only when the owner asks.
