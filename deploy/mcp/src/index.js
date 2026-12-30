import meta from "../../../build/mcp/meta.json" with { type: "json" };
import { createApp } from "./app.js";

let app;

export default {
  fetch(request, env) {
    app ??= createApp(meta, async (path) => {
      const found = await env.ASSETS.fetch(new URL(path, "https://assets.invalid/"));
      if (!found.ok) throw new Error("A file of the server is missing");
      return found.text();
    });
    return app.fetch(request);
  },
};
