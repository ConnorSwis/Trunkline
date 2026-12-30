// The night town behind the route: our own flat-coloured voxels, merged into a few meshes, laid out the same way
// every time. Nothing in front of the cable is taller than a kerb, so no camera position can hide a device.
import { AdditiveBlending, BufferGeometry, CanvasTexture, Color, Float32BufferAttribute, Mesh, MeshBasicMaterial,
  SRGBColorSpace } from "three";

const WARM = 0xffc873, AMBER = 0xd99a4e;
const noise = (n) => { const s = Math.sin(n * 91.7 + 13.1) * 43758.5453; return s - Math.floor(s); };

// a soft round light, painted here: used for lamp pools, the packet and the arrivals
export function glowTexture() {
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = 64;
  const paint = canvas.getContext("2d"), fade = paint.createRadialGradient(32, 32, 0, 32, 32, 32);
  for (const [at, a] of [[0, 1], [0.25, 0.55], [0.6, 0.14], [1, 0]]) fade.addColorStop(at, `rgba(255,255,255,${a})`);
  paint.fillStyle = fade;
  paint.fillRect(0, 0, 64, 64);
  const texture = new CanvasTexture(canvas);
  texture.colorSpace = SRGBColorSpace;
  return texture;
}

function bucket() {
  const position = [], uv = [], color = [], index = [], tint = new Color();
  return {
    quad(corners, hex, shade = 1) {
      tint.set(hex).multiplyScalar(shade);
      const n = position.length / 3;
      for (const c of corners) position.push(...c);
      for (let i = 0; i < 4; i++) color.push(tint.r, tint.g, tint.b);
      uv.push(0, 1, 1, 1, 1, 0, 0, 0);
      index.push(n, n + 3, n + 2, n, n + 2, n + 1);
    },
    // a box standing on y, centred on x and z; the sides we can see are shaded as the game does
    box(x, y, z, w, h, d, hex, flat = false) {
      const a = x - w / 2, b = x + w / 2, c = y, e = y + h, f = z - d / 2, g = z + d / 2;
      this.quad([[a, e, f], [b, e, f], [b, e, g], [a, e, g]], hex);
      this.quad([[a, e, g], [b, e, g], [b, c, g], [a, c, g]], hex, flat ? 1 : 0.7);
      this.quad([[b, e, g], [b, e, f], [b, c, f], [b, c, g]], hex, flat ? 1 : 0.45);
      this.quad([[a, e, f], [a, e, g], [a, c, g], [a, c, f]], hex, flat ? 1 : 0.45);
    },
    mesh(material) {
      const geometry = new BufferGeometry();
      geometry.setAttribute("position", new Float32BufferAttribute(position, 3));
      geometry.setAttribute("uv", new Float32BufferAttribute(uv, 2));
      geometry.setAttribute("color", new Float32BufferAttribute(color, 3));
      geometry.setIndex(index);
      return new Mesh(geometry, material);
    },
  };
}

export function createTown(glow, { plinth, face, registry, clear }) {
  const solid = bucket(), lit = bucket(), pools = bucket();
  const pool = (x, z, r, hex, y = 0.02) =>
    pools.quad([[x - r, y, z - r], [x + r, y, z - r], [x + r, y, z + r], [x - r, y, z + r]], hex);

  // ground: grass in two tones, then the road in front of the cable with its dashes and kerbs
  solid.box(0, -0.6, -6, 90, 0.59, 52, 0x111b22);
  const inWay = (x, z) => clear.some(([a, b]) => x > Math.min(a[0], b[0]) - 0.6 && x < Math.max(a[0], b[0]) + 0.6
    && z > Math.min(a[2], b[2]) - 0.6 && z < Math.max(a[2], b[2]) + 0.6);
  for (let i = 0; i < 240; i++) {
    const x = noise(i) * 44 - 23, z = noise(i + 500) * 20 - 14;
    solid.box(x, -0.02, z, 1, 0.012 + noise(i + 7) * 0.006, 1, noise(i + 9) > 0.5 ? 0x15222a : 0x0f1920);
    if (z > -12 && !inWay(x + 0.2, z + 0.1)) solid.box(x + 0.2, -0.02, z + 0.1, 0.07, 0.14 + noise(i + 3) * 0.1, 0.07, 0x27463f);
  }
  solid.box(0, -0.02, 2.35, 70, 0.035, 1.7, 0x222736);
  solid.box(0, -0.02, 1.42, 70, 0.09, 0.14, 0x39415a);
  solid.box(0, -0.02, 3.28, 70, 0.09, 0.14, 0x39415a);
  for (let x = -24; x < 24; x += 1.4) solid.box(x, 0.01, 2.35, 0.6, 0.012, 0.09, 0x767b8c);
  for (let i = 0; i < 46; i++) { // flowers along the far side of the road
    const x = i - 22 + noise(i + 40) * 0.6;
    solid.box(x, -0.02, 3.75 + noise(i + 41) * 1.6, 0.11, 0.09, 0.11, [0x8a4a63, 0x9a8a4a, 0x4f6a96][i % 3]);
  }

  function window_(x, y, z, w = 0.5, h = 0.55, on = true) {
    solid.box(x, y - 0.05, z, w + 0.12, h + 0.1, 0.04, 0x1a1a24);
    lit.box(x, y, z + 0.03, w, h, 0.02, on ? WARM : 0x26344d, true);
    solid.box(x, y, z + 0.05, 0.05, h, 0.02, 0x2a2430);
    solid.box(x, y + h / 2 - 0.02, z + 0.05, w, 0.05, 0.02, 0x2a2430);
  }
  function house(x, z, w, h, wall, roof, seed) {
    const d = 1.7, front = z + d / 2;
    solid.box(x, 0, z, w, h, d, wall);
    solid.box(x, 0, z, w + 0.1, 0.22, d + 0.1, 0x3a3f50);
    for (let i = 0; i < 4; i++) solid.box(x, h + i * 0.24, z, w + 0.35 - i * 0.55, 0.24, d + 0.35 - i * 0.42, roof);
    solid.box(x + w * 0.28, h + 0.2, z - 0.3, 0.34, 1, 0.34, 0x3b3038);
    solid.box(x, 0, front + 0.02, 0.62, 1.15, 0.04, 0x3d2c28);
    lit.box(x + 0.18, 0.55, front + 0.05, 0.07, 0.07, 0.02, AMBER, true);
    const n = Math.max(1, Math.floor((w - 1) / 1.7));
    for (let i = 1; i <= n; i++) {
      for (const side of [-1, 1]) window_(x + side * i * (w / 2 - 0.4) / n, 0.65, front, 0.5, 0.55, noise(seed + i * side) > 0.25);
    }
    pool(x, front + 0.8, 1.5, 0x3a2a16);
  }
  house(-5.6, -3.3, 4.6, 2, 0x4a3b36, 0x5a2f35, 3); // the player's house, behind the phone and access point
  house(6.4, -3.1, 2.9, 1.7, 0x35424a, 0x29465a, 11); // the web server's owner
  house(10.6, -3.6, 2.7, 1.6, 0x454056, 0x4a2f48, 17);
  house(-11.6, -3.8, 3, 1.7, 0x3c4a40, 0x57413a, 23);

  // the provider's shop, with its sign
  solid.box(-0.55, 0, -2.9, 2.7, 2.15, 1.4, 0x2f3c57);
  solid.box(-0.55, 2.15, -2.9, 2.95, 0.18, 1.65, 0x55607e);
  window_(-1.15, 0.5, -2.2, 0.9, 0.7);
  solid.box(0.25, 0, -2.18, 0.6, 1.2, 0.04, 0x1c2438);
  lit.box(0.25, 0.75, -2.15, 0.36, 0.3, 0.02, 0x8fd8d0, true);
  solid.box(-0.55, 1.45, -2.14, 2, 0.6, 0.06, 0x131a2e);
  const LETTERS = [["10001", "11001", "10101", "10011", "10001"], ["111", "100", "110", "100", "111"],
    ["111", "010", "010", "010", "010"]]; // NET
  let left = -1.29;
  for (const rows of LETTERS) {
    rows.forEach((row, line) => [...row].forEach((on, k) => {
      if (on === "1") lit.box(left + k * 0.11, 1.9 - line * 0.09, -2.09, 0.105, 0.088, 0.02, 0x7ff0e0, true);
    }));
    left += rows[0].length * 0.11 + 0.14;
  }
  pool(-0.55, -1.5, 1.7, 0x0f4a46);

  // the registry's plinth and the little hall around it
  const { x: rx, z: rz } = registry;
  // one plain block, its side where the cable climbs, with a rim of light round the floor behind
  const wide = (face - rx) * 2;
  solid.box(rx, 0, rz, wide, plinth, wide, 0x4a4778);
  solid.box(rx, 0, rz - 1.25, 2.6, 0.12, 0.9, 0x39375a);
  // slim posts under the level runs
  for (const [a, b] of clear) {
    const length = Math.hypot(b[0] - a[0], b[2] - a[2]);
    if (length < 0.8 || a[1] > 0.7) continue;
    const posts = Math.max(1, Math.round(length / 1.4));
    for (let i = 0; i < posts; i++) {
      const t = (i + 0.5) / posts, x = a[0] + (b[0] - a[0]) * t, z = a[2] + (b[2] - a[2]) * t;
      solid.box(x, 0, z, 0.13, a[1] - 0.22, 0.13, 0x454d66);
      solid.box(x, 0, z, 0.3, 0.04, 0.3, 0x39415a);
    }
  }
  for (const side of [-1, 1]) {
    for (const back of [0.9, -0.9]) {
      solid.box(rx + side * 1.45, 0, rz - 0.4 + back * 0.7, 0.26, 2.7, 0.26, 0x6b678f);
      lit.box(rx + side * 1.45, 2.7, rz - 0.4 + back * 0.7, 0.2, 0.2, 0.2, 0xc79cf2, true);
    }
  }
  pool(rx, rz + 0.4, 2.4, 0x2a1840);

  for (const [i, x] of [-9.4, -6.4, -3.1, 0.9, 4.1, 8.4, 12.6].entries()) { // street lamps behind the cable
    const z = -1.35;
    solid.box(x, 0, z, 0.1, 1.9, 0.1, 0x454d66);
    solid.box(x, 1.9, z, 0.34, 0.08, 0.34, 0x454d66);
    lit.box(x, 1.64, z, 0.22, 0.26, 0.22, WARM, true);
    pool(x, z + 0.15, 1.35, 0x4a3414, 0.03 + i * 0.001);
    pools.quad([[x - 0.55, 2.32, z + 0.13], [x + 0.55, 2.32, z + 0.13], [x + 0.55, 1.22, z + 0.13], [x - 0.55, 1.22, z + 0.13]], 0x6a4a1e);
  }

  function tree(x, z, s) {
    solid.box(x, 0, z, 0.25 * s, 0.8 * s, 0.25 * s, 0x3a2c26);
    solid.box(x, 0.7 * s, z, 1.2 * s, 0.6 * s, 1.2 * s, 0x1d3b33);
    solid.box(x, 1.3 * s, z, 0.85 * s, 0.45 * s, 0.85 * s, 0x24483d);
    solid.box(x, 1.75 * s, z, 0.45 * s, 0.35 * s, 0.45 * s, 0x2b5647);
  }
  [[-9.1, -2.6, 1.2], [-2.4, -3.4, 1.05], [4.55, -2.5, 0.9], [8.5, -2.4, 1.1], [13.2, -2.9, 1.3]].forEach((t) => tree(...t));
  for (let i = 0; i < 46; i++) {
    const x = noise(i + 100) * 44 - 22, z = -6.5 - noise(i + 200) * 8;
    if (Math.abs(x - rx) > 2.6 || z < -9) tree(x, z, 0.8 + noise(i + 300) * 0.8);
  }
  for (let i = 0; i < 9; i++) { // farther roofs with a light or two
    const x = i * 5.2 - 21 + noise(i + 60) * 2, z = -13 - noise(i + 61) * 3, w = 1.8 + noise(i + 62);
    solid.box(x, 0, z, w, 1.3 + noise(i + 63), 1.4, 0x232c45);
    solid.box(x, 1.3 + noise(i + 63), z, w * 0.7, 0.35, 1.1, 0x2d2a44);
    lit.box(x - 0.3, 0.7, z + 0.72, 0.24, 0.28, 0.02, AMBER, true);
    if (i % 2) lit.box(x + 0.4, 0.7, z + 0.72, 0.24, 0.28, 0.02, AMBER, true);
  }
  for (let i = 0; i < 40; i++) { // hills: stepped columns which the fog softens
    const x = i * 2 - 39, far = 1.4 + Math.sin(i * 0.45) * 0.8 + Math.sin(i * 0.17 + 2) * 0.9 + noise(i) * 0.4;
    solid.box(x, 0, -19 - (i % 2), 2.05, Math.max(0.6, Math.round(far * 2.5) / 2.5), 2, 0x0e1522);
    solid.box(x + 1, 0, -26, 2.05, Math.max(1, Math.round((far + 1.2 + Math.sin(i * 0.3)) * 2) / 2), 2, 0x0a101d);
  }

  const meshes = [
    solid.mesh(new MeshBasicMaterial({ vertexColors: true })),
    lit.mesh(new MeshBasicMaterial({ vertexColors: true })),
    pools.mesh(new MeshBasicMaterial({ map: glow, vertexColors: true, transparent: true, depthWrite: false,
      blending: AdditiveBlending })),
  ];

  // stars hang on the camera, so there is sky above the hills at every step
  const stars = bucket();
  for (let i = 0; i < 90; i++) {
    const x = noise(i + 700) * 90 - 45, y = 5.5 + noise(i + 800) * 12, r = 0.07 + noise(i + 900) * 0.09;
    stars.quad([[x - r, y + r, -60], [x + r, y + r, -60], [x + r, y - r, -60], [x - r, y - r, -60]], 0xc8d2f0,
      0.25 + noise(i + 950) * 0.6);
  }
  return { meshes, stars: stars.mesh(new MeshBasicMaterial({ vertexColors: true, fog: false })) };
}
