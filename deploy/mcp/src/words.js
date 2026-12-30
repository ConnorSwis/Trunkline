// How text is split into words. build.js makes the index with this and the Worker splits queries with it, so there
// is one implementation.
const STOP = new Set("a an and are as at be by can do does for from how i in is it my of on or the to what with you"
  .split(" "));

export function words(text) {
  const out = [];
  for (const word of text.toLowerCase().match(/[a-z0-9_]+/g) ?? []) {
    for (const part of word.includes("_") ? [word, ...word.split("_")] : [word]) {
      if (part && !STOP.has(part)) out.push(part.length > 3 && part.endsWith("s") ? part.slice(0, -1) : part);
    }
  }
  return out;
}
