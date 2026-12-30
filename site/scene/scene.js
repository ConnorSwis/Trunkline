// The night diorama: the mod's own blocks in a small town, the cables between them and the packet. Loaded only when the section
// comes near. Draws only when asked to.
import {
  AdditiveBlending, BoxGeometry, BufferGeometry, Color, Float32BufferAttribute, Fog, Group, Mesh, MeshBasicMaterial,
  NearestFilter, PerspectiveCamera, QuadraticBezierCurve3, Scene, Sprite, SpriteMaterial, SRGBColorSpace, Texture,
  Vector3, WebGLRenderer,
} from "three";
import data from "./models.js";
import { createTown, glowTexture } from "./town.js";

const V = (x, y, z) => new Vector3(x, y, z);
const COPPER = 0xe0884c, TEAL = 0x5fd6c6;
const PLINTH = 1.1;
// Where each step stands: model, place, size, quarter turns (a block's front is north; turned to face us).
const NODES = {
  cell: { model: "cell", at: V(-8, 0, 0.3), size: 2, turn: 0, top: 1.95 },
  ap: { model: "ap", at: V(-4.8, 0, 0), size: 1.25, turn: 2, top: 1.45 },
  home: { model: "router", at: V(-1.6, 0, 0), size: 1.15, turn: 2, top: 1.45 },
  provider: { model: "router", at: V(2.2, 0, 0), size: 1.15, turn: 2, top: 1.45 },
  registry: { model: "registry", at: V(2.4, PLINTH, -4.4), size: 1.3, turn: 2, top: PLINTH + 1.55 },
  server: { model: "server", at: V(6, 0, 0), size: 1.15, turn: 2, top: 1.45 },
};
const ROUTE = ["cell", "ap", "home", "provider", "registry", "provider", "server", "provider", "home", "ap", "cell"];

export function createScene(canvas, image, { fog }) {
  const renderer = new WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: "low-power" });
  const scene = new Scene();
  scene.fog = new Fog(new Color(fog), 20, 40);
  const camera = new PerspectiveCamera(32, 1, 0.5, 80);
  const [atlasW, atlasH] = data.atlas;
  const atlas = new Texture(image);
  Object.assign(atlas, { colorSpace: SRGBColorSpace, magFilter: NearestFilter, minFilter: NearestFilter,
    generateMipmaps: false, flipY: false, needsUpdate: true });
  const textured = new MeshBasicMaterial({ map: atlas, vertexColors: true, alphaTest: 0.5 });
  const flat = (color, more) => new MeshBasicMaterial({ color, ...more });
  const box = (w, h, d, material, x, y, z, parent = scene) => {
    const mesh = new Mesh(new BoxGeometry(w, h, d), material);
    mesh.position.set(x, y, z);
    parent.add(mesh);
    return mesh;
  };

  // quads: four corners (x y z u v each, seen from outside from the top left) and a shade. Everything with a texture
  // goes into one mesh.
  const position = [], uv = [], color = [], index = [], tint = new Color();
  function add(quads, place) {
    for (const quad of quads) {
      const n = position.length / 3;
      tint.setRGB(quad[20], quad[20], quad[20], SRGBColorSpace);
      for (let i = 0; i < 20; i += 5) {
        position.push(...(place ? place(quad[i], quad[i + 1], quad[i + 2]) : [quad[i], quad[i + 1], quad[i + 2]]));
        uv.push(quad[i + 3] / atlasW, quad[i + 4] / atlasH);
        color.push(tint.r, tint.g, tint.b);
      }
      index.push(n, n + 3, n + 2, n, n + 2, n + 1);
    }
  }
  // a block of the mod: its centre and floor, its size, half turns
  function block(model, at, size, turn) {
    const sign = turn % 4 === 2 ? -1 : 1, drop = model === "cell" ? 1 / 16 : 0;
    add(data.models[model], (x, y, z) =>
      [at.x + (x - 0.5) * size * sign, at.y + (y - drop) * size, at.z + (z - 0.5) * size * sign]);
  }

  const glow = glowTexture();
  const town = createTown(glow, { plinth: PLINTH, registry: NODES.registry.at });
  scene.add(...town.meshes, camera);
  camera.add(town.stars);

  const slabs = [];
  for (const node of Object.values(NODES)) {
    block(node.model, node.at, node.size, node.turn);
    if (node !== NODES.registry) slabs.push(node);
  }
  // the radio tower, far behind the town
  for (let i = 0; i < 4; i++) block("mast", V(-3.2, i * 1.3, -12), 1.3, 2);
  block("tower", V(-3.2, 5.2, -12), 1.3, 2);
  for (const node of slabs) {
    const phone = node.model === "cell", wide = phone ? 1.3 : node.size + 0.35;
    box(wide, 0.1, phone ? 0.8 : wide, flat(0x343e60), node.at.x, -0.055, node.at.z);
  }

  // cables: square runs a quarter block thick, the texture repeated every block, as in the game
  function cable(a, b, kind) {
    const slot = data.cables[kind], cell = data.cell, px = cell / 16;
    const u0 = (slot % data.columns) * cell + 6 * px, u1 = u0 + 4 * px, top = Math.floor(slot / data.columns) * cell;
    const along = b.clone().sub(a), length = along.length();
    along.normalize();
    const side = V(-along.z, 0, along.x).multiplyScalar(0.11);
    const quads = [];
    for (let s = 0; s < length; s += 1) {
      const t = Math.min(1, length - s), p = a.clone().addScaledVector(along, s), q = p.clone().addScaledVector(along, t);
      const v1 = top + t * cell;
      const at = (c, k, y) => [c.x + side.x * k, c.y + y, c.z + side.z * k];
      const face = (c1, c2, c3, c4, shade) => quads.push([...c1, u0, top, ...c2, u1, top, ...c3, u1, v1, ...c4, u0, v1, shade]);
      face(at(p, -1, 0.14), at(p, 1, 0.14), at(q, 1, 0.14), at(q, -1, 0.14), 1);
      face(at(p, 1, 0.14), at(p, 1, -0.08), at(q, 1, -0.08), at(q, 1, 0.14), 0.7);
      face(at(p, -1, -0.08), at(p, -1, 0.14), at(q, -1, 0.14), at(q, -1, -0.08), 0.7);
    }
    add(quads);
  }
  // up the front of the plinth
  function riser(x, z, height, kind) {
    const slot = data.cables[kind], cell = data.cell, u0 = (slot % data.columns) * cell + 6 * cell / 16;
    const u1 = u0 + cell / 4, top = Math.floor(slot / data.columns) * cell, a = x - 0.11, b = x + 0.11;
    add([[a, height, z, u0, top, b, height, z, u1, top, b, 0.05, z, u1, top + cell, a, 0.05, z, u0, top + cell, 0.85]]);
  }
  cable(NODES.ap.at, NODES.home.at, 0);
  cable(NODES.home.at, NODES.provider.at, 0);
  const { at: hall } = NODES.registry, face = hall.z + 1.16;
  const corner = V(NODES.provider.at.x, 0, face + 0.7), foot = V(hall.x, 0, face + 0.7);
  cable(NODES.provider.at, corner, 1);
  cable(corner.clone().setX(corner.x - 0.11), foot, 1);
  cable(foot, V(hall.x, 0, face), 1);
  riser(hall.x, face + 0.02, PLINTH, 1);
  cable(V(hall.x, PLINTH, face), V(hall.x, PLINTH, hall.z), 1);
  cable(NODES.provider.at, NODES.server.at, 1);
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new Float32BufferAttribute(position, 3));
  geometry.setAttribute("uv", new Float32BufferAttribute(uv, 2));
  geometry.setAttribute("color", new Float32BufferAttribute(color, 3));
  geometry.setIndex(index);
  scene.add(new Mesh(geometry, textured));

  // radio: teal dashes over the air between the phone and the access point
  const over = (node) => V(node.at.x, node.top, node.at.z);
  const arc = new QuadraticBezierCurve3(over(NODES.cell), V(-6.4, 3.3, 0.2), over(NODES.ap));
  const dashes = [], tip = V(0, 0, 0);
  for (let i = 1; i < 12; i++) {
    const at = arc.getPointAt(i / 12), along = arc.getTangentAt(i / 12);
    const piece = new BoxGeometry(0.17, 0.05, 0.05).rotateZ(Math.atan2(along.y, along.x)).translate(at.x, at.y, at.z);
    const corners = piece.getAttribute("position"), order = piece.getIndex();
    for (let k = 0; k < order.count; k++) dashes.push(...tip.fromBufferAttribute(corners, order.getX(k)).toArray());
    piece.dispose();
  }
  const dashed = new BufferGeometry();
  dashed.setAttribute("position", new Float32BufferAttribute(dashes, 3));
  scene.add(new Mesh(dashed, flat(TEAL)));

  // The packet's way for each hop: up out of one block, along the cable, down into the next.
  const paths = ROUTE.slice(1).map((name, i) => {
    const a = NODES[ROUTE[i]], b = NODES[name];
    if (ROUTE[i] === "cell" || name === "cell") {
      const points = arc.getSpacedPoints(24);
      return name === "cell" ? points.reverse() : points;
    }
    if (name === "registry" || ROUTE[i] === "registry") {
      const up = [over(NODES.provider), V(corner.x, 0.34, -1), V(corner.x, 0.34, corner.z), V(hall.x, 0.34, corner.z),
        V(hall.x, 0.34, face + 0.15), V(hall.x, PLINTH + 0.34, face + 0.15), over(NODES.registry)];
      return name === "registry" ? up : up.reverse();
    }
    const towards = b.at.clone().sub(a.at).normalize();
    const low = (node, sign) => node.at.clone().addScaledVector(towards, sign * node.size * 0.85).setY(0.34);
    return [over(a), low(a, 1), low(b, -1), over(b)];
  });
  const where = (hop) => {
    const i = Math.min(paths.length - 1, Math.max(0, Math.floor(hop)));
    return onPath(paths[i], Math.min(1, Math.max(0, hop - i)));
  };
  function onPath(points, t) {
    const lengths = points.slice(1).map((p, i) => p.distanceTo(points[i]));
    let left = t * lengths.reduce((a, b) => a + b, 0), i = 0;
    while (i < lengths.length - 1 && left > lengths[i]) left -= lengths[i++];
    return points[i].clone().lerp(points[i + 1], Math.min(1, left / lengths[i]));
  }

  // the packet with its glow and short tail, the padlock it comes home with, and the flash where it arrives
  const shine = (size, opacity) => {
    const sprite = new Sprite(new SpriteMaterial({ map: glow, color: TEAL, opacity, transparent: true,
      depthWrite: false, blending: AdditiveBlending }));
    sprite.scale.setScalar(size);
    scene.add(sprite);
    return sprite;
  };
  const tail = [1, 2, 3, 4, 5].map((n) => shine(0.62 - n * 0.08, 0));
  const flash = shine(1, 0);
  const packet = new Group();
  const core = box(0.2, 0.2, 0.2, flat(0xffffff), 0, 0, 0, packet);
  const halo = shine(1.3, 0.85);
  const lock = new Group(), gold = flat(0xffc247), steel = flat(0xdfe3ee);
  box(0.46, 0.36, 0.2, gold, 0, 0, 0, lock);
  box(0.07, 0.14, 0.04, flat(0x3a2a10), 0, -0.01, 0.11, lock);
  box(0.07, 0.24, 0.09, steel, -0.13, 0.28, 0, lock);
  box(0.07, 0.24, 0.09, steel, 0.13, 0.28, 0, lock);
  box(0.33, 0.07, 0.09, steel, 0, 0.41, 0, lock);
  packet.add(lock);
  scene.add(packet);

  // how the camera sees each step: what it looks at, how near a wide screen and a narrow one may come, and the
  // half width which must fit
  const views = Object.fromEntries(Object.entries(NODES).map(([name, node]) =>
    [name, { look: V(node.at.x, 1.05, node.at.z), wide: 9.2, narrow: 7.2, span: 1.7 }]));
  views.registry = { look: V(2.35, 1.2, -2.2), wide: 12, narrow: 12.6, span: 2 };
  const distance = (view) => Math.max(aspect > 1.2 ? view.wide : view.narrow,
    view.span / (Math.tan(camera.fov * Math.PI / 360) * aspect));

  const look = V(0, 0, 0), centre = V(-1.2, 0.7, -1.6);
  let aspect = 1;
  return {
    resize(width, height, ratio) {
      renderer.setPixelRatio(ratio);
      renderer.setSize(width, height, false);
      aspect = width / height;
      camera.aspect = aspect;
      camera.updateProjectionMatrix();
    },
    draw({ hop, wide, px, py, pulse, at }) {
      const i = Math.min(paths.length - 1, Math.floor(hop)), t = Math.min(1, hop - i);
      packet.position.copy(where(hop));
      const locked = hop > 6, colour = locked ? COPPER : TEAL;
      lock.visible = locked;
      core.visible = !locked;
      halo.position.copy(packet.position);
      halo.material.color.set(colour);
      const moving = Math.sin(Math.PI * t);
      tail.forEach((spark, n) => {
        spark.position.copy(where(hop - (n + 1) * (hop > 6 ? 0.09 : 0.035)));
        spark.material.color.set(colour);
        spark.material.opacity = moving * (0.6 - n * 0.1);
      });
      const reached = NODES[ROUTE[at]];
      flash.position.copy(reached.at).y += reached.size * 0.55;
      flash.material.color.set(colour);
      flash.material.opacity = pulse * 0.6;
      flash.scale.setScalar(1.4 + (1 - pulse) * 2.4);
      // follow the step we are at; at the end draw back to see the whole way, if the picture is wide enough
      const from = views[ROUTE[i]], to = views[ROUTE[i + 1]];
      look.copy(from.look).lerp(to.look, t);
      let far = distance(from) + (distance(to) - distance(from)) * t;
      const back = aspect > 1.2 ? wide : 0;
      look.lerp(centre, back);
      far += (Math.max(far, 10.6 / (Math.tan(camera.fov * Math.PI / 360) * aspect)) - far) * back;
      camera.position.set(look.x + far * (0.24 + px * 0.035), look.y + far * (0.34 - py * 0.02), look.z + far * 0.91);
      camera.lookAt(look);
      scene.fog.near = far + 4;
      scene.fog.far = far + 27;
      renderer.render(scene, camera);
    },
    dispose() {
      scene.traverse((o) => { o.geometry?.dispose(); o.material?.dispose(); });
      atlas.dispose();
      glow.dispose();
      renderer.dispose();
      renderer.forceContextLoss();
    },
  };
}
