'use strict';

/**
 * Changing how cards look on the TV, with a preview.
 *
 * The preview does the same sums as PosterCard.kt in the TV app, so change both together.
 */

const SCREEN = { width: 1920, height: 1080, left: 128, right: 96, top: 216 };
const CLOSE = 2.4;
const SAMPLES = { 3: 'Missing', 12: '12 Mar', 17: 'Downloading' };
const NO_TITLE_IMAGE = 5;

/** What's being changed. Kept when leaving the page, so nothing is lost by going back */
let tweak = null;

/** On the main page, for those who may use it */
function lookLink() {
  const section = el('section', { hidden: true });
  api('GET', 'look/edit').then(() => {
    section.append(el('ul', { className: 'lists' }, el('li', {},
      el('button', { onclick: () => { location.hash = 'look'; } },
        el('strong', {}, 'Look and feel'), el('span', { className: 'quiet' }, 'Cards on the TV')))));
    section.hidden = false;
  }, () => { /* Only for administrators */ });
  return section;
}

async function openLook() {
  const [data, items] = await Promise.all([api('GET', 'look/edit'), api('GET', 'look/examples')]);
  tweak = { ...data, sent: data.look, look: tweak?.look ?? { ...data.look }, items, picked: 2, close: innerWidth < 700 };
  const stage = el('div', { className: 'stage' });
  const screen = el('div', {
    className: 'screen', tabIndex: 0, role: 'group', 'aria-label': 'Preview. Use the arrow keys to move between cards', onkeydown: moveKey,
  }, stage);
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

const pictures = new Map();
/** Images need the sign-in, so they can't just be addresses */
function picture(id, kind) {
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
  picture(id, kind).then((url) => { image.src = url; }, () => { pictures.delete(`${id}/${kind}`); });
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
    const { look } = tweak;
    const size = cardSize(look);
    const rows = Math.ceil((SCREEN.height - SCREEN.top) / (size.height + look.spacing));
    const count = Math.min(tweak.items.length, rows * look.columns);
    const shape = `${look.art}/${count}`;
    if (tweak.shape !== shape || !stage.children.length) {
      tweak.shape = shape;
      stage.replaceChildren(el('div', { className: 'heading' }, 'Library'), ...tweak.items.slice(0, count).map(card));
    }
    stage.querySelectorAll('.card').forEach((node, index) => layOut(node, index, size));
    pickCard(Math.min(tweak.picked, count - 1));
    view.querySelector('.hint').textContent = look.art === 'poster'
      ? "Posters already have a title on them, so there's no floating one. Choose Backdrop under Picture to try it."
      : 'Text-free posters come with the images page. Until then, backdrops stand in for them.';
    const sent = sameLook(look, tweak.sent);
    view.querySelector('.state').textContent = sent ? 'This is on the TV' : 'Not on the TV yet';
    view.querySelector('.send').disabled = sent;
    [...view.querySelectorAll('.use')].forEach((button, i) => {
      button.setAttribute('aria-pressed', String(sameLook(look, { ...tweak.default, ...Object.values(tweak.saved)[i] })));
    });
  });
}

function cardSize(look) {
  const width = (SCREEN.width - SCREEN.left - SCREEN.right - look.spacing * (look.columns - 1)) / look.columns;
  return { width, height: width * look.height / 100 };
}

function card(item, index) {
  const floating = tweak.look.art === 'backdrop';
  const tags = SAMPLES[index]
    ? [el('span', { className: 'why' }, SAMPLES[index])]
    : [el('span', {}, String(item.year ?? '')),
      item.watched ? icon('seen') : null,
      item.left && !item.watched ? el('span', { className: 'left' }, String(item.left)) : null,
      item.favourite ? el('span', { className: 'heart' }, '♥') : null];
  let title = null;
  if (floating) {
    title = index === NO_TITLE_IMAGE
      ? el('div', { className: 'title words' }, item.name)
      : el('div', { className: 'title' }, loadInto(el('img', { alt: '', onload: drawLook }), item.id, 'Logo'));
  }
  return el('div', { className: `card${SAMPLES[index] ? ' missing' : ''}`, onclick: () => pickCard(index), onpointerenter: (event) => { if (event.pointerType === 'mouse') pickCard(index); } },
    el('div', { className: 'body' },
      el('div', { className: 'solid' },
        loadInto(el('img', { alt: '' }), item.id, floating ? 'Backdrop' : 'Primary'),
        el('div', { className: 'fade' }), el('div', { className: 'edge' })),
      el('div', { className: 'tags' }, ...tags)),
    title);
}

function layOut(node, index, { width, height }) {
  const { look } = tweak;
  const column = index % look.columns;
  const row = Math.floor(index / look.columns);
  const bottom = Math.min(100, 15000 / look.height);
  const floating = look.art === 'backdrop';
  const end = floating ? Math.min(bottom, Math.max(look.fadeEnd, look.fadeStart + 1)) : bottom;
  const start = Math.min(floating ? look.fadeStart : bottom - 20, end - 1);
  const set = (values) => { for (const [name, value] of Object.entries(values)) node.style.setProperty(`--${name}`, value); };
  set({
    x: `${SCREEN.left + column * (width + look.spacing)}px`,
    y: `${SCREEN.top + row * (height + look.spacing)}px`,
    width: `${width}px`,
    height: `${height}px`,
    corner: `${width * look.corners / 100}px`,
    background: look.background,
    start: `${start}%`,
    end: `${end}%`,
    border: look.border,
    selected: look.borderSelected,
    thickness: `${look.borderWidth}px`,
    glow: `0 0 ${width * 0.12}px color-mix(in srgb, ${look.borderSelected} ${look.glow}%, transparent)`,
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
  const image = title.querySelector('img');
  const ratio = image ? (image.naturalWidth / image.naturalHeight || 2) : 2.4;
  let titleWidth = Math.min(1.04, look.titleSize / 100 * Math.sqrt(ratio / 2));
  titleWidth = Math.min(titleWidth, 0.36 * ratio) * width;
  if (!image) {
    // About as big as the TV makes it: one line if that isn't too small
    const tall = titleWidth / ratio;
    set({ words: `${Math.max(tall * 0.46, Math.min(tall * 0.68, titleWidth / (title.textContent.length * 0.4)))}px` });
  }
  const middle = height * look.titlePosition / 100;
  const scale = 1 + look.titleGrow / 100;
  // Keep it on the screen at either end
  const over = Math.max(0, (titleWidth * scale - width * (1 + look.cardGrow / 100)) / 2);
  const inwards = column === 0 ? over : column === look.columns - 1 ? -over : 0;
  set({
    'title-width': `${titleWidth}px`,
    'title-height': `${titleWidth / ratio}px`,
    'title-middle': `${middle}px`,
    'title-grow': scale,
    'title-x': `${inwards}px`,
    'title-y': `${(middle - height / 2) * look.cardGrow / 100}px`,
  });
}

function pickCard(index) {
  const cards = view.querySelectorAll('.card');
  if (!cards.length) return;
  tweak.picked = Math.max(0, Math.min(cards.length - 1, index));
  cards.forEach((node, i) => node.classList.toggle('on', i === tweak.picked));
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
    const { width, height } = cardSize(tweak.look);
    const { columns, spacing } = tweak.look;
    const keep = (middle, size) => Math.max(0, Math.min(size - size / zoom, middle - size / zoom / 2));
    x = keep(SCREEN.left + (tweak.picked % columns) * (width + spacing) + width / 2, SCREEN.width);
    y = keep(SCREEN.top + Math.floor(tweak.picked / columns) * (height + spacing) + height / 2, SCREEN.height);
  }
  screen.firstChild.style.transform = `scale(${scale}) translate(${-x}px, ${-y}px)`;
}
