'use strict';

const view = document.getElementById('view');
const dialog = document.getElementById('dialog');
const toastBox = document.getElementById('toast');
const COLOURS = ['#e5556b', '#58b7c9', '#e8a33d', '#a88be0', '#7fbf6a', '#e07fb5', '#d9d17a', '#6f93e8'];

let session = null;
try { session = JSON.parse(localStorage.getItem('freeatre-session')); } catch { /* start signed out */ }

// ---- Helpers ----

/** Build an element. Text is always set as text, never as HTML. */
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
    else if (key in node) node[key] = value;
    else node.setAttribute(key, value);
  }
  node.append(...children.filter((c) => c !== null && c !== undefined));
  return node;
}

function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.setAttribute('aria-hidden', 'true');
  svg.append(use);
  return svg;
}

let toastTimer;
function toast(text) {
  toastBox.textContent = text;
  // As a popover, so that it shows above an open dialog
  toastBox.hidePopover();
  toastBox.showPopover();
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastBox.hidePopover(), 5000);
}

/** Something for the worker to do. See control() for what still works without it */
const api = (method, path, body) => request(method, `/api/${path}`, body);
const control = (method, path, body) => request(method, `/control/${path}`, body);

async function request(method, url, body) {
  const headers = {};
  if (body) headers['Content-Type'] = 'application/json';
  if (session) {
    headers['X-Freeatre-Token'] = session.token;
    headers['X-Freeatre-User'] = session.user;
  }
  let response;
  try {
    response = await fetch(url, { method, headers, body: body && JSON.stringify(body) });
  } catch {
    throw new Error("Can't reach the companion. Check that you're on the home network or Tailscale");
  }
  const data = await response.json();
  if (response.ok) return data;
  const error = new Error(data.error);
  error.stopped = data.stopped;
  error.status = response.status;
  throw error;
}

/** Run something started by a button, disabling the button until it finishes */
async function run(button, action) {
  if (button) button.disabled = true;
  try {
    await action();
  } catch (error) {
    // Keep unsaved work on screen if the session runs out while editing
    if (error.status === 401 && session && !isDirty()) {
      signOut();
      toast('Sign in again');
    } else if (error.stopped) {
      offerRestart();
    } else {
      toast(error.message);
    }
  } finally {
    if (button) button.disabled = false;
  }
}

const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;
const pad = (n) => String(n).padStart(2, '0');
function code(item) {
  if (item.season === null || item.episode === null) return '';
  return `S${pad(item.season)}E${pad(item.episode)}${item.episodeEnd ? `-E${pad(item.episodeEnd)}` : ''}`;
}
const group = (item) => item.show ?? 'Films';

function openDialog(...children) {
  dialog.replaceChildren(...children);
  if (!dialog.open) dialog.showModal();
}
const closeButton = (label = 'Cancel') => el('button', { type: 'button', onclick: () => dialog.close() }, label);

// ---- Restarting the companion ----

function offerRestart() {
  const button = el('button', { className: 'main' }, 'Restart it');
  button.addEventListener('click', () => run(button, () => restart(button)));
  openDialog(
    el('h2', {}, "The companion isn't responding"),
    el('p', {}, isDirty() ? 'Your unsaved changes are still here. Restart it, then save again.' : 'Restarting it takes a few seconds.'),
    el('div', { className: 'bar' }, closeButton('Not now'), button),
  );
}

async function restart(button) {
  await control('POST', 'restart', {});
  const label = [...button.childNodes];
  button.textContent = 'Restarting…';
  try {
    for (let i = 0; i < 15; i++) {
      await new Promise((resolve) => { setTimeout(resolve, 2000); });
      if ((await control('GET', 'status')).running) {
        if (dialog.open) dialog.close();
        toast('The companion is running');
        if (!editor) route();
        return;
      }
    }
  } finally {
    button.replaceChildren(...label);
  }
  throw new Error("It hasn't come back. Check the server");
}

/** A line saying how things are, with a restart button */
function companionStatus() {
  const text = el('span', { className: 'quiet' }, 'Checking the companion…');
  const button = el('button', {}, icon('restart'), 'Restart companion');
  button.addEventListener('click', () => run(button, () => restart(button)));
  const name = (word) => word[0].toUpperCase() + word.slice(1);
  control('GET', 'status').then((status) => {
    if (!status.running) {
      text.textContent = "The companion isn't responding";
      return;
    }
    const services = ['sonarr', 'radarr'].filter((s) => status[s]?.configured);
    const broken = services.filter((s) => status[s].ok === false);
    text.textContent = broken.length
      ? broken.map((s) => `${name(s)}: ${status[s].error}`).join('. ')
      : ['Companion running', ...services.map((s) => `${name(s)} ${status[s].ok ? 'connected' : 'loading'}`)].join(', ');
    text.className = broken.length ? 'error' : 'quiet';
  }, (error) => { text.textContent = error.message; });
  return el('div', { className: 'bar status' }, text, button);
}

/** Who sees what Sonarr and Radarr are waiting for. Administrators can choose for everyone */
function wantedChoices() {
  const section = el('section', { hidden: true },
    el('h2', {}, 'Upcoming and missing'),
    el('p', { className: 'quiet' }, 'Faded cards on the TV for what Sonarr and Radarr are waiting for.'));
  api('GET', 'wanted/people').then((people) => {
    for (const person of people) {
      const toggle = el('input', { type: 'checkbox', checked: person.shown });
      toggle.addEventListener('change', () => run(toggle, async () => {
        const shown = toggle.checked;
        try {
          await api('PUT', `wanted/people/${person.id}`, { shown });
          toast(`${shown ? 'Shown to' : 'Hidden from'} ${person.name}. The TV can take 5 minutes to catch up`);
        } catch (error) {
          toggle.checked = !shown;
          throw error;
        }
      }));
      section.append(el('label', { className: 'switch' }, toggle, el('span', {}, person.name)));
    }
    section.hidden = false;
  }, (error) => {
    section.append(el('p', { className: 'error' }, error.message));
    section.hidden = false;
  });
  return section;
}

// ---- Sign in ----

function signOut() {
  session = null;
  localStorage.removeItem('freeatre-session');
  editor = null;
  if (dialog.open) dialog.close();
  route();
}

function showSignIn() {
  const username = el('input', { autocomplete: 'username', required: true, autocapitalize: 'none' });
  const password = el('input', { type: 'password', autocomplete: 'current-password' });
  const button = el('button', { className: 'main' }, 'Sign in');
  view.replaceChildren(
    el('form', {
      className: 'signin',
      onsubmit: (event) => {
        event.preventDefault();
        run(button, async () => {
          session = await api('POST', 'login', { username: username.value, password: password.value });
          localStorage.setItem('freeatre-session', JSON.stringify(session));
          route();
        });
      },
    },
    el('h1', {}, "Crow's Nest"),
    el('p', { className: 'quiet' }, 'Use your Jellyfin account.'),
    el('label', {}, el('span', {}, 'User name'), username),
    el('label', {}, el('span', {}, 'Password'), password),
    button),
  );
}

// ---- All lists ----

async function showLists() {
  const lists = await api('GET', 'playlists');
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('h1', {}, 'Watch orders'),
      el('button', { className: 'main', onclick: newList }, icon('add'), 'New list')),
    lists.length
      ? el('ul', { className: 'lists' }, ...lists.map((list) => el('li', {},
        el('button', { onclick: () => { location.hash = list.id; } },
          el('strong', {}, list.name),
          list.watchOrder
            ? el('span', { className: 'on' }, 'In Continue Watching')
            : el('span', { className: 'quiet' }, list.count == null ? '' : plural(list.count, 'item'))))))
      : el('p', { className: 'quiet' }, 'No playlists yet. Make a new list, then add shows to it or import one.'),
    lookLinks(),
    wantedChoices(),
    companionStatus(),
    el('button', { className: 'plain quiet', onclick: signOut }, `Sign out ${session.name}`),
  );
}

function newList() {
  const name = el('input', { required: true, maxLength: 100 });
  const button = el('button', { className: 'main' }, 'Create list');
  openDialog(el('form', {
    onsubmit: (event) => {
      event.preventDefault();
      run(button, async () => {
        const { id } = await api('POST', 'playlists', { name: name.value });
        dialog.close();
        location.hash = id;
      });
    },
  },
  el('h2', {}, 'New list'),
  el('label', {}, el('span', {}, 'Name'), name),
  el('div', { className: 'bar' }, closeButton(), button)));
}

// ---- One list ----

/** The list being edited: its items, those last saved, and which are selected */
let editor = null;

const isDirty = () => editor !== null
  && (editor.items.length !== editor.saved.length || editor.items.some((item, i) => item.id !== editor.saved[i].id));

async function openList(id) {
  const list = await api('GET', `playlists/${id}`);
  editor = { ...list, saved: list.items, picked: new Set(), range: false, last: null };
  editor.items = [...list.items];
  const toggle = el('input', { type: 'checkbox', checked: list.watchOrder });
  toggle.addEventListener('change', () => run(toggle, async () => {
    const enabled = toggle.checked;
    try {
      await api('PUT', `playlists/${id}/watch-order`, { enabled });
      toast(enabled ? 'Shown in Continue Watching' : 'No longer in Continue Watching');
    } catch (error) {
      toggle.checked = !enabled;
      throw error;
    }
  }));
  const canvas = el('canvas', { 'aria-hidden': 'true' });
  canvas.addEventListener('pointerdown', (event) => { canvas.setPointerCapture(event.pointerId); jump(event); });
  canvas.addEventListener('pointermove', (event) => { if (event.buttons) jump(event); });
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'All lists', 'aria-label': 'All lists', onclick: leave }, icon('back')),
      el('h1', {}, list.name)),
    el('label', { className: 'switch' }, toggle, el('span', {}, 'Show in Continue Watching')),
    el('div', { className: 'bar tools' },
      el('button', { onclick: addItems }, icon('add'), 'Add'),
      el('button', { onclick: orderByAirDate }, icon('date'), 'Order by air date'),
      el('button', { onclick: importList }, icon('in'), 'Import'),
      el('button', { onclick: exportList }, icon('out'), 'Export')),
    el('div', { className: 'weave' }, canvas, el('div', { className: 'key' })),
    el('ol', { className: 'order' }),
    el('div', { className: 'dock', hidden: true }),
  );
  draw();
}

function leave() {
  if (!isDirty()) {
    location.hash = '';
    return;
  }
  openDialog(
    el('h2', {}, 'Leave without saving?'),
    el('p', {}, 'Your changes to this list will be lost.'),
    el('div', { className: 'bar' }, closeButton('Keep editing'),
      el('button', { className: 'main', onclick: () => { editor = null; dialog.close(); location.hash = ''; } }, 'Leave')),
  );
}

function colours() {
  // By when a show joined the list, so colours don't jump around while reordering
  editor.colours ??= new Map();
  for (const item of editor.items) {
    if (!editor.colours.has(group(item))) editor.colours.set(group(item), COLOURS[editor.colours.size % COLOURS.length]);
  }
  return editor.colours;
}

function draw() {
  const map = colours();
  const order = view.querySelector('.order');
  order.replaceChildren(...editor.items.map((item, index) => {
    const picked = editor.picked.has(item.id);
    const row = el('li', { className: `row${picked ? ' picked' : ''}${item.watched ? ' seen' : ''}` },
      el('button', { className: 'pick', 'aria-pressed': String(picked), onclick: (event) => pick(index, event.shiftKey) },
        el('span', { className: 'num' }, String(index + 1)),
        el('span', { className: 'what' },
          el('span', {}, item.title),
          el('small', {}, item.show ? `${code(item)} ${item.show}` : String(item.year ?? 'Film'))),
        item.watched ? icon('seen') : null),
      el('button', { className: 'plain grip', tabIndex: -1, 'aria-hidden': 'true', onpointerdown: (event) => startDrag(event, index) }, icon('grip')));
    row.style.setProperty('--show', map.get(group(item)));
    return row;
  }));
  const used = new Set(editor.items.map(group));
  view.querySelector('.key').replaceChildren(...[...map].filter(([name]) => used.has(name)).map(([name, colour]) => {
    const label = el('span', {}, name);
    label.style.setProperty('--show', colour);
    return label;
  }));
  if (!editor.items.length) {
    order.append(el('li', { className: 'quiet' }, 'Nothing here yet. Add a show or film, or import a list.'));
  }
  drawWeave();
  drawDock();
}

function drawWeave() {
  const canvas = view.querySelector('canvas');
  if (!canvas) return;
  const { items, picked } = editor;
  canvas.parentElement.hidden = !items.length;
  canvas.width = canvas.clientWidth * devicePixelRatio;
  canvas.height = canvas.clientHeight * devicePixelRatio;
  const context = canvas.getContext('2d');
  const width = canvas.width / items.length;
  items.forEach((item, i) => {
    context.globalAlpha = item.watched ? 0.4 : 1;
    context.fillStyle = picked.has(item.id) ? '#f3dfc1' : editor.colours.get(group(item));
    const x = Math.round(i * width);
    context.fillRect(x, 0, Math.max(1, Math.round((i + 1) * width) - x - (width > 6 ? 1 : 0)), canvas.height);
  });
}

function jump(event) {
  const box = event.currentTarget.getBoundingClientRect();
  const index = Math.floor(((event.clientX - box.left) / box.width) * editor.items.length);
  const row = view.querySelectorAll('.row')[Math.max(0, Math.min(editor.items.length - 1, index))];
  row?.scrollIntoView({ block: 'center' });
}

function drawDock() {
  const dock = view.querySelector('.dock');
  const count = editor.picked.size;
  dock.hidden = !count && !isDirty();
  if (count) {
    dock.replaceChildren(el('div', { className: 'bar' },
      el('span', {}, editor.range ? 'Pick the other end' : `${count} selected`),
      el('button', { onclick: moveTo }, 'Move to…'),
      el('button', { 'aria-pressed': String(editor.range), onclick: () => { editor.range = !editor.range; drawDock(); } }, editor.range ? 'Cancel range' : 'Range'),
      el('button', { onclick: removePicked }, 'Remove'),
      el('button', { onclick: clearPicked }, 'Done')));
  } else {
    dock.replaceChildren(el('div', { className: 'bar' },
      el('span', {}, 'Unsaved changes'),
      el('button', { onclick: () => { editor.items = [...editor.saved]; draw(); } }, 'Undo all'),
      el('button', { className: 'main', onclick: (event) => run(event.currentTarget, save) }, 'Save')));
  }
}

async function save() {
  const { id, items, saved } = editor;
  await api('PUT', `playlists/${id}`, { ids: items.map((i) => i.id), before: saved.map((i) => i.id) });
  if (editor?.id !== id) return;
  editor.saved = [...items];
  drawDock();
  toast('Saved');
}

// ---- Selecting & moving ----

function pick(index, shift) {
  const { items, picked } = editor;
  const id = items[index].id;
  const from = items.findIndex((i) => i.id === editor.last);
  if ((shift || editor.range) && from >= 0) {
    for (let i = Math.min(from, index); i <= Math.max(from, index); i++) picked.add(items[i].id);
  } else if (!picked.delete(id)) {
    picked.add(id);
  }
  editor.range = false;
  editor.last = id;
  refreshPicked();
}

/** Update the selection without rebuilding the rows, which would lose keyboard focus */
function refreshPicked() {
  view.querySelectorAll('.row').forEach((row, i) => {
    const on = editor.picked.has(editor.items[i].id);
    row.classList.toggle('picked', on);
    row.querySelector('.pick').setAttribute('aria-pressed', String(on));
  });
  drawWeave();
  drawDock();
}

function clearPicked() {
  editor.picked.clear();
  editor.range = false;
  refreshPicked();
}

/** Move items so that they start where `slot`, a gap between the current rows, is now */
function moveItems(ids, slot) {
  const { items } = editor;
  const moving = items.filter((i) => ids.has(i.id));
  const before = items.slice(0, slot).filter((i) => !ids.has(i.id));
  const after = items.slice(slot).filter((i) => !ids.has(i.id));
  editor.items = [...before, ...moving, ...after];
  draw();
}

function moveTo() {
  const count = editor.picked.size;
  const max = editor.items.length - count + 1;
  const position = el('input', { type: 'number', inputMode: 'numeric', min: 1, max, required: true });
  openDialog(el('form', {
    onsubmit: (event) => {
      event.preventDefault();
      const rest = editor.items.filter((i) => !editor.picked.has(i.id));
      const next = rest[position.valueAsNumber - 1];
      moveItems(editor.picked, next ? editor.items.indexOf(next) : editor.items.length);
      dialog.close();
      view.querySelector('.row.picked')?.scrollIntoView({ block: 'center' });
    },
  },
  el('h2', {}, `Move ${plural(count, 'item')}`),
  el('label', {}, el('span', {}, `New position for the first one, 1 to ${max}`), position),
  el('div', { className: 'bar' }, closeButton(), el('button', { className: 'main' }, 'Move'))));
}

function removePicked() {
  const count = editor.picked.size;
  editor.items = editor.items.filter((i) => !editor.picked.has(i.id));
  editor.picked.clear();
  draw();
  toast(`${plural(count, 'item')} removed`);
}

function startDrag(event, index) {
  if (event.button) return;
  event.preventDefault();
  const order = view.querySelector('.order');
  const rows = [...order.querySelectorAll('.row')];
  const id = editor.items[index].id;
  const ids = editor.picked.has(id) ? new Set(editor.picked) : new Set([id]);
  rows.forEach((row, i) => row.classList.toggle('moving', ids.has(editor.items[i].id)));
  const line = el('div', { className: 'drop' });
  order.append(line);
  const badge = ids.size > 1 ? el('div', { className: 'count' }, plural(ids.size, 'item')) : null;
  if (badge) document.body.append(badge);
  const height = rows[0].offsetHeight;
  let { clientX: x, clientY: y } = event;
  let slot = index;
  let frame;
  const update = () => {
    // Scroll when near the top or bottom, faster towards the edge
    const edge = 90;
    const top = view.querySelector('.weave').offsetHeight;
    if (y < top + edge) scrollBy(0, -Math.min(24, (top + edge - y) / 4));
    else if (y > innerHeight - edge) scrollBy(0, Math.min(24, (y - innerHeight + edge) / 4));
    slot = Math.max(0, Math.min(rows.length, Math.round((y - order.getBoundingClientRect().top) / height)));
    line.style.top = `${slot * height}px`;
    if (badge) { badge.style.left = `${Math.max(8, x - 110)}px`; badge.style.top = `${Math.min(innerHeight, y) - 48}px`; }
    frame = requestAnimationFrame(update);
  };
  const move = (e) => { if (e.pointerId === event.pointerId) { x = e.clientX; y = e.clientY; } };
  const end = (e) => {
    if (e.type !== 'keydown' && e.pointerId !== event.pointerId) return;
    if (e.type === 'keydown' && e.key !== 'Escape') return;
    cancelAnimationFrame(frame);
    removeEventListener('pointermove', move);
    for (const type of ['pointerup', 'pointercancel', 'keydown']) removeEventListener(type, end);
    line.remove();
    badge?.remove();
    if (e.type === 'pointerup') moveItems(ids, slot);
    else rows.forEach((row) => row.classList.remove('moving'));
  };
  // On the window, since the handle itself can scroll out of view
  addEventListener('pointermove', move);
  for (const type of ['pointerup', 'pointercancel', 'keydown']) addEventListener(type, end);
  update();
}

function orderByAirDate() {
  // The same rule as the TV app: same-day items keep their order, and an undated one follows its show
  const previous = new Map();
  editor.items = editor.items
    .map((item) => {
      const aired = item.aired ?? previous.get(group(item)) ?? null;
      if (aired) previous.set(group(item), aired);
      return { item, aired };
    })
    .sort((a, b) => (a.aired === b.aired ? 0 : a.aired === null ? 1 : b.aired === null ? -1 : a.aired < b.aired ? -1 : 1))
    .map(({ item }) => item);
  draw();
  toast(isDirty() ? 'Ordered by air date. Save to keep it' : 'Already in air date order');
}

// ---- Adding ----

/** Add after the selection, or at the end, skipping anything already in the list */
function insert(items) {
  const existing = new Set(editor.items.map((i) => i.id));
  const fresh = items.filter((i) => !existing.has(i.id));
  const last = editor.items.findLastIndex((i) => editor.picked.has(i.id));
  editor.items.splice(last >= 0 ? last + 1 : editor.items.length, 0, ...fresh);
  editor.picked.clear();
  draw();
  const skipped = items.length - fresh.length;
  toast(`${plural(fresh.length, 'item')} added${skipped ? `, ${skipped} already in the list` : ''}`);
}

function addItems() {
  const results = el('ul', { className: 'results' });
  const term = el('input', { type: 'search', 'aria-label': 'Show or film', placeholder: 'Show or film' });
  let latest = 0;
  let timer;
  term.addEventListener('input', () => {
    clearTimeout(timer);
    timer = setTimeout(() => run(null, async () => {
      const request = ++latest;
      const found = await api('POST', 'search', { term: term.value });
      if (request !== latest) return;
      results.replaceChildren(...found.map((item) => el('li', {},
        el('button', {
          onclick: (event) => run(event.currentTarget, async () => {
            if (item.type === 'show') return chooseEpisodes(item);
            insert([item]);
            dialog.close();
          }),
        }, `${item.title}${item.year ? ` (${item.year})` : ''}`, el('span', { className: 'quiet' }, item.type === 'show' ? 'Show' : 'Film')))));
      if (!found.length && term.value.trim()) results.append(el('li', { className: 'quiet' }, 'Nothing in your library matches'));
    }), 250);
  });
  openDialog(
    el('h2', {}, editor.picked.size ? 'Add after the selected items' : 'Add to the end'),
    el('label', {}, term), results,
    el('div', { className: 'bar' }, closeButton()),
  );
  term.focus();
}

async function chooseEpisodes(show) {
  const episodes = await api('GET', `shows/${show.id}`);
  if (!episodes.length) throw new Error('This show has no episodes in your library');
  const options = () => episodes.map((e, i) => el('option', { value: i }, `${code(e)} ${e.title}`.trim()));
  const from = el('select', {}, ...options());
  const to = el('select', {}, ...options());
  const button = el('button', { className: 'main' });
  const update = () => {
    const count = to.value - from.value + 1;
    button.disabled = count < 1;
    button.textContent = count < 1 ? 'Ends before it starts' : `Add ${plural(count, 'episode')}`;
  };
  const setRange = (matches) => {
    const indexes = episodes.map((e, i) => (matches(e) ? i : -1)).filter((i) => i >= 0);
    from.value = indexes[0] ?? 0;
    to.value = indexes.at(-1) ?? episodes.length - 1;
    update();
  };
  from.addEventListener('change', update);
  to.addEventListener('change', update);
  const seasons = [...new Set(episodes.map((e) => e.season))].filter((s) => s !== null);
  openDialog(el('form', {
    onsubmit: (event) => {
      event.preventDefault();
      const chosen = episodes.slice(+from.value, +to.value + 1);
      // Specials can sit in the middle of a range, so only include them when asked for
      const special = episodes[from.value].season === 0 || episodes[to.value].season === 0;
      insert(special ? chosen : chosen.filter((e) => e.season !== 0));
      dialog.close();
    },
  },
  el('h2', {}, show.title),
  el('div', { className: 'seasons' },
    el('button', { type: 'button', onclick: () => setRange((e) => e.season !== 0) }, 'All'),
    ...seasons.map((s) => el('button', { type: 'button', onclick: () => setRange((e) => e.season === s) }, s === 0 ? 'Specials' : `S${pad(s)}`))),
  el('label', {}, el('span', {}, 'From'), from),
  el('label', {}, el('span', {}, 'To'), to),
  el('div', { className: 'bar' }, closeButton(), button)));
  setRange((e) => e.season !== 0);
}

// ---- Import & export ----

function importList() {
  const text = el('textarea', { spellcheck: false, placeholder: 'Buffy the Vampire Slayer | S04E01\nAngel | S01E01' });
  const file = el('input', { type: 'file', accept: '.txt,text/plain' });
  file.addEventListener('change', () => run(null, async () => { if (file.files[0]) text.value = await file.files[0].text(); }));
  const button = el('button', { className: 'main' }, 'Check list');
  openDialog(el('form', {
    onsubmit: (event) => {
      event.preventDefault();
      run(button, async () => {
        const result = await api('POST', 'match', { text: text.value });
        if (!result.items.length && !result.problems.length) throw new Error('Choose a file or paste a list first');
        reviewImport(result);
      });
    },
  },
  el('h2', {}, 'Import a list'),
  el('p', { className: 'quiet' }, 'One per line, in order. A line can also be a whole season (Angel | S01), a range (Angel | S01E01-E05) or a film with its year.'),
  el('label', {}, el('span', {}, 'Text file'), file),
  el('label', {}, el('span', {}, 'Or paste it'), text),
  el('div', { className: 'bar' }, closeButton(), button)));
}

function reviewImport({ items, problems }) {
  const replace = () => {
    editor.items = items;
    editor.picked.clear();
    draw();
    dialog.close();
    toast(`${plural(items.length, 'item')} imported. Save to keep them`);
  };
  openDialog(
    el('h2', {}, `${plural(items.length, 'item')} found`),
    ...(problems.length ? [
      el('p', { className: 'error' }, `${plural(problems.length, 'line')} will be left out:`),
      el('ul', { className: 'problems' }, ...problems.map((p) => el('li', {},
        `Line ${p.line}: ${p.text}`, el('br'), el('span', { className: 'quiet' }, p.reason)))),
    ] : []),
    el('div', { className: 'bar' }, closeButton(),
      ...(items.length ? [
        editor.items.length ? el('button', { onclick: () => { insert(items); dialog.close(); } }, 'Add to list') : null,
        el('button', { className: 'main', onclick: replace }, editor.items.length ? 'Replace list' : 'Import'),
      ].filter(Boolean) : [])),
  );
}

async function exportList(event) {
  await run(event.currentTarget, async () => {
    const { text } = await api('POST', 'export', { name: editor.name, items: editor.items });
    const area = el('textarea', { readOnly: true, value: text, 'aria-label': 'Exported list' });
    const url = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
    const name = `${editor.name.replace(/[^\p{L}\p{N} _-]/gu, '').trim() || 'watch order'}.txt`;
    openDialog(
      el('h2', {}, 'Export this list'),
      el('p', { className: 'quiet' }, 'Edit it anywhere, or give it to Claude to rearrange, then import it here.'),
      area,
      el('div', { className: 'bar' }, closeButton('Close'),
        el('button', {
          onclick: () => {
            // Works without HTTPS, unlike the newer clipboard API
            area.select();
            toast(document.execCommand('copy') ? 'Copied' : 'Select the text and copy it');
          },
        }, 'Copy'),
        el('button', { className: 'main', onclick: () => el('a', { href: url, download: name }).click() }, 'Download')),
    );
    dialog.addEventListener('close', () => URL.revokeObjectURL(url), { once: true });
  });
}

// ---- Navigation ----

function route() {
  if (!session) {
    showSignIn();
    return;
  }
  const id = location.hash.slice(1);
  if (editor && editor.id === id) return;
  if (isDirty()) {
    // The browser's back button was used, so go back to the list and ask
    history.pushState(null, '', `#${editor.id}`);
    leave();
    return;
  }
  if (isImageDirty() && id !== `images/${frameEditor.id}`) {
    history.pushState(null, '', `#images/${frameEditor.id}`);
    leaveImage();
    return;
  }
  editor = null;
  frameEditor = null;
  view.classList.remove('wide');
  view.replaceChildren(el('p', { className: 'quiet' }, 'Loading…'));
  const image = id.match(/^images\/([0-9a-f]{32})$/);
  const open = id === 'look' ? openLook() : id === 'images' ? openImages() : id === 'hidden' ? openHidden() : image ? openImage(image[1]) : /^[0-9a-f]{32}$/.test(id) ? openList(id) : showLists();
  run(null, () => open.catch((error) => {
    if (error.status !== 401) {
      view.replaceChildren(el('p', { className: 'error' }, error.message), el('button', { onclick: route }, 'Try again'));
    }
    throw error;
  }));
}

addEventListener('hashchange', route);
addEventListener('resize', () => { if (editor) drawWeave(); });
addEventListener('beforeunload', (event) => { if (isDirty() || isImageDirty()) event.preventDefault(); });
route();
