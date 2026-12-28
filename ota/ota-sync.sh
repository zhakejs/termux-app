#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
BASE="https://raw.githubusercontent.com/zhakejs/termux-app/master/ota"
mkdir -p "$HOME/.local/bin"

INIT_PROP="$PREFIX/etc/profile.d/init-termux-properties.sh"
if [ -f "$INIT_PROP" ] && grep -q "/data/data/com.termux/files/" "$INIT_PROP" 2>/dev/null; then
  sed -i 's|/data/data/com.termux/files/home|$HOME|g; s|/data/data/com.termux/files/usr|$PREFIX|g' "$INIT_PROP" 2>/dev/null || true
fi

OK_CNT=0
FAIL_CNT=0
dl() {
  local url="$1" dest="$2" exec_flag="$3"
  local tmp="${dest}.tmp"
  if curl -fsSL --max-time 15 "${url}?t=$(date +%s)" -o "$tmp" 2>/dev/null && [ -s "$tmp" ]; then
    if [ "$exec_flag" = "1" ]; then
      head -n1 "$tmp" | grep -q '^#!' || { rm -f "$tmp"; FAIL_CNT=$((FAIL_CNT + 1)); echo "[!] File bukan skrip valid: $url" >&2; return 0; }
      chmod +x "$tmp"
    fi
    mv -f "$tmp" "$dest"
    OK_CNT=$((OK_CNT + 1))
  else
    rm -f "$tmp" 2>/dev/null || true
    FAIL_CNT=$((FAIL_CNT + 1))
    echo "[!] Gagal mengunduh: $url" >&2
  fi
}

dl "$BASE/motd.txt" "$PREFIX/etc/motd" 0
if [ "$PREFIX" = "/data/data/com.termux.aistudio/files/usr" ]; then
  dl "$BASE/pkg-wrapper.sh" "$HOME/.local/bin/pkg" 1
fi
for item in ai-hub pc-emu tvm vm phone-server ota-sync; do
  dl "$BASE/${item}.sh" "$HOME/.local/bin/${item}" 1
done

touch "$HOME/.bashrc"
if ! grep -q 'HOME/.local/bin' "$HOME/.bashrc" 2>/dev/null; then
  echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.bashrc"
fi

python3 - << 'PY'
import os, re
p = os.path.expanduser("~/.bashrc")
s = open(p).read()
s = re.sub(r'\n?# AISTUDIO_AUTO_ROUTE_START.*?# AISTUDIO_AUTO_ROUTE_END\n?', '\n', s, flags=re.S)
s = re.sub(r'\n?# AISTUDIO_AUTO_ROUTE_V[0-9]+\n.*?command_not_found_handle\(\) \{.*?\n\}\n?', '\n', s, flags=re.S)
s = re.sub(r'\n{3,}', '\n\n', s)
open(p, "w").write(s.rstrip() + "\n")
PY

cat >> "$HOME/.bashrc" << 'ROUTE_EOF'

# AISTUDIO_AUTO_ROUTE_START
_aistudio_shq() {
  local s="$1"
  printf "'%s'" "${s//\'/\'\\\'\'}"
}
_aistudio_is_heavy() {
  local cmd="$1"
  shift || true
  local first_word="${cmd%% *}"
  local full="$cmd $*"
  local avail_kb
  avail_kb=$(awk '/^MemAvailable:/ {print $2; exit}' /proc/meminfo 2>/dev/null || echo 2000000)
  [ "${avail_kb:-2000000}" -lt 921600 ] && return 0
  case "$first_word" in
    docker|docker-compose|podman|kubectl|helm|terraform|ansible|\
    gradle|./gradlew|mvn|cargo|rustc|cmake|ninja|bazel|flutter|\
    ffmpeg|blender|ollama|vllm|whisper) return 0 ;;
  esac
  case "$full" in
    *"npm run build"*|*"pnpm build"*|*"yarn build"*|*"make -j"*|*"pytest"*|*"pip install torch"*|*"pip install tensorflow"*) return 0 ;;
  esac
  return 1
}
_aistudio_try_cloud() {
  local qcmd="$1" qargs="$2" allow_cs="${3:-0}"
  [ -f "$HOME/.config/aistudio/cloud_vm.conf" ] || return 127
  local CLOUD_TYPE="" SSH_TARGET="" SSH_PORT="22" CS_NAME=""
  source "$HOME/.config/aistudio/cloud_vm.conf" 2>/dev/null || return 127
  if [ "$CLOUD_TYPE" = "ssh" ] && [ -n "$SSH_TARGET" ] && command -v ssh >/dev/null 2>&1; then
    if ssh -o BatchMode=yes -o ConnectTimeout=2 -p "$SSH_PORT" -- "$SSH_TARGET" "command -v -- $qcmd >/dev/null 2>&1" 2>/dev/null; then
      ssh -o ConnectTimeout=3 -p "$SSH_PORT" -- "$SSH_TARGET" "$qcmd$qargs"
      return $?
    fi
  elif [ "$allow_cs" = "1" ] && [ "$CLOUD_TYPE" = "codespace" ] && command -v gh >/dev/null 2>&1; then
    local cs_args=()
    [ -n "$CS_NAME" ] && cs_args=(-c "$CS_NAME")
    gh codespace ssh "${cs_args[@]}" -- "$qcmd$qargs"
    return $?
  fi
  return 127
}
command_not_found_handle() {
  local cmd="$1"
  shift
  local qcmd qargs="" pd_bin="" rp="" deb_cwd="" vm_mode="auto" rc=0
  qcmd=$(_aistudio_shq "$cmd")
  for a in "$@"; do qargs+=" $(_aistudio_shq "$a")"; done
  [ -f "$HOME/.config/aistudio/vm_mode" ] && vm_mode=$(cat "$HOME/.config/aistudio/vm_mode" 2>/dev/null || echo "auto")

  if [ "$vm_mode" = "cloud" ] || { [ "$vm_mode" = "auto" ] && _aistudio_is_heavy "$cmd" "$@"; }; then
    rc=0; _aistudio_try_cloud "$qcmd" "$qargs" 1 || rc=$?
    [ "$rc" -ne 127 ] && return "$rc"
  fi
  if command -v tux >/dev/null 2>&1; then
    if tux "command -v -- $qcmd >/dev/null 2>&1" 2>/dev/null; then
      tux "$qcmd$qargs"
      return $?
    fi
  fi
  pd_bin=$(command -v pd 2>/dev/null || command -v proot-distro 2>/dev/null || true)
  if [ -n "$pd_bin" ]; then
    if "$pd_bin" login debian -- bash -c "command -v -- $qcmd >/dev/null 2>&1" 2>/dev/null; then
      rp=$(pwd -P 2>/dev/null || printf '%s' "$PWD")
      case "$rp" in
        /sdcard|/sdcard/*|/storage/emulated/0|/storage/emulated/0/*)
          deb_cwd="${rp/#\/storage\/emulated\/0/\/sdcard}"
          ;;
      esac
      if [ -n "$deb_cwd" ]; then
        "$pd_bin" login debian --shared-tmp --bind /sdcard:/sdcard -- bash -c 'cd "$1" 2>/dev/null; shift; exec "$@"' _ "$deb_cwd" "$cmd" "$@"
      else
        "$pd_bin" login debian --shared-tmp --bind /sdcard:/sdcard -- "$cmd" "$@"
      fi
      return $?
    fi
  fi
  if command -v ssh >/dev/null 2>&1 && (echo >/dev/tcp/127.0.0.1/2222) 2>/dev/null; then
    local ssh_opts=(-o BatchMode=yes -o ConnectTimeout=1 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -p 2222)
    if ssh "${ssh_opts[@]}" root@127.0.0.1 "command -v -- $qcmd >/dev/null 2>&1" 2>/dev/null; then
      ssh -o ConnectTimeout=2 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -p 2222 root@127.0.0.1 "$qcmd$qargs"
      return $?
    fi
  fi
  if [ "$vm_mode" = "auto" ]; then
    rc=0; _aistudio_try_cloud "$qcmd" "$qargs" 0 || rc=$?
    [ "$rc" -ne 127 ] && return "$rc"
  fi
  echo "bash: $cmd: command not found" >&2
  return 127
}
# AISTUDIO_AUTO_ROUTE_END
ROUTE_EOF

if [ "$FAIL_CNT" -gt 0 ]; then
  echo "[Live OTA] Selesai sebagian ($OK_CNT berhasil, $FAIL_CNT gagal). Cek koneksi internet lalu jalankan 'ota-sync' lagi."
else
  echo "[Live OTA] Sinkron selesai! ($OK_CNT file terverifikasi)."
fi
