// The wiki as a reader uses it. Dead links and missing facts are already faults of scripts/wiki.py --check.
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { test } from "node:test";
import { DESKTOP, open, PHONE, picture, ROOT, sound, WIKI } from "./browser.js";

const built = path.join(ROOT, "build/wiki");
const pages = fs.readdirSync(built, { recursive: true }).filter((name) => name.endsWith(".html") && name !== "404.html").sort();

test("wiki: every page is whole at phone width", () => open("wiki-pages", { viewport: PHONE }, async (page) => {
  assert.ok(pages.length > 50, `only ${pages.length} pages built`);
  // Every bad page is named, not only the first. Four tabs share the work.
  const waiting = [...pages], bad = [];
  const tabs = [page, ...await Promise.all([1, 2, 3].map(() => page.context().newPage()))];
  await Promise.all(tabs.map(async (tab) => {
    for (let name = waiting.shift(); name; name = waiting.shift()) {
      await tab.goto(`${WIKI}/${name}`);
      await sound(tab).catch((error) => bad.push(`${name}: ${JSON.stringify(error.actual)}`));
    }
  }));
  assert.deepEqual(bad, []);
}));

for (const [size, viewport] of Object.entries({ desktop: DESKTOP, phone: PHONE })) {
  test(`wiki: pictures at ${size} size`, () => open(`wiki-${size}`, { viewport }, async (page) => {
    for (const name of ["index.html", "guides/first-network.html", "items/router.html", "api/index.html"]) {
      await page.goto(`${WIKI}/${name}`);
      await sound(page);
      await picture(page, `wiki-${name.replace(/\W+/g, "-").replace(/-html$/, "")}-${size}`);
    }
  }));
}

test("wiki: search finds pages and opens them from the keyboard", () => open("wiki-search", {}, async (page) => {
  for (const [question, title] of [["router", "Router"], ["how do I get https?", "HTTPS"], ["trunkline.net", "trunkline.net"]]) {
    // From a page in a folder: its links need the way back to the root.
    await page.goto(`${WIKI}/guides/install.html`);
    await page.keyboard.press("/");
    await page.keyboard.type(question);
    const hits = await page.locator("#results a").allTextContents();
    assert.ok(hits.slice(0, 3).some((hit) => hit.toLowerCase().includes(title.toLowerCase())), `${question}: ${hits.slice(0, 3)}`);
    await page.keyboard.press("Enter");
    await page.waitForURL((url) => !url.pathname.includes("install"));
    assert.ok(await page.locator("main h1").isVisible());
  }
  await page.locator("#q").fill("zzzzqqq");
  assert.match(await page.locator("#results").textContent(), /Nothing found/);
}));

test("wiki: light or dark is kept on the next page", () => open("wiki-theme", {}, async (page) => {
  const paper = () => page.evaluate(() => getComputedStyle(document.body).backgroundColor);
  await page.goto(`${WIKI}/index.html`);
  const light = await paper();
  await page.locator("#theme").click();
  const dark = await paper();
  assert.notEqual(light, dark);
  await page.goto(`${WIKI}/items/router.html`);
  assert.equal(await paper(), dark);
  await picture(page, "wiki-items-router-dark");
}));

test("wiki: a wrong address at any depth shows a whole page", () => open("wiki-404", {}, async (page) => {
  page.expected = [/404/];
  assert.equal((await page.goto(`${WIKI}/no/such/page`)).status(), 404);
  await sound(page);
  await page.locator("#q").fill("router");
  await page.keyboard.press("Enter");
  await page.waitForURL(/router/);
}));
