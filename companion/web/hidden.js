'use strict';

// Everything hidden on the TV, and the PIN for it. Only for administrators

async function openHidden() {
  const data = await api('GET', 'hidden/all');
  const list = el('ul', { className: 'hiddens' }, ...data.items.map((item) => {
    const button = el('button', { title: `Show ${item.name} again` }, 'Show again');
    const row = el('li', {},
      el('div', { className: 'grow' },
        el('strong', {}, item.name),
        el('div', { className: 'quiet' }, item.who.includes(null) ? 'Hidden for everyone' : `Hidden for ${item.who.join(', ')}`)),
      button);
    button.addEventListener('click', () => run(button, async () => {
      await api('POST', 'hidden/show-all', { id: item.id });
      row.remove();
      toast(`${item.name} is showing again. TVs can take a minute to catch up`);
    }));
    return row;
  }));
  view.replaceChildren(
    el('div', { className: 'bar' },
      el('button', { className: 'plain', title: 'Back', 'aria-label': 'Back', onclick: () => { location.hash = ''; } }, icon('back')),
      el('h1', {}, 'Hidden')),
    el('div', { className: 'bar' },
      el('p', { className: 'quiet grow' }, data.pin
        ? 'The TV asks for the PIN to hide something for everyone, or to see what’s hidden.'
        : 'Set a PIN to hide things for everyone, and to see what’s hidden on the TV.'),
      el('button', { className: data.pin ? '' : 'main', onclick: () => changePin(data.pin) }, data.pin ? 'Change PIN' : 'Set PIN')),
    data.items.length ? list : el('p', { className: 'quiet' }, 'Nothing is hidden. On the TV, hold select on a film or show to hide it.'),
  );
}

/** With arrows, since most TV remotes don't have numbers */
function changePin(replace) {
  const keys = { ArrowUp: 'U', ArrowRight: 'R', ArrowDown: 'D', ArrowLeft: 'L' };
  let pin = '';
  const dots = el('div', { className: 'pin', role: 'status' });
  const save = el('button', { className: 'main' }, 'Save PIN');
  const change = (value) => {
    pin = value.slice(0, 12);
    dots.textContent = pin ? '●'.repeat(pin.length) : 'At least 4 presses';
    dots.setAttribute('aria-label', plural(pin.length, 'press').replace('presss', 'presses'));
    save.disabled = pin.length < 4;
  };
  const arrow = (letter, symbol, name) => el('button', { type: 'button', title: name, 'aria-label': name, onclick: () => change(pin + letter) }, symbol);
  change('');
  openDialog(el('form', {
    onkeydown: (event) => {
      const key = keys[event.key] ?? (/^[0-9]$/.test(event.key) ? event.key : null);
      if (key) change(pin + key);
      else if (event.key === 'Backspace') change(pin.slice(0, -1));
      else return;
      event.preventDefault();
    },
    onsubmit: (event) => {
      event.preventDefault();
      run(save, async () => {
        await api('PUT', 'hidden/pin', { pin, replace });
        dialog.close();
        toast('PIN saved');
        await openHidden();
      });
    },
  },
  el('h2', {}, replace ? 'Change PIN' : 'Set PIN'),
  el('p', { className: 'quiet' }, 'Use the arrows, like on the remote. With a keyboard you can use numbers too, if your remote has them.'),
  dots,
  el('div', { className: 'arrows' }, arrow('L', '←', 'Left'), arrow('U', '↑', 'Up'), arrow('D', '↓', 'Down'), arrow('R', '→', 'Right')),
  el('div', { className: 'bar' }, el('button', { type: 'button', onclick: () => change('') }, 'Clear'), closeButton(), save)));
}
