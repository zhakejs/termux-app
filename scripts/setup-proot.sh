#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
python3 - << 'PY_EOF'
import json, os, shutil, subprocess, tarfile, urllib.request

base = os.path.expanduser("~/tmp_addon")
shutil.rmtree(base, ignore_errors=True)
os.makedirs(base, exist_ok=True)

print("1/3 Mengunduh paket proot, tree, tmux dari proot-addon-v1...")
rel = json.loads(urllib.request.urlopen("[https://api.github.com/repos/zhakejs/termux-app/releases/tags/proot-addon-v1](https://api.github.com/repos/zhakejs/termux-app/releases/tags/proot-addon-v1)").read().decode())
debs = []
for a in rel["assets"]:
    name = a["name"]
    if name.endswith(".deb") and "-static_" not in name:
        dst = os.path.join(base, name)
        urllib.request.urlretrieve(a["browser_download_url"], dst)
        debs.append(dst)
        print("  OK:", name)

print("2/3 Memasang paket .deb ke Termux AI Studio...")
subprocess.run(["dpkg", "--force-depends", "-i"] + debs, check=True)

print("3/3 Memasang proot-distro v5.12.0...")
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
if os.path.lexists(pd_link): os.remove(pd_link)
os.symlink(launcher, pd_link)
shutil.rmtree(base, ignore_errors=True)
print("SELESAI! Jalankan: proot-distro install debian && proot-distro login debian")
PY_EOF
