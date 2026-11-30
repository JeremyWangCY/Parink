# Parink

English | [简体中文](README.md)

A native interactive fiction and roleplay client built on a **Rust domain core (`core/`) + Tauri 2 / React frontend (`desktop/`)**, supporting **Windows** (desktop) and **Android** (experimental / beta), with **macOS / Linux** on the roadmap.

## Key Features

- **Cards & Worldbooks**: Native V1 / V2 / CCv3 character cards, keyword-triggered worldbooks, preset management, MVU variables, EJS templates, regex scripts, and interactive HTML panels
- **Agent Workbench**: Dedicated workbench to inspect, audit, and transform character cards, worldbooks, presets, and memory sheets
- **Multi-Stage Generation & Memory**: Streaming & tool-calling across OpenAI / Claude / Gemini, SQLite structured sheets, story chronicles, and floor rollback/branching
- **Extensions & Export**: Built-in dice checks, illustration generation & gallery, single-file plugins, Pure Novel / Play Log EPUB (with inline illustrations and default image compression) & TXT export, and cross-device backup

## Repository Layout

| Directory | Description |
|---|---|
| `core/` | Cross-platform Rust core: card/worldbook/preset parsing, macros & EJS engine, MVU state machine, regex engine, SQLite sheets & chronicles, storage, LLM clients, dice, illustrations, novel export, and backup |
| `desktop/` | Tauri 2 + React + TypeScript UI (Desktop & Android): chat & floor renderer, Agent Workbench, Card Studio, and management panels for worldbooks, presets, plugins, models, memory, illustrations, and dice |
| `docs/` | Architecture notes, plugin documentation, sandbox boundaries, UIA debugging, and CI guides |

## Quick Start & Verification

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

See [.github/workflows/desktop.yml](.github/workflows/desktop.yml), [.github/workflows/android.yml](.github/workflows/android.yml), and [docs/ci.md](docs/ci.md) for desktop and Android build pipelines.

## Upgrading Across the Identifier Change

The bundle identifier moved from `dev.gorp.desktop` to `dev.parink.app`. On Windows the first launch migrates both the data directory and the system keychain automatically, leaving the old directory untouched for rollback. On Android the new package name is a separate app, so export a backup from the old build before reinstalling. Details: [docs/identifier-migration.md](docs/identifier-migration.md).

## License

This project is licensed under the [MIT License](LICENSE).
