#!/usr/bin/env bash
set -euo pipefail

# Opt-in isolated A/B D-Bus + disk-backed login.keyring regression runner for parink-desktop
# model-settings commands (text / image / TTS). Does not touch real user keyring or embed secrets.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

for bin in dbus-run-session gnome-keyring-daemon busctl; do
  if ! command -v "$bin" >/dev/null 2>&1; then
    echo "error: required tool '$bin' not found in PATH" >&2
    exit 1
  fi
done

if [ -f "$HOME/.cargo/env" ]; then
  # shellcheck disable=SC1091
  source "$HOME/.cargo/env"
fi

ISOL_ROOT="${PARINK_ISOL_ROOT:-/tmp/agy-parink-15-prodtcmd-isol}"
case "$ISOL_ROOT" in
  /tmp/*) ;;
  *)
    echo "error: PARINK_ISOL_ROOT must reside under /tmp/: $ISOL_ROOT" >&2
    exit 1
    ;;
esac

export RUSTUP_HOME="${RUSTUP_HOME:-$HOME/.rustup}"
export CARGO_HOME="${CARGO_HOME:-$HOME/.cargo}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-/tmp/parink-wt15-verify-target}"
export PARINK_ISOL_ROOT="$ISOL_ROOT"

cd "$REPO_ROOT"
exec env -u DISPLAY -u WAYLAND_DISPLAY -u DBUS_SESSION_BUS_ADDRESS \
  cargo test -p parink-desktop --features tauri/custom-protocol \
  commands::tests::isolated_keyring_ab::model_settings_persist_across_isolated_dbus_sessions \
  -- --ignored --nocapture
