#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
BASE="https://raw.githubusercontent.com/zhakejs/termux-app/master/ota"
TMP_JSON=$(mktemp)
trap 'rm -f "$TMP_JSON" 2>/dev/null || true' EXIT INT TERM

if ! curl -fsSL --max-time 15 "${BASE}/catalog.json?t=$(date +%s)" -o "$TMP_JSON" 2>/dev/null || [ ! -s "$TMP_JSON" ]; then
  echo "[!] Gagal mengunduh catalog.json dari GitHub. Cek koneksi internet kamu."
  exit 1
fi

python3 - "$TMP_JSON" << 'PY'
import sys, json
data = json.load(open(sys.argv[1]))
print(f"\n=== {data.get('hub', 'AI Studio Cloud Hub')} (v{data.get('version', '?')}) ===")
print(f"Shared Storage: {data.get('storage', '/sdcard/Workspace')}\n")
for i, m in enumerate(data.get("modules", []), 1):
    print(f"  [{i}] {m['name']}  ->  {m['cmd']}")
    print(f"      {m['desc']}")
print("\n  [0] Keluar")
PY

read -rp $'\nPilih nomor fitur [0-5]: ' CH
case "$CH" in
  1) exec tvm store ;;
  2) exec vm store ;;
  3) exec phone-server ;;
  4) read -rp "Ketik argumen pkg (contoh: search htop): " -a ARR; [ ${#ARR[@]} -gt 0 ] && exec pkg "${ARR[@]}" ;;
  5) exec ota-sync ;;
  0|"") exit 0 ;;
  *) echo "[!] Pilihan tidak dikenal: $CH"; exit 1 ;;
esac
