const $ = (id) => document.getElementById(id);
const wa = window.api;  // 'api' is taken by contextBridge
let state = { runtime: false, apps: [] };
let previewJob = null;  // { url, promise } for the URL being previewed
let autoName = '';      // name filled in from a preview, not typed by the user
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
      snack(`Opening ${app.name}…`);
      const res = await wa.launch(app.id);
      if (!res.ok) snack(res.message || `Could not open ${app.name}.`, true);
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
  previewJob = null;
  $('preview').className = 'preview';
}

// Resolves to the preview of the URL currently in the field, or null if it failed.
// Repeated calls for the same URL share one request.
function runPreview() {
  const url = $('url').value.trim();
  if (previewJob && previewJob.url === url) return previewJob.promise;
  resetPreview();
  // Drop a name we filled in for the previous URL, but keep one the user typed.
  if (autoName && $('name').value === autoName) $('name').value = '';
  autoName = '';
  if (!url) return Promise.resolve(null);
  const job = { url };
  previewJob = job;
  job.promise = loadPreview(job);
  return job.promise;
}

async function loadPreview(job) {
  const res = await wa.preview(job.url);
  if (previewJob !== job) return res.ok ? res.data : null;  // a newer URL took over
  if (!res.ok) {
    previewJob = null;
    snack(res.message, true);
    return null;
  }
  showPreview(res.data);
  return res.data;
}

function showPreview(data) {
  $('p-name').textContent = data.name;
  $('p-url').textContent = data.url;
  const chip = $('p-chip');
  chip.textContent = data.installable ? 'manifest found' : 'no manifest · generated';
  chip.className = data.installable ? 'chip' : 'chip warn';
  const img = $('p-icon');
  if (data.icon) {
    img.src = data.icon;
    img.style.display = '';
  } else {
    img.removeAttribute('src');
    img.style.display = 'none';
  }
  $('preview').className = 'preview on';
  if (!$('name').value.trim() && data.name) {
    $('name').value = data.name;
    autoName = data.name;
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
  clearTimeout(previewTimer);
  const data = await runPreview();
  const res = await wa.install({
    url: data ? data.url : url,
    manifestUrl: data ? data.manifestUrl : null,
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
