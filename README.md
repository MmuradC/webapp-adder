# webapp-adder

Install any website as a desktop app on Linux with
[firefoxpwa](https://github.com/filips123/PWAsForFirefox).

Paste a site URL; the tool reads the page's web app manifest, installs the app with
`firefoxpwa` and can hide Firefox's titlebar inside the installed app.

The repository has two front ends for the same job:

| | `webapp-adder.py` | `app/` |
| --- | --- | --- |
| Toolkit | GTK4 / PyGObject, one Python file | Electron, Material 3 UI |
| Dependencies | Python 3, `python-gobject`, `gtk4` | Node.js, Electron |
| Manifest preview (name, description, icon) | no | yes |
| Site without a manifest | error | manifest is generated |
| Titlebar | auto-hide: 4 px strip that expands on hover | hidden completely |
| Installed apps list | Launch, Remove | Launch, Remove |

## Requirements

- Linux
- `firefoxpwa` with its browser runtime installed:

  ```bash
  firefoxpwa runtime install
  ```

- For `webapp-adder.py`: Python 3 with `python-gobject` and GTK 4
- For `app/`: Node.js and Electron

## Usage

GTK 4 version:

```bash
python3 webapp-adder.py
```

Electron version:

```bash
cd app
electron .
```

Enter the site URL. When the name field is left empty the name from the manifest (or
the site's hostname) is used. The installed app appears in your launcher under
firefoxpwa's name.

## Android

`android/` is a separate Android app for the same job. It does not use `firefoxpwa`: sites
open in the system WebView, each with its own home screen icon and recents entry.

```bash
cd android
./gradlew assembleDebug
```

Needs JDK 17 and the Android SDK (platform 36); runs on Android 8.0 and later. Web push,
camera, microphone and location are not supported, and some sign-in pages (Google, for
example) refuse to run in a WebView. All web apps share one set of cookies.

## How it works

- The page is fetched and its `<link rel="manifest">` is located.
- `firefoxpwa site install <manifest-url> --document-url <url> --name <name>` installs it.
  The Electron version can generate a manifest for sites that do not have one.
- With the titlebar option enabled, `user.js` and `userChrome.css` are written to the
  default firefoxpwa profile (`~/.local/share/firefoxpwa/profiles/…`). Turning the option
  off removes them. Only the tool's own lines are touched; other content in those files
  is kept.
- Installed apps are read from `~/.local/share/firefoxpwa/config.json`.

## Limits

- Needs `firefoxpwa`; it does not create desktop entries itself.
- The titlebar change applies to the default firefoxpwa profile, so it affects all web
  apps installed there.
- A manifest is required for the GTK 4 version; sites that need JavaScript to render
  their `<link rel="manifest">` may not be detected.

## Support

<p align="center">
  <a href="https://kreosus.com/sn1per10n">
    <img src="https://img.shields.io/badge/Support%20on%20Kreosus-MmuradC-e61a58?logo=kreosus&amp;logoColor=white" alt="Support on Kreosus">
  </a>
</p>

You can support the project on [Kreosus](https://kreosus.com/sn1per10n).

## License

MIT, see [LICENSE](LICENSE).
