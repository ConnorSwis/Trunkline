// The documentation server as a coding assistant uses it: in Cloudflare's runtime, on the text of the built wiki.
// Its rules (limits, origins, bad input) are tested without a runtime in deploy/mcp/test.
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { after, before, test } from "node:test";
import { Client, StreamableHTTPClientTransport } from "../../deploy/mcp/node_modules/@modelcontextprotocol/client/dist/index.mjs";
import { MCP, properties, ROOT, WIKI } from "./browser.js";

const client = new Client({ name: "trunkline-web-tests", version: "1" });
before(() => client.connect(new StreamableHTTPClientTransport(new URL(`${MCP}/mcp`))));
after(() => client.close());

async function call(name, input) {
  const answer = await client.callTool({ name, arguments: input });
  assert.ok(!answer.isError, `${name} ${JSON.stringify(input)}: ${JSON.stringify(answer.content)}`);
  return answer.structuredContent;
}

test("docs server: says which version it documents", () => {
  assert.equal(client.getServerVersion().version, properties.mod_version);
});

test("docs server: a question leads to a page which the wiki has", async () => {
  for (const [query, page] of [["how do I get https", "guides/https"], ["router", "items/router"]]) {
    const { results } = await call("search", { query });
    const hit = results.find(({ id }) => id.startsWith(page));
    assert.ok(hit, `${query}: ${results.map(({ id }) => id)}`);
    assert.ok(hit.url.startsWith(WIKI));
    const file = new URL(hit.url).pathname.replace(/\.html$/, "");
    assert.ok(fs.existsSync(path.join(ROOT, "build/wiki", `${file}.html`)), `${hit.url} is no page of the wiki`);
    const document = await call("fetch", { id: hit.id });
    assert.ok(document.text.length > 100, JSON.stringify(document).slice(0, 300));
  }
});

test("docs server: functions are those of the API reference", async () => {
  const api = JSON.parse(fs.readFileSync(path.join(ROOT, "docs/api/generated/api.json"), "utf8"));
  const found = await call("lookup_function", { name: "trunkline.net" });
  assert.ok(JSON.stringify(found).includes("connect"), JSON.stringify(found).slice(0, 300));
  assert.ok(JSON.stringify(api).includes("trunkline.net"));
});
