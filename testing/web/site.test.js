// The website as a visitor uses it. Run: scripts/verify.py web [--tests "part of a name"]
import assert from "node:assert/strict";
import { test } from "node:test";
import { DESKTOP, open, PHONE, picture, properties, SITE, sound, WIKI } from "./browser.js";

for (const [size, viewport] of Object.entries({ desktop: DESKTOP, phone: PHONE })) {
  test(`website: whole at ${size} size`, () => open(`site-${size}`, { viewport }, async (page) => {
    await page.goto(SITE);
    await sound(page);
    assert.ok(await page.locator("h1").isVisible());
    await picture(page, `site-${size}`, { fullPage: true });
  }));
}

test("website: the download buttons give this version's files", () => open("site-download", {}, async (page) => {
  await page.goto(SITE);
  const links = await page.locator("#download a").evaluateAll((all) => all.map((a) => a.href));
  const { curseforge_url: project, repo_url: repository, minecraft_version: minecraft, mod_version: version } = properties;
  for (const loader of ["fabric", "neoforge"]) {
    const file = properties[`curseforge_${loader}_file`];
    if (project && file) assert.ok(links.includes(`${project}/files/${file}`), `no CurseForge link for ${loader} in ${links}`);
    const jar = `${repository}/releases/download/v${version}/trunkline-${loader}-${minecraft}-${version}.jar`;
    assert.ok(links.includes(jar), `no link to ${jar} in ${links}`);
  }
}));

test("website: the copy buttons copy what stands beside them", () => open("site-copy",
  { permissions: ["clipboard-read", "clipboard-write"] }, async (page) => {
    await page.goto(SITE);
    const buttons = await page.locator("button[data-copy]").all();
    assert.ok(buttons.length > 0);
    for (const button of buttons) {
      await button.click();
      await page.waitForFunction((b) => b.textContent === "Copied", await button.elementHandle());
      const wanted = await page.locator(`#${await button.getAttribute("data-copy")}`).textContent();
      assert.equal(await page.evaluate(() => navigator.clipboard.readText()), wanted);
      assert.ok(wanted.includes(`${properties.mcp_url}/mcp`), `not the server's address: ${wanted}`);
    }
  }));

test("website: every link to the wiki leads to a page with that section", () => open("site-wiki", {}, async (page) => {
  await page.goto(SITE);
  const links = await page.locator(`a[href^="${WIKI}"]`).evaluateAll((all) => [...new Set(all.map((a) => a.href))]);
  assert.ok(links.length > 5);
  for (const link of links) {
    assert.equal((await page.goto(link)).status(), 200, link);
    const id = new URL(link).hash.slice(1);
    if (id) assert.equal(await page.locator(`[id="${id}"]`).count(), 1, `${link}: no such section`);
  }
}));

test("website: the 3D route is drawn and follows the scroll", () => open("site-scene",
  { reducedMotion: "no-preference" }, async (page) => {
    await page.goto(SITE);
    await page.locator("[data-scene]").scrollIntoViewIfNeeded();
    await page.locator(".stage.live.on canvas").waitFor({ timeout: 20000 });
    const words = page.locator(".stage .caption > div");
    const scrollTo = (part) => page.evaluate((p) => {
      const stage = document.querySelector(".stage");
      scrollTo({ top: stage.getBoundingClientRect().top + scrollY + p * (stage.offsetHeight - innerHeight), behavior: "instant" });
    }, part);
    const seen = [];
    for (const [name, part] of [["start", 0.05], ["middle", 0.5]]) {
      await scrollTo(part);
      await page.waitForTimeout(700);
      const shot = await page.locator(".stage canvas").screenshot();
      seen.push({ words: await words.textContent(), size: shot.length, shot: shot.toString("base64") });
      await picture(page, `site-scene-${name}`);
    }
    // An empty canvas is one colour, which PNG packs into a few kilobytes.
    assert.ok(seen.every(({ size }) => size > 30000), `the scene is empty: ${seen.map((s) => s.size)} bytes`);
    assert.notEqual(seen[0].words, seen[1].words, "the caption does not follow the scroll");
    assert.notEqual(seen[0].shot, seen[1].shot, "the scene does not move with the scroll");
  }));

test("website: a wrong address says so and leads back", () => open("site-404", {}, async (page) => {
  page.expected = [/404/];
  assert.equal((await page.goto(`${SITE}/no/such/page`)).status(), 404);
  await page.locator('a[href="/"]').first().click();
  assert.equal(new URL(page.url()).pathname, "/");
  assert.ok(await page.locator("#download").isVisible());
}));
