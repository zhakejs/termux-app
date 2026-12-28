#!/usr/bin/env bash
set -e
BASE="https://raw.githubusercontent.com/zhakejs/termux-app/master"
TMP_CAT="${TMPDIR:-/tmp}/aistudio_catalog.json"
echo "[ai-hub] Mengambil katalog fitur terbaru dari GitHub..."
curl -fsSL "$BASE/ota/catalog.json?t=$(date +%s)" -o "$TMP_CAT"
python3 - "$TMP_CAT" "$BASE" << 'PY'
import sys, json, subprocess, urllib.request, tempfile
cat = json.load(open(sys.argv[1]))
base = sys.argv[2]
feats = cat.get("features", [])
print("
=== Termux AI Studio Cloud Hub (Live GitHub) ===")
for i, f in enumerate(feats, 1):
    print(f" {i}) {f['name']}")
print(" 0) Keluar")
sel = input("Pilih fitur [0-%d]: " % len(feats)).strip()
if not sel.isdigit() or int(sel) == 0:
    sys.exit(0)
idx = int(sel) - 1
if idx < 0 or idx >= len(feats):
    print("Pilihan tidak valid."); sys.exit(1)
f = feats[idx]
url = f"{base}/{f['url']}"
print(f"[ai-hub] Menarik {f['id']} dari GitHub (on-demand)...")
code = urllib.request.urlopen(url).read()
with tempfile.NamedTemporaryFile(delete=False, suffix=".sh") as tf:
    tf.write(code)
    path = tf.name
cmd = [f.get("cmd", "bash"), path]
if f.get("args"):
    cmd.extend(f["args"].split())
subprocess.call(cmd)
PY
