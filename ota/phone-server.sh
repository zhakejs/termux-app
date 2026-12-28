#!/usr/bin/env bash
set -e
echo "============================================"
echo "   Termux AI Studio - HP Jadi Server"
echo "============================================"
echo " 1) Web / File Server Lokal (Wi-Fi Port 8080)"
echo " 2) Server Publik ke Internet (HTTPS gratis)"
echo " 3) SSH Server Remote Control (Port 8022)"
echo " 0) Keluar"
echo "============================================"
CHOICE="${1:-}"
if [ -z "$CHOICE" ]; then
  read -rp "Pilih mode [0-3]: " CHOICE
fi

get_ip() {
  python3 -c "import socket; s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.connect(('8.8.8.8',80)); print(s.getsockname()[0]); s.close()" 2>/dev/null || echo "127.0.0.1"
}

case "$CHOICE" in
  1|local)
    DIR="${2:-$HOME/work}"
    [ -d "$DIR" ] || DIR="$HOME"
    IP=$(get_ip)
    echo "[Server Lokal] Folder: $DIR"
    echo "Buka dari HP/Laptop 1 Wi-Fi: http://$IP:8080"
    echo "Tekan Ctrl+C untuk berhenti."
    cd "$DIR" && python3 -m http.server 8080 --bind 0.0.0.0
    ;;
  2|public)
    DIR="${2:-$HOME/work}"
    [ -d "$DIR" ] || DIR="$HOME"
    echo "[Server Publik] Folder: $DIR (Port 8080 -> Tunnel HTTPS Publik)"
    echo "Tekan Ctrl+C untuk berhenti."
    (cd "$DIR" && python3 -m http.server 8080 --bind 127.0.0.1 >/dev/null 2>&1) &
    SRV_PID=$!
    trap "kill $SRV_PID 2>/dev/null || true" EXIT
    sleep 1
    if command -v cloudflared >/dev/null 2>&1; then
      cloudflared tunnel --url http://127.0.0.1:8080
    elif command -v ssh >/dev/null 2>&1; then
      echo "Membuka tunnel publik gratis via localhost.run (tunggu link https://... muncul)..."
      ssh -o StrictHostKeyChecking=no -R 80:localhost:8080 nokey@localhost.run
    else
      echo "[!] Butuh 'openssh' atau 'cloudflared'. Jalankan 'pkg install openssh' dulu."
      exit 1
    fi
    ;;
  3|ssh)
    if ! command -v sshd >/dev/null 2>&1; then
      echo "[!] OpenSSH belum terpasang. Jalankan 'pkg install openssh' dulu."
      exit 1
    fi
    IP=$(get_ip)
    USER_NAME=$(whoami)
    sshd
    echo "[SSH Server] Aktif! Login dari PC/Laptop:"
    echo "  ssh $USER_NAME@$IP -p 8022"
    echo "  (Set password dulu pakai perintah 'passwd' jika belum pernah.)"
    ;;
  0) exit 0 ;;
  *) echo "Pilihan tidak dikenal: $CHOICE" ;;
esac
