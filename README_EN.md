# Parink

English | [简体中文](README.md)

A **local-first** interactive fiction and roleplay client built on a **Rust domain core (`core/`) + Tauri 2 / React frontend (`desktop/`)**: character cards, worldbooks and presets are first-class, and your data stays on your own machine. **Windows** (desktop) and **Android** (experimental / beta) are released; **macOS / Linux** are on the roadmap.

## Download

| Platform | Artifact | Requirements |
|---|---|---|
| Windows x64 | `Parink_<version>_x64-setup.exe` (NSIS installer) | Windows 10+; WebView2 Runtime (bundled with Windows 11, the installer prompts on Windows 10 if missing) |
| Android | `Parink_<version>_arm64.apk` (v2 + v3 signed) | Android 7.0+ (API 24), arm64-v8a only |

Installers, SHA-256 sums and signing fingerprints are on [Releases](https://github.com/JeremyWangCY/Parink/releases/latest). macOS / Linux builds are not published yet; on those platforms you have to run from source (see "Run From Source" below).

If you only want the app, skip the source section and grab the package for your platform from Releases.

## Key Features

- **Cards & Worldbooks**: Native V1 / V2 / CCv3 character cards, keyword-triggered worldbooks, preset management, MVU variables, EJS templates, regex scripts, and interactive HTML panels
- **Agent Workbench**: Dedicated workbench to inspect, audit, and transform character cards, worldbooks, presets, and memory sheets
- **Multi-Stage Generation & Memory**: Streaming & tool-calling across OpenAI / Claude / Gemini, SQLite structured sheets, story chronicles, and floor rollback/branching
- **Extensions & Export**: Built-in dice checks, illustration generation & gallery, single-file plugins, Pure Novel / Play Log EPUB (with inline illustrations and default image compression) & TXT export, and cross-device backup

### Compatibility Matrix (can I bring my existing assets?)

| Input | Supported | Notes |
|---|---|---|
| Character card V1 (PNG / JSON) | Yes | Raw JSON preserved, no lossy rewrite |
| Character card V2 | Yes | Field projection without dropping unknown keys |
| Character card CCv3 | Yes | Same as V2 |
| SillyTavern worldbook JSON | Yes | Arrays, `{ "entries": [] }` and `{ "entries": { "0": {…} } }` all import; export writes the ST shape back |
| SillyTavern chat-completion preset (JSON) | Yes | Reads `prompt_order`, prompt entries and sampling parameters; the raw JSON stays editable |
| Regex scripts embedded in a card (ST's `extensions.regex_scripts`) | Yes | ST field names are read directly (`findRegex` / `replaceString` / `placement` / `markdownOnly`…); scripts kept only in SillyTavern's global settings have to be moved by hand |

## Repository Layout

| Directory | Description |
|---|---|
| `core/` | Cross-platform Rust core: card/worldbook/preset parsing, macros & EJS engine, MVU state machine, regex engine, SQLite sheets & chronicles, storage, LLM clients, dice, illustrations, novel export, and backup |
| `desktop/` | Tauri 2 + React + TypeScript UI (Desktop & Android): chat & floor renderer, Agent Workbench, Card Studio, and management panels for worldbooks, presets, plugins, models, memory, illustrations, and dice |
| `docs/` | Documentation index: [docs/README.md](docs/README.md) (architecture notes, plugin documentation, sandbox boundaries, web bridge, UIA debugging, CI guides) |

## Run From Source

Requires Node.js, Rust and the Tauri 2 platform dependencies.

```powershell
# Run desktop app in development mode
cd desktop
npm ci
npm run tauri dev
```

Frontend checks (version parity + `tsc` + `vitest`):

```bash
npm run check --prefix desktop
```

Rust workspace checks:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

See [.github/workflows/desktop.yml](.github/workflows/desktop.yml), [.github/workflows/android.yml](.github/workflows/android.yml), and [docs/ci.md](docs/ci.md) for desktop and Android build pipelines; Android release details are in [docs/release-android.md](docs/release-android.md).

Domain terms (floor, swipe, MVU, memory sheet…) are defined in [GLOSSARY.md](GLOSSARY.md). Before touching code, read [docs/architecture/desktop-first.md](docs/architecture/desktop-first.md) — it explains why the `gorp` name still shows up in the source.

## Upgrading Across the Identifier Change

The bundle identifier moved from `dev.gorp.desktop` to `dev.parink.app`. On Windows the first launch migrates both the data directory and the system keychain automatically, leaving the old directory untouched for rollback. On Android the new package name is a separate app, so export a backup from the old build before reinstalling. Details: [docs/identifier-migration.md](docs/identifier-migration.md).

Release-by-release change index: [CHANGELOG.md](CHANGELOG.md). Checksums and known issues stay in the corresponding Release.

## License

This project is licensed under the [MIT License](LICENSE).
