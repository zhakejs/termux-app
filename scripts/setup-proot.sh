#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e

python3 - << 'PY_EOF'
import json, os, shutil, subprocess, tarfile, urllib.request

base = os.path.expanduser("~/tmp_addon")
shutil.rmtree(base, ignore_errors=True)
os.makedirs(base, exist_ok=True)

print("1/4 Mengunduh paket proot, tree, tmux dari proot-addon-v1...")
req = urllib.request.Request(
    "https://api.github.com/repos/zhakejs/termux-app/releases/tags/proot-addon-v1",
    headers={"User-Agent": "termux-aistudio"},
)
rel = json.loads(urllib.request.urlopen(req).read().decode())
debs = []
for a in rel["assets"]:
    name = a["name"]
    if name.endswith(".deb") and "-static_" not in name:
        dst = os.path.join(base, name)
        urllib.request.urlretrieve(a["browser_download_url"], dst)
        debs.append(dst)
        print("  OK:", name)

print("2/4 Memasang paket .deb & proot-distro v5.12.0...")
subprocess.run(["dpkg", "--force-depends", "-i"] + debs, check=True)

tgz = os.path.join(base, "proot-distro.tar.gz")
urllib.request.urlretrieve("https://github.com/termux/proot-distro/archive/refs/tags/v5.12.0.tar.gz", tgz)
lib_dir = os.path.expanduser("~/.local/lib/proot-distro")
shutil.rmtree(lib_dir, ignore_errors=True)
os.makedirs(os.path.dirname(lib_dir), exist_ok=True)
with tarfile.open(tgz, "r:gz") as tf:
    tf.extractall(base)
shutil.move(os.path.join(base, "proot-distro-5.12.0"), lib_dir)

bin_dir = os.path.expanduser("~/.local/bin")
os.makedirs(bin_dir, exist_ok=True)
launcher = os.path.join(bin_dir, "proot-distro")
with open(launcher, "w") as f:
    f.write("""#!/data/data/com.termux.aistudio/files/usr/bin/python3
import os, sys
os.environ.setdefault("TERMUX_APP__PACKAGE_NAME", "com.termux.aistudio")
os.environ.setdefault("TERMUX__PREFIX", "/data/data/com.termux.aistudio/files/usr")
os.environ.setdefault("TERMUX__HOME", "/data/data/com.termux.aistudio/files/home")
os.environ.setdefault("TERMUX_VERSION", "0.118.0-aistudio")
sys.path.insert(0, "/data/data/com.termux.aistudio/files/home/.local/lib/proot-distro")
from proot_distro.cli import main
main()
""")
os.chmod(launcher, 0o755)
pd_link = os.path.join(bin_dir, "pd")
if os.path.lexists(pd_link):
    os.remove(pd_link)
os.symlink(launcher, pd_link)
shutil.rmtree(base, ignore_errors=True)
PY_EOF

echo "3/4 Memasang Auto-Tux, Sinkronisasi ~/work, tux-push & tux-pull..."
git config --global core.pager cat 2>/dev/null || true
mkdir -p ~/.local/bin /sdcard/Workspace/.bridge /sdcard/Download/ArduinoHex
ln -sfn /sdcard/Workspace ~/work
if command -v tux >/dev/null 2>&1; then
  tux 'ln -sfn /sdcard/Workspace "$HOME/work"' 2>/dev/null || true
  tux 'grep -q "AUTO_WORK_DIR" "$HOME/.bashrc" 2>/dev/null || printf "\n# AUTO_WORK_DIR\n[[ \$- == *i* ]] && [ \"\$PWD\" = \"\$HOME\" ] && [ -d \"\$HOME/work\" ] && cd \"\$HOME/work\"\n" >> "$HOME/.bashrc"' 2>/dev/null || true
fi

grep -q 'HOME/.local/bin' ~/.bashrc 2>/dev/null || echo 'export PATH="$HOME/.local/bin:$PATH"' >> ~/.bashrc
grep -q "command_not_found_handle" ~/.bashrc 2>/dev/null || cat << 'BRC_EOF' >> ~/.bashrc

# Auto-forward perintah yang tidak ada di Termux AI Studio ke Termux standar via tux
command_not_found_handle() {
  local cmd="$1"
  if [ -z "$cmd" ] || [ "$cmd" = "tux" ] || [ "$cmd" = "pkg" ]; then
    echo "bash: $cmd: command not found" >&2
    return 127
  fi
  if command -v tux >/dev/null 2>&1; then
    local q=""
    for arg in "$@"; do q="$q $(printf '%q' "$arg")"; done
    tux "${q# }"
    return $?
  fi
  echo "bash: $cmd: command not found" >&2
  return 127
}
BRC_EOF

grep -q "AUTO_WORK_DIR" ~/.bashrc 2>/dev/null || cat << 'AW_EOF' >> ~/.bashrc
# AUTO_WORK_DIR
[[ $- == *i* ]] && [ "$PWD" = "$HOME" ] && [ -d "$HOME/work" ] && cd "$HOME/work"
AW_EOF

cat << 'TPUSH_EOF' > ~/.local/bin/tux-push
#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
SRC="$1"
[ -n "$SRC" ] && [ -e "$SRC" ] || { echo "Pakai: tux-push <file_atau_folder>"; exit 1; }
ABS="$(realpath "$SRC")"
tar -cf /sdcard/Workspace/.bridge/xfer.tar -C "$(dirname "$ABS")" "$(basename "$ABS")"
tux 'tar -xf /sdcard/Workspace/.bridge/xfer.tar -C "$HOME" && rm -f /sdcard/Workspace/.bridge/xfer.tar'
echo "[tux-push] OK -> ~/$(basename "$ABS") dikirim ke Termux standar."
TPUSH_EOF

cat << 'TPULL_EOF' > ~/.local/bin/tux-pull
#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
NAME="$1"
[ -n "$NAME" ] || { echo "Pakai: tux-pull <nama_di_home_termux_standar>"; exit 1; }
tux "tar -cf /sdcard/Workspace/.bridge/xfer.tar -C \"\$HOME\" \"$NAME\""
tar -xf /sdcard/Workspace/.bridge/xfer.tar -C "$HOME"
rm -f /sdcard/Workspace/.bridge/xfer.tar
echo "[tux-pull] OK -> ~/$NAME ditarik ke Termux AI Studio."
TPULL_EOF

echo "4/4 Memasang shortcut Arduino Uno OTG (uno-flash & uno-run)..."
cat << 'URUN_EOF' > ~/.local/bin/uno-run
#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
TARGET="$1"
[ -n "$TARGET" ] || { echo "Pakai: uno-run <folder_sketch_atau_file.ino>"; exit 1; }
DIR="$TARGET"; [ -f "$TARGET" ] && DIR="$(dirname "$TARGET")"
NAME="$(basename "$DIR")"
OUT="/sdcard/Download/ArduinoHex/build"
mkdir -p "$OUT"
pd login debian -- arduino-cli compile --fqbn arduino:avr:uno --output-dir "$OUT" "$DIR"
uno-flash "$OUT/${NAME}.ino.hex"
URUN_EOF

chmod +x ~/.local/bin/tux-push ~/.local/bin/tux-pull ~/.local/bin/uno-run
echo "SELESAI! Semua fitur Termux AI Studio aktif (proot/pd, auto-tux, ~/work, tux-push/pull, uno-run)."
echo "Untuk pasang Debian Linux: pd install debian && pd login debian"
