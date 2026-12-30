import assert from "node:assert/strict";
import { test } from "node:test";
import { Client, StreamableHTTPClientTransport } from "@modelcontextprotocol/client";
import { split } from "../build.js";
import { createApp, MAX_BODY } from "../src/app.js";
import { PAGE_SIZE } from "../src/library.js";
import { words } from "../src/words.js";

const WIKI = "https://wiki.example.com";
const URL_ = "https://mcp.example.com/mcp";

function page(id, kind, title, sections) {
  let text = `# ${title}\n`;
  const anchors = {};
  for (const [anchor, heading, body] of sections) {
    const start = text.length + 1;
    text += `\n## ${heading}\n\n${body}\n`;
    anchors[anchor] = [start, text.length, 2, heading];
  }
  return { id, kind, title, summary: "", url: `${WIKI}/${id}`, text, anchors };
}

const receive = {
  id: "api/net#Conn.receive", name: "Conn:receive", class: "trunkline.net.Conn", module: "trunkline.net",
  require: "trunkline.net", signature: "Conn:receive(n?)", description: "Reads from the socket.",
  params: [{ name: "n", type: "integer", optional: true, doc: "" }],
  returns: [{ name: "data", type: "string?", doc: "" }], errors: ["closed"], on: ["computer"], waits: true,
  unstable: "", examples: [],
};

const data = {
  version: "9.9", minecraft: "1.21.1", wikiUrl: WIKI,
  pages: [
    page("index", "page", "Trunkline wiki", []),
    page("guides/first", "guide", "Your first network", [["cable", "Lay the cable", "Put a router down."]]),
    page("ref/LONG", "reference", "Long manual", [["all", "All", "lorem ipsum\n".repeat(5000)]]),
    page("api/net", "api", "trunkline.net", [["Conn.receive", "Conn:receive(n?)", "Reads from the socket."]]),
  ],
  modules: [{ id: "api/net", name: "trunkline.net", kind: "module", summary: "Sockets.",
    classes: ["trunkline.net.Conn"] }],
  classes: {
    "trunkline.net.Conn": { parents: [], module: "trunkline.net" },
    "trunkline.net.Tls": { parents: ["trunkline.net.Conn"], module: "trunkline.net" },
  },
  functions: [receive],
  errorCodes: { closed: "It is closed." },
};

const { meta, files } = split(data);
const read = [];
const app = createApp(meta, async (path) => {
  read.push(path);
  return files.get(path);
});

async function connect(pin) {
  const client = new Client({ name: "test", version: "1" },
    pin ? { versionNegotiation: { mode: { pin } } } : undefined);
  await client.connect(new StreamableHTTPClientTransport(new URL(URL_), {
    fetch: (url, init) => app.fetch(new Request(url, init)),
  }));
  return client;
}

const call = async (client, name, args) => client.callTool({ name, arguments: args });
const post = (body, headers = {}) => app.fetch(new Request(URL_, {
  method: "POST", body, headers: { "content-type": "application/json",
    accept: "application/json, text/event-stream", ...headers },
}));

for (const [era, pin] of [["initialize handshake", undefined], ["2026-07-28", "2026-07-28"]]) {
  test(`an MCP client with the ${era} lists and calls every tool`, async () => {
    const client = await connect(pin);
    const { tools } = await client.listTools();
    assert.deepEqual(tools.map((t) => t.name), ["search", "fetch", "lookup_function"]);
    for (const tool of tools) {
      assert.equal(tool.annotations.readOnlyHint, true);
      assert.ok(tool.description && tool.outputSchema);
    }

    const found = await call(client, "search", { query: "how do I lay a cable" });
    const [first] = found.structuredContent.results;
    assert.equal(first.id, "guides/first#cable");
    assert.equal(first.url, `${WIKI}/guides/first#cable`);
    assert.deepEqual(JSON.parse(found.content[0].text), found.structuredContent);

    const read = await call(client, "fetch", { id: first.id });
    assert.match(read.structuredContent.text, /^## Lay the cable/);
    assert.equal(read.structuredContent.url, first.url);

    const looked = await call(client, "lookup_function", { name: "Conn:receive" });
    assert.equal(looked.structuredContent.matches[0].signature, "Conn:receive(n?)");
    assert.deepEqual(looked.structuredContent.matches[0].errors, [{ code: "closed", meaning: "It is closed." }]);
    await client.close();
  });
}

test("a long page comes in parts which add up to the whole", async () => {
  const client = await connect();
  let offset = 0;
  let whole = "";
  for (let part = 0; part < 10; part++) {
    const { structuredContent: doc } = await call(client, "fetch", { id: `${WIKI}/ref/LONG`, offset });
    assert.ok(doc.text.length <= PAGE_SIZE + 200);
    const next = doc.metadata.next_offset;
    whole += next ? doc.text.slice(0, doc.text.lastIndexOf("[Cut here.") - 1) : doc.text;
    if (!next) break;
    offset = Number(next);
  }
  assert.equal(whole, data.pages[2].text);
  await client.close();
});

test("lookup finds modules and inherited functions", async () => {
  const client = await connect();
  const module = await call(client, "lookup_function", { name: "trunkline.net" });
  assert.deepEqual(module.structuredContent.modules[0].functions, ["Conn:receive(n?)"]);
  const inherited = await call(client, "lookup_function", { name: "Tls:receive" });
  assert.equal(inherited.structuredContent.matches[0].name, "Conn:receive");
  await client.close();
});

test("unknown ids and bad arguments give errors which help", async () => {
  const client = await connect();
  for (const [name, args, pattern] of [
    ["fetch", { id: "guides/nothing" }, /no page .*search/],
    ["fetch", { id: "guides/first#nothing" }, /no page/],
    ["fetch", { id: "https://elsewhere.example/x" }, /no page/],
    ["fetch", { id: "guides/first#__proto__" }, /no page/],
    ["fetch", { id: "guides/first", offset: 999999 }, /past the end/],
    ["fetch", { id: "guides/first", offset: -1 }, /offset/],
    ["search", { query: "x".repeat(201) }, /query/],
    ["search", {}, /query/],
    ["lookup_function", { name: "nothing.here" }, /No function or module/],
  ]) {
    const result = await call(client, name, args);
    assert.equal(result.isError, true, `${name} ${JSON.stringify(args)}`);
    assert.match(result.content[0].text, pattern);
  }
  await assert.rejects(call(client, "delete_everything", {}), /not found/);
  await client.close();
});

// Clients of the older revisions are answered as one server-sent event, newer ones with plain JSON.
const message = async (response) => {
  const text = await response.text();
  return JSON.parse(text.startsWith("event:") ? text.split("data: ")[1] : text);
};

test("bad requests are refused", async () => {
  const ping = JSON.stringify({ jsonrpc: "2.0", id: 1, method: "ping" });
  const errorOf = async (response, status, code) => {
    assert.equal(response.status, status);
    assert.equal((await message(response)).error.code, code);
  };
  await errorOf(await post("{nonsense"), 400, -32700);
  await errorOf(await post(`[${ping}]`), 400, -32600);
  await errorOf(await post("x".repeat(MAX_BODY + 1)), 413, -32000);
  await errorOf(await post(ping, { "content-type": "text/plain" }), 415, -32000);
  await errorOf(await post(ping, { origin: "null" }), 403, -32000);
  await errorOf(await post(ping, { origin: "file://x" }), 403, -32000);
  const unknown = await post(JSON.stringify({ jsonrpc: "2.0", id: 7, method: "no/such" }));
  assert.equal((await message(unknown)).error.code, -32601);
  const invalid = await post(JSON.stringify({ hello: 1 }));
  assert.ok([-32600, -32700].includes((await message(invalid)).error.code));
  for (const method of ["GET", "DELETE", "PUT"]) {
    assert.equal((await app.fetch(new Request(URL_, { method }))).status, 405, method);
  }
  assert.equal((await app.fetch(new Request("https://mcp.example.com/other"))).status, 404);
});

test("browsers may call it, and the front page says how to add it", async () => {
  const preflight = await app.fetch(new Request(URL_, { method: "OPTIONS",
    headers: { origin: "http://localhost:6274" } }));
  assert.equal(preflight.status, 204);
  assert.equal(preflight.headers.get("access-control-allow-origin"), "*");
  assert.match(preflight.headers.get("access-control-allow-headers"), /MCP-Protocol-Version/);
  const home = await app.fetch(new Request("https://mcp.example.com/"));
  assert.equal(home.status, 200);
  const html = await home.text();
  assert.match(html, /claude mcp add --transport http trunkline https:\/\/mcp\.example\.com\/mcp/);
  assert.match(html, /ChatGPT/);
});

test("nothing is read until a tool needs it, only known pages are, and each once", async () => {
  const seen = [];
  const fresh = createApp(meta, async (path) => (seen.push(path), files.get(path)));
  const tool = async (name, args) => (await fresh.fetch(new Request(URL_, { method: "POST",
    headers: { "content-type": "application/json", accept: "application/json, text/event-stream" },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }) }))).text();
  await fresh.fetch(new Request("https://mcp.example.com/"));
  assert.deepEqual(seen, []);
  await tool("fetch", { id: "guides/first" });
  await tool("fetch", { id: "guides/first#cable" });
  await tool("fetch", { id: "../functions" });
  assert.deepEqual(seen, ["index.json", "pages/guides/first.json"]);
});

test("the index holds the words as a query is split", async () => {
  const index = JSON.parse(files.get("index.json"));
  assert.deepEqual(words("How do I lay the Cables of a trunkline_router?"),
    ["lay", "cable", "trunkline_router", "trunkline", "router"]);
  for (const word of words("Lay the cable. Reads from the socket.")) assert.ok(Object.hasOwn(index.postings, word), word);
});
