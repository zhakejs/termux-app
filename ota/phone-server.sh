#!/data/data/com.termux.aistudio/files/usr/bin/bash
set -e
BASE_DIR="$HOME/work"
[ -d "$BASE_DIR" ] || BASE_DIR="/sdcard/Workspace"
WEB_DIR="$BASE_DIR/public"
mkdir -p "$WEB_DIR"

get_ip() {
  python3 -c "import socket; s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.connect(('8.8.8.8',80)); print(s.getsockname()[0]); s.close()" 2>/dev/null || echo "127.0.0.1"
}

echo "=== Termux AI Studio — Phone Server ==="
echo "Folder publik terisolasi: $WEB_DIR"
echo "  [1] Web Server Wi-Fi Lokal (port 8080)"
echo "  [2] Web Server + Tunnel HTTPS Publik (cloudflared / localhost.run)"
echo "  [3] SSH Server HP (port 8022)"
echo "  [0] Keluar"
read -rp "Pilih [0-3]: " MODE

SRV_PID=""
cleanup() {
  [ -n "$SRV_PID" ] && kill "$SRV_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

start_http_loopback() {
  python3 -m http.server 8080 --bind 127.0.0.1 --directory "$WEB_DIR" >/dev/null 2>&1 &
  SRV_PID=$!
  sleep 1
  if ! kill -0 "$SRV_PID" 2>/dev/null; then
    echo "[!] Gagal menyalakan HTTP server di 127.0.0.1:8080 (port mungkin sedang dipakai)."
    exit 1
  fi
}

case "$MODE" in
  1)
    IP=$(get_ip)
    echo "[*] Menyalakan HTTP server Wi-Fi di http://${IP}:8080 (Ctrl+C untuk berhenti)"
    exec python3 -m http.server 8080 --directory "$WEB_DIR"
    ;;
  2)
    read -rp "[Keamanan] Tunnel publik akan mengekspos $WEB_DIR ke internet. Lanjutkan? [y/N]: " ans
    case "$ans" in y|Y|yes|YES) ;; *) echo "Dibatalkan."; exit 0 ;; esac
    start_http_loopback
    if command -v cloudflared >/dev/null 2>&1; then
      echo "[*] Membuka tunnel publik via cloudflared..."
      cloudflared tunnel --url http://127.0.0.1:8080
    elif command -v ssh >/dev/null 2>&1; then
      echo "[*] Membuka tunnel HTTPS publik via localhost.run (Ctrl+C untuk berhenti)..."
      ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ServerAliveInterval=30 -R 80:127.0.0.1:8080 nokey@localhost.run
    else
      echo "[!] cloudflared maupun ssh tidak ditemukan. Pasang openssh terlebih dahulu."
      exit 1
    fi
    ;;
  3)
    if ! command -v sshd >/dev/null 2>&1; then
      echo "[!] openssh belum terpasang. Jalankan: pkg install openssh"
      exit 1
    fi
    sshd
    IP=$(get_ip)
    echo "[*] SSH Server aktif di: ssh $(whoami)@${IP} -p 8022"
    echo "    (Jalankan 'passwd' jika belum mengatur kata sandi SSH)"
    ;;
  0|"") exit 0 ;;
  *) echo "[!] Pilihan tidak valid."; exit 1 ;;
esac
