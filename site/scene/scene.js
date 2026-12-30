// The night diorama: the mod's own blocks in a small town, the cables between them and the packet. Loaded only when the section
// comes near. Draws only when asked to.
import {
  AdditiveBlending, BoxGeometry, BufferGeometry, Color, Float32BufferAttribute, Fog, Group, Mesh, MeshBasicMaterial,
  Box3, NearestFilter, PerspectiveCamera, QuadraticBezierCurve3, Ray, Scene, Sprite, SpriteMaterial, SRGBColorSpace, Texture,
  Vector3, WebGLRenderer,
} from "three";
import data from "./models.js";
import { cableQuads } from "./cables.js";
import { createTown, glowTexture } from "./town.js";

const V = (x, y, z) => new Vector3(x, y, z);
const COPPER = 0xe0884c, TEAL = 0x5fd6c6;
// a cable pixel: a sixteenth of the blocks it joins
const PLINTH = 1.1, PX = 1.15 / 16;
// the access point is low: it stands on a shelf, so that its port is level with everyone else's
const SHELF = 8 * PX - 3 * 1.25 / 16;
// Where each step stands: model, place, size, quarter turns (a block's front is north; turned to face us).
const NODES = {
  cell: { model: "cell", at: V(-8, 0, 0.3), size: 2, turn: 0, top: 1.95 },
  ap: { model: "ap", at: V(-4.8, SHELF, 0), size: 1.25, turn: 2, top: SHELF + 1.45 },
  home: { model: "router", at: V(-1.6, 0, 0), size: 1.15, turn: 2, top: 1.45 },
  provider: { model: "router", at: V(2.2, 0, 0), size: 1.15, turn: 2, top: 1.45 },
  registry: { model: "registry", at: V(2.4, PLINTH, -4.4), size: 1.3, turn: 2, top: PLINTH + 1.6 },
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

  // Each connection from port to port: the ports are in the middle of a block's sides, and the cables run level
  // from one to the next, as between two machines in the game.
  const mid = 8 * PX, step = 4.5 * PX, half = 8 * PX, apFace = 6 * NODES.ap.size / 16;
  const { at: ap } = NODES.ap, { at: home } = NODES.home, { at: provider } = NODES.provider;
  const { at: hall } = NODES.registry, { at: server } = NODES.server;
  const up = hall.x + NODES.registry.size / 2, climb = up + step, port = PLINTH + NODES.registry.size / 2;
  const behind = provider.z - half, run = -2;
  const routes = {
    "ap-home": [[ap.x + apFace, mid, 0], [home.x - half, mid, 0]],
    "home-provider": [[home.x + half, mid, 0], [provider.x - half, mid, 0]],
    "provider-server": [[provider.x + half, mid, 0], [server.x - half, mid, 0]],
    "provider-registry": [[provider.x, mid, behind], [provider.x, mid, run], [climb, mid, run], [climb, mid, hall.z],
      [climb, port, hall.z], [up, port, hall.z]],
  };

  const glow = glowTexture();
  const town = createTown(glow, { plinth: PLINTH, face: climb - 3 * PX, registry: NODES.registry.at,
    clear: Object.values(routes).flatMap((points) => points.slice(1).map((p, i) => [points[i], p])) });
  scene.add(...town.meshes, camera);
  camera.add(town.stars);

  const slabs = [];
  for (const node of Object.values(NODES)) {
    block(node.model, node.at, node.size, node.turn);
    if (node !== NODES.registry && node !== NODES.ap) slabs.push(node);
  }
  box(1.25, SHELF, 1.25, flat(0x343e60), NODES.ap.at.x, SHELF / 2 - 0.002, NODES.ap.at.z);
  // the radio tower, far behind the town
  for (let i = 0; i < 4; i++) block("mast", V(-3.2, i * 1.3, -12), 1.3, 2);
  block("tower", V(-3.2, 5.2, -12), 1.3, 2);
  for (const node of slabs) {
    const phone = node.model === "cell", wide = phone ? 1.3 : node.size + 0.35;
    box(wide, 0.1, phone ? 0.8 : wide, flat(0x343e60), node.at.x, -0.055, node.at.z);
  }

  // cables, as the game builds them (cables.js)
  const place = (slot) => (u, v) => [(slot % data.columns) * data.cell + u * data.cell / 16,
    Math.floor(slot / data.columns) * data.cell + v * data.cell / 16];
  for (const [name, points] of Object.entries(routes)) {
    const fibre = name === "provider-server" || name === "provider-registry";
    const [straight, joint, collar] = data.cables[fibre ? 1 : 0].map(place);
    add(cableQuads(points, { px: PX, ground: 0, fibre, skin: { run: straight, joint, collar } }));
  }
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
    // along the cable's own middle, rising over each block just outside its port
    const route = (routes[`${ROUTE[i]}-${name}`] ?? [...routes[`${name}-${ROUTE[i]}`]].reverse()).map((p) => V(...p));
    const outside = (end, next) => end.clone().addScaledVector(next.clone().sub(end).normalize(), 0.3);
    const points = [outside(route[0], route[1]), ...route.slice(1, -1), outside(route.at(-1), route.at(-2))];
    const lift = (p, node) => p.clone().setY(node.top);
    return [over(a), lift(points[0], a), ...points, lift(points.at(-1), b), over(b)];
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
      depthWrite: false, depthTest: false, blending: AdditiveBlending }));
    sprite.renderOrder = 2;
    sprite.scale.setScalar(size);
    scene.add(sprite);
    return sprite;
  };
  const tail = [1, 2, 3, 4, 5].map((n) => shine(0.62 - n * 0.08, 0));
  const flash = shine(1, 0);
  const packet = new Group();
  const front = { depthTest: false, transparent: true };
  const core = box(0.2, 0.2, 0.2, flat(0xffffff, front), 0, 0, 0, packet);
  const halo = shine(1.3, 0.85);
  const lock = new Group(), gold = flat(0xffc247, front), steel = flat(0xdfe3ee, front);
  box(0.46, 0.36, 0.2, gold, 0, 0, 0, lock);
  box(0.07, 0.14, 0.04, flat(0x3a2a10, front), 0, -0.01, 0.11, lock);
  box(0.07, 0.24, 0.09, steel, -0.13, 0.28, 0, lock);
  box(0.07, 0.24, 0.09, steel, 0.13, 0.28, 0, lock);
  box(0.33, 0.07, 0.09, steel, 0, 0.41, 0, lock);
  packet.add(lock);
  packet.traverse((part) => { part.renderOrder = 3; });
  // drawn last, in the order built: the keyhole over the body
  lock.children[1].renderOrder = 4;
  scene.add(packet);

  const blocks = Object.values(NODES).filter((node) => node.model !== "cell" && node.model !== "ap").map((node) =>
    new Box3(V(node.at.x, node.at.y, node.at.z), V(node.at.x, node.at.y + node.size, node.at.z))
      .expandByVector(V(node.size / 2 - 0.04, -0.04, node.size / 2 - 0.04)));
  const sight = new Ray(), hit = V(0, 0, 0);
  const covered = (point) => {
    sight.origin.copy(camera.position);
    sight.direction.copy(point).sub(camera.position).normalize();
    const reach = camera.position.distanceTo(point);
    return blocks.some((block) => sight.intersectBox(block, hit) && hit.distanceTo(camera.position) < reach);
  };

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
      flash.material.opacity = pulse * 0.5;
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
      const dim = covered(packet.position) ? 0.2 : 1;
      halo.material.opacity = 0.85 * dim;
      packet.traverse((part) => { if (part.material) part.material.opacity = dim; });
      tail.forEach((spark) => { spark.material.opacity *= covered(spark.position) ? 0.2 : 1; });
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
