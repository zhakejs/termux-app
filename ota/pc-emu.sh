#!/usr/bin/env bash
set -e
echo "============================================"
echo "   Termux AI Studio - PC Emulator Hub"
echo "   (On-Demand: tidak install tanpa izin!)"
echo "============================================"
echo " 1) Desktop Linux PC (XFCE4 + Termux:X11)"
echo " 2) Windows .exe (Box64 + Wine, ringan/2D)"
echo " 3) Mesin Virtual OS / ISO (QEMU x86_64)"
echo " 4) Bersihkan Cache & Sisa APK Download"
echo " 0) Keluar"
echo "============================================"
CHOICE="${1:-}"
if [ -z "$CHOICE" ]; then
  read -rp "Pilih mode [0-4]: " CHOICE
fi

confirm_install() {
  local label="$1"
  read -rp "[Konfirmasi] $label. Lanjutkan? [y/N]: " ans
  case "$ans" in
    y|Y) return 0 ;;
    *) echo "Dibatalkan. Memori HP aman."; exit 0 ;;
  esac
}

run_in_debian() {
  if command -v pd >/dev/null 2>&1; then
    pd login debian -- bash -c "$1"
  elif command -v proot-distro >/dev/null 2>&1; then
    proot-distro login debian -- bash -c "$1"
  else
    echo "[!] Debian belum terpasang. Jalankan 'ai-hub' -> Install Linux Debian dulu."
    exit 1
  fi
}

case "$CHOICE" in
  1|desktop)
    if ! run_in_debian "dpkg -s xfce4 >/dev/null 2>&1"; then
      confirm_install "Akan mengunduh XFCE4 Desktop (~180 MB) di Debian"
      run_in_debian "apt-get update && apt-get install -y xfce4 xfce4-terminal dbus-x11"
    fi
    echo "Menjalankan XFCE4 ke DISPLAY=:0 (buka aplikasi Termux:X11)..."
    run_in_debian "export DISPLAY=:0; dbus-launch --exit-with-session startxfce4"
    ;;
  2|wine)
    EXE_PATH="${2:-}"
    if [ -z "$EXE_PATH" ]; then
      read -rp "Path file .exe (misal /sdcard/Download/app.exe): " EXE_PATH
    fi
    if ! run_in_debian "command -v wine >/dev/null 2>&1"; then
      confirm_install "Akan mengunduh Box64 + Wine (~250 MB) di Debian"
      run_in_debian "apt-get update && apt-get install -y wine box64 mesa-utils"
    fi
    echo "Menjalankan: $EXE_PATH"
    run_in_debian "export DISPLAY=:0 MESA_GL_VERSION_OVERRIDE=3.3 LIBGL_ALWAYS_SOFTWARE=1; box64 wine '$EXE_PATH'"
    ;;
  3|qemu)
    ISO_PATH="${2:-}"
    if [ -z "$ISO_PATH" ]; then
      read -rp "Path file .iso / .qcow2 (misal /sdcard/Download/tinycore.iso): " ISO_PATH
    fi
    if ! run_in_debian "command -v qemu-system-x86_64 >/dev/null 2>&1"; then
      confirm_install "Akan mengunduh QEMU x86_64 (~120 MB) di Debian"
      run_in_debian "apt-get update && apt-get install -y qemu-system-x86"
    fi
    echo "Menjalankan VM (RAM 1024M, VNC 127.0.0.1:5901 -> buka VNC Viewer)..."
    run_in_debian "qemu-system-x86_64 -m 1024 -smp 2 -cdrom '$ISO_PATH' -boot d -vnc 127.0.0.1:1 -net nic -net user"
    ;;
  4|clean)
    echo "[Cleaner] Menghapus sisa file APK di /sdcard/Download..."
    rm -f /sdcard/Download/Termux-AI-Studio*.apk 2>/dev/null || true
    run_in_debian "apt-get clean && apt-get autoremove -y" 2>/dev/null || true
    echo "[Cleaner] Selesai! Memori HP lebih lega."
    ;;
  0) exit 0 ;;
  *) echo "Pilihan tidak dikenal: $CHOICE" ;;
esac
