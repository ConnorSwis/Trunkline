// A browser which finds the real addresses on this machine and nothing else on any other.
// Pages are opened as https://trunklinemc.us and https://wiki.trunklinemc.us (site_url and wiki_url of
// gradle.properties) and answered by the local services of scripts/services.py, so links between the two, secure
// contexts and the Content-Security-Policy work as online. A request to any other host is refused and is a fault.
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { after } from "node:test";
import { chromium } from "playwright-core";

export const ROOT = path.resolve(import.meta.dirname, "../..");
export const PICTURES = path.join(ROOT, "reports/web");
export const properties = Object.fromEntries(fs.readFileSync(path.join(ROOT, "gradle.properties"), "utf8").split("\n")
  .filter((line) => line.includes("=") && !line.startsWith("#")).map((line) => {
    const at = line.indexOf("=");
    return [line.slice(0, at).trim(), line.slice(at + 1).trim()];
  }));
export const SITE = properties.site_url;
export const WIKI = properties.wiki_url;

function service(name) {
  const address = process.env[`TRUNKLINE_${name}`];
  if (!address) throw new Error("no local services: run scripts/verify.py web, or scripts/services.py run -- node --test ...");
  return address;
}
const LOCAL = { [new URL(SITE).host]: service("SITE"), [new URL(WIKI).host]: service("WIKI") };
export const MCP = service("MCP");

export const DESKTOP = { width: 1280, height: 800 };
export const PHONE = { width: 390, height: 844 };

// One browser for each test file, started by its first page: with --tests a file may have none, and Node then ends
// without waiting for a browser which is still starting.
let browser;
function launch() {
  if (!fs.existsSync(chromium.executablePath())) {
    throw new Error("the browser is not installed: npx --prefix testing/web playwright-core install chromium");
  }
  // Software drawing, so that the 3D scene looks the same on every machine and needs no graphics card.
  return chromium.launch({ channel: "chromium", args: ["--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
}
after(async () => { await (await browser)?.close(); });

// Runs `use(page)` in a fresh browser profile. Afterwards fails on anything the page reported: script errors, console
// errors, refused or failed requests. A failed test leaves reports/web/FAILED-<name>.png and says so.
export async function open(name, { viewport = DESKTOP, ...options }, use) {
  browser ??= launch();
  const context = await (await browser).newContext({ viewport, reducedMotion: "reduce", colorScheme: "light", ...options });
  const faults = [];
  await context.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    const local = LOCAL[url.host];
    if (!local) {
      faults.push(`asked another host: ${url.href}`);
      return route.abort();
    }
    try {
      return await route.fulfill({ response: await route.fetch({ url: local + url.pathname + url.search }) });
    } catch (error) {
      // The page was closed while it still loaded something.
      if (!/closed|disposed/i.test(error.message)) throw error;
    }
  });
  context.on("weberror", (error) => faults.push(`script error: ${error.error().stack ?? error.error().message}`));
  context.on("console", (message) => {
    // Notes of the software renderer on reading back pixels are about this browser, not the page.
    if (["error", "warning"].includes(message.type()) && !/GPU stall|GL Driver Message|swiftshader/i.test(message.text())) {
      faults.push(`console ${message.type()}: ${message.text()} (${message.location().url})`);
    }
  });
  context.on("response", (response) => {
    if (response.status() >= 400) faults.push(`HTTP ${response.status()}: ${response.url()}`);
  });
  const page = await context.newPage();
  page.expected = []; // patterns of faults which a test causes on purpose
  fs.mkdirSync(PICTURES, { recursive: true });
  const failed = path.join(PICTURES, `FAILED-${name}.png`);
  fs.rmSync(failed, { force: true });
  try {
    await use(page);
    assert.deepEqual(faults.filter((fault) => !page.expected.some((pattern) => pattern.test(fault))), [], `faults of ${page.url()}`);
  } catch (error) {
    await page.screenshot({ path: failed }).catch(() => {});
    error.message += `\n  page: ${page.url()}\n  picture: ${path.relative(ROOT, failed)}\n  faults: ${JSON.stringify(faults)}`;
    throw error;
  } finally {
    await context.close();
  }
}

// A picture for whoever checks how it looks: reports/web/<name>.png.
export async function picture(page, name, options = {}) {
  await page.screenshot({ path: path.join(PICTURES, `${name}.png`), animations: "disabled", ...options });
}

// What a person sees at once and a link checker does not: missing pictures and a page wider than the window.
export async function sound(page) {
  const found = await page.evaluate(async () => {
    const pictures = [...document.images];
    for (const image of pictures) image.loading = "eager";
    await Promise.all(pictures.map((image) => image.decode().catch(() => {})));
    const wide = document.documentElement.scrollWidth - document.documentElement.clientWidth;
    const past = (element) => element.getBoundingClientRect().right > document.documentElement.clientWidth + 1;
    return {
      broken: pictures.filter((image) => !image.naturalWidth).map((image) => image.currentSrc || image.outerHTML),
      wide: wide > 1 ? [...document.querySelectorAll("body *")].filter(past).slice(0, 5)
        .map((element) => `${element.tagName}.${element.className}`) : [],
    };
  });
  assert.deepEqual(found, { broken: [], wide: [] }, `broken pictures or a page wider than the window: ${page.url()}`);
}
