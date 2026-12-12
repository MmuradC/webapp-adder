const $ = (id) => document.getElementById(id);
const wa = window.api;  // 'api' is taken by contextBridge
let state = { runtime: false, apps: [] };
let previewData = null;
let snackTimer = null;
let previewTimer = null;

function snack(message, isError) {
  const bar = $('snackbar');
  bar.textContent = message;
  bar.className = isError ? 'on error' : 'on';
  clearTimeout(snackTimer);
  snackTimer = setTimeout(() => { bar.className = ''; }, 4200);
}

function ripple(event) {
  const el = event.currentTarget;
  if (!(el instanceof HTMLElement)) return;
  const rect = el.getBoundingClientRect();
  const size = Math.max(rect.width, rect.height);
  const span = document.createElement('span');
  span.className = 'ripple';
  span.style.width = span.style.height = `${size}px`;
  span.style.left = `${event.clientX - rect.left - size / 2}px`;
  span.style.top = `${event.clientY - rect.top - size / 2}px`;
  el.appendChild(span);
  setTimeout(() => span.remove(), 520);
}

document.addEventListener('pointerdown', (event) => {
  const el = event.target.closest('.filled, .icon-btn, .text-btn');
  if (el) ripple({ currentTarget: el, clientX: event.clientX, clientY: event.clientY });
});

function iconButton(title, path, handler, danger) {
  const btn = document.createElement('button');
  btn.className = 'icon-btn';
  btn.title = title;
  btn.innerHTML = `<svg viewBox="0 0 24 24"><path d="${path}"/></svg>`;
  if (danger) btn.style.color = 'var(--error)';
  btn.addEventListener('click', handler);
  return btn;
}

const ICONS = {
  open: 'M19 19H5V5h7V3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z',
  remove: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z',
};

function renderList() {
  const list = $('list');
  list.textContent = '';
  const apps = state.apps || [];
  $('count').textContent = apps.length ? String(apps.length) : '';

  if (!apps.length) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    empty.textContent = 'No web apps yet. Paste a URL above and press Install.';
    list.appendChild(empty);
    return;
  }

  for (const app of apps) {
    const row = document.createElement('div');
    row.className = 'item';

    if (app.icon) {
      const img = document.createElement('img');
      img.src = app.icon;
      img.alt = '';
      img.onerror = () => img.replaceWith(fallbackIcon(app.name));
      row.appendChild(img);
    } else {
      row.appendChild(fallbackIcon(app.name));
    }

    const meta = document.createElement('div');
    meta.className = 'meta';
    meta.innerHTML = `<div class="title"></div><div class="sub"></div>`;
    meta.querySelector('.title').textContent = app.name;
    meta.querySelector('.sub').textContent = app.url;
    row.appendChild(meta);

    const actions = document.createElement('div');
    actions.className = 'actions';
    actions.appendChild(iconButton('Open', ICONS.open, async () => {
      await wa.launch(app.id);
      snack(`Opening ${app.name}…`);
    }));
    actions.appendChild(iconButton('Remove', ICONS.remove, async () => {
      const res = await wa.remove(app.id);
      if (res.ok) {
        snack(`Removed ${app.name}.`);
        await refresh();
      } else {
        snack(res.message || 'Could not remove.', true);
      }
    }, true));
    row.appendChild(actions);
    list.appendChild(row);
  }
}

function fallbackIcon(name) {
  const div = document.createElement('div');
  div.className = 'fallback';
  div.textContent = (name || '?').slice(0, 1).toUpperCase();
  return div;
}

async function refresh() {
  state = await wa.state();
  $('banner').className = state.runtime ? 'banner' : 'banner on';
  renderList();
}

function resetPreview() {
  previewData = null;
  $('preview').className = 'preview';
}

async function runPreview() {
  const url = $('url').value.trim();
  resetPreview();
  if (!url) return;
  const res = await wa.preview(url);
  if (!res.ok) {
    snack(res.message, true);
    return;
  }
  previewData = res.data;
  $('p-name').textContent = previewData.name;
  $('p-url').textContent = previewData.url;
  const chip = $('p-chip');
  chip.textContent = previewData.installable ? 'manifest found' : 'no manifest · generated';
  chip.className = previewData.installable ? 'chip' : 'chip warn';
  const img = $('p-icon');
  if (previewData.icon) {
    img.src = previewData.icon;
    img.style.display = '';
  } else {
    img.removeAttribute('src');
    img.style.display = 'none';
  }
  $('preview').className = 'preview on';
  if (!$('name').value.trim() && previewData.name) {
    $('name').value = previewData.name;
  }
}

$('url').addEventListener('input', () => {
  clearTimeout(previewTimer);
  previewTimer = setTimeout(runPreview, 650);
});
$('url').addEventListener('keydown', (e) => {
  if (e.key === 'Enter') { clearTimeout(previewTimer); runPreview(); }
});

$('install').addEventListener('click', async () => {
  const button = $('install');
  const url = $('url').value.trim();
  if (!url) { snack('Enter a URL first.', true); return; }
  button.disabled = true;
  button.textContent = 'Installing…';
  const res = await wa.install({
    url: previewData ? previewData.url : url,
    manifestUrl: previewData ? previewData.manifestUrl : null,
    name: $('name').value.trim(),
    autohide: $('autohide').checked,
  });
  button.disabled = false;
  button.textContent = 'Install';
  if (res.ok) {
    snack(res.message);
    $('url').value = '';
    $('name').value = '';
    resetPreview();
    await refresh();
  } else {
    snack(res.message || 'Install failed.', true);
  }
});

$('close').addEventListener('click', () => wa.close());
$('theme').addEventListener('click', () => {
  const light = document.documentElement.classList.toggle('light');
  localStorage.setItem('theme', light ? 'light' : 'dark');
});
if (localStorage.getItem('theme') === 'light') document.documentElement.classList.add('light');

refresh().catch((err) => snack(`Could not read state: ${err.message}`, true));
