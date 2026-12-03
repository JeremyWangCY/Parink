<p align="center">
  <img src="./docs/readme/hero-en.svg" width="100%" alt="Parink — a local-first interactive fiction and roleplay client">
</p>

<p align="center">
  <strong>English</strong> · <a href="./README.md">简体中文</a>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <img src="https://img.shields.io/badge/desktop-Windows%20x64-2d6a4f" alt="Windows x64">
  <img src="https://img.shields.io/badge/mobile-Android%20arm64-b89a63" alt="Android arm64">
  <img src="https://img.shields.io/badge/core-Rust-24201a" alt="Rust core">
  <img src="https://img.shields.io/badge/license-MIT-5c5347" alt="MIT">
</p>

A **Rust domain core (`core/`) + Tauri 2 / React client (`desktop/`)**, with native character-card, world-book, and preset support. Your data stays on your own machine. **Windows desktop** and **Android (experimental / Beta)** are released; macOS / Linux are planned.

<p align="center">
  <img src="./docs/readme/section-01-en.svg" width="100%" alt="01 · Download">
</p>

| Platform | Artifact | Requirement |
|---|---|---|
| Windows x64 | `Parink_<version>_x64-setup.exe` (NSIS installer) | Windows 10+; WebView2 Runtime (bundled on Windows 11, the installer prompts when missing on Windows 10) |
| Android | `Parink_<version>_arm64.apk` (v2 + v3 signed) | Android 7.0+ (API 24), arm64-v8a only |

Installers, SHA-256 digests, and signing fingerprints are on [Releases](https://github.com/JeremyWangCY/Parink/releases/latest). If you only want to run the app, skip the source sections below.

<p align="center">
  <img src="./docs/readme/section-02-en.svg" width="100%" alt="02 · Interface">
</p>

<p align="center">
  <img src="./docs/readme/shot-light.png" width="49%" alt="Parink light theme: left navigation (chats, character cards, workbench, world books), floor rendering and candidate actions in the middle, MVU variable panel on the right">
  <img src="./docs/readme/shot-dark.png" width="49%" alt="Parink dark theme: the same interface with the character card list and variable panel">
</p>

Chats, character cards, workbench, and world books sit in the left navigation; the middle renders floors and candidate actions; the right panel edits MVU variables per field or falls back to raw JSON.

<p align="center">
  <img src="./docs/readme/section-03-en.svg" width="100%" alt="03 · Capabilities">
</p>

- **Character cards & world books**: V1 / V2 / CCv3 cards, on-demand world-book triggering, preset management, MVU variables, EJS templates, regex scripts, and HTML interactive panels.
- **Agent workbench**: a separate workbench for analysing and reworking cards, world books, presets, and record tables.
- **Multi-stage generation & memory**: OpenAI / Claude / Gemini streaming and tool calls, SQLite record tables, story summaries, and multi-floor backtracking / branching.
- **Extensions & export**: built-in dice checks, illustration generation and management, single-file plugins, novel / transcript EPUB (with inline illustrations and default image compression), TXT export, and cross-device backup.

<p align="center">
  <img src="./docs/readme/section-04-en.svg" width="100%" alt="04 · Compatibility">
</p>

Whether material from elsewhere works as-is:

| Input | Supported | Notes |
|---|---|---|
| Character card V1 (PNG / JSON) | Yes | Original JSON preserved, no lossy rewrite |
| Character card V2 / CCv3 | Yes | Field projection, unknown keys kept |
| SillyTavern world-book JSON | Yes | All three shapes import — array, `{ "entries": [] }`, `{ "entries": { "0": {…} } }`; export writes ST format back |
| SillyTavern completion preset (JSON) | Yes | Reads `prompt_order`, prompt entries, and sampling parameters; raw JSON stays editable |
| Regex scripts embedded in a card (ST `extensions.regex_scripts`) | Yes | Reads ST field names directly (`findRegex` / `replaceString` / `placement` / `markdownOnly`…); scripts that only live in SillyTavern global settings must be moved by hand |

<p align="center">
  <img src="./docs/readme/section-05-en.svg" width="100%" alt="05 · Run from source">
</p>

Requires Node.js, Rust, and the Tauri 2 platform dependencies.

```powershell
cd desktop
npm ci
npm run tauri dev
```

```bash
npm run check --prefix desktop            # version consistency + tsc + vitest
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

---

<details>
<summary><strong>Layout and documentation</strong></summary>

| Path | Contents |
|---|---|
| `core/` | Cross-platform Rust domain core: card / world-book / preset parsing, macro and EJS engines, MVU state machine, regex engine, SQLite record tables and summaries, storage and transactions, multi-model clients, dice, illustrations, novel export, and backup |
| `desktop/` | Tauri 2 + React + TypeScript client (desktop and Android): chat and floor rendering, the standalone workbench, card studio, and world-book / preset / plugin / model / memory / illustration / dice management |
| `docs/` | Index at [docs/README.md](docs/README.md) — architecture, plugin development, sandbox boundaries, the web bridge, UIA debugging, and CI |

Development vocabulary (floors, swipes, MVU, record tables) is in [GLOSSARY.md](GLOSSARY.md). Read [docs/architecture/desktop-first.md](docs/architecture/desktop-first.md) before changing code — it explains why `gorp` still appears in the source.

Build flows live in [.github/workflows/desktop.yml](.github/workflows/desktop.yml), [.github/workflows/android.yml](.github/workflows/android.yml), and [docs/ci.md](docs/ci.md); Android release details are in [docs/release-android.md](docs/release-android.md).

</details>

<details>
<summary><strong>Upgrades and identifier migration</strong></summary>

The app identifier changed from `dev.gorp.desktop` to `dev.parink.app`:

- **Windows**: the first launch migrates the data directory and system keychain; the old directory stays in place so you can roll back.
- **Android**: the package-name change makes this a fresh install — export a backup from the old version first.

See [docs/identifier-migration.md](docs/identifier-migration.md). The version-by-version index is [CHANGELOG.md](CHANGELOG.md).

</details>

---

Released under the [MIT License](LICENSE).
