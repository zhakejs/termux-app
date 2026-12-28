#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e

_shq() {
  local s="$1"
  printf "'%s'" "${s//\'/\'\\\'\'}"
}

if [ $# -eq 0 ]; then
  echo "Pemakaian: pkg <install|upgrade|search|uninstall|list-installed|root-repo|x11-repo> [paket...]"
  exit 0
fi

if command -v tux >/dev/null 2>&1; then
  qargs=""
  for a in "$@"; do qargs+=" $(_shq "$a")"; done
  exec tux "pkg${qargs}"
fi

PD_BIN=$(command -v pd 2>/dev/null || command -v proot-distro 2>/dev/null || true)
if [ -n "$PD_BIN" ]; then
  sub="$1"
  shift
  case "$sub" in
    root-repo|x11-repo)
      echo "[pkg] Stock Termux (tux) tidak terdeteksi. '$sub' khusus repo Termux — di Debian gunakan apt standar."
      exit 1
      ;;
    install|in|i) exec "$PD_BIN" login debian -- apt-get install -y "$@" ;;
    uninstall|remove|rm) exec "$PD_BIN" login debian -- apt-get remove -y "$@" ;;
    upgrade|up) exec "$PD_BIN" login debian -- bash -c 'apt-get update && apt-get upgrade -y' ;;
    update) exec "$PD_BIN" login debian -- apt-get update ;;
    search|se) exec "$PD_BIN" login debian -- apt-cache search "$@" ;;
    list-installed) exec "$PD_BIN" login debian -- dpkg --get-selections ;;
    *) echo "[pkg] Perintah '$sub' belum didukung pada mode fallback Debian."; exit 1 ;;
  esac
fi

echo "[!] Baik Stock Termux (tux) maupun Debian (proot-distro) belum siap."
exit 1
