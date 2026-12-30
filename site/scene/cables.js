// Thick cable as the mod draws it (CableShapes, CableMesh): a run 6 pixels square, a joint box of 7 where it turns and
// a collar of 8, one deep, against a machine. Runs follow one axis at a time; texture pixels are never stretched.
export const HALF = 3, JOINT = 3.5, COLLAR = 4;
const WRAP = [0, 6, 4, 2]; // where each face's strip of copper starts, so that the stripes wind round the cable
const SHADES = [[0.6, 0.6], [1, 0.5], [0.8, 0.8]]; // the game's: east, west; up, down; south, north
const UNIT = [[1, 0, 0], [0, 1, 0], [0, 0, 1]];
const cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];

// The quads (as scene.js takes them) of a box from min to max, in world units; `uv` gives a corner's texture pixel.
function box(out, min, max, pixel, uv) {
  for (let n = 0; n < 3; n++) {
    for (const sign of [1, -1]) {
      const a = (n + 1) % 3, b = (n + 2) % 3, normal = UNIT[n].map((v) => v * sign);
      // anticlockwise seen from outside, then handed on as: top left, top right, bottom right, bottom left
      let ring = [[0, 0], [1, 0], [1, 1], [0, 1]].map(([i, j]) => {
        const p = [0, 0, 0];
        p[n] = sign > 0 ? max[n] : min[n];
        p[a] = i ? max[a] : min[a];
        p[b] = j ? max[b] : min[b];
        return p;
      });
      if (sign < 0) ring = ring.reverse();
      const quad = [];
      for (const p of [ring[0], ring[3], ring[2], ring[1]]) {
        quad.push(...p, ...pixel(...uv(p, normal, n)));
      }
      out.push([...quad, SHADES[n][sign > 0 ? 0 : 1]]);
    }
  }
}

/**
 * One connection: `points` run from port to port along the axes, `ground` is the floor, `px` the size of a texture
 * pixel in the world, `skin` gives the atlas place of a pixel of the run, joint and collar textures.
 */
export function cableQuads(points, { px, ground, fibre, skin }) {
  const out = [];
  const centred = (centre) => (p, normal, n) =>
    [0, 1].map((k) => 8 + (p[(n + 1 + k) % 3] - centre[(n + 1 + k) % 3]) / px);
  const square = (centre, half, only) => {
    const min = centre.map((c, k) => c - (k === only?.axis ? 0 : half * px));
    const max = centre.map((c, k) => c + (k === only?.axis ? 0 : half * px));
    if (only) [min[only.axis], max[only.axis]] = only.span;
    min[1] = Math.max(min[1], ground);
    return [min, max];
  };
  for (let i = 1; i < points.length; i++) {
    const from = points[i - 1], to = points[i];
    const axis = [0, 1, 2].find((k) => Math.abs(to[k] - from[k]) > 1e-6);
    const low = Math.min(from[axis], to[axis]), high = Math.max(from[axis], to[axis]), block = 16 * px;
    // cut where the texture begins again
    for (let s = low; s < high - 1e-6;) {
      const start = Math.floor(s / block + 1e-6) * block, next = Math.min(high, start + block);
      const [min, max] = square(from, HALF, { axis, span: [s, next] });
      box(out, min, max, skin.run, (p, normal, n) => {
        if (n === axis) return centred(from)(p, normal, n);
        let face = UNIT[axis === 1 ? 2 : 1], k = 0;
        while (k < 3 && face.some((v, j) => v !== normal[j])) { face = cross(UNIT[axis], face); k++; }
        const across = cross(UNIT[axis], normal), j = across.findIndex((v) => v !== 0);
        return [(fibre ? 5 : WRAP[k]) + HALF + (p[j] - from[j]) * across[j] / px, (p[axis] - start) / px];
      });
      s = next;
    }
  }
  for (const corner of points.slice(1, -1)) box(out, ...square(corner, JOINT), skin.joint, centred(corner));
  for (const [end, next] of [[points[0], points[1]], [points.at(-1), points.at(-2)]]) {
    const axis = [0, 1, 2].find((k) => Math.abs(next[k] - end[k]) > 1e-6), in_ = end[axis] + Math.sign(next[axis] - end[axis]) * px;
    box(out, ...square(end, COLLAR, { axis, span: [Math.min(end[axis], in_), Math.max(end[axis], in_)] }), skin.collar,
      centred(end));
  }
  return out;
}
