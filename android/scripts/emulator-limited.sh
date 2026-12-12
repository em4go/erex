#!/usr/bin/env bash
# Runs emulator.sh inside a user scope with a hard memory limit.
# If the workflow exceeds the limit, the kernel OOM-kills the emulator/build
# inside that cgroup instead of taking down the whole host.
#
#   android/scripts/emulator-limited.sh start
#   android/scripts/emulator-limited.sh install
#   android/scripts/emulator-limited.sh status
#   android/scripts/emulator-limited.sh stop
set -euo pipefail

script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
emulator=$script_dir/emulator.sh

if command -v systemd-run >/dev/null 2>&1 \
  && [ -n "${XDG_RUNTIME_DIR:-}" ] \
  && systemd-run --user --scope -- true >/dev/null 2>&1; then
  HEX_MEMORY_SCOPE=1 exec systemd-run --user --scope --collect \
    -p MemoryHigh=8G \
    -p MemoryMax=9G \
    -p MemorySwapMax=1G \
    -- "$emulator" "$@"
fi

echo "emulator-limited: systemd-run --user no disponible; ejecutando sin límite de cgroup" >&2
exec "$emulator" "$@"
