#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
VM_DIR="/sdcard/Workspace/.aistudio-vms"
LAST_TVM_FILE="$VM_DIR/.last_tvm"
LAST_VM_FILE="$VM_DIR/.last_vm"
mkdir -p "$VM_DIR"

confirm() {
  local msg="$1"
  read -rp "$msg [y/N]: " ans
  case "$ans" in
    y|Y|yes|YES) return 0 ;;
    *) echo "Dibatalkan."; exit 0 ;;
  esac
}

run_in_debian() {
  local cmd_str="$1"
  shift
  local pd_bin
  pd_bin=$(command -v pd 2>/dev/null || command -v proot-distro 2>/dev/null || true)
  if [ -z "$pd_bin" ]; then
    echo "[!] proot-distro (pd) belum terpasang. Pasang Debian dulu di Termux."
    exit 1
  fi
  "$pd_bin" login debian --shared-tmp --bind /sdcard:/sdcard -- bash -c "$cmd_str" _ "$@"
}

check_debian_storage() {
  run_in_debian '[ -d /sdcard/Workspace ]' || {
    echo "[!] /sdcard/Workspace belum terlihat di dalam Debian. Pastikan izin penyimpanan (termux-setup-storage) aktif."
    exit 1
  }
}

resolve_iso_url() {
  local index_url="$1" base_url="$2" pattern="$3"
  local fn
  fn=$(curl -fsSL --max-time 15 "$index_url" | grep -oE "$pattern" | head -n1 || true)
  if [ -z "$fn" ]; then
    echo "[!] Gagal mendeteksi versi ISO terbaru dari $index_url (cek internet)." >&2
    exit 1
  fi
  printf '%s%s' "$base_url" "$fn"
}

ensure_qemu_arm64() {
  if ! run_in_debian 'command -v qemu-system-aarch64 >/dev/null 2>&1 && [ -f /usr/share/qemu-efi-aarch64/QEMU_EFI.fd ]'; then
    confirm "Pasang QEMU ARM64 + UEFI Firmware (~90 MB) di Debian?"
    run_in_debian 'DEBIAN_FRONTEND=noninteractive apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y qemu-system-arm qemu-efi-aarch64 qemu-utils curl'
  fi
}

ensure_qemu_x86() {
  if ! run_in_debian 'command -v qemu-system-x86_64 >/dev/null 2>&1 && (command -v smbd >/dev/null 2>&1 || [ -x /usr/sbin/smbd ])'; then
    confirm "Pasang QEMU x86_64 + GUI + Samba SMB share (~150 MB) di Debian?"
    run_in_debian 'DEBIAN_FRONTEND=noninteractive apt-get update && (DEBIAN_FRONTEND=noninteractive apt-get install -y qemu-system-x86 qemu-system-gui qemu-utils samba curl || true)'
    run_in_debian 'command -v qemu-system-x86_64 >/dev/null 2>&1 && (command -v smbd >/dev/null 2>&1 || [ -x /usr/sbin/smbd ])' || {
      echo "[!] Pemasangan QEMU x86_64 / smbd di Debian belum lengkap."
      exit 1
    }
  fi
}

boot_arm64_tvm() {
  local name="$1" iso="$2" idx_url="$3" base_url="$4" pat="$5" disk="$6" size_mb="$7"
  check_debian_storage
  ensure_qemu_arm64
  echo "$name" > "$LAST_TVM_FILE"
  local use_cd=1
  if [ ! -f "$disk" ]; then
    run_in_debian 'qemu-img create -f qcow2 "$1" 8G' "$disk"
  else
    read -rp "Disk $name sudah ada. Boot dari disk (tanpa ISO)? [Y/n]: " bopt
    case "$bopt" in n|N) use_cd=1 ;; *) use_cd=0 ;; esac
  fi
  if [ "$use_cd" = "1" ] && [ ! -f "$iso" ]; then
    confirm "Unduh ISO $name (~${size_mb} MB) ke $VM_DIR?"
    local url
    url=$(resolve_iso_url "$idx_url" "$base_url" "$pat")
    echo "[tvm] Mengunduh: $url"
    run_in_debian 'curl -fL --progress-bar "$1" -o "$2.tmp" && mv -f "$2.tmp" "$2"' "$url" "$iso"
  fi
  echo "[tvm] Menyalakan $name (Headless Serial Console). Keluar QEMU: Ctrl+A lalu X"
  echo "[tvm] Mount penyimpanan HP di dalam VM:"
  echo "      modprobe 9pnet_virtio 2>/dev/null; mkdir -p /mnt/work /mnt/sdcard"
  echo "      mount -t 9p -o trans=virtio,version=9p2000.L work /mnt/work"
  echo "      mount -t 9p -o trans=virtio,version=9p2000.L sdcard /mnt/sdcard"
  if [ "$use_cd" = "1" ]; then
    run_in_debian 'qemu-system-aarch64 -M virt -cpu cortex-a53 -m 1024 -smp 2 -nographic \
      -bios /usr/share/qemu-efi-aarch64/QEMU_EFI.fd \
      -device virtio-scsi-pci,id=scsi0 \
      -drive id=hd0,if=none,file="$1",format=qcow2 -device scsi-hd,drive=hd0 \
      -drive id=cd0,if=none,media=cdrom,readonly=on,file="$2" -device scsi-cd,drive=cd0 \
      -netdev user,id=net0,hostfwd=tcp::2222-:22 -device virtio-net-pci,netdev=net0 \
      -virtfs local,path=/sdcard/Workspace,mount_tag=work,security_model=none \
      -virtfs local,path=/sdcard,mount_tag=sdcard,security_model=none' "$disk" "$iso"
  else
    run_in_debian 'qemu-system-aarch64 -M virt -cpu cortex-a53 -m 1024 -smp 2 -nographic \
      -bios /usr/share/qemu-efi-aarch64/QEMU_EFI.fd \
      -device virtio-scsi-pci,id=scsi0 \
      -drive id=hd0,if=none,file="$1",format=qcow2 -device scsi-hd,drive=hd0 \
      -netdev user,id=net0,hostfwd=tcp::2222-:22 -device virtio-net-pci,netdev=net0 \
      -virtfs local,path=/sdcard/Workspace,mount_tag=work,security_model=none \
      -virtfs local,path=/sdcard,mount_tag=sdcard,security_model=none' "$disk"
  fi
}

boot_x86_vm() {
  local name="$1" iso="$2" disk="$3" ram="${4:-768}"
  check_debian_storage
  ensure_qemu_x86
  echo "$name" > "$LAST_VM_FILE"
  local use_cd=1
  if [ ! -f "$disk" ]; then
    run_in_debian 'qemu-img create -f qcow2 "$1" 8G' "$disk"
  else
    read -rp "Disk $name sudah ada. Boot dari disk (tanpa ISO)? [Y/n]: " bopt
    case "$bopt" in n|N) use_cd=1 ;; *) use_cd=0 ;; esac
  fi
  if [ "$use_cd" = "1" ] && [ ! -f "$iso" ]; then
    echo "[!] File ISO tidak ditemukan: $iso"
    exit 1
  fi
  read -rp "Tampilan layar: [1] VNC 127.0.0.1:5901 (default)  [2] Termux:X11 (DISPLAY=:0): " dopt
  local disp_args="-vnc 127.0.0.1:1"
  if [ "$dopt" = "2" ]; then
    disp_args="-display gtk"
    echo "[vm] Menampilkan layar VM ke Termux:X11 (DISPLAY=:0)"
  else
    echo "[vm] VNC aktif di 127.0.0.1:5901 (buka lewat VNC Viewer)"
  fi
  echo "[vm] Akses penyimpanan HP dari Windows/ReactOS: \\\\10.0.2.4\\qemu"
  if [ "$use_cd" = "1" ]; then
    run_in_debian 'DISPLAY="${DISPLAY:-:0}" qemu-system-x86_64 -m "$1" -smp 2 $4 \
      -hda "$2" -cdrom "$3" -boot order=dc \
      -netdev user,id=n0,hostfwd=tcp::2222-:22,smb=/sdcard/Workspace -device e1000,netdev=n0' "$ram" "$disk" "$iso" "$disp_args"
  else
    run_in_debian 'DISPLAY="${DISPLAY:-:0}" qemu-system-x86_64 -m "$1" -smp 2 $3 \
      -hda "$2" -boot order=c \
      -netdev user,id=n0,hostfwd=tcp::2222-:22,smb=/sdcard/Workspace -device e1000,netdev=n0' "$ram" "$disk" "$disp_args"
  fi
}

show_tvm_store() {
  echo "=== Terminal VM Store (Headless / Tanpa GUI) ==="
  echo "  [1] Alpine Linux ARM64 + Docker (~60 MB) [Rekomendasi]"
  echo "  [2] Debian ARM64 Netinst (~650 MB)"
  echo "  [3] Ubuntu 24.04 Server ARM64 (~1.5 GB)"
  echo "  [4] Bersihkan cache ISO/disk VM"
  echo "  [0] Keluar"
  read -rp "Pilih [0-4]: " C
  case "$C" in
    1) exec "$0" alpine ;;
    2) exec "$0" debian ;;
    3) exec "$0" ubuntu ;;
    4) exec "$0" clean ;;
    *) exit 0 ;;
  esac
}

show_vm_store() {
  echo "=== VM OS Store (Visual / Desktop / Windows) ==="
  echo "  [1] Alpine Linux ARM64 (Terminal VM)"
  echo "  [2] Debian ARM64 (Terminal VM)"
  echo "  [3] Ubuntu 24.04 ARM64 (Terminal VM)"
  echo "  [4] TinyCore Linux x86 GUI (~25 MB)"
  echo "  [5] ReactOS Live x86 (Windows-compatible, ~120 MB)"
  echo "  [6] Custom / Windows ISO (URL atau path file lokal)"
  echo "  [7] Desktop XFCE4 + Termux:X11 (Native di Debian)"
  echo "  [8] Box64 + Wine (Jalankan .exe Windows)"
  echo "  [9] Bersihkan cache ISO/disk VM"
  echo "  [0] Keluar"
  read -rp "Pilih [0-9]: " C
  case "$C" in
    1) exec "$0" alpine ;;
    2) exec "$0" debian ;;
    3) exec "$0" ubuntu ;;
    4) exec "$0" tinycore ;;
    5) exec "$0" reactos ;;
    6) exec "$0" custom ;;
    7) exec "$0" desktop ;;
    8) exec "$0" wine ;;
    9) exec "$0" clean ;;
    *) exit 0 ;;
  esac
}

CMD="${1:-store}"
shift || true

case "$CMD" in
  tvm-store) show_tvm_store ;;
  store) show_vm_store ;;
  alpine|docker)
    boot_arm64_tvm "alpine" "$VM_DIR/alpine-virt-aarch64.iso" \
      "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/latest-releases.yaml" \
      "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/" \
      'alpine-virt-[0-9.]+-aarch64\.iso' "$VM_DIR/alpine.qcow2" "60"
    ;;
  debian)
    IMG="$VM_DIR/debian-13-nocloud.qcow2"
    check_debian_storage
    mkdir -p "$VM_DIR"
    if [ ! -f "$IMG" ]; then
      confirm "Unduh Debian 13 ARM64 siap pakai (~270 MB, tanpa installer)?"
      curl -fL --progress-bar "https://cloud.debian.org/images/cloud/trixie/latest/debian-13-nocloud-arm64.qcow2" -o "$IMG.tmp" && mv -f "$IMG.tmp" "$IMG"
      echo "[*] Boot pertama: isi password root saat diminta (jangan di-skip), lalu login sebagai root."
    fi
    echo "[tvm] Menjalankan Debian 13 ARM64 (RAM 768MB, /mnt/work -> /sdcard/Workspace)..."
    echo "      Keluar aman: ketik 'poweroff' di dalam VM (atau darurat: Ctrl+A lalu X)."
    BOOT_CMD='
      command -v qemu-system-aarch64 >/dev/null 2>&1 || { apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y qemu-system-arm qemu-utils qemu-efi-aarch64; }
      BIOS=""
      for b in "/sdcard/Workspace/.aistudio-vms/QEMU_EFI.fd" "/usr/share/qemu-efi-aarch64/QEMU_EFI.fd" "${PREFIX:-/usr}/share/qemu/edk2-aarch64-code.fd"; do
        [ -f "$b" ] && BIOS="$b" && break
      done
      [ -n "$BIOS" ] || { echo "[!] UEFI firmware tidak ditemukan."; exit 1; }
      command -v qemu-img >/dev/null 2>&1 && qemu-img resize "$1" 10G >/dev/null 2>&1 || true
      exec qemu-system-aarch64 -M virt -cpu cortex-a53 -smp 2 -m 768 -bios "$BIOS"         -drive file="$1",if=virtio,format=qcow2         -netdev user,id=n1,hostfwd=tcp:127.0.0.1:2222-:22 -device virtio-net-pci,netdev=n1         -virtfs local,path=/sdcard/Workspace,mount_tag=work,security_model=none -nographic
    '
    if command -v qemu-system-aarch64 >/dev/null 2>&1; then
      bash -c "$BOOT_CMD" _ "$IMG"
    else
      run_in_debian "$BOOT_CMD" "$IMG"
    fi
    ;;
  ubuntu)
    boot_arm64_tvm "ubuntu" "$VM_DIR/ubuntu-24.04-server-arm64.iso" \
      "https://cdimage.ubuntu.com/releases/24.04/release/" \
      "https://cdimage.ubuntu.com/releases/24.04/release/" \
      'ubuntu-24\.04(\.[0-9]+)?-live-server-arm64\.iso' "$VM_DIR/ubuntu.qcow2" "1500"
    ;;
  tinycore)
    ISO="$VM_DIR/tinycore-x86.iso"
    check_debian_storage
    if [ ! -f "$ISO" ] && [ ! -f "$VM_DIR/tinycore.qcow2" ]; then
      confirm "Unduh TinyCore x86 (~25 MB)?"
      run_in_debian 'curl -fL --progress-bar "http://tinycorelinux.net/15.x/x86/release/TinyCore-current.iso" -o "$1.tmp" && mv -f "$1.tmp" "$1"' "$ISO"
    fi
    boot_x86_vm "tinycore" "$ISO" "$VM_DIR/tinycore.qcow2" "512"
    ;;
  reactos)
    ISO="$VM_DIR/reactos-live.iso"
    check_debian_storage
    if [ ! -f "$ISO" ] && [ ! -f "$VM_DIR/reactos.qcow2" ]; then
      confirm "Unduh ReactOS Live ISO (~120 MB)?"
      run_in_debian 'trap "rm -rf /tmp/ros" EXIT; mkdir -p /tmp/ros && curl -fL -A "Mozilla/5.0" --progress-bar "https://sourceforge.net/projects/reactos/files/latest/download" -o /tmp/ros/ros.zip && (command -v unzip >/dev/null 2>&1 || (DEBIAN_FRONTEND=noninteractive apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y unzip)) && unzip -o /tmp/ros/ros.zip -d /tmp/ros && FN=$(find /tmp/ros -name "*.iso" | head -n1) && [ -n "$FN" ] && mv -f "$FN" "$1"' "$ISO"
    fi
    boot_x86_vm "reactos" "$ISO" "$VM_DIR/reactos.qcow2" "768"
    ;;
  custom|windows)
    check_debian_storage
    SRC="${1:-}"
    if [ -z "$SRC" ]; then
      if [ -f "$VM_DIR/custom.iso" ] || [ -f "$VM_DIR/custom.qcow2" ]; then
        SRC="$VM_DIR/custom.iso"
      else
        read -rp "Masukkan URL ISO atau path lokal (/sdcard/...): " SRC
      fi
    fi
    [ -n "$SRC" ] || { echo "[!] Path/URL ISO kosong."; exit 1; }
    ISO="$SRC"
    if [[ "$SRC" == http://* || "$SRC" == https://* ]]; then
      ISO="$VM_DIR/custom.iso"
      confirm "Unduh Custom ISO ke $ISO?"
      run_in_debian 'curl -fL --progress-bar "$1" -o "$2.tmp" && mv -f "$2.tmp" "$2"' "$SRC" "$ISO"
    fi
    boot_x86_vm "custom" "$ISO" "$VM_DIR/custom.qcow2" "1024"
    ;;
  desktop)
    confirm "Pasang & jalankan XFCE4 Desktop di Debian + Termux:X11 (~450 MB)?"
    run_in_debian 'command -v startxfce4 >/dev/null 2>&1 || (DEBIAN_FRONTEND=noninteractive apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y xfce4 xfce4-terminal dbus-x11)'
    echo "[vm] Menjalankan XFCE4 ke Termux:X11 (DISPLAY=:0)..."
    run_in_debian 'DISPLAY=:0 dbus-launch --exit-with-session startxfce4'
    ;;
  wine|win)
    if ! run_in_debian 'command -v box64 >/dev/null 2>&1 && command -v wine >/dev/null 2>&1'; then
      confirm "Pasang Box64 + Wine di Debian (~350 MB)?"
      run_in_debian 'DEBIAN_FRONTEND=noninteractive apt-get update && if apt-cache show box64 >/dev/null 2>&1; then DEBIAN_FRONTEND=noninteractive apt-get install -y box64 wine; else echo "[!] Paket box64 tidak tersedia di repo Debian ini. Gunakan opsi VM x86 (ReactOS/Custom ISO) atau tambahkan repo box64."; exit 1; fi'
    fi
    if [ $# -eq 0 ]; then
      echo "Pemakaian: vm win /sdcard/Workspace/app.exe"
      exit 0
    fi
    run_in_debian 'DISPLAY=:0 box64 wine "$@"' "$@"
    ;;
  clean)
    ls -lh "$VM_DIR" 2>/dev/null || true
    confirm "Hapus SEMUA file ISO & disk VM di $VM_DIR?"
    rm -rf "${VM_DIR:?}"/* "${VM_DIR:?}"/.last_* 2>/dev/null || true
    echo "[*] Cache VM dibersihkan."
    ;;
  *)
    echo "[!] Subperintah tidak dikenal: $CMD"
    exit 1
    ;;
esac
