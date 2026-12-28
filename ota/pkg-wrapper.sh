#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
if [ -x "$HOME/.local/bin/tux" ] || command -v tux >/dev/null 2>&1; then
  exec tux pkg "$@"
fi
if [ -x "$PREFIX/bin/pkg.orig" ] && [ "$PREFIX" = "/data/data/com.termux/files/usr" ]; then
  exec "$PREFIX/bin/pkg.orig" "$@"
fi
echo "[Termux AI Studio] Smart pkg:"
echo "  - Agar 'pkg $*' berjalan native: pasang Termux standar (F-Droid) dengan allow-external-apps=true."
echo "  - Tanpa Termux standar: pakai Debian mandiri -> ketik 'pd login debian' lalu 'apt install ...'"
echo "  - Atau ketik 'ai-hub' untuk fitur cloud on-demand dari GitHub."
exit 1
