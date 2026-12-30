// The page's motion: short entrances, the trunk cable growing with the scroll, and the 3D route. Nothing here runs
// under "reduced motion", and nothing is hidden until it is about to be animated: without this script the page is whole.
import { animate, createTimeline, stagger } from "animejs";

const reduced = matchMedia("(prefers-reduced-motion: reduce)");
const clamp = (n) => Math.min(1, Math.max(0, n));
const all = (selector) => [...document.querySelectorAll(selector)];

// calls back once, when the element is first scrolled into view
function arrive(element, then) {
  const watch = new IntersectionObserver(([entry]) => {
    if (!entry.isIntersecting) return;
    watch.disconnect();
    then();
  });
  watch.observe(element);
}
const below = (element) => element.getBoundingClientRect().top > innerHeight;

function entrances() {
  const rise = ".trunk h2, .bento > img, img.wide, .roles li, .phones img, .clients > div, .need table";
  for (const element of all(rise).filter(below)) {
    arrive(element, () => animate(element, { opacity: [0, 1], translateY: [18, 0], duration: 600, ease: "outCubic" }));
  }
  const icons = all(".blocks li"), row = document.querySelector(".blocks");
  if (row && row.getBoundingClientRect().bottom > 0) {
    // already in sight: they only hop into place, so that nothing blinks
    const fade = below(row) ? { opacity: [0, 1] } : {};
    arrive(row, () => animate(icons, { ...fade, translateY: [16, 0], delay: stagger(45), duration: 500, ease: "outCubic" }));
  }
}

function trunk() {
  const wraps = all(".trunk section > .wrap");
  let waiting = false;
  const grow = () => {
    waiting = false;
    const tops = wraps.map((wrap) => wrap.getBoundingClientRect());
    wraps.forEach((wrap, i) => wrap.style.setProperty("--grow", clamp((innerHeight * 0.85 - tops[i].top) / tops[i].height)));
  };
  const soon = () => { if (!waiting) { waiting = true; requestAnimationFrame(grow); } };
  addEventListener("scroll", soon, { passive: true });
  addEventListener("resize", soon);
  grow();
}

function route() {
  const section = document.querySelector("[data-scene]");
  const list = section?.querySelector(".route");
  if (!list) return;
  const probe = document.createElement("canvas").getContext("webgl2");
  if (!probe) return;
  probe.getExtension("WEBGL_lose_context")?.loseContext();

  const make = (tag, name, parent) => {
    const element = document.createElement(tag);
    element.className = name;
    parent.append(element);
    return element;
  };
  const stage = document.createElement("div");
  stage.className = "stage live";
  list.before(stage);
  const pin = make("div", "pin", stage);
  pin.append(list);
  const view = make("div", "view", pin);
  const canvas = make("canvas", "", view);
  const caption = make("div", "caption", pin);
  canvas.setAttribute("aria-hidden", "true");
  caption.setAttribute("aria-hidden", "true");
  const count = make("small", "", caption), words = make("div", "", caption);
  const steps = [...list.children].map((li) => li.querySelector("div"));

  // ten hops with a rest at each stop; the way home is one quick run
  const state = { hop: 0, wide: 0, px: 0, py: 0, pulse: 0, at: 0 };
  const flash = { pulse: 0 };
  const timeline = createTimeline({ autoplay: false, defaults: { ease: "inOutSine", duration: 700 } });
  for (let hop = 1; hop <= 6; hop++) timeline.add(state, { hop: [hop - 1, hop] }, "+=350");
  timeline.add(state, { hop: [6, 10], duration: 1800 }, "+=500")
    .add(state, { wide: [0, 1], duration: 1200 }, "<<")
    .add(state, { wide: 1, duration: 500 });

  let scene, observers = [], frame = 0, visible = false, shown = -1, over = false;
  const events = new AbortController();

  function draw() {
    frame = 0;
    if (!scene || !visible || document.hidden) return;
    try {
      const box = stage.getBoundingClientRect();
      timeline.seek(clamp(-box.top / (box.height - pin.offsetHeight)) * timeline.duration);
      // a short flash on each device the packet reaches
      const stop = Math.round(state.hop);
      if (Math.abs(state.hop - stop) < 0.04 && stop !== state.at) {
        state.at = stop;
        animate(flash, { pulse: [1, 0], duration: 700, ease: "outQuad", onUpdate: redraw });
      }
      state.pulse = flash.pulse;
      scene.draw(state);
      // hops 0-4 are their own step; 5 is the way down from the registry; from 6 on it is the server's
      const step = stop > 5 ? 5 : Math.min(stop, 4);
      // on the way home the words are still the server's, but no step is where we are: a padlock instead of a number
      count.classList.toggle("locked", state.hop > 6.3);
      if (step !== shown) {
        shown = step;
        words.replaceChildren(...[...steps[step].children].map((child) => child.cloneNode(true)));
        count.textContent = `${step + 1} / ${steps.length}`;
        animate(words, { opacity: [0, 1], translateY: [8, 0], duration: 250, ease: "outCubic" });
      }
    } catch (error) {
      fail(error);
    }
  }
  const redraw = () => { frame ||= requestAnimationFrame(draw); };

  // back to the list, for good
  function fail(error) {
    if (over) return;
    over = true;
    if (error) console.warn("3D route:", error.message || error);
    events.abort();
    observers.forEach((o) => o.disconnect());
    cancelAnimationFrame(frame);
    const past = stage.getBoundingClientRect().bottom < 0, height = stage.offsetHeight;
    stage.replaceWith(list);
    if (past) scrollBy(0, list.offsetHeight - height);
    scene?.dispose();
    scene = null;
  }

  async function load() {
    try {
      const image = new Image();
      image.src = section.dataset.atlas;
      const [{ createScene }] = await Promise.all(
        [import(new URL(section.dataset.scene, document.baseURI).href), image.decode()]);
      if (over) return;
      scene = createScene(canvas, image, { fog: getComputedStyle(section).backgroundColor });
      const size = () => {
        const ratio = Math.min(devicePixelRatio, innerWidth < 640 ? 1.5 : 2);
        scene?.resize(view.clientWidth, view.clientHeight, ratio);
      };
      const { signal } = events;
      canvas.addEventListener("webglcontextlost", () => fail(new Error("context lost")), { signal });
      addEventListener("scroll", redraw, { passive: true, signal });
      document.addEventListener("visibilitychange", redraw, { signal });
      if (matchMedia("(pointer: fine)").matches) {
        pin.addEventListener("pointermove", (e) => {
          state.px = (e.clientX / innerWidth) * 2 - 1;
          state.py = (e.clientY / innerHeight) * 2 - 1;
          redraw();
        }, { passive: true, signal });
      }
      // swap and first frame in one go, so there is never an empty picture
      stage.classList.add("on");
      size();
      visible = true;
      draw();
      const resized = new ResizeObserver(() => { size(); draw(); });
      resized.observe(view);
      const seen = new IntersectionObserver(([entry]) => { visible = entry.isIntersecting; redraw(); });
      seen.observe(stage);
      observers.push(resized, seen);
    } catch (error) {
      fail(error);
    }
  }

  const near = new IntersectionObserver(([entry]) => {
    if (!entry.isIntersecting) return;
    near.disconnect();
    load();
  }, { rootMargin: "100% 0px" });
  near.observe(stage);
  observers.push(near);
  reduced.addEventListener("change", () => { if (reduced.matches) fail(); });
}

if (!reduced.matches && "IntersectionObserver" in window) {
  entrances();
  trunk();
  route();
}
