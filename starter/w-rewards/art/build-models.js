// Builds the W Rewards crate and key models in Blockbench (Java Block/Item format) and saves each as
// <name>.bbmodel (editable source) and <name>.json (the game model).
//
// To edit a model, open its .bbmodel in Blockbench. To rebuild them all: python paint.py, then serve the
// Blockbench web app from a local server that also serves this folder at /__file/<name> and saves a POST
// to /__save/<name> here. In its console: await (await fetch('/__file/build-models.js')).text().then(eval)
// Then: await W.buildAll()
//
// Model space: 16 units = 1 block, front = north (z = 0). A crate's box is 16.3 wide and 16.1 tall so it
// covers whatever block the crate sits on; the lid goes on top. The open model is the same with the lid
// tilted back 45 degrees (the most a Java model allows) and the inside showing.
(() => {
  const T = (t, u1 = 0, v1 = 0, u2 = 16, v2 = 16) => ({ t, uv: [(t % 4) * 16 + u1, Math.floor(t / 4) * 16 + v1, (t % 4) * 16 + u2, Math.floor(t / 4) * 16 + v2] });
  const SIDES = ['north', 'south', 'east', 'west', 'up', 'down'];

  // A face's size in model units, to take that much of a tile (capped at the tile).
  function size(face, from, to) {
    const [dx, dy, dz] = [to[0] - from[0], to[1] - from[1], to[2] - from[2]];
    return face === 'north' || face === 'south' ? [dx, dy] : face === 'east' || face === 'west' ? [dz, dy] : [dx, dz];
  }

  // m: a tile index for every face, or {all, north, up, ...}; a face given as T(...) uses that exact region.
  function cube(tex, name, from, to, m, rot) {
    const map = typeof m === 'number' || m.uv ? { all: m } : m;
    const faces = {};
    for (const f of SIDES) {
      let spec = map[f] ?? map.all;
      if (spec === undefined) continue;
      if (typeof spec === 'number') {
        // the middle of the tile, so thin trims get the metal's face, not its bevelled edge
        const [w, h] = size(f, from, to).map(n => Math.max(0.25, Math.min(16, n)));
        spec = T(spec, (16 - w) / 2, (16 - h) / 2, (16 + w) / 2, (16 + h) / 2);
      }
      faces[f] = { uv: spec.uv, texture: tex.uuid };
    }
    const c = new Cube({ name, from, to, faces, ...(rot ? { origin: rot.origin, rotation: rot.rotation } : {}) });
    c.init();
    return c;
  }

  function project(name, texName, size) {
    newProject(Formats.java_block);
    Project.name = name;
    Project.texture_width = size;
    Project.texture_height = size;
    return fetch(`/__file/${texName}.png`).then(r => r.blob()).then(b => new Promise(res => {
      const fr = new FileReader();
      fr.onload = () => {
        const tex = new Texture({ name: texName, namespace: 'wplugins', folder: 'item' }).fromDataURL(fr.result).add(false);
        tex.name = texName;
        res(tex);
      };
      fr.readAsDataURL(b);
    }));
  }

  function display(slots) {
    for (const [id, d] of Object.entries(slots)) {
      Project.display_settings[id] = new DisplaySlot(id, { rotation: [0, 0, 0], translation: [0, 0, 0], scale: [1, 1, 1], ...d });
    }
  }

  const CRATE_DISPLAY = {
    // The front is the north face: these turn it toward whoever looks, the way chests show theirs.
    gui: { rotation: [30, 135, 0], translation: [0, -2, 0], scale: [0.45, 0.45, 0.45] },
    ground: { translation: [0, 3, 0], scale: [0.25, 0.25, 0.25] },
    fixed: { rotation: [0, 180, 0], translation: [0, -1.5, 0], scale: [0.45, 0.45, 0.45] },
    thirdperson_righthand: { rotation: [75, 45, 0], translation: [0, 2.5, 0], scale: [0.3, 0.3, 0.3] },
    thirdperson_lefthand: { rotation: [75, 45, 0], translation: [0, 2.5, 0], scale: [0.3, 0.3, 0.3] },
    firstperson_righthand: { rotation: [0, 135, 0], translation: [0, 0, 0], scale: [0.32, 0.32, 0.32] },
    firstperson_lefthand: { rotation: [0, 225, 0], translation: [0, 0, 0], scale: [0.32, 0.32, 0.32] },
  };
  const KEY_DISPLAY = {
    gui: { rotation: [0, 0, -45], translation: [0, 0, 0], scale: [1.05, 1.05, 1.05] },
    ground: { translation: [0, 2, 0], scale: [0.5, 0.5, 0.5] },
    fixed: { rotation: [0, 180, 0], scale: [1, 1, 1] },
    thirdperson_righthand: { rotation: [0, -90, 55], translation: [0, 4, 0.5], scale: [0.85, 0.85, 0.85] },
    thirdperson_lefthand: { rotation: [0, 90, -55], translation: [0, 4, 0.5], scale: [0.85, 0.85, 0.85] },
    firstperson_righthand: { rotation: [0, -90, 25], translation: [1.13, 3.2, 1.13], scale: [0.5, 0.5, 0.5] },
    firstperson_lefthand: { rotation: [0, 90, -25], translation: [1.13, 3.2, 1.13], scale: [0.5, 0.5, 0.5] },
  };

  // Four thin strips around a box's top or bottom edge, so a rim never covers the box's own top face.
  function rim(tex, name, x1, x2, z1, z2, y1, y2, t, out) {
    cube(tex, name + ' front', [x1 - out, y1, z1 - out], [x2 + out, y2, z1], t);
    cube(tex, name + ' back', [x1 - out, y1, z2], [x2 + out, y2, z2 + out], t);
    cube(tex, name + ' left', [x1 - out, y1, z1], [x1, y2, z2], t);
    cube(tex, name + ' right', [x2, y1, z1], [x2 + out, y2, z2], t);
  }

  const HINGE = (z) => ({ origin: [8, 16.1, z], rotation: [45, 0, 0] });

  function treasure(tex, open) {
    const lid = open ? HINGE(16.45) : undefined;
    cube(tex, 'body', [-0.15, 0, -0.15], [16.15, 16.1, 16.15], { all: 0, up: 3, down: 4 });
    cube(tex, 'base trim', [-0.45, 0, -0.45], [16.45, 1, 16.45], 2);
    rim(tex, 'top trim', -0.15, 16.15, -0.15, 16.15, 15.1, 16.1, 2, 0.3);
    for (const [a, b] of [[2.5, 4.5], [11.5, 13.5]]) {
      cube(tex, 'band front', [a, 1, -0.45], [b, 15.1, -0.15], 2);
      cube(tex, 'band back', [a, 1, 16.15], [b, 15.1, 16.45], 2);
      cube(tex, 'band left', [-0.45, 1, a], [-0.15, 15.1, b], 2);
      cube(tex, 'band right', [16.15, 1, a], [16.45, 15.1, b], 2);
    }
    for (const [x, z] of [[-0.6, -0.6], [14.6, -0.6], [-0.6, 14.6], [14.6, 14.6]]) {
      cube(tex, 'corner', [x, 0, z], [x + 2, 3, z + 2], 2);
    }
    cube(tex, 'lock', [5, 8.5, -0.65], [11, 15.6, -0.15], { all: 2, north: T(5, 3, 3, 13, 15) });
    cube(tex, 'lid', [-0.4, 16.1, -0.4], [16.4, 18.6, 16.4], { all: 7, up: 1, down: 4 }, lid);
    cube(tex, 'lid middle', [-0.4, 18.6, 1.6], [16.4, 19.8, 14.4], { all: 7, up: 1 }, lid);
    cube(tex, 'lid top', [-0.4, 19.8, 4.6], [16.4, 20.6, 11.4], { all: 7, up: 1 }, lid);
    for (const [a, b] of [[2.5, 4.5], [11.5, 13.5]]) {
      cube(tex, 'lid band', [a, 16.1, -0.7], [b, 18.9, 16.7], 2, lid);
      cube(tex, 'lid band middle', [a, 18.9, 1.3], [b, 20.1, 14.7], 2, lid);
      cube(tex, 'lid band top', [a, 20.1, 4.3], [b, 20.9, 11.7], 2, lid);
    }
    cube(tex, 'hasp', [7, 14.6, -0.95], [9, 17.8, -0.65], 2, lid);
    if (open) {
      cube(tex, 'coins', [1.5, 16.1, 1.5], [7.5, 17.1, 7.5], 3);
      cube(tex, 'coins high', [8, 16.1, 6], [14.5, 17.8, 12.5], 3);
      cube(tex, 'coins low', [3, 16.1, 9], [7, 16.7, 14], 3);
      cube(tex, 'ruby', [4, 17.1, 3], [5.5, 18.3, 4.5], T(6, 5, 4, 9, 8));
      cube(tex, 'ruby high', [10.5, 17.8, 8.5], [12, 19, 10], T(6, 5, 4, 9, 8));
    }
    display(CRATE_DISPLAY);
  }

  function vote(tex, open) {
    const lid = open ? HINGE(16.35) : undefined;
    cube(tex, 'body', [-0.15, 0, -0.15], [16.15, 16.1, 16.15], { all: 0, north: 4, up: 3, down: 1 });
    cube(tex, 'base', [-0.5, 0, -0.5], [16.5, 1.5, 16.5], 1);
    for (const [x, z] of [[-0.5, -0.5], [14.5, -0.5], [-0.5, 14.5], [14.5, 14.5]]) {
      cube(tex, 'post', [x, 1.5, z], [x + 2, 15, z + 2], 2);
    }
    rim(tex, 'top trim', -0.15, 16.15, -0.15, 16.15, 15, 16.1, 2, 0.35);
    cube(tex, 'plaque', [3, 3, -0.45], [13, 13, -0.15], { all: 7, north: T(4, 3, 3, 13, 13) });
    cube(tex, 'lid', [-0.35, 16.1, -0.35], [16.35, 18, 16.35], { all: 1, up: 5 }, lid);
    cube(tex, 'slot', [3, 18, 6], [13, 18.6, 10], { all: 7, up: T(5, 3, 6, 13, 10) }, lid);
    for (const x of [-0.6, 14.6]) cube(tex, 'lid cap', [x, 16.1, -0.6], [x + 2, 18.4, 16.6], 2, lid);
    cube(tex, 'seal', [7, 13.5, -0.9], [9, 15.5, -0.45], T(6, 5, 4, 9, 8));
    if (open) {
      cube(tex, 'ballot', [3, 16.1, 4], [8, 21, 4.3], { all: T(3, 1, 1, 7, 6) }, { origin: [5.5, 16.1, 4], rotation: [-22.5, 0, 0] });
      cube(tex, 'ballot 2', [9, 16.1, 9], [14, 20, 9.3], { all: T(3, 8, 3, 14, 8) }, { origin: [11.5, 16.1, 9], rotation: [22.5, 0, 0] });
    }
    display(CRATE_DISPLAY);
  }

  function key(tex, fancy) {
    const M = T(0, 0, 0, 8, 16), G = T(0, 8, 0, 16, 8);
    // the key texture is 16x16, so tiles are 16 wide: T(0, ...) maps straight to pixels
    const metal = { all: M };
    cube(tex, 'ring top', [5.5, 15, 7.5], [10.5, 16, 8.5], metal);
    cube(tex, 'ring bottom', [5.5, 10, 7.5], [10.5, 11, 8.5], metal);
    cube(tex, 'ring left', [4.5, 11, 7.5], [5.5, 15, 8.5], metal);
    cube(tex, 'ring right', [10.5, 11, 7.5], [11.5, 15, 8.5], metal);
    cube(tex, 'gem', [6.5, 11.5, 7.2], [9.5, 14.5, 8.8], { all: G });
    cube(tex, 'collar', [6.5, 8.5, 7.25], [9.5, 10, 8.75], metal);
    cube(tex, 'shaft', [7.5, 1, 7.5], [8.5, 8.5, 8.5], metal);
    cube(tex, 'tooth', [8.5, 1, 7.5], [10.5, 2.5, 8.5], metal);
    cube(tex, 'tooth 2', [8.5, 3.5, 7.5], [10, 4.5, 8.5], metal);
    if (fancy) {
      cube(tex, 'crown', [7.5, 16, 7.5], [8.5, 17, 8.5], metal);
      cube(tex, 'tooth 3', [8.5, 5.5, 7.5], [9.5, 6.5, 8.5], metal);
    }
    display(KEY_DISPLAY);
    Project.front_gui_light = true;
  }

  const MODELS = [
    ['treasure_crate', 'treasure_crate', 64, tex => treasure(tex, false)],
    ['treasure_crate_open', 'treasure_crate', 64, tex => treasure(tex, true)],
    ['vote_crate', 'vote_crate', 64, tex => vote(tex, false)],
    ['vote_crate_open', 'vote_crate', 64, tex => vote(tex, true)],
    ['treasure_key', 'treasure_key', 16, tex => key(tex, true)],
    ['vote_key', 'vote_key', 16, tex => key(tex, false)],
  ];

  async function save(name, ext, body) {
    const r = await fetch(`/__save/${name}${ext ? '.' + ext : ''}`, { method: 'POST', body });
    if (!r.ok) throw new Error(`save ${name}.${ext}: ${r.status}`);
  }

  async function build([name, texName, size, make]) {
    const tex = await project(name, texName, size);
    make(tex);
    Canvas.updateAll();
    await save(name, 'json', Codecs.java_block.compile());
    await save(name, 'bbmodel', Codecs.project.compile());
    const p = Preview.selected;
    p.render();
    const png = await new Promise(r => p.canvas.toBlob(r, 'image/png'));
    await save(`preview-${name.replace(/_/g, '-')}`, '', png);
    return name;
  }

  window.W = {
    MODELS,
    build: n => build(MODELS.find(m => m[0] === n)),
    async buildAll() {
      const done = [];
      for (const m of MODELS) done.push(await build(m));
      return done;
    },
  };
})();
