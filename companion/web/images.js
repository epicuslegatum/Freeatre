'use strict';

/** Choosing and framing the picture and title of each film and show */

const FILTERS = {
  all: ['Everything', () => true],
  picture: ['No text-free poster', (item) => !item.art.p],
  title: ['No title image', (item) => !item.titled],
  chosen: ['Changed by you', (item) => item.art.c?.length > 0],
};
const PAGE = 48;
/** A card has one picture, which is either a poster or a backdrop */
const TABS = { poster: 'Poster', title: 'Title', backdrop: 'Backdrop' };

/** The list, kept so that coming back from one item is quick and in the same place */
let gallery = { search: '', filter: 'all', shown: PAGE, scroll: 0 };
/** What's being edited */
let frameEditor = null;

const isImageDirty = () => frameEditor !== null && JSON.stringify(frameEditor.choice) !== frameEditor.saved;

// ---- All of them ----

async function openImages() {
  frameEditor = null;
  const [data, { look }] = await Promise.all([api('GET', 'art/list'), api('GET', 'look/edit')]);
  Object.assign(gallery, data, { look: shape(look) });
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
    el('div', { className: 'bar finder' }, search, ...filters, data.libraries.length > 1 ? el('button', { onclick: chooseLibraries }, 'Libraries…') : null),
    el('div', { className: 'gallery' }),
    el('button', { className: 'more', onclick: () => { gallery.shown += PAGE; drawGallery(); } }, 'Show more'),
    el('p', { className: 'quiet credit' }, 'Images are from TMDB, found by Jellyfin.'),
  ].filter(Boolean));
  drawGallery();
  scrollTo(0, gallery.scroll);
}

/** So that an administrator can work on libraries that only other people have */
function chooseLibraries() {
  const boxes = gallery.libraries.map((library) => el('label', { className: 'switch' },
    el('input', { type: 'checkbox', name: library.id, checked: library.on }),
    el('span', {}, library.name, library.mine ? null : el('small', { className: 'quiet' }, `Only for ${library.people.join(', ')}`))));
  const button = el('button', { className: 'main' }, 'Show these');
  openDialog(el('form', {
    className: 'libraries',
    onsubmit: (event) => {
      event.preventDefault();
      run(button, async () => {
        const libraries = [...event.target.querySelectorAll('input:checked')].map((box) => box.name);
        await api('PUT', 'art/libraries', { libraries });
        gallery.shown = PAGE;
        gallery.scroll = 0;
        await openImages();
        dialog.close();
      });
    },
  },
  el('h2', {}, 'Libraries to show here'),
  el('p', { className: 'quiet' }, "This doesn't change what anyone sees on the TV."),
  ...boxes,
  el('div', { className: 'bar' }, closeButton(), button)));
}

function drawGallery() {
  const words = gallery.search.toLowerCase().split(/\s+/).filter(Boolean);
  const matches = FILTERS[gallery.filter][1];
  const found = gallery.items
    .filter((item) => matches(item) && words.every((word) => `${item.name} ${item.year ?? ''}`.toLowerCase().includes(word)))
    .sort((a, b) => a.name.localeCompare(b.name));
  for (const button of view.querySelectorAll('.finder .use')) button.setAttribute('aria-pressed', String(button.name === gallery.filter));
  const width = innerWidth < 700 ? 104 : 150;
  view.querySelector('.gallery').style.setProperty('--column', `${width}px`);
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
  const [details, { look }] = await Promise.all([api('GET', `art/item/${id}`), api('GET', 'look/edit')]);
  const { p, t, c = [] } = details.art;
  const choice = { picture: c.includes('p') ? p : null, title: c.includes('t') ? t : null };
  frameEditor = { ...details, details: details.art, look: shape(look), choice, saved: JSON.stringify(choice), tab: null, part: 'picture', grown: false };
  // Straight away, rather than waiting for its turn
  if (!frameEditor.found.picture && details.options.clean.length) {
    frameEditor.found.picture = await api('POST', 'art/fetch', { kind: 'picture', path: details.options.clean[0].path }).catch(() => null);
  }
  const strip = el('div', { className: 'strip', tabIndex: 0, role: 'group', 'aria-label': 'Preview. Drag or use the arrow keys to move the image, and plus or minus to zoom', onkeydown: frameKey });
  strip.addEventListener('pointerdown', startFraming);
  strip.addEventListener('wheel', (event) => {
    event.preventDefault();
    zoomTo(currentFrame().zoom * Math.exp(-event.deltaY / 600));
  }, { passive: false });
  view.classList.add('wide');
  const grow = el('button', { className: 'plain growth', onclick: () => { frameEditor.grown = !frameEditor.grown; showGrowth(); } });
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'All images', 'aria-label': 'All images', onclick: leaveImage }, icon('back')),
      el('h1', {}, details.name)),
    el('div', { className: 'stand' }, strip, grow),
    el('div', { className: 'tabs', role: 'tablist', onkeydown: tabKey }, ...Object.entries(TABS).map(([name, label]) => el('button', {
      name, role: 'tab', id: `tab-${name}`, onclick: () => showTab(name),
    }, label))),
    el('div', { className: 'choices', role: 'tabpanel' }),
    el('div', { className: 'dock' }, el('div', { className: 'bar' },
      el('span', { className: 'state' }),
      el('button', { onclick: () => { frameEditor.choice = { picture: null, title: null }; drawImage(); showTab(frameEditor.tab === 'title' ? 'title' : pictureTab()); } }, 'Use automatic'),
      el('button', { className: 'main save', onclick: (event) => saveImage(event.currentTarget) }, 'Save'))),
  );
  new ResizeObserver(sizeStrip).observe(strip);
  drawImage();
  showTab(pictureTab());
  // Its shape decides how far it can move
  view.querySelector('.strip').addEventListener('load', drawImageState, true);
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
  return { id, name, year, art: { ...art, g: frameEditor.details.g, c: [...(choice.picture ? ['p'] : []), ...(choice.title ? ['t'] : [])] } };
}

/** Which tab the card's picture belongs to */
function pictureTab() {
  const { picture } = frameEditor.card.art;
  if (picture.kind) return picture.kind === 'Backdrop' ? 'backdrop' : 'poster';
  return (frameEditor.choice.picture ?? frameEditor.found.picture).ratio > 1 ? 'backdrop' : 'poster';
}

function drawImage() {
  // Bigger than the rest of the page shows it, for zooming in
  frameEditor.card = card(editedItem(), frameEditor.look, { pixels: LARGE });
  view.querySelector('.strip').replaceChildren(frameEditor.card);
  showGrowth();
  sizeStrip();
  drawImageState();
}

/** Selected or at rest, as it would be on the TV */
function showGrowth() {
  const { card: node, grown } = frameEditor;
  node.classList.toggle('on', grown);
  const button = view.querySelector('.growth');
  const label = grown ? 'Show it at rest' : 'Show it selected';
  button.replaceChildren(icon(grown ? 'shrink' : 'grow'));
  button.title = label;
  button.setAttribute('aria-label', label);
}

function drawImageState() {
  const dirty = isImageDirty();
  const { choice } = frameEditor;
  view.querySelector('.state').textContent = dirty ? 'Not saved yet' : choice.picture || choice.title ? 'Changed by you' : 'Automatic';
  view.querySelector('.save').disabled = !dirty;
  const now = currentFrame();
  if (!view.querySelector('.framing')) return;
  const limits = now && positionLimits();
  for (const [name, { get, range }] of Object.entries(FRAMING)) {
    const [low, high] = now ? range(limits) : [0, 0];
    for (const input of view.querySelectorAll(`.framing [name=${name}]`)) {
      // Such as moving a picture sideways when it only just fits
      input.disabled = !now || high - low < 0.05;
      input.min = low;
      input.max = high;
      // Not while it's being typed
      if (document.activeElement !== input || input.type === 'range') input.value = now ? get(now) : '';
    }
  }
  view.querySelector('.framing button').disabled = !now;
  const unused = view.querySelector('.unused');
  unused.hidden = now !== null;
  unused.textContent = {
    poster: 'The card is using a backdrop. Pick a poster to use that instead.',
    title: 'The card has no floating title. Pick one to add it.',
    backdrop: 'The card is using a poster. Pick a backdrop to use that instead.',
  }[frameEditor.tab];
}

function sizeStrip() {
  const strip = view.querySelector('.strip');
  if (!strip?.children.length) return;
  const { look, card: node } = frameEditor;
  const height = look.height / 100;
  // Room for the card, its glow and its title to grow, so that nothing moves or gets cut off
  const beside = Math.max(overhang(look), look.cardGrow / 200 + 0.12);
  const above = height * look.cardGrow / 200 + 0.12;
  const width = Math.min(strip.clientWidth / (1 + beside * 2), innerHeight * 0.5 / (height + above * 2));
  strip.style.height = `${width * (height + above * 2)}px`;
  frameEditor.width = width;
  place(node, (strip.clientWidth - width) / 2, width * above);
  layOut(node, look, width);
}

// ---- Moving and zooming ----

const percent = (value) => Math.round(value * 10) / 10 || 0;
/** The controls for where an image is, as percentages of the card's width */
const FRAMING = {
  zoom: { label: 'Size', get: (now) => percent(now.zoom * 100), set: (value) => zoomTo(value / 100), range: () => zoomLimits().map((v) => percent(v * 100)) },
  x: { label: 'X', get: (now) => percent(now.x * 100), set: (value) => positionAt({ x: value / 100 }), range: ({ x }) => x.map((v) => percent(v * 100)) },
  y: { label: 'Y', get: (now) => percent(now.y * 100), set: (value) => positionAt({ y: value / 100 }), range: ({ y }) => y.map((v) => percent(v * 100)) },
};

function framingControl([name, { label, set }]) {
  const slider = el('input', { type: 'range', name, step: 0.1, 'aria-label': label, oninput: () => set(slider.valueAsNumber) });
  const number = el('input', { type: 'number', name, step: 0.1, 'aria-label': `${label}, %` });
  number.addEventListener('change', () => {
    if (!Number.isNaN(number.valueAsNumber)) set(Math.min(Number(number.max), Math.max(Number(number.min), number.valueAsNumber)));
    number.blur();
    drawImageState();
  });
  number.addEventListener('keydown', (event) => { if (event.key === 'Enter') number.blur(); });
  return [el('span', {}, label), slider, number, el('span', { className: 'quiet' }, '%')];
}

/** Where this tab's image is now, or null if the card isn't using one */
function currentFrame() {
  const { tab, card: { art } } = frameEditor;
  if (tab === 'title') return art.title;
  return tab === pictureTab() ? art.picture : null;
}

/** The first change to something found automatically makes it a choice */
async function setFrame(change) {
  const { part, choice, found } = frameEditor;
  if (!currentFrame()) return;
  if (!choice[part]) {
    const { picture, title } = frameEditor.card.art;
    if (part === 'title') {
      choice.title = title.words ? { use: 'words' } : { ...(frameEditor.jellyfin.title ?? found.title ?? { use: 'words' }) };
    } else {
      const use = picture.kind === 'Primary' ? frameEditor.jellyfin.poster : picture.kind ? null : found.picture;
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
  Object.assign(currentFrame(), change);
  frameEditor.card.redo();
  drawImageState();
}

const pictureShape = () => {
  const { naturalWidth, naturalHeight } = frameEditor.card.querySelector('.solid img');
  return naturalWidth / naturalHeight || 2 / 3;
};

/** How far it can go each way, in card widths. A picture can't leave a gap at the top or sides */
function positionLimits() {
  if (frameEditor.part === 'title') return { x: [-1, 1], y: [-1.6, 1] };
  const [low, high] = [-9, 9].map((far) => frame({ ...currentFrame(), x: far, y: far }, pictureShape()));
  return { x: [low.x, high.x], y: [low.y, high.y] };
}

function positionAt(change) {
  const now = currentFrame();
  if (!now) return;
  const { x, y } = positionLimits();
  const within = ([low, high], value) => Math.max(low, Math.min(high, value));
  // As it ends up, so that dragging past an edge doesn't have to be undone
  setFrame({ x: within(x, change.x ?? now.x), y: within(y, change.y ?? now.y), zoom: now.zoom });
}

const moveBy = (x, y) => { const now = currentFrame(); if (now) positionAt({ x: now.x + x, y: now.y + y }); };

const zoomLimits = () => {
  if (frameEditor.part === 'title') return [0.4, 2.5];
  return [frame({ x: 0, y: 0, zoom: 0 }, pictureShape()).least, 4];
};

function zoomTo(value) {
  const now = currentFrame();
  if (!now) return;
  const [low, high] = zoomLimits();
  const zoom = Math.min(high, Math.max(low, value));
  // Around the middle of the card, not of the picture
  const by = frameEditor.part === 'picture' ? zoom / now.zoom : 1;
  setFrame({ zoom, x: now.x * by, y: now.y * by });
  if (frameEditor.part === 'picture') positionAt({});
}

function startFraming(event) {
  if (!event.target.closest('.card') || event.button) return;
  event.preventDefault();
  const strip = event.currentTarget;
  strip.focus({ preventScroll: true });
  strip.framing ??= new Map();
  const { framing } = strip;
  framing.set(event.pointerId, { x: event.clientX, y: event.clientY });
  if (framing.size > 1) return;
  strip.setPointerCapture(event.pointerId);
  const grown = () => (frameEditor.grown ? 1 + frameEditor.look.cardGrow / 100 : 1);
  const spread = () => { const [a, b] = [...framing.values()]; return Math.hypot(a.x - b.x, a.y - b.y); };
  const move = (moved) => {
    const last = framing.get(moved.pointerId);
    if (!last) return;
    const before = framing.size > 1 ? spread() : 0;
    framing.set(moved.pointerId, { x: moved.clientX, y: moved.clientY });
    if (framing.size > 1) {
      if (before > 0) zoomTo(currentFrame()?.zoom * spread() / before);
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

function tabKey(event) {
  const names = Object.keys(TABS);
  const by = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
  if (!by) return;
  event.preventDefault();
  const next = names[(names.indexOf(frameEditor.tab) + by + names.length) % names.length];
  showTab(next);
  view.querySelector(`#tab-${next}`).focus();
}

function showTab(tab) {
  frameEditor.tab = tab;
  const part = tab === 'title' ? 'title' : 'picture';
  frameEditor.part = part;
  for (const button of view.querySelectorAll('.tabs button')) {
    button.setAttribute('aria-selected', String(button.name === tab));
    button.tabIndex = button.name === tab ? 0 : -1;
  }
  const { options, jellyfin, problem } = frameEditor;
  const thumbs = (children) => el('div', { className: `thumbs ${tab}s` }, ...children);
  const group = (title, children) => (children.length ? [el('h2', {}, title), thumbs(children)] : []);
  const only = (children) => (children.length ? thumbs(children) : el('p', { className: 'quiet' }, 'None were found. You can upload one or use a link.'));
  const tmdb = (list, kind, text) => list.map((image) => thumb(`https://image.tmdb.org/t/p/${kind === 'backdrop' ? 'w300' : 'w185'}${image.path}`,
    (button) => run(button, async () => choose(part, await api('POST', 'art/fetch', { kind, path: image.path }), text))));
  const mine = (image, text) => (image ? [thumb(imageFile(image, SMALL), () => choose(part, image, text))] : []);
  const box = view.querySelector('.choices');
  box.setAttribute('aria-labelledby', `tab-${tab}`);
  box.replaceChildren(...[
    el('div', { className: 'framing' }, ...Object.entries(FRAMING).flatMap(framingControl),
      el('button', { className: 'plain', title: 'Put back in the middle', 'aria-label': 'Put back in the middle', onclick: () => { setFrame({ x: 0, y: 0, zoom: 1 }); } }, icon('restart'))),
    el('p', { className: 'quiet unused' }),
    problem ? el('p', { className: 'error' }, `${problem}.`) : null,
    el('div', { className: 'bar own' }, uploadButton(part), linkButton(part), ...(tab === 'title' ? [
      el('button', { onclick: () => choose('title', { use: 'words' }) }, 'Write it instead'),
      el('button', { onclick: () => choose('title', { use: 'none' }) }, 'No title')] : [])),
    ...{
      poster: () => {
        const groups = [...group('Text-free', tmdb(options.clean, 'picture')),
          ...group('With text, so no floating title', [...mine(jellyfin.poster, true), ...tmdb(options.posters, 'picture', true)])];
        return groups.length ? groups : [only([])];
      },
      title: () => [only([...mine(jellyfin.title), ...tmdb(options.titles, 'title')])],
      backdrop: () => [only(tmdb(options.backdrops, 'backdrop'))],
    }[tab](),
  ].filter(Boolean));
  drawImageState();
}

function thumb(url, onpick) {
  const button = el('button', { className: 'thumb', 'aria-label': 'Use this image' }, el('img', { src: url, alt: '', loading: 'lazy' }));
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
  // Such as after uploading a wide picture as a poster
  if (part === 'picture' && frameEditor.tab !== pictureTab()) showTab(pictureTab());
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
