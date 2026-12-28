#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
VM_DIR="/sdcard/Workspace/.aistudio-vms"
LAST_TVM_FILE="$VM_DIR/.last_tvm"
CFG_DIR="$HOME/.config/aistudio"
MODE_FILE="$CFG_DIR/vm_mode"
CLOUD_CFG="$CFG_DIR/cloud_vm.conf"
mkdir -p "$CFG_DIR"
chmod 700 "$CFG_DIR" 2>/dev/null || true

get_mode() {
  [ -f "$MODE_FILE" ] && cat "$MODE_FILE" || echo "auto"
}

is_heavy_workload() {
  local cmd="$1"
  shift || true
  local first_word="${cmd%% *}"
  local full="$cmd $*"
  local avail_kb
  avail_kb=$(awk '/^MemAvailable:/ {print $2; exit}' /proc/meminfo 2>/dev/null || echo 2000000)
  if [ "${avail_kb:-2000000}" -lt 921600 ]; then
    return 0
  fi
  case "$first_word" in
    docker|docker-compose|podman|kubectl|helm|terraform|ansible|\
    gradle|./gradlew|mvn|cargo|rustc|cmake|ninja|bazel|flutter|\
    ffmpeg|blender|ollama|vllm|whisper)
      return 0 ;;
  esac
  case "$full" in
    *"npm run build"*|*"pnpm build"*|*"yarn build"*|*"make -j"*|*"pytest"*|*"pip install torch"*|*"pip install tensorflow"*)
      return 0 ;;
  esac
  return 1
}

setup_cloud() {
  echo "=== Termux AI Studio — Smart Hybrid Cloud VM Setup ==="
  echo "  [1] GitHub Codespaces (Gratis 60 jam/bln, x86_64 + Docker)"
  echo "  [2] Custom SSH / VPS / PC Rumah (Tailscale / IP)"
  echo "  [3] Set Mode AUTO (ringan di HP, berat/RAM <900MB -> Cloud)"
  echo "  [4] Set Mode LOKAL HP saja (QEMU)"
  echo "  [0] Batal"
  read -rp "Pilih [0-4]: " CH
  case "$CH" in
    1)
      command -v gh >/dev/null 2>&1 || { echo "[!] GitHub CLI (gh) belum terpasang. Jalankan: pkg install gh"; exit 1; }
      gh auth status >/dev/null 2>&1 || gh auth login
      echo "[*] Daftar Codespace aktif kamu:"
      gh codespace list || true
      read -rp "Masukkan nama Codespace (kosongkan untuk pilih interaktif): " CS_NAME
      [[ "$CS_NAME" != -* ]] || { echo "[!] Nama Codespace tidak valid."; exit 1; }
      printf 'CLOUD_TYPE="codespace"\nCS_NAME=%q\n' "$CS_NAME" > "$CLOUD_CFG"
      chmod 600 "$CLOUD_CFG"
      echo "auto" > "$MODE_FILE"
      echo "[tvm] Cloud VM siap! Mode aktif: AUTO (ringan di HP, beban berat -> Codespaces)."
      ;;
    2)
      read -rp "User@Host (contoh: root@100.x.y.z atau ubuntu@vps.kamu): " SSH_TARGET
      [[ -n "$SSH_TARGET" && "$SSH_TARGET" != -* && "$SSH_TARGET" != *[[:space:]]* ]] || { echo "[!] Format User@Host tidak valid."; exit 1; }
      read -rp "Port SSH [22]: " SSH_PORT
      SSH_PORT="${SSH_PORT:-22}"
      [[ "$SSH_PORT" =~ ^[0-9]+$ ]] || { echo "[!] Port SSH harus berupa angka."; exit 1; }
      read -rp "Folder kerja di server [~/work]: " REMOTE_WORK
      REMOTE_WORK="${REMOTE_WORK:-~/work}"
      printf 'CLOUD_TYPE="ssh"\nSSH_TARGET=%q\nSSH_PORT=%q\nREMOTE_WORK=%q\n' "$SSH_TARGET" "$SSH_PORT" "$REMOTE_WORK" > "$CLOUD_CFG"
      chmod 600 "$CLOUD_CFG"
      echo "auto" > "$MODE_FILE"
      echo "[tvm] Cloud VM siap! Mode aktif: AUTO (ringan di HP, beban berat -> $SSH_TARGET:$SSH_PORT)."
      echo "      Tips: jalankan 'ssh-copy-id -p $SSH_PORT $SSH_TARGET' sekali agar login tanpa password."
      ;;
    3) echo "auto" > "$MODE_FILE"; echo "[tvm] Mode diubah ke: AUTO" ;;
    4) echo "local" > "$MODE_FILE"; echo "[tvm] Mode diubah ke: LOCAL (HP saja)" ;;
    *) exit 0 ;;
  esac
}

run_cloud() {
  if [ ! -f "$CLOUD_CFG" ]; then
    echo "[tvm] Cloud VM belum dikonfigurasi. Membuka setup..."
    setup_cloud
    exit 0
  fi
  source "$CLOUD_CFG"
  if [ "$CLOUD_TYPE" = "codespace" ]; then
    command -v gh >/dev/null 2>&1 || { echo "[!] gh belum terpasang (pkg install gh)."; exit 1; }
    local cs_args=()
    [ -n "${CS_NAME:-}" ] && cs_args=(-c "$CS_NAME")
    if [ $# -eq 0 ]; then
      exec gh codespace ssh "${cs_args[@]}"
    elif [ $# -eq 1 ]; then
      exec gh codespace ssh "${cs_args[@]}" -- "$1"
    else
      local qargs=""
      for a in "$@"; do qargs+=" '${a//\'/\'\\\'\'}'"; done
      exec gh codespace ssh "${cs_args[@]}" -- "${qargs# }"
    fi
  else
    command -v ssh >/dev/null 2>&1 || { echo "[!] openssh belum terpasang (pkg install openssh)."; exit 1; }
    local ssh_opts=(-o ConnectTimeout=5 -o ServerAliveInterval=30 -p "${SSH_PORT:-22}")
    if [ $# -eq 0 ]; then
      exec ssh "${ssh_opts[@]}" -- "$SSH_TARGET"
    elif [ $# -eq 1 ]; then
      exec ssh "${ssh_opts[@]}" -- "$SSH_TARGET" "$1"
    else
      local qargs=""
      for a in "$@"; do qargs+=" '${a//\'/\'\\\'\'}'"; done
      exec ssh "${ssh_opts[@]}" -- "$SSH_TARGET" "${qargs# }"
    fi
  fi
}

sync_cloud() {
  local dir="$1"
  [ -f "$CLOUD_CFG" ] || { echo "[!] Jalankan 'tvm cloud' dulu untuk mengatur server."; exit 1; }
  source "$CLOUD_CFG"
  local local_work="$HOME/work"
  [ -d "$local_work" ] || local_work="/sdcard/Workspace"
  if [ "$CLOUD_TYPE" = "codespace" ]; then
    local cs_args=()
    [ -n "${CS_NAME:-}" ] && cs_args=(-c "$CS_NAME")
    if [ "$dir" = "up" ]; then
      exec gh codespace cp -r "${cs_args[@]}" "$local_work/." "remote:~/work/"
    else
      exec gh codespace cp -r "${cs_args[@]}" "remote:~/work/." "$local_work/"
    fi
  else
    local rwork="${REMOTE_WORK:-~/work}"
    if command -v rsync >/dev/null 2>&1; then
      if [ "$dir" = "up" ]; then
        exec rsync -avz -e "ssh -p ${SSH_PORT:-22}" "$local_work/" "${SSH_TARGET}:${rwork}/"
      else
        exec rsync -avz -e "ssh -p ${SSH_PORT:-22}" "${SSH_TARGET}:${rwork}/" "$local_work/"
      fi
    else
      if [ "$dir" = "up" ]; then
        exec scp -r -P "${SSH_PORT:-22}" "$local_work/." "${SSH_TARGET}:${rwork}/"
      else
        exec scp -r -P "${SSH_PORT:-22}" "${SSH_TARGET}:${rwork}/." "$local_work/"
      fi
    fi
  fi
}

MODE=$(get_mode)

if [ $# -eq 0 ]; then
  if [ "$MODE" = "cloud" ]; then
    echo "[tvm] Mode aktif: CLOUD (ketik 'tvm mode auto' atau 'tvm mode local' untuk ubah)"
    run_cloud
  elif [ -f "$LAST_TVM_FILE" ]; then
    LAST=$(cat "$LAST_TVM_FILE")
    echo "[tvm] Mode aktif: ${MODE^^} — menjalankan VM lokal ($LAST)"
    exec pc-emu "$LAST"
  else
    exec pc-emu tvm-store
  fi
fi

case "$1" in
  cloud)
    shift
    if [ $# -eq 0 ]; then setup_cloud; else run_cloud "$@"; fi
    exit 0
    ;;
  mode)
    if [ "${2:-}" = "auto" ] || [ "${2:-}" = "cloud" ] || [ "${2:-}" = "local" ]; then
      echo "$2" > "$MODE_FILE"
      echo "[tvm] Mode Hybrid diubah ke: ${2^^}"
    else
      echo "[tvm] Mode aktif saat ini: $MODE"
      echo "      Pilihan: 'tvm mode auto' (default) | 'tvm mode local' | 'tvm mode cloud'"
    fi
    exit 0
    ;;
  sync-up) sync_cloud up ;;
  sync-down) sync_cloud down ;;
esac

if [ $# -eq 1 ]; then
  case "$1" in
    store) exec pc-emu tvm-store ;;
    alpine|docker|debian|ubuntu|clean) exec pc-emu "$1" ;;
  esac
elif [ "$1" = "clean" ]; then
  exec pc-emu "$@"
fi

if [ "$MODE" = "cloud" ]; then
  run_cloud "$@"
elif [ "$MODE" = "auto" ] && [ -f "$CLOUD_CFG" ] && is_heavy_workload "$@"; then
  run_cloud "$@"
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

if [ "$MODE" = "auto" ] && [ -f "$CLOUD_CFG" ]; then
  run_cloud "$@"
fi

echo "[tvm] Terminal VM belum menyala (mode: $MODE)."
echo "  - Lokal HP : jalankan 'tvm alpine' dulu di sesi baru"
echo "  - Cloud VM : jalankan 'tvm cloud' (otomatis offload beban berat & beban HP ~0%)"
exit 1
