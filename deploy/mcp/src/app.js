// The HTTP side of the documentation server: one stateless MCP endpoint and one page of words.
// Nothing is stored or logged, and no address given by a caller is ever requested.
import { createMcpHandler, McpServer } from "@modelcontextprotocol/server";
import * as z from "zod";
import { createLibrary, MAX_RESULTS } from "./library.js";

export const MAX_BODY = 16 * 1024;
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers":
    "Content-Type, Accept, Authorization, MCP-Protocol-Version, Mcp-Method, Mcp-Name, Mcp-Session-Id, Last-Event-ID",
  "Access-Control-Expose-Headers": "MCP-Protocol-Version, Mcp-Session-Id",
  "Access-Control-Max-Age": "86400",
};
const READ_ONLY = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false };
const quiet = { debug() {}, info() {}, warn() {}, error() {} };

const answer = (value) => ({ content: [{ type: "text", text: JSON.stringify(value) }], structuredContent: value });
const refuse = (message) => ({ content: [{ type: "text", text: message }], isError: true });

const hit = z.object({ id: z.string(), title: z.string(), url: z.string(), kind: z.string(), text: z.string() });
const document = z.object({ id: z.string(), title: z.string(), text: z.string(), url: z.string(),
  metadata: z.record(z.string(), z.string()) });
const value = z.object({ name: z.string(), type: z.string(), doc: z.string() });
const match = z.object({ name: z.string(), signature: z.string(), module: z.string(), require: z.string(),
  description: z.string(), params: z.array(value.extend({ optional: z.boolean() })), returns: z.array(value),
  errors: z.array(z.object({ code: z.string(), meaning: z.string() })), on: z.array(z.string()), waits: z.boolean(),
  unstable: z.string(), examples: z.array(z.string()), id: z.string(), url: z.string() });
const moduleInfo = z.object({ name: z.string(), id: z.string(), url: z.string(), summary: z.string(),
  functions: z.array(z.string()), functionCount: z.number() });

const searchInput = z.object({ query: z.string().min(1).max(200).describe("Words to look for") });
const searchOutput = z.object({ results: z.array(hit) });
const fetchInput = z.object({
  id: z.string().min(1).max(200).describe("Id from search, such as guides/first-network or api/net#net.connect"),
  offset: z.number().int().min(0).max(10_000_000).optional().describe("Where to go on, in characters"),
});
const lookupInput = z.object({
  name: z.string().min(1).max(100).describe("Such as net.connect, Conn:receive, router.set or trunkline.mail"),
});
const lookupOutput = z.object({ matches: z.array(match), otherMatches: z.array(z.string()),
  modules: z.array(moduleInfo) });

function mcpServer(library, meta) {
  const server = new McpServer({ name: "trunkline-docs", title: "Trunkline documentation", version: meta.version }, {
    instructions: `Documentation of Trunkline ${meta.version}, an in-game Internet and telephone add-on for ` +
      `CC: Tweaked (Minecraft ${meta.minecraft}). Use search, then fetch. Before writing Lua, check calls with ` +
      "lookup_function. Cite the url of what you use.",
  });
  server.registerTool("search", {
    title: "Search the Trunkline docs",
    description: `Search Trunkline's guides, item pages, Lua API and reference documents. Returns up to ` +
      `${MAX_RESULTS} results; read one with fetch.`,
    inputSchema: searchInput,
    outputSchema: searchOutput,
    annotations: READ_ONLY,
  }, async ({ query }) => answer({ results: await library.search(query) }));
  server.registerTool("fetch", {
    title: "Read a Trunkline docs page",
    description: "Read one page or section as Markdown, by an id from search. A long one comes in parts: pass " +
      "metadata.next_offset as offset for the next.",
    inputSchema: fetchInput,
    outputSchema: document,
    annotations: READ_ONLY,
  }, async ({ id, offset }) => {
    const found = await library.fetch(id, offset);
    return found.error ? refuse(found.error) : answer(found.document);
  });
  server.registerTool("lookup_function", {
    title: "Look up a Trunkline Lua function",
    description: "Exact signature, parameters, returns and error codes of a Trunkline Lua function, or the list " +
      "of functions of a module or peripheral.",
    inputSchema: lookupInput,
    outputSchema: lookupOutput,
    annotations: READ_ONLY,
  }, async ({ name }) => {
    const found = await library.lookup(name);
    return found.error ? refuse(found.error) : answer(found);
  });
  return server;
}

// The specification asks servers to check Origin, against DNS rebinding. This one is public, without sign-in or
// private data, so any web page may use it; "null" and other things which are no web origin are refused.
function originAllowed(origin) {
  if (origin === null) return true;
  try {
    const url = new URL(origin);
    return (url.protocol === "https:" || url.protocol === "http:") && url.origin === origin;
  } catch {
    return false;
  }
}

function rpcError(status, code, message) {
  return Response.json({ jsonrpc: "2.0", id: null, error: { code, message } }, { status });
}

async function readLimited(request) {
  if (Number(request.headers.get("content-length") ?? 0) > MAX_BODY) return null;
  const chunks = [];
  let size = 0;
  for await (const chunk of request.body ?? []) {
    size += chunk.byteLength;
    if (size > MAX_BODY) return null;
    chunks.push(chunk);
  }
  return await new Blob(chunks).text();
}

const escape = (text) => text.replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`);

function homePage(meta, address) {
  const url = escape(address);
  return `<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Trunkline documentation for coding assistants</title>
<style>body{font-family:system-ui,sans-serif;max-width:40rem;margin:2rem auto;padding:0 1rem;line-height:1.5}
pre{overflow-x:auto;border:1px solid #8886;padding:.75rem}:root{color-scheme:light dark}</style></head><body>
<h1>Trunkline documentation for coding assistants</h1>
<p>This is an <a href="https://modelcontextprotocol.io">MCP</a> server: your assistant can search and read the
<a href="${escape(meta.wikiUrl)}/">Trunkline wiki</a> and look up Lua functions. It only reads, needs no sign-in and
stores and logs nothing.</p>
<p>Address:</p><pre>${url}</pre>
<h2>ChatGPT (web)</h2>
<p>Open Plugins, press the plus button, choose <em>Add custom MCP server</em>, give it a name and the address above,
pick no authentication, confirm and create it, then install it. Which plans offer this is decided by OpenAI.</p>
<h2>Claude Code</h2><pre>claude mcp add --transport http trunkline ${url}</pre>
<h2>Cursor (.cursor/mcp.json)</h2><pre>{ "mcpServers": { "trunkline": { "url": "${url}" } } }</pre>
<h2>VS Code (.vscode/mcp.json)</h2><pre>{ "servers": { "trunkline": { "type": "http", "url": "${url}" } } }</pre>
</body></html>
`;
}

export function createApp(meta, read) {
  const library = createLibrary(meta, read);
  const handler = createMcpHandler(() => mcpServer(library, meta), {
    logger: quiet, onerror() {}, maxRequestBodySize: MAX_BODY, responseMode: "json",
  });

  async function serveMcp(request) {
    if (request.method === "OPTIONS") return new Response(null, { status: 204 });
    if (request.method !== "POST") {
      return new Response("Only POST is served here.\n", { status: 405, headers: { Allow: "POST, OPTIONS" } });
    }
    const type = (request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase();
    if (type !== "application/json") return rpcError(415, -32000, "Content-Type must be application/json");
    const body = await readLimited(request);
    if (body === null) return rpcError(413, -32000, `The request is larger than ${MAX_BODY} bytes`);
    let parsed;
    try {
      parsed = JSON.parse(body);
    } catch {
      return rpcError(400, -32700, "Parse error");
    }
    // Batches left the protocol in 2025-06-18, and would let one request ask for many answers.
    if (Array.isArray(parsed)) return rpcError(400, -32600, "Batches are not supported");
    return handler.fetch(new Request(request.url, { method: "POST", headers: request.headers, body }));
  }

  return {
    async fetch(request) {
      const url = new URL(request.url);
      if (!originAllowed(request.headers.get("origin"))) return rpcError(403, -32000, "Origin not allowed");
      let response;
      if (url.pathname === "/mcp") {
        response = await serveMcp(request);
      } else if (url.pathname === "/" && (request.method === "GET" || request.method === "HEAD")) {
        response = new Response(homePage(meta, `${url.origin}/mcp`), {
          headers: { "Content-Type": "text/html; charset=utf-8",
            "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'" },
        });
      } else {
        response = new Response("Not found. The MCP endpoint is /mcp.\n", { status: 404 });
      }
      const out = new Response(response.body, response);
      for (const [name, text] of Object.entries(CORS)) out.headers.set(name, text);
      out.headers.set("X-Content-Type-Options", "nosniff");
      return out;
    },
  };
}
