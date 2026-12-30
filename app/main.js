'use strict';
// Web Apps - Material 3 front-end for firefoxpwa.
const { app, BrowserWindow, ipcMain, Menu } = require('electron');
const { execFile } = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');

const HOME = os.homedir();
const PWA = path.join(HOME, '.local/share/firefoxpwa');
const CONFIG = path.join(PWA, 'config.json');
const RUNTIME = path.join(PWA, 'runtime');
const UA = 'Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0';
const AUTOHIDE_CSS =
  '#titlebar, #TabsToolbar, #nav-bar, #toolbar-menubar, #PersonalToolbar ' +
  '{ display: none !important; }\n' +
  '#browser, #appcontent { margin-top: 0 !important; }\n';
// Written by the GTK version (webapp-adder.py); replaced when switching front ends.
const GTK_CSS =
  '#titlebar{height:4px;overflow:hidden;transition:height .15s ease}\n' +
  '#titlebar:hover{height:34px}\n';
const STYLESHEETS_PREF = 'toolkit.legacyUserProfileCustomizations.stylesheets';

app.commandLine.appendSwitch('ozone-platform-hint', 'auto');

function readConfig() {
  try {
    return JSON.parse(fs.readFileSync(CONFIG, 'utf8'));
  } catch {
    return { profiles: {}, sites: {} };
  }
}

function profileDir() {
  const cfg = readConfig();
  const profiles = cfg.profiles || {};
  const ulid = Object.keys(profiles).find(
    (k) => (profiles[k].name || '').toLowerCase() === 'default'
  );
  return path.join(PWA, 'profiles', ulid || '00000000000000000000000000');
}

function run(args, { input, timeout = 180000 } = {}) {
  return new Promise((resolve) => {
    const child = execFile(
      'firefoxpwa',
      args,
      { timeout, maxBuffer: 4 * 1024 * 1024 },
      (err, stdout, stderr) => {
        resolve({ ok: !err, out: `${stdout || ''}${stderr || ''}`.trim() });
      }
    );
    if (input) {
      try {
        child.stdin.end(input);
      } catch {
        /* stdin already closed */
      }
    }
  });
}

function normalize(raw) {
  let u = String(raw || '').trim();
  if (!u) return null;
  if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(u)) u = `http://${u}`;
  try {
    const parsed = new URL(u);
    if (!/^https?:$/.test(parsed.protocol)) return null;
    return parsed.href;
  } catch {
    return null;
  }
}

async function get(url, asJson) {
  const res = await fetch(url, { headers: { 'User-Agent': UA }, redirect: 'follow' });
  if (!res.ok) throw new Error(`HTTP ${res.status} from ${url}`);
  return { body: await (asJson ? res.json() : res.text()), url: res.url || url };
}

async function preview(rawUrl) {
  let url = normalize(rawUrl);
  if (!url) throw new Error('That does not look like a URL.');

  const page = await get(url, false);
  const html = page.body;
  const tag = html.match(/<link[^>]+rel=["']?manifest["']?[^>]*>/i);
  let manifestUrl = null;
  let manifest = {};

  if (tag) {
    const href = tag[0].match(/\shref\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'>]+))/i);
    if (href) {
      manifestUrl = new URL(href[1] || href[2] || href[3], page.url).href;
      try {
        manifest = (await get(manifestUrl, true)).body || {};
      } catch {
        manifestUrl = null;
      }
    }
  }

  // The document URL must share the manifest's origin, so follow redirects such as
  // http -> https. Without a manifest, leave the site alone unless the host matches:
  // the redirect may just be an external login page.
  const requested = new URL(url);
  const final = new URL(page.url);
  if (final.origin !== requested.origin) {
    if (final.hostname === requested.hostname) {
      final.pathname = requested.pathname;
      final.search = requested.search;
      final.hash = requested.hash;
      url = final.href;
    } else if (manifestUrl) {
      url = final.href;
    }
  }

  const title = html.match(/<title[^>]*>([^<]*)<\/title>/i);
  const icons = Array.isArray(manifest.icons) ? manifest.icons : [];
  const iconSrc = icons.length ? icons[icons.length - 1].src : null;
  const host = new URL(url).hostname;

  return {
    url,
    manifestUrl,
    installable: Boolean(manifestUrl && (manifest.name || manifest.short_name)),
    name: manifest.name || manifest.short_name || (title && title[1].trim()) || host,
    description: manifest.description || '',
    icon: iconSrc ? new URL(iconSrc, manifestUrl || url).href : null,
  };
}

// A data: URL keeps working after install, so firefoxpwa can re-read it on update.
function manifestDataUrl(manifest) {
  const body = Buffer.from(JSON.stringify(manifest)).toString('base64');
  return `data:application/manifest+json;base64,${body}`;
}

function readText(file) {
  try {
    return fs.readFileSync(file, 'utf8');
  } catch (err) {
    if (err.code === 'ENOENT') return '';
    throw err;
  }
}

function writeOrRemove(file, text) {
  if (text.trim()) {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, text);
  } else {
    fs.rmSync(file, { force: true });
  }
}

// Adds or removes only our own lines; other user.js / userChrome.css content is kept.
function applyAutohide(enabled) {
  const dir = profileDir();
  const userJs = path.join(dir, 'user.js');
  const userChrome = path.join(dir, 'chrome', 'userChrome.css');

  const css = readText(userChrome).replace(AUTOHIDE_CSS, '').replace(GTK_CSS, '');
  const js = readText(userJs)
    .split('\n')
    .filter((line) => !line.includes(`"${STYLESHEETS_PREF}"`))
    .join('\n');

  if (enabled) {
    const gap = js && !js.endsWith('\n') ? '\n' : '';
    writeOrRemove(userJs, `${js}${gap}user_pref("${STYLESHEETS_PREF}",true);\n`);
    writeOrRemove(userChrome, AUTOHIDE_CSS + css);
  } else {
    // Someone else's userChrome.css still needs the pref.
    if (!css.trim()) writeOrRemove(userJs, js);
    writeOrRemove(userChrome, css);
  }
}

async function install({ url: rawUrl, manifestUrl, name, autohide }) {
  const url = normalize(rawUrl);
  if (!url) return { ok: false, message: 'That does not look like a URL.' };
  let manifest = manifestUrl;

  if (!manifest) {
    const host = new URL(url).hostname;
    const generated = {
      name: name || host,
      short_name: name || host,
      start_url: url,
      scope: url,
      display: 'standalone',
      background_color: '#ffffff',
      theme_color: '#ffffff',
    };
    manifest = manifestDataUrl(generated);
  }

  const args = ['site', 'install', manifest, '--document-url', url];
  if (name) args.push('--name', name);
  const result = await run(args);
  if (!result.ok) return { ok: false, message: result.out || 'firefoxpwa failed.' };

  try {
    applyAutohide(autohide);
  } catch (err) {
    return { ok: true, message: `Installed, but the titlebar setting failed: ${err.message}` };
  }

  const id = (result.out.match(/Web app installed:\s*(\w+)/) || [])[1] || '';
  return { ok: true, id, message: 'Installed. Search it in your launcher.' };
}

function listApps() {
  const cfg = readConfig();
  return Object.entries(cfg.sites || {})
    .map(([ulid, site]) => {
      const conf = site.config || {};
      const man = site.manifest || {};
      const icons = Array.isArray(man.icons) ? man.icons : [];
      return {
        id: ulid,
        name: conf.name || man.name || ulid,
        url: conf.document_url || '',
        icon: icons.length ? icons[icons.length - 1].src : null,
      };
    })
    .sort((a, b) => a.name.localeCompare(b.name));
}

ipcMain.handle('state', () => ({
  runtime: fs.existsSync(RUNTIME),
  apps: listApps(),
  profile: profileDir(),
}));
ipcMain.handle('preview', async (_e, url) => {
  try {
    return { ok: true, data: await preview(url) };
  } catch (err) {
    return { ok: false, message: err.message };
  }
});
ipcMain.handle('install', async (_e, payload) => {
  try {
    return await install(payload);
  } catch (err) {
    return { ok: false, message: err.message };
  }
});
ipcMain.handle('remove', async (_e, id) => {
  const res = await run(['site', 'uninstall', id], { input: 'y\n' });
  return { ok: res.ok, message: res.ok ? 'Removed.' : res.out };
});
ipcMain.handle('launch', async (_e, id) => {
  const res = await run(['site', 'launch', id], { timeout: 0 });
  return { ok: res.ok, message: res.ok ? '' : res.out || 'firefoxpwa failed.' };
});

function createWindow() {
  const win = new BrowserWindow({
    width: 880,
    height: 760,
    minWidth: 620,
    minHeight: 520,
    frame: false,
    backgroundColor: '#141218',
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
    },
  });
  Menu.setApplicationMenu(null);
  win.loadFile(path.join(__dirname, 'index.html'));
  win.once('ready-to-show', () => win.show());
  if (process.env.WA_EVAL) {
    win.webContents.once('did-finish-load', () => {
      setTimeout(async () => {
        try {
          const code = fs.readFileSync(process.env.WA_EVAL, 'utf8');
          const out = await win.webContents.executeJavaScript(code);
          console.log('EVAL-RESULT:', out);
        } catch (err) {
          console.log('EVAL-ERROR:', err.message);
        }
      }, 2000);
    });
  }
  if (process.env.WA_DEBUG) {
    win.webContents.on('console-message', (...args) => {
      const detail = args
        .map((a) => (typeof a === 'string' ? a : (a && a.message) || ''))
        .filter(Boolean)
        .join(' | ');
      if (detail) console.log('RENDERER-CONSOLE:', detail.slice(0, 300));
    });
    win.webContents.on('preload-error', (_e, p, err) =>
      console.log('PRELOAD-ERROR:', p, err.message)
    );
    win.webContents.on('did-fail-load', (_e, code, desc, url) =>
      console.log('FAIL-LOAD:', code, desc, url)
    );
    win.webContents.once('did-finish-load', () => {
      setTimeout(async () => {
        const text = await win.webContents.executeJavaScript(
          'document.body.innerText'
        );
        console.log('--- DOM TEXT ---\n' + text + '\n--- END ---');
        const probe = await win.webContents.executeJavaScript(`(async () => {
          const out = { api: typeof window.api, refresh: typeof refresh };
          if (!window.api) return out;
          try {
            const s = await window.api.state();
            out.runtime = s.runtime;
            out.apps = (s.apps || []).length;
          } catch (e) {
            out.stateError = String(e && e.message);
          }
          const list = document.getElementById('list');
          out.listChildren = list ? list.children.length : -1;
          out.listHtml = list ? list.innerHTML.slice(0, 160) : '';
          out.count = document.getElementById('count').textContent;
          if (typeof refresh === 'function') {
            try {
              await refresh();
              out.afterRefresh = list.children.length;
              out.afterHtml = list.innerHTML.slice(0, 160);
            } catch (e) {
              out.refreshError = String(e && e.message);
            }
          }
          return out;
        })()`);
        console.log('--- PROBE ---', JSON.stringify(probe));
      }, 1500);
    });
  }
  ipcMain.on('window:close', () => win.close());
}

app.whenReady().then(createWindow);
app.on('window-all-closed', () => app.quit());
