'use strict';

/** Choosing and framing the picture and title of each film and show */

const FILTERS = {
  all: ['Everything', () => true],
  picture: ['No text-free poster', (item) => !item.art.p],
  title: ['No title image', (item) => !item.titled],
  chosen: ['Changed by you', (item) => item.art.c?.length > 0],
};
const PAGE = 48;

/** The list, kept so that coming back from one item is quick and in the same place */
let gallery = { search: '', filter: 'all', shown: PAGE, scroll: 0 };
/** What's being edited */
let frameEditor = null;

const isImageDirty = () => frameEditor !== null && JSON.stringify(frameEditor.choice) !== frameEditor.saved;

// ---- All of them ----

async function openImages() {
  frameEditor = null;
  const [data, { look }] = await Promise.all([api('GET', 'art/list'), api('GET', 'look/edit')]);
  Object.assign(gallery, data, { look });
  const search = el('input', { type: 'search', placeholder: 'Find a film or show', 'aria-label': 'Find a film or show', value: gallery.search });
  search.addEventListener('input', () => { gallery.search = search.value; gallery.shown = PAGE; drawGallery(); });
  const filters = Object.entries(FILTERS).map(([key, [label]]) => el('button', {
    className: 'use',
    name: key,
    onclick: () => { gallery.filter = key; gallery.shown = PAGE; drawGallery(); },
  }, label));
  const note = data.error ? el('p', { className: 'error' }, `${data.error}. It keeps trying.`)
    : data.waiting ? el('p', { className: 'quiet' }, `Still looking for images for ${plural(data.waiting, 'title')}. Reload the page to see more.`) : null;
  view.classList.add('wide');
  view.replaceChildren(...[
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'Back', 'aria-label': 'Back', onclick: () => { location.hash = ''; } }, icon('back')),
      el('h1', {}, 'Images')),
    note,
    el('div', { className: 'bar finder' }, search, ...filters),
    el('div', { className: 'gallery' }),
    el('button', { className: 'more', onclick: () => { gallery.shown += PAGE; drawGallery(); } }, 'Show more'),
    el('p', { className: 'quiet credit' }, 'Images are from TMDB, found by Jellyfin.'),
  ].filter(Boolean));
  drawGallery();
  scrollTo(0, gallery.scroll);
}

function drawGallery() {
  const words = gallery.search.toLowerCase().split(/\s+/).filter(Boolean);
  const matches = FILTERS[gallery.filter][1];
  const found = gallery.items
    .filter((item) => matches(item) && words.every((word) => `${item.name} ${item.year ?? ''}`.toLowerCase().includes(word)))
    .sort((a, b) => a.name.localeCompare(b.name));
  for (const button of view.querySelectorAll('.finder .use')) button.setAttribute('aria-pressed', String(button.name === gallery.filter));
  const width = innerWidth < 700 ? 104 : 150;
  view.querySelector('.gallery').replaceChildren(...(found.length ? found.slice(0, gallery.shown).map((item) => {
    const node = card(item, gallery.look);
    place(node, 0, 0);
    layOut(node, gallery.look, width);
    return el('button', {
      className: 'pickable',
      'aria-label': `${item.name} ${item.year ?? ''}`,
      onclick: () => { gallery.scroll = scrollY; location.hash = `images/${item.id}`; },
      onpointerenter: () => node.classList.add('on'),
      onpointerleave: () => node.classList.remove('on'),
    }, node);
  }) : [el('p', { className: 'quiet' }, 'Nothing here.')]));
  view.querySelector('.more').hidden = found.length <= gallery.shown;
}

// ---- One of them ----

async function openImage(id) {
  const [details, { look }, examples] = await Promise.all([api('GET', `art/item/${id}`), api('GET', 'look/edit'), api('GET', 'look/examples')]);
  const { p, t, c = [] } = details.art;
  const choice = { picture: c.includes('p') ? p : null, title: c.includes('t') ? t : null };
  frameEditor = {
    ...details, look, choice, saved: JSON.stringify(choice), part: 'picture', neighbours: examples.filter((e) => e.id !== id).slice(0, 4),
  };
  // Straight away, rather than waiting for its turn
  if (!frameEditor.found.picture && details.options.clean.length) {
    frameEditor.found.picture = await api('POST', 'art/fetch', { kind: 'picture', path: details.options.clean[0].path }).catch(() => null);
  }
  const zoom = el('input', { type: 'range', min: 0, max: 100, 'aria-label': 'Zoom', oninput: () => zoomTo(sliderZoom(zoom.valueAsNumber)) });
  const strip = el('div', { className: 'strip', tabIndex: 0, role: 'group', 'aria-label': 'Preview. Drag or use the arrow keys to move the image, and plus or minus to zoom', onkeydown: frameKey });
  strip.addEventListener('pointerdown', startFraming);
  strip.addEventListener('wheel', (event) => {
    event.preventDefault();
    zoomTo(currentFrame().zoom * Math.exp(-event.deltaY / 600));
  }, { passive: false });
  view.classList.add('wide');
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'All images', 'aria-label': 'All images', onclick: leaveImage }, icon('back')),
      el('h1', {}, details.name)),
    strip,
    el('div', { className: 'bar framing' },
      ...['picture', 'title'].map((part) => el('button', { className: 'use part', name: part, onclick: () => showPart(part) }, part === 'picture' ? 'Picture' : 'Title')),
      icon('small'), zoom, icon('large'),
      el('button', { className: 'plain', title: 'Put back in the middle', 'aria-label': 'Put back in the middle', onclick: () => { setFrame({ x: 0, y: 0, zoom: 1 }); } }, icon('restart'))),
    el('div', { className: 'choices' }),
    el('div', { className: 'dock' }, el('div', { className: 'bar' },
      el('span', { className: 'state' }),
      el('button', { onclick: () => { frameEditor.choice = { picture: null, title: null }; drawImage(); showPart(frameEditor.part); } }, 'Use automatic'),
      el('button', { className: 'main save', onclick: (event) => saveImage(event.currentTarget) }, 'Save'))),
  );
  new ResizeObserver(sizeStrip).observe(strip);
  drawImage();
  showPart('picture');
}

function leaveImage() {
  if (!isImageDirty()) {
    location.hash = 'images';
    return;
  }
  openDialog(
    el('h2', {}, 'Leave without saving?'),
    el('div', { className: 'bar' }, closeButton('Keep editing'),
      el('button', { className: 'main', onclick: () => { frameEditor = null; dialog.close(); location.hash = 'images'; } }, 'Leave')),
  );
}

async function saveImage(button) {
  const { id, choice } = frameEditor;
  await run(button, async () => {
    await api('PUT', `art/item/${id}`, choice);
    frameEditor.saved = JSON.stringify(choice);
    toast('Saved. An open library page on the TV changes within 20 seconds');
  });
  drawImage();
}

/** What the preview shows, in the same form as a card's art */
function editedItem() {
  const { id, name, year, choice, found } = frameEditor;
  const art = { p: choice.picture ?? found.picture ?? undefined, t: choice.title ?? found.title ?? undefined };
  return { id, name, year, art: { ...art, c: [...(choice.picture ? ['p'] : []), ...(choice.title ? ['t'] : [])] } };
}

/** This one selected and at rest, among others from the library */
function drawImage() {
  const strip = view.querySelector('.strip');
  const { look, neighbours } = frameEditor;
  const item = editedItem();
  // Bigger than the rest of the page shows them, for zooming in
  const selected = card(item, look, { pixels: LARGE });
  selected.classList.add('on', 'mine');
  const resting = card(item, look, { pixels: LARGE });
  resting.classList.add('mine');
  const [first, second, third] = neighbours.map((other) => card(other, look));
  const cards = innerWidth < 700 ? [selected, first, resting] : [first, selected, second, resting, third];
  strip.replaceChildren(...cards.filter(Boolean));
  frameEditor.cards = [selected, resting];
  sizeStrip();
  drawImageState();
}

function drawImageState() {
  const dirty = isImageDirty();
  const { choice } = frameEditor;
  view.querySelector('.state').textContent = dirty ? 'Not saved yet' : choice.picture || choice.title ? 'Changed by you' : 'Automatic';
  view.querySelector('.save').disabled = !dirty;
  const slider = view.querySelector('.framing input');
  const now = currentFrame();
  slider.disabled = !now;
  if (now && document.activeElement !== slider) slider.value = zoomSlider(now.zoom);
}

function sizeStrip() {
  const strip = view.querySelector('.strip');
  if (!strip?.children.length) return;
  const { look } = frameEditor;
  const gap = 0.16;
  // Room for a title to grow at either end
  const room = Math.max(gap, overhang(look));
  const count = strip.children.length;
  // As big as fits, leaving room to grow
  const wide = strip.clientWidth / (count + gap * (count - 1) + room * 2);
  const tall = innerHeight * 0.6 / (look.height / 100 + 0.3);
  const width = Math.min(wide, tall);
  const start = (strip.clientWidth - width * (count + gap * (count - 1))) / 2;
  strip.style.height = `${width * (look.height / 100 + 0.3)}px`;
  frameEditor.width = width;
  [...strip.children].forEach((node, i) => {
    place(node, start + i * width * (1 + gap), width * 0.15);
    layOut(node, look, width);
  });
}

// ---- Moving and zooming ----

/** Where the picture or title is now, or null if there isn't one */
function currentFrame() {
  const { art } = frameEditor.cards[0];
  return frameEditor.part === 'picture' ? art.picture : art.title;
}

/** The first change to something found automatically makes it a choice */
async function setFrame(change) {
  const { part, choice, found } = frameEditor;
  if (!currentFrame()) return;
  if (!choice[part]) {
    const { picture, title } = frameEditor.cards[0].art;
    if (part === 'title') {
      choice.title = title.words ? { use: 'words' } : { ...(frameEditor.jellyfin.title ?? found.title ?? { use: 'words' }) };
    } else {
      const use = picture.kind === 'Primary' ? frameEditor.jellyfin.poster : found.picture;
      if (!use) {
        toast('Choose a picture first');
        return;
      }
      choice.picture = { ...use };
      if (picture.kind === 'Primary') choice.title ??= { use: 'none' };
    }
    Object.assign(choice[part], change);
    drawImage();
    return;
  }
  Object.assign(choice[part], change);
  for (const node of frameEditor.cards) {
    Object.assign(part === 'picture' ? node.art.picture : node.art.title, change);
    node.redo();
  }
  drawImageState();
}

function moveBy(x, y) {
  const now = currentFrame();
  if (!now) return;
  if (frameEditor.part === 'title') {
    setFrame({ x: Math.max(-1, Math.min(1, now.x + x)), y: Math.max(-1.6, Math.min(1, now.y + y)) });
    return;
  }
  const { naturalWidth, naturalHeight } = frameEditor.cards[0].querySelector('.solid img');
  // As it ends up, so that dragging past an edge doesn't have to be undone
  const framed = frame({ ...now, x: now.x + x, y: now.y + y }, naturalWidth / naturalHeight || 2 / 3);
  setFrame({ x: framed.x, y: framed.y, zoom: framed.zoom });
}

const zoomLimits = () => {
  if (frameEditor.part === 'title') return [0.4, 2.5];
  const { naturalWidth, naturalHeight } = frameEditor.cards[0].querySelector('.solid img');
  return [frame({ x: 0, y: 0, zoom: 0 }, naturalWidth / naturalHeight || 2 / 3).least, 4];
};
// Each step of the slider makes the same difference
const sliderZoom = (value) => { const [low, high] = zoomLimits(); return low * (high / low) ** (value / 100); };
const zoomSlider = (zoom) => { const [low, high] = zoomLimits(); return Math.log(zoom / low) / Math.log(high / low) * 100; };

function zoomTo(value) {
  const now = currentFrame();
  if (!now) return;
  const [low, high] = zoomLimits();
  const zoom = Math.min(high, Math.max(low, value));
  // Around the middle of the card, not of the picture
  const by = frameEditor.part === 'picture' ? zoom / now.zoom : 1;
  setFrame({ zoom, x: now.x * by, y: now.y * by });
  if (frameEditor.part === 'picture') moveBy(0, 0);
}

function startFraming(event) {
  const node = event.target.closest('.card.mine');
  if (!node || event.button) return;
  event.preventDefault();
  const strip = event.currentTarget;
  strip.focus({ preventScroll: true });
  strip.framing ??= new Map();
  const { framing } = strip;
  framing.set(event.pointerId, { x: event.clientX, y: event.clientY });
  if (framing.size > 1) return;
  // The title lets clicks through, so see whether it's under the pointer
  const box = node.querySelector('.title')?.getBoundingClientRect();
  const onTitle = box && event.clientX > box.left && event.clientX < box.right && event.clientY > box.top && event.clientY < box.bottom;
  showPart(onTitle ? 'title' : 'picture');
  strip.setPointerCapture(event.pointerId);
  const grown = () => (node.classList.contains('on') ? 1 + frameEditor.look.cardGrow / 100 : 1);
  const spread = () => { const [a, b] = [...framing.values()]; return Math.hypot(a.x - b.x, a.y - b.y); };
  const move = (moved) => {
    const last = framing.get(moved.pointerId);
    if (!last) return;
    const before = framing.size > 1 ? spread() : 0;
    framing.set(moved.pointerId, { x: moved.clientX, y: moved.clientY });
    if (framing.size > 1) {
      if (before > 0) zoomTo(currentFrame().zoom * spread() / before);
    } else {
      const size = frameEditor.width * grown();
      moveBy((moved.clientX - last.x) / size, (moved.clientY - last.y) / size);
    }
  };
  const stop = (ended) => {
    framing.delete(ended.pointerId);
    if (framing.size) return;
    strip.removeEventListener('pointermove', move);
    strip.removeEventListener('pointerup', stop);
    strip.removeEventListener('pointercancel', stop);
  };
  strip.addEventListener('pointermove', move);
  strip.addEventListener('pointerup', stop);
  strip.addEventListener('pointercancel', stop);
}

function frameKey(event) {
  const step = event.shiftKey ? 0.1 : 0.02;
  const by = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[event.key];
  if (by) moveBy(...by);
  else if (event.key === '+' || event.key === '=') zoomTo(currentFrame()?.zoom * 1.05);
  else if (event.key === '-') zoomTo(currentFrame()?.zoom / 1.05);
  else return;
  event.preventDefault();
}

// ---- Choosing ----

function showPart(part) {
  const box = view.querySelector('.choices');
  for (const button of view.querySelectorAll('.part')) button.setAttribute('aria-pressed', String(button.name === part));
  if (frameEditor.part === part && box.children.length && box.dataset.part === part) {
    drawImageState();
    return;
  }
  frameEditor.part = part;
  box.dataset.part = part;
  const { options, jellyfin, problem } = frameEditor;
  const group = (title, children) => (children.length ? [el('h2', {}, title), el('div', { className: 'thumbs' }, ...children)] : []);
  const tmdb = (list, kind, text) => list.map((image) => thumb(`https://image.tmdb.org/t/p/${kind === 'backdrop' ? 'w300' : 'w185'}${image.path}`, image.ratio, kind === 'title',
    (button) => run(button, async () => choose(part, await api('POST', 'art/fetch', { kind, path: image.path }), text))));
  const mine = (image, text) => (image ? [thumb(imageFile(image, SMALL), image.ratio, part === 'title', () => choose(part, image, text))] : []);
  const own = [uploadButton(part), linkButton(part)];
  box.replaceChildren(...[
    problem ? el('p', { className: 'error' }, `${problem}.`) : null,
    ...(part === 'picture'
      ? [el('div', { className: 'bar' }, ...own),
        ...group('Text-free posters', tmdb(options.clean, 'picture')),
        ...group('Backdrops', tmdb(options.backdrops, 'backdrop')),
        ...group('With text, so no floating title', [...mine(jellyfin.poster, true), ...tmdb(options.posters, 'picture', true)])]
      : [el('div', { className: 'bar' }, ...own,
        el('button', { onclick: () => choose('title', { use: 'words' }) }, 'Write it instead'),
        el('button', { onclick: () => choose('title', { use: 'none' }) }, 'No title')),
      ...group('Title images', [...mine(jellyfin.title), ...tmdb(options.titles, 'title')])]),
  ].filter(Boolean));
  drawImageState();
}

function thumb(url, ratio, dark, onpick) {
  const button = el('button', { className: `thumb${dark ? ' logo' : ''}`, 'aria-label': 'Use this image' }, el('img', { src: url, alt: '', loading: 'lazy' }));
  button.style.aspectRatio = String(Math.min(4, Math.max(0.5, ratio)));
  button.addEventListener('click', () => onpick(button));
  return button;
}

/** @param text whether the picture has a title on it already */
function choose(part, image, text = false) {
  const { choice } = frameEditor;
  choice[part] = { ...image, x: 0, y: 0, zoom: 1 };
  if (part === 'picture') {
    if (text) choice.title = { use: 'none', x: 0, y: 0, zoom: 1 };
    else if (choice.title?.use === 'none') choice.title = null;
  }
  drawImage();
  view.querySelector('.strip').scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}

function uploadButton(part) {
  const input = el('input', { type: 'file', accept: 'image/*', hidden: true });
  const button = el('button', { onclick: () => input.click() }, icon('in'), 'Upload your own');
  input.addEventListener('change', () => run(button, async () => {
    const [file] = input.files;
    if (!file) return;
    const data = await shrink(file, part === 'title');
    input.value = '';
    choose(part, await api('POST', 'art/upload', { data }));
  }));
  return el('span', {}, input, button);
}

function linkButton(part) {
  return el('button', { onclick: () => {
    const url = el('input', { type: 'url', required: true, placeholder: 'https://' });
    const button = el('button', { className: 'main' }, 'Use it');
    openDialog(el('form', {
      onsubmit: (event) => {
        event.preventDefault();
        run(button, async () => {
          const data = await shrink(await fetchLink(url.value), part === 'title');
          choose(part, await api('POST', 'art/upload', { data }));
          dialog.close();
        });
      },
    },
    el('h2', {}, 'Use a link'),
    el('p', { className: 'quiet' }, "The address of the image itself, not the page it's on."),
    el('label', {}, el('span', {}, 'Link'), url),
    el('div', { className: 'bar' }, closeButton(), button)));
  } }, 'Use a link');
}

/** Through the companion, since most websites don't let other pages read their images */
async function fetchLink(url) {
  const response = await fetch('/api/art/link', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Freeatre-Token': session.token, 'X-Freeatre-User': session.user },
    body: JSON.stringify({ url }),
  });
  if (!response.ok) throw new Error((await response.json().catch(() => null))?.error ?? "Couldn't get that image");
  return response.blob();
}

/** Any image that the browser can open, as a sensibly sized JPEG or, to keep see-through parts, PNG */
async function shrink(file, seeThrough) {
  const url = URL.createObjectURL(file);
  try {
    const image = el('img', { src: url });
    await image.decode().catch(() => { throw new Error("That file isn't an image this browser can open"); });
    const most = seeThrough ? [2000, 2000] : [3840, 3840];
    const scale = Math.min(1, most[0] / image.naturalWidth, most[1] / image.naturalHeight);
    const canvas = el('canvas', { width: Math.max(1, Math.round(image.naturalWidth * scale)), height: Math.max(1, Math.round(image.naturalHeight * scale)) });
    canvas.getContext('2d').drawImage(image, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL(seeThrough ? 'image/png' : 'image/jpeg', 0.95).split(',')[1];
  } finally {
    URL.revokeObjectURL(url);
  }
}
