#!/usr/bin/env bash
set -e
BASE="https://raw.githubusercontent.com/zhakejs/termux-app/master/ota"
mkdir -p "$HOME/.local/bin"

INIT_PROP="$PREFIX/etc/profile.d/init-termux-properties.sh"
if [ -f "$INIT_PROP" ] && grep -q "/data/data/com.termux/files/" "$INIT_PROP" 2>/dev/null; then
  sed -i 's|/data/data/com.termux/files/home|$HOME|g; s|/data/data/com.termux/files/usr|$PREFIX|g' "$INIT_PROP" 2>/dev/null || true
fi

curl -fsSL "$BASE/motd.txt?t=$(date +%s)" -o "$PREFIX/etc/motd" 2>/dev/null || true

if [ "$PREFIX" = "/data/data/com.termux.aistudio/files/usr" ]; then
  curl -fsSL "$BASE/pkg-wrapper.sh?t=$(date +%s)" -o "$HOME/.local/bin/pkg" 2>/dev/null && chmod +x "$HOME/.local/bin/pkg" || true
fi

for item in ai-hub pc-emu phone-server ota-sync; do
  curl -fsSL "$BASE/${item}.sh?t=$(date +%s)" -o "$HOME/.local/bin/${item}" 2>/dev/null && chmod +x "$HOME/.local/bin/${item}" || true
done

if ! grep -q 'HOME/.local/bin' "$HOME/.bashrc" 2>/dev/null; then
  echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.bashrc"
fi

echo "[Live OTA] Sinkron selesai! Ketik 'ai-hub', 'pc-emu', atau 'phone-server' kapan saja."
