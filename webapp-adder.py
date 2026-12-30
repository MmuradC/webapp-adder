#!/usr/bin/env python3
"""webapp-adder - a small GTK4 front-end for firefoxpwa.

Paste a site URL, the tool finds the page's web app manifest, installs the
PWA with firefoxpwa, and optionally makes Firefox's titlebar auto-hide.

Replaces the manual incantation:

    firefoxpwa site install <manifest-url> --document-url <page-url> --name X

Requires: python-gobject, gtk4, firefoxpwa (with runtime installed).
"""

import json
import os
import re
import subprocess
import sys
import threading
from urllib.parse import urljoin, urlparse
from urllib.request import Request, urlopen

import gi

gi.require_version("Gtk", "4.0")
from gi.repository import GLib, Gtk  # noqa: E402

BASE = os.path.expanduser("~/.local/share/firefoxpwa")
CONFIG = os.path.join(BASE, "config.json")
RUNTIME = os.path.join(BASE, "runtime")

UA = "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0"

AUTOHIDE_CSS = """#titlebar{height:4px;overflow:hidden;transition:height .15s ease}
#titlebar:hover{height:34px}
"""
# Written by the Electron version (app/main.js); replaced when switching front ends.
ELECTRON_CSS = (
    "#titlebar, #TabsToolbar, #nav-bar, #toolbar-menubar, #PersonalToolbar "
    "{ display: none !important; }\n"
    "#browser, #appcontent { margin-top: 0 !important; }\n"
)
STYLESHEETS_PREF = "toolkit.legacyUserProfileCustomizations.stylesheets"


# --------------------------------------------------------------------------
# helpers
# --------------------------------------------------------------------------
def normalize(url: str):
    url = (url or "").strip()
    if not url:
        return None
    if "://" not in url:  # urlparse() reads "localhost:8080" as a scheme
        url = "http://" + url
    return url


def fetch(url: str, timeout: int = 12):
    """Return (body, final_url) after redirects."""
    req = Request(url, headers={"User-Agent": UA})
    with urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "replace"), resp.geturl()


def find_manifest(doc_url: str):
    """Return (doc_url, manifest_url, manifest_dict) from the page's <link>."""
    html, final_url = fetch(doc_url)
    tag = re.search(r"<link[^>]+rel=[\"']?manifest[^>]*>", html, re.I)
    if not tag:
        raise RuntimeError(
            "No <link rel=\"manifest\"> found. The site is not a web app, "
            "or the page needs JS to render."
        )
    href = re.search(
        r"""\shref\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'>]+))""", tag.group(0), re.I
    )
    if not href:
        raise RuntimeError("Manifest <link> has no href.")
    manifest_url = urljoin(final_url, href.group(1) or href.group(2) or href.group(3))
    # The document URL must share the manifest's origin (http -> https redirects).
    old, new = urlparse(doc_url), urlparse(final_url)
    if (old.scheme, old.netloc) != (new.scheme, new.netloc):
        if old.hostname == new.hostname:
            doc_url = old._replace(scheme=new.scheme, netloc=new.netloc).geturl()
        else:
            doc_url = final_url
    try:
        return doc_url, manifest_url, json.loads(fetch(manifest_url)[0])
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"Manifest at {manifest_url} is not JSON ({exc}).")


def firefoxpwa(*args, stdin=None):
    proc = subprocess.run(
        ["firefoxpwa", *args],
        capture_output=True,
        text=True,
        input=stdin,
        timeout=180,
    )
    return proc.returncode, (proc.stdout or "") + (proc.stderr or "")


def read_config():
    try:
        with open(CONFIG, encoding="utf-8") as fh:
            return json.load(fh)
    except (OSError, json.JSONDecodeError):
        return {"profiles": {}, "sites": {}}


def default_profile_dir():
    cfg = read_config()
    ulid = None
    for pid, prof in (cfg.get("profiles") or {}).items():
        if (prof.get("name") or "").lower() == "default":
            ulid = pid
            break
    ulid = ulid or "00000000000000000000000000"
    return os.path.join(BASE, "profiles", ulid)


def installed_apps():
    cfg = read_config()
    out = []
    for ulid, site in (cfg.get("sites") or {}).items():
        name = (
            (site.get("config") or {}).get("name")
            or (site.get("manifest") or {}).get("name")
            or ulid
        )
        url = (site.get("config") or {}).get("document_url") or ""
        out.append((ulid, name, url))
    return sorted(out, key=lambda row: row[1].lower())


def read_text(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except FileNotFoundError:
        return ""


def write_or_remove(path, text):
    if text.strip():
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text)
    elif os.path.exists(path):
        os.remove(path)


def apply_autohide(enabled: bool):
    """Add or remove only our own lines; keep other content in both files."""
    pdir = default_profile_dir()
    # user.js, not prefs.js: Firefox rewrites prefs.js on exit.
    user_js = os.path.join(pdir, "user.js")
    user_chrome = os.path.join(pdir, "chrome", "userChrome.css")

    css = read_text(user_chrome)
    for block in (AUTOHIDE_CSS, ELECTRON_CSS):
        css = css.replace(block, "")
    js = "".join(
        line
        for line in read_text(user_js).splitlines(keepends=True)
        if f'"{STYLESHEETS_PREF}"' not in line
    )

    if enabled:
        if js and not js.endswith("\n"):
            js += "\n"
        write_or_remove(user_js, f'{js}user_pref("{STYLESHEETS_PREF}",true);\n')
        write_or_remove(user_chrome, AUTOHIDE_CSS + css)
    else:
        # Someone else's userChrome.css still needs the pref.
        if not css.strip():
            write_or_remove(user_js, js)
        write_or_remove(user_chrome, css)


# --------------------------------------------------------------------------
# UI
# --------------------------------------------------------------------------
class Window(Gtk.ApplicationWindow):
    def __init__(self, app):
        super().__init__(application=app, title="Add Web App")
        self.set_default_size(620, 520)

        outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        for side in ("top", "bottom", "start", "end"):
            getattr(outer, f"set_margin_{side}")(18)
        self.set_child(outer)

        heading = Gtk.Label(label="Web app installer", xalign=0)
        heading.add_css_class("title-2")
        outer.append(heading)

        grid = Gtk.Grid(row_spacing=10, column_spacing=12)
        outer.append(grid)

        grid.attach(Gtk.Label(label="Site URL", xalign=0), 0, 0, 1, 1)
        self.url = Gtk.Entry(
            hexpand=True,
            placeholder_text="http://127.0.0.1:8080/",
        )
        self.url.connect("activate", lambda *_: self.on_install())
        grid.attach(self.url, 1, 0, 1, 1)

        grid.attach(Gtk.Label(label="Name", xalign=0), 0, 1, 1, 1)
        self.name = Gtk.Entry(
            hexpand=True, placeholder_text="(taken from the manifest)"
        )
        grid.attach(self.name, 1, 1, 1, 1)

        self.autohide = Gtk.CheckButton(
            label="Auto-hide the Firefox titlebar (userChrome.css)"
        )
        self.autohide.set_active(True)
        grid.attach(self.autohide, 1, 2, 1, 1)

        self.btn = Gtk.Button(label="Install web app")
        self.btn.add_css_class("suggested-action")
        self.btn.connect("clicked", lambda *_: self.on_install())
        grid.attach(self.btn, 1, 3, 1, 1)

        self.status = Gtk.Label(label="", xalign=0, wrap=True, selectable=True)
        self.status.add_css_class("dim-label")
        outer.append(self.status)

        outer.append(Gtk.Separator())
        header = Gtk.Label(label="Installed web apps", xalign=0)
        header.add_css_class("heading")
        outer.append(header)

        self.listbox = Gtk.ListBox(selection_mode=Gtk.SelectionMode.NONE)
        self.listbox.add_css_class("boxed-list")
        scroller = Gtk.ScrolledWindow(vexpand=True)
        scroller.set_child(self.listbox)
        outer.append(scroller)

        self.refresh()
        self.check_runtime()

    # -- runtime check -----------------------------------------------------
    def check_runtime(self):
        if not os.path.isdir(RUNTIME):
            self.set_status(
                "No Firefox runtime yet - run this once in a terminal:\n"
                "    firefoxpwa runtime install"
            )

    def set_status(self, text):
        self.status.set_text(text)

    # -- list --------------------------------------------------------------
    def refresh(self):
        child = self.listbox.get_first_child()
        while child is not None:
            nxt = child.get_next_sibling()
            self.listbox.remove(child)
            child = nxt

        apps = installed_apps()
        if not apps:
            row = Gtk.ListBoxRow(activatable=False, selectable=False)
            row.set_child(
                Gtk.Label(
                    label="Nothing installed yet.",
                    xalign=0,
                    margin_top=8,
                    margin_bottom=8,
                )
            )
            self.listbox.append(row)
            return

        for ulid, name, url in apps:
            row = Gtk.ListBoxRow(activatable=False, selectable=False)
            box = Gtk.Box(spacing=8, margin_top=6, margin_bottom=6)
            box.set_margin_start(6)
            box.set_margin_end(6)

            text = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, hexpand=True)
            title = Gtk.Label(label=name, xalign=0)
            title.add_css_class("heading")
            subtitle = Gtk.Label(label=url or ulid, xalign=0)
            subtitle.add_css_class("dim-label")
            subtitle.set_ellipsize(3)
            text.append(title)
            text.append(subtitle)
            box.append(text)

            launch = Gtk.Button(label="Launch")
            launch.connect(
                "clicked",
                lambda _b, u=ulid: self.run_async(
                    ("site", "launch", u),
                    f"Launched {u}.",
                ),
            )
            box.append(launch)

            remove = Gtk.Button(label="Remove")
            remove.add_css_class("destructive-action")
            remove.connect("clicked", lambda _b, u=ulid, n=name: self.remove(u, n))
            box.append(remove)

            row.set_child(box)
            self.listbox.append(row)


    # -- actions -----------------------------------------------------------
    def run_async(self, args, ok_message):
        def work():
            rc, out = firefoxpwa(*args)
            if rc != 0:
                GLib.idle_add(self.finish, f"Failed: {out.strip()[-400:]}", True)
            else:
                GLib.idle_add(self.finish, ok_message, True)

        GLib.idle_add(self.set_status, "Working…")
        threading.Thread(target=work, daemon=True).start()

    def remove(self, ulid, name):
        def work():
            rc, out = firefoxpwa("site", "uninstall", ulid, stdin="y\n")
            if rc != 0:
                GLib.idle_add(self.finish, f"Failed: {out.strip()[-400:]}", True)
            else:
                GLib.idle_add(self.finish, f"Removed “{name}”.", True)

        GLib.idle_add(self.set_status, f"Removing {name}…")
        threading.Thread(target=work, daemon=True).start()

    def finish(self, message, _=None):
        self.btn.set_sensitive(True)
        self.set_status(message)
        self.refresh()
        return False

    def on_install(self):
        url = normalize(self.url.get_text())
        if not url:
            self.set_status("Enter a URL first.")
            return
        if not os.path.isdir(RUNTIME):
            self.set_status(
                "No Firefox runtime installed.\n"
                "Run: firefoxpwa runtime install"
            )
            return

        name = self.name.get_text().strip()
        autohide = self.autohide.get_active()
        self.btn.set_sensitive(False)
        self.set_status(f"Looking for the manifest of {url}…")

        def work():
            try:
                doc_url, manifest_url, manifest = find_manifest(url)
            except Exception as exc:  # noqa: BLE001
                GLib.idle_add(self.finish, f"Could not read the page: {exc}")
                return

            app_name = (
                name
                or manifest.get("name")
                or manifest.get("short_name")
                or urlparse(doc_url).hostname
            )
            GLib.idle_add(self.set_status, f"Installing {app_name}…")
            rc, out = firefoxpwa(
                "site",
                "install",
                manifest_url,
                "--document-url",
                doc_url,
                "--name",
                app_name,
            )
            if rc != 0:
                GLib.idle_add(
                    self.finish, f"firefoxpwa failed: {out.strip()[-400:]}"
                )
                return

            try:
                apply_autohide(autohide)
            except Exception as exc:  # noqa: BLE001
                GLib.idle_add(
                    self.finish,
                    f"Installed “{app_name}”, but autohide failed: {exc}",
                )
                return

            suffix = " (+ titlebar autohide)" if autohide else ""
            GLib.idle_add(
                self.finish, f"Installed “{app_name}”{suffix}. Search it in rofi."
            )

        threading.Thread(target=work, daemon=True).start()


class App(Gtk.Application):
    def __init__(self):
        super().__init__(application_id="io.github.local.WebAppAdder")

    def do_activate(self):
        win = self.props.active_window
        if win is None:
            win = Window(self)
        win.present()


def main():
    if not any(a in sys.argv for a in ("-h", "--help")):
        pass
    return App().run(sys.argv)


if __name__ == "__main__":
    sys.exit(main())
