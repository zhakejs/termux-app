#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
VM_DIR="/sdcard/Workspace/.aistudio-vms"
LAST_VM_FILE="$VM_DIR/.last_vm"

if [ $# -eq 0 ]; then
  if [ -f "$LAST_VM_FILE" ]; then
    LAST=$(cat "$LAST_VM_FILE")
    echo "[vm] Menjalankan VM terakhir: $LAST (ketik 'vm store' untuk ganti OS)"
    exec pc-emu "$LAST"
  else
    exec pc-emu store
  fi
fi

if [ $# -eq 1 ]; then
  case "$1" in
    store|alpine|docker|debian|ubuntu|tinycore|reactos|windows|custom|desktop|wine|win|clean)
      exec pc-emu "$1"
      ;;
  esac
else
  case "$1" in
    custom|windows|win|wine|clean)
      exec pc-emu "$@"
      ;;
  esac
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

echo "[vm] VM belum menyala. Ketik 'vm' untuk boot, 'tvm' untuk Terminal VM, atau 'vm win <app.exe>'."
exit 1
