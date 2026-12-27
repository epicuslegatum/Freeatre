'use strict';

/**
 * Changing how cards look on the TV, with a preview.
 *
 * The preview does the same sums as PosterCard.kt in the TV app, so change both together.
 */

const SCREEN = { width: 1920, height: 1080, left: 128, right: 96, top: 216 };
const CLOSE = 2.4;
const SAMPLES = { 3: 'Missing', 12: '12 Mar', 17: 'Downloading' };

/** What's being changed. Kept when leaving the page, so nothing is lost by going back */
let tweak = null;

/** On the main page, for those who may use it */
function lookLinks() {
  const section = el('section', { hidden: true });
  const link = (hash, name, about) => el('li', {}, el('button', { onclick: () => { location.hash = hash; } },
    el('strong', {}, name), el('span', { className: 'quiet' }, about)));
  api('GET', 'look/edit').then(() => {
    section.append(el('h2', {}, 'On the TV'), el('ul', { className: 'lists' },
      link('look', 'Look and feel', 'Sizes, colours and movement'),
      link('images', 'Images', 'Pictures and titles for each film and show'),
      link('hidden', 'Hidden', 'What’s hidden and who from, and the PIN')));
    section.hidden = false;
  }, () => { /* Only for administrators */ });
  return section;
}

async function openLook() {
  const [data, items] = await Promise.all([api('GET', 'look/edit'), api('GET', 'look/examples')]);
  tweak = { ...data, sent: data.look, look: { ...data.look, ...tweak?.look }, items, picked: 2, close: innerWidth < 700 };
  const stage = el('div', { className: 'stage' });
  const mist = el('canvas', { className: 'mist', width: 640, height: 360 });
  const screen = el('div', {
    className: 'screen', tabIndex: 0, role: 'group', 'aria-label': 'Preview. Use the arrow keys to move between cards', onkeydown: moveKey,
  }, mist, stage);
  const zoom = el('button', { 'aria-pressed': String(tweak.close) }, 'Close up');
  zoom.addEventListener('click', () => {
    tweak.close = !tweak.close;
    zoom.setAttribute('aria-pressed', String(tweak.close));
    placeStage();
  });
  const step = (by, name, label) => el('button', { className: 'plain', title: label, 'aria-label': label, onclick: () => pickCard(tweak.picked + by) }, icon(name));
  view.classList.add('wide');
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'Back', 'aria-label': 'Back', onclick: () => { location.hash = ''; } }, icon('back')),
      el('h1', {}, 'Look and feel')),
    el('div', { className: 'look' },
      el('div', { className: 'preview' }, screen,
        el('div', { className: 'bar' }, step(-1, 'back', 'Previous card'), step(1, 'next', 'Next card'), zoom,
          el('p', { className: 'quiet hint' }))),
      el('div', { className: 'controls' }, savedLooks(), ...tweak.controls.map(([title, controls]) => el('fieldset', {},
        el('legend', {}, title), ...controls.map(controlRow))))),
    el('div', { className: 'dock' }, el('div', { className: 'bar' },
      el('span', { className: 'state' }),
      el('button', { onclick: () => useLook(tweak.default) }, 'Reset'),
      el('button', { onclick: saveLook }, 'Save as…'),
      el('button', { className: 'main send', onclick: (event) => sendLook(event.currentTarget) }, 'Send to TV'))),
  );
  new ResizeObserver(placeStage).observe(screen);
  drawLook();
  runMist(mist);
}

// ---- Controls ----

function controlRow([name, label, , ...limits]) {
  const change = (value) => { tweak.look[name] = value; drawLook(); };
  if (limits.length === 0) {
    const input = el('input', { type: 'color', name, oninput: () => change(input.value) });
    return el('label', { className: 'control' }, el('span', {}, label), input);
  }
  if (typeof limits[0] === 'object') {
    const input = el('select', { name, onchange: () => change(input.value) },
      ...Object.entries(limits[0]).map(([value, text]) => el('option', { value }, text)));
    return el('label', { className: 'control' }, el('span', {}, label), input);
  }
  const [min, max, unit] = limits;
  const slider = el('input', { type: 'range', name, min, max, 'aria-label': label, oninput: () => change(slider.valueAsNumber) });
  const number = el('input', { type: 'number', name, min, max, 'aria-label': label });
  number.addEventListener('change', () => {
    if (Number.isNaN(number.valueAsNumber)) fillControls();
    else change(Math.round(Math.min(max, Math.max(min, number.valueAsNumber))));
  });
  return el('div', { className: 'control' }, el('span', {}, label), slider, number, el('span', { className: 'quiet unit' }, unit));
}

function fillControls() {
  for (const input of view.querySelectorAll('.controls [name]')) input.value = tweak.look[input.name];
}

const sameLook = (a, b) => Object.keys(tweak.default).every((name) => a[name] === b[name]);

function useLook(look) {
  tweak.look = { ...look };
  drawLook();
}

async function sendLook(button) {
  const look = { ...tweak.look };
  await run(button, async () => {
    await api('PUT', 'look', { look });
    tweak.sent = look;
    toast('Sent. An open library page on the TV changes within 20 seconds');
  });
  drawLook();
}

function savedLooks() {
  return el('div', { className: 'saved' }, ...Object.entries(tweak.saved).map(([name, look]) => el('span', {},
    el('button', { className: 'use', onclick: () => useLook({ ...tweak.default, ...look }) }, name),
    el('button', { className: 'plain', title: `Delete ${name}`, 'aria-label': `Delete ${name}`, onclick: () => deleteLook(name) }, icon('close')))));
}

async function changeSaved(button, body) {
  await run(button, async () => {
    tweak.saved = (await api('PUT', 'look/saved', body)).saved;
    dialog.close();
    view.querySelector('.saved').replaceWith(savedLooks());
    drawLook();
  });
}

function saveLook() {
  const name = el('input', { required: true, maxLength: 40 });
  const button = el('button', { className: 'main' }, 'Save');
  openDialog(el('form', {
    onsubmit: (event) => {
      event.preventDefault();
      changeSaved(button, { name: name.value, look: tweak.look });
    },
  },
  el('h2', {}, 'Save this look'),
  el('p', { className: 'quiet' }, 'To come back to later. Using a name again replaces it.'),
  el('label', {}, el('span', {}, 'Name'), name),
  el('div', { className: 'bar' }, closeButton(), button)));
}

function deleteLook(name) {
  const button = el('button', { className: 'main', onclick: () => changeSaved(button, { name }) }, 'Delete');
  openDialog(el('h2', {}, `Delete ${name}?`), el('p', {}, "This doesn't change the TV."), el('div', { className: 'bar' }, closeButton(), button));
}

// ---- Preview ----

/** With the card's height, which is the picture and just enough for the tags, where it's solid. The same as in look.py */
function shape(look) {
  const height = PICTURE_HEIGHT * 100 + Math.floor((look.tagSize * 12 + look.tagPosition * 20 + 5) / 10);
  return { ...look, height, fadeEnd: Math.floor(PICTURE_HEIGHT * 10000 / height) };
}

const pictures = new Map();
/** Images need the sign-in, so they can't just be addresses */
function jellyfinImage(id, kind) {
  const key = `${id}/${kind}`;
  if (!pictures.has(key)) {
    pictures.set(key, fetch(`/api/look/image/${key}`, {
      headers: { 'X-Freeatre-Token': session.token, 'X-Freeatre-User': session.user },
    }).then((response) => {
      if (!response.ok) throw new Error('No image');
      return response.blob();
    }).then((blob) => URL.createObjectURL(blob)));
  }
  return pictures.get(key);
}

function loadInto(image, id, kind) {
  jellyfinImage(id, kind).then((url) => { image.src = url; }, () => { pictures.delete(`${id}/${kind}`); });
  return image;
}

let drawing = 0;
/** Redraw at most once a frame, however fast a slider moves */
function drawLook() {
  cancelAnimationFrame(drawing);
  drawing = requestAnimationFrame(() => {
    const stage = view.querySelector('.stage');
    if (!stage) return;
    fillControls();
    const look = shape(tweak.look);
    const size = cardSize(look);
    const rows = Math.ceil((SCREEN.height - SCREEN.top) / (size.height + look.spacing));
    const count = Math.min(tweak.items.length, rows * look.columns);
    const showing = `${look.picture}/${count}`;
    if (tweak.showing !== showing || !stage.children.length) {
      tweak.showing = showing;
      stage.replaceChildren(el('div', { className: 'heading' }, 'Library'), ...tweak.items.slice(0, count).map((item, index) => card(item, look, {
        sample: SAMPLES[index],
        onpick: () => pickCard(index),
      })));
    }
    stage.querySelectorAll('.card').forEach((node, index) => {
      const column = index % look.columns;
      place(node, size.left + column * (size.width + look.spacing), SCREEN.top + Math.floor(index / look.columns) * (size.height + look.spacing));
      layOut(node, look, size.width);
    });
    pickCard(Math.min(tweak.picked, count - 1));
    view.querySelector('.hint').textContent = {
      clean: 'Anything without a text-free poster uses its usual one, and leaves off the floating title.',
      backdrop: "Images that you've chosen are used whichever you pick here.",
      poster: 'These have a title on them already, so there is no floating one.',
    }[look.picture];
    const sent = sameLook(look, tweak.sent);
    view.querySelector('.state').textContent = sent ? 'This is on the TV' : 'Not on the TV yet';
    view.querySelector('.send').disabled = sent;
    [...view.querySelectorAll('.use')].forEach((button, i) => {
      button.setAttribute('aria-pressed', String(sameLook(look, { ...tweak.default, ...Object.values(tweak.saved)[i] })));
    });
  });
}

function cardSize(look) {
  const room = overhang(look);
  const width = (SCREEN.width - SCREEN.left - SCREEN.right - look.spacing * (look.columns - 1)) / (look.columns + room * 2);
  return { width, height: width * look.height / 100, left: SCREEN.left + width * room };
}

/** How wide a title is before growing, in card widths, so that wide and square ones look about as big as each other */
const titleWidthOf = (look, ratio) => Math.min(1.04, look.titleSize / 100 * Math.sqrt(ratio / 2), 0.36 * ratio);

/** How far a card or its title can reach past the card's side once it has grown, in card widths */
function overhang(look) {
  const title = look.picture === 'poster' ? 0 : titleWidthOf(look, 10) * (1 + look.titleGrow / 100);
  return Math.max(0, title - 1, look.cardGrow / 100) / 2 + 0.02;
}

/** Originals can be several megabytes, so these are copies this many pixels wide. It has to be one of sizes.py's */
const SMALL = 480;
const LARGE = 1280;
const imageFile = (part, pixels) => `/api/art/file/${part.file}/${pixels}`;

/** Which images a card uses, the same way as PosterCard.kt */
function artwork(item, look, pixels) {
  const { p, t, c = [], g = {} } = item.art ?? {};
  const chosen = c.includes('p');
  const file = (part) => imageFile(part, pixels);
  let picture = null;
  if (chosen || (p && look.picture === 'clean')) picture = { url: file(p), colour: p.colour, x: p.x ?? 0, y: p.y ?? 0, zoom: p.zoom ?? 1 };
  else if (look.picture === 'backdrop') picture = { kind: 'Backdrop', colour: g.Backdrop, x: 0, y: 0, zoom: 1 };
  if (!picture) return { picture: { kind: 'Primary', colour: g.Primary, x: 0, y: 0, zoom: 1 }, title: null };
  const mine = c.includes('t') ? t : null;
  let title = { kind: 'Logo', next: t?.file ? file(t) : null };
  if (mine?.use === 'none') title = null;
  else if (mine?.use === 'words') title = { words: true };
  else if (mine) title = { url: file(mine) };
  return { picture, title: title && { x: 0, y: 0, zoom: 1, ...title, ...(mine && { x: mine.x ?? 0, y: mine.y ?? 0, zoom: mine.zoom ?? 1 }) } };
}

/**
 * A card. Use place() and layOut() afterwards, since nothing has a size yet.
 *
 * @param sample a reason to show, as if it's missing
 */
function card(item, look, { sample = null, onpick = null, pixels = SMALL } = {}) {
  const art = artwork(item, look, pixels);
  const tags = sample
    ? [el('span', { className: 'why' }, sample)]
    : [el('span', {}, String(item.year ?? '')),
      item.watched ? icon('seen') : null,
      item.left && !item.watched ? el('span', { className: 'left' }, String(item.left)) : null,
      item.favourite ? el('span', { className: 'heart' }, '♥') : null];
  // Titles that are words are ready before the rest of the card
  let node = null;
  const again = () => node?.redo?.();
  const picture = el('img', { alt: '', draggable: false, onload: again });
  if (art.picture.url) picture.src = art.picture.url;
  else loadInto(picture, item.id, art.picture.kind);
  let title = null;
  if (art.title) {
    title = el('div', { className: 'title' });
    const words = () => { title.classList.add('words'); title.replaceChildren(item.name); again(); };
    if (art.title.words) {
      words();
    } else {
      const image = el('img', { alt: '', draggable: false, onload: () => { image.classList.toggle('dark', isDark(image)); again(); } });
      title.append(image);
      if (art.title.url) {
        image.src = art.title.url;
        image.onerror = words;
      } else {
        jellyfinImage(item.id, 'Logo').then((url) => { image.src = url; }, () => {
          if (art.title.next) {
            image.onerror = words;
            image.src = art.title.next;
          } else {
            words();
          }
        });
      }
    }
  }
  node = el('div', { className: `card${sample ? ' missing' : ''}` },
    el('div', { className: 'body' },
      el('div', { className: 'halo' }),
      el('div', { className: 'solid' }, picture, el('div', { className: 'fade' }), el('div', { className: 'edge' })),
      el('div', { className: 'tags' }, ...tags)),
    title);
  node.art = art;
  if (onpick) {
    node.addEventListener('click', onpick);
    node.addEventListener('pointerenter', (event) => { if (event.pointerType === 'mouse') onpick(); });
  }
  return node;
}

/** Whether nearly all of a title would disappear on black. The TV turns those white */
function isDark(image) {
  const size = 24;
  const canvas = el('canvas', { width: size, height: size });
  const context = canvas.getContext('2d', { willReadFrequently: true });
  context.drawImage(image, 0, 0, size, size);
  const { data } = context.getImageData(0, 0, size, size);
  let seen = 0;
  let dark = 0;
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] > 127) {
      seen++;
      // As light looks to the eye, on the same scale as the TV app
      const [red, green, blue] = [0, 1, 2].map((n) => (data[i + n] / 255) ** 2.2);
      if (0.2126 * red + 0.7152 * green + 0.0722 * blue < 0.03) dark++;
    }
  }
  return seen > 0 && dark > seen * 0.85;
}

/** The same colour with this much light, the same way as Ambience.kt. Nearly black has no colour worth using */
function lit(colour, light, fallback) {
  const channels = [1, 3, 5].map((i) => parseInt(colour.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  const most = Math.max(...channels);
  if (most < 0.004) return fallback;
  const seen = 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
  const scale = Math.min(light / Math.max(seen, 0.0001), 1 / most);
  const white = Math.max(0, light - seen * scale);
  return `#${channels.map((v) => Math.min(1, v * scale + white)).map((v) => (v <= 0.0031308 ? v * 12.92 : 1.055 * v ** (1 / 2.4) - 0.055))
    .map((v) => Math.round(Math.max(0, Math.min(1, v)) * 255).toString(16).padStart(2, '0')).join('')}`;
}

/** Roughly what Mist.kt draws, without bending it, in the colours of the selected card */
function runMist(canvas) {
  const context = canvas.getContext('2d');
  const fog = el('img', { src: '/mist.webp' });
  const sheets = [0.16, 0.08].map((light) => ({ light, colour: null, canvas: el('canvas', { width: 256, height: 256 }) }));
  const still = matchMedia('(prefers-reduced-motion: reduce)');
  let last = 0;
  let time = 40;
  const draw = (now) => {
    if (!canvas.isConnected) return;
    requestAnimationFrame(draw);
    if (now - last < 30 || !fog.naturalWidth) return;
    const { mist, mistSpeed } = tweak.look;
    if (!still.matches) time += Math.min(now - last, 100) / 1000 * mistSpeed / 50;
    last = now;
    const { width, height } = canvas;
    context.clearRect(0, 0, width, height);
    if (!mist) return;
    const side = Math.hypot(width, height) * 1.35;
    const picked = view.querySelector('.card.on')?.style.getPropertyValue('--background') || '#000000';
    sheets.forEach((sheet, i) => {
      const colour = lit(picked, sheet.light, '#4a4560');
      if (sheet.colour !== colour) {
        sheet.colour = colour;
        const paint = sheet.canvas.getContext('2d');
        paint.globalCompositeOperation = 'copy';
        paint.drawImage(fog, 0, 0, 256, 256);
        paint.globalCompositeOperation = 'source-in';
        paint.fillStyle = colour;
        paint.fillRect(0, 0, 256, 256);
      }
      context.save();
      context.globalAlpha = mist / 100 * 0.6;
      context.translate(width / 2 + Math.sin(time * 0.19 + i) * 14, height / 2 + Math.cos(time * 0.16 + i) * 14);
      context.rotate((i ? -1 : 1) * time * 0.02 + i * 2.1);
      context.drawImage(sheet.canvas, -side / 2, -side / 2, side, side);
      context.restore();
    });
  };
  requestAnimationFrame(draw);
}

function setAll(node, values) {
  for (const [name, value] of Object.entries(values)) node.style.setProperty(`--${name}`, value);
}

const place = (node, x, y) => setAll(node, { x: `${x}px`, y: `${y}px` });

/** How tall the fade needs the picture to be, as a part of the card's width */
const PICTURE_HEIGHT = 1.5;
const LEAST_HEIGHT = 0.9;

/**
 * Where a picture goes, in card widths. It covers the space above the fade, then moves and zooms from there,
 * but never leaves a gap at the top or sides.
 */
function frame({ x, y, zoom }, ratio) {
  const cover = Math.max(1, PICTURE_HEIGHT * ratio);
  const least = Math.max(1 / cover, LEAST_HEIGHT * ratio / cover);
  const size = Math.max(zoom, least);
  const width = cover * size;
  const height = width / ratio;
  const left = Math.min(0, Math.max(1 - width, (1 - width) / 2 + x));
  const top = Math.min(0, Math.max(LEAST_HEIGHT - height, (PICTURE_HEIGHT - height) / 2 + y));
  return { width, height, left, top, least, x: left - (1 - width) / 2, y: top - (PICTURE_HEIGHT - height) / 2, zoom: size };
}

function layOut(node, look, width) {
  node.redo = () => layOut(node, look, width);
  const height = width * look.height / 100;
  const { picture, title: titleArt } = node.art;
  const background = (look.gradient === 'picture' && picture.colour) || look.background;
  const image = node.querySelector('.solid img');
  const pictureRatio = image.naturalWidth / image.naturalHeight || 2 / 3;
  const framed = frame(picture, pictureRatio);
  const bottom = Math.min(100, (framed.top + framed.height) * 10000 / look.height);
  const floating = titleArt !== null || picture.url !== undefined || picture.kind === 'Backdrop';
  const end = floating ? Math.min(bottom, Math.max(look.fadeEnd, look.fadeStart + 1)) : bottom;
  const start = Math.max(0, Math.min(floating ? look.fadeStart : bottom - 20, end - 1));
  setAll(node, {
    width: `${width}px`,
    height: `${height}px`,
    'picture-width': `${framed.width * width}px`,
    'picture-height': `${framed.height * width}px`,
    'picture-left': `${framed.left * width}px`,
    'picture-top': `${framed.top * width}px`,
    corner: `${width * look.corners / 100}px`,
    background,
    start: `${start}%`,
    end: `${end}%`,
    border: look.border,
    selected: look.borderSelected,
    thickness: `${look.borderWidth}px`,
    glow: `0 0 ${width * 0.12}px color-mix(in srgb, ${look.glowColour === 'picture' ? lit(background, 0.42, look.borderSelected) : look.borderSelected} ${look.glow}%, transparent)`,
    breath: 1 - look.glowPulse / 100,
    grow: 1 + look.cardGrow / 100,
    speed: `${look.speed}ms`,
    tag: `${width * look.tagSize / 100}px`,
    below: `${width * look.tagPosition / 100}px`,
    between: `${width * look.tagSpacing / 100}px`,
    missing: look.missing / 100,
    landed: Math.max(0.7, look.missing / 100),
  });
  const title = node.querySelector('.title');
  if (!title) return;
  const titleImage = title.querySelector('img');
  const ratio = titleImage ? (titleImage.naturalWidth / titleImage.naturalHeight || 2) : 2.4;
  const titleWidth = titleWidthOf(look, ratio) * width * titleArt.zoom;
  if (!titleImage) {
    // About as big as the TV makes it: one line if that isn't too small
    const tall = titleWidth / ratio;
    setAll(node, { words: `${Math.max(tall * 0.46, Math.min(tall * 0.68, titleWidth / (title.textContent.length * 0.4)))}px` });
  }
  const across = width * (0.5 + titleArt.x);
  const middle = height * look.titlePosition / 100 + titleArt.y * width;
  const scale = 1 + look.titleGrow / 100;
  setAll(node, {
    'title-width': `${titleWidth}px`,
    'title-height': `${titleWidth / ratio}px`,
    'title-across': `${across}px`,
    'title-middle': `${middle}px`,
    'title-grow': scale,
    'title-blur': `${titleWidth * 0.035}px`,
    'title-shadow': `color-mix(in srgb, ${background} ${look.titleShadow}%, transparent)`,
    'title-fade': 1 - look.titleFade / 100,
    'title-x': `${(across - width / 2) * look.cardGrow / 100}px`,
    'title-y': `${(middle - height / 2) * look.cardGrow / 100}px`,
  });
}

function pickCard(index) {
  const cards = view.querySelectorAll('.card');
  if (!cards.length) return;
  tweak.picked = Math.max(0, Math.min(cards.length - 1, index));
  const row = (i) => Math.floor(i / tweak.look.columns);
  cards.forEach((node, i) => {
    node.classList.toggle('on', i === tweak.picked);
    node.classList.toggle('beside', Math.abs(i - tweak.picked) === 1 && row(i) === row(tweak.picked));
  });
  placeStage();
}

function moveKey(event) {
  const by = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -tweak.look.columns, ArrowDown: tweak.look.columns }[event.key];
  if (!by) return;
  event.preventDefault();
  const next = tweak.picked + by;
  if (next >= 0 && next < view.querySelectorAll('.card').length) pickCard(next);
}

/** Fit the whole screen, or zoom in on the selected card */
function placeStage() {
  const screen = view.querySelector('.screen');
  if (!screen) return;
  const zoom = tweak.close ? CLOSE : 1;
  const scale = screen.clientWidth / SCREEN.width * zoom;
  let x = 0;
  let y = 0;
  if (tweak.close) {
    const { width, height, left } = cardSize(shape(tweak.look));
    const { columns, spacing } = tweak.look;
    const keep = (middle, size) => Math.max(0, Math.min(size - size / zoom, middle - size / zoom / 2));
    x = keep(left + (tweak.picked % columns) * (width + spacing) + width / 2, SCREEN.width);
    y = keep(SCREEN.top + Math.floor(tweak.picked / columns) * (height + spacing) + height / 2, SCREEN.height);
  }
  screen.querySelector('.stage').style.transform = `scale(${scale}) translate(${-x}px, ${-y}px)`;
}
