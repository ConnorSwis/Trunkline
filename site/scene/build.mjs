// Rebuilds out/page.js and out/scene.js, which are committed so that scripts/site.py needs no node:
//   cd site/scene && npm ci && npm run build      (npm run models first, when the mod's blocks have changed)
import { readFileSync } from "node:fs";
import { build } from "esbuild";

const notice = (name) => {
  const { version } = JSON.parse(readFileSync(`node_modules/${name}/package.json`, "utf8"));
  const licence = readFileSync(`node_modules/${name}/${name === "three" ? "LICENSE" : "LICENSE.md"}`, "utf8");
  return `/*! ${name} ${version}\n${licence.trim()}\n*/`;
};
for (const [entry, library] of [["page", "animejs"], ["scene", "three"]]) {
  await build({
    entryPoints: [`${entry}.js`], outfile: `out/${entry}.js`, bundle: true, minify: true, format: "esm",
    target: "es2022", legalComments: "none", banner: { js: notice(library) },
  });
}
