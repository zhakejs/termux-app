#!/usr/bin/env bash
set -e
VM_DIR="/sdcard/Workspace/.aistudio-vms"
LAST_TVM_FILE="$VM_DIR/.last_tvm"

if [ $# -eq 0 ]; then
  if [ -f "$LAST_TVM_FILE" ]; then
    LAST=$(cat "$LAST_TVM_FILE")
    echo "[tvm] Menjalankan Terminal VM terakhir: $LAST (ketik 'tvm store' untuk ganti OS)"
    exec pc-emu "$LAST"
  else
    exec pc-emu tvm-store
  fi
fi

if [ $# -eq 1 ]; then
  case "$1" in
    store) exec pc-emu tvm-store ;;
    alpine|docker|debian|ubuntu|clean) exec pc-emu "$1" ;;
  esac
elif [ "$1" = "clean" ]; then
  exec pc-emu "$@"
fi

if command -v ssh >/dev/null 2>&1 && (echo >/dev/tcp/127.0.0.1/2222) 2>/dev/null; then
  SSH_OPTS=(-o ConnectTimeout=2 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -p 2222)
  if [ $# -eq 1 ]; then
    exec ssh "${SSH_OPTS[@]}" root@127.0.0.1 "$1"
  else
    qargs=""
    for a in "$@"; do qargs+=" '${a//\'/\'\\\'\'}'"; done
    exec ssh "${SSH_OPTS[@]}" root@127.0.0.1 "${qargs# }"
  fi
fi

echo "[tvm] Terminal VM belum menyala (atau openssh belum terpasang)."
echo "  - Jalankan 'tvm' (atau 'tvm alpine') dulu di sesi baru, lalu ketik 'tvm <perintah>'."
exit 1
