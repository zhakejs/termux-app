#!/usr/bin/env python3
"""Termux AI Studio - Bagi & Terima Proyek Lokal via Wi-Fi/Hotspot (PIN 6 digit)."""
import argparse
import hashlib
import http.server
import json
import os
import secrets
import socket
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

UDP_PORT = 47831
MAGIC = "AISTUDIO_PROJSHARE_V1"

SKIP_DIRS = {
    ".git", "node_modules", "__pycache__", ".venv", "venv",
    ".gradle", "build", ".idea", ".cache", "dist", "target"
}
SKIP_FILES = {
    ".env", ".env.local", ".env.production", "cookies.sqlite",
    "id_rsa", "id_ed25519", "local.properties"
}
SKIP_EXTS = {".key", ".pem", ".jks", ".keystore", ".p12", ".pfx"}


def get_local_ip():
    import re, subprocess
    # 1. Coba baca IPv4 LAN/Hotspot langsung dari interface (jalan meski 100% offline)
    candidates = []
    for cmd in (["ip", "-4", "-o", "addr", "show"], ["ifconfig"]):
        try:
            out = subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL, timeout=2)
            for m in re.finditer(r"(\d+\.\d+\.\d+\.\d+)", out):
                ip = m.group(1)
                if ip.startswith("127.") or ip.startswith("0.") or ip.endswith(".255"):
                    continue
                if ip.startswith(("192.168.", "10.", "172.")):
                    candidates.append(ip)
            if candidates:
                return candidates[0]
        except Exception:
            pass
    # 2. Fallback UDP routing probe (lokal dulu, baru publik)
    for target in ("192.168.43.1", "192.168.1.1", "10.0.0.1", "8.8.8.8"):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect((target, 80))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
        except Exception:
            pass
        finally:
            s.close()
    return "127.0.0.1"


def should_skip(rel_path: Path) -> bool:
    for part in rel_path.parts[:-1]:
        if part in SKIP_DIRS:
            return True
    name = rel_path.name
    if name in SKIP_FILES:
        return True
    if rel_path.suffix.lower() in SKIP_EXTS:
        return True
    return False


def pack_project(src_dir: Path, out_zip: Path):
    count = 0
    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as zf:
        for root, dirs, files in os.walk(src_dir):
            dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
            for fn in files:
                full = Path(root) / fn
                rel = full.relative_to(src_dir)
                if should_skip(rel):
                    continue
                zf.write(full, rel.as_posix())
                count += 1
    h = hashlib.sha256()
    with open(out_zip, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return count, h.hexdigest(), out_zip.stat().st_size


def cmd_send(args):
    src = Path(args.path).resolve()
    if not src.is_dir():
        print(f"Error: folder tidak ditemukan: {src}", flush=True)
        sys.exit(1)

    pin = args.pin or f"{secrets.randbelow(1000000):06d}"
    proj_name = src.name
    tmp_dir = Path(tempfile.mkdtemp(prefix="projshare_"))
    zip_path = tmp_dir / f"{proj_name}.zip"

    print(f"[projshare] Mengemas '{proj_name}'...", flush=True)
    count, sha256, size = pack_project(src, zip_path)
    print(f"[projshare] Siap: {count} file ({size/1024:.1f} KB), SHA256={sha256[:12]}...", flush=True)

    stop_event = threading.Event()
    meta = {
        "name": proj_name,
        "files": count,
        "size": size,
        "sha256": sha256,
    }

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, fmt, *a):
            pass

        def do_GET(self):
            req_pin = self.headers.get("X-Pin", "")
            if not secrets.compare_digest(req_pin, pin):
                self.send_response(403)
                self.end_headers()
                self.wfile.write(b"PIN salah")
                return
            if self.path == "/meta":
                data = json.dumps(meta).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
            elif self.path == "/download":
                self.send_response(200)
                self.send_header("Content-Type", "application/zip")
                self.send_header("Content-Length", str(size))
                self.end_headers()
                with open(zip_path, "rb") as f:
                    for chunk in iter(lambda: f.read(65536), b""):
                        self.wfile.write(chunk)
                print(f"[projshare] Terkirim ke {self.client_address[0]}!", flush=True)
                if args.once:
                    stop_event.set()
            else:
                self.send_response(404)
                self.end_headers()

    httpd = http.server.ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    actual_port = httpd.server_address[1]
    ip = get_local_ip()

    def beacon():
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        payload = json.dumps({
            "magic": MAGIC,
            "ip": ip,
            "port": actual_port,
            "name": proj_name,
        }).encode("utf-8")
        while not stop_event.is_set():
            try:
                targets = ["255.255.255.255"]
                if ip.count(".") == 3 and not ip.startswith("127."):
                    targets.append(ip.rsplit(".", 1)[0] + ".255")
                for dst in targets:
                    try:
                        sock.sendto(payload, (dst, UDP_PORT))
                    except Exception:
                        pass
            except Exception:
                pass
            stop_event.wait(1.0)
        sock.close()

    t_beacon = threading.Thread(target=beacon, daemon=True)
    t_beacon.start()

    print("", flush=True)
    print("==========================================", flush=True)
    print(f"  PROYEK : {proj_name}", flush=True)
    print(f"  PIN    : {pin}", flush=True)
    print(f"  ALAMAT : {ip}:{actual_port}", flush=True)
    print("==========================================", flush=True)
    print("Di HP teman, pilih menu 'Terima Proyek' lalu masukkan PIN.", flush=True)
    print("Jika beda subnet/hotspot, pakai: projshare recv --ip "
          f"{ip}:{actual_port} --pin {pin}", flush=True)
    print("Tekan Ctrl+C untuk berhenti.", flush=True)

    httpd.timeout = 0.5
    try:
        while not stop_event.is_set():
            httpd.handle_request()
    except KeyboardInterrupt:
        print("\n[projshare] Dihentikan.", flush=True)
    finally:
        stop_event.set()
        httpd.server_close()
        try:
            zip_path.unlink(missing_ok=True)
            tmp_dir.rmdir()
        except Exception:
            pass


def discover_sender(timeout=10.0):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("", UDP_PORT))
    except Exception:
        sock.close()
        return None
    sock.settimeout(1.0)
    deadline = time.time() + timeout
    print(f"[projshare] Memindai pengirim di Wi-Fi/Hotspot ({int(timeout)}d)...", flush=True)
    try:
        while time.time() < deadline:
            try:
                data, addr = sock.recvfrom(4096)
                info = json.loads(data.decode("utf-8", errors="ignore"))
                if info.get("magic") == MAGIC:
                    host = info.get("ip") or addr[0]
                    port = int(info["port"])
                    print(f"[projshare] Ditemukan '{info.get('name')}' di {host}:{port}", flush=True)
                    return f"{host}:{port}"
            except socket.timeout:
                continue
            except Exception:
                continue
    finally:
        sock.close()
    return None


def cmd_recv(args):
    target = args.ip
    if not target:
        target = discover_sender(timeout=args.timeout)
        if not target:
            print("[projshare] Tidak ada pengirim terdeteksi lewat broadcast.", flush=True)
            target = input("Masukkan IP:PORT pengirim (contoh 192.168.43.1:12345): ").strip()
            if not target:
                sys.exit(1)

    pin = args.pin
    if not pin:
        pin = input("Masukkan PIN 6 digit: ").strip()
    if not pin:
        print("Error: PIN wajib diisi.", flush=True)
        sys.exit(1)

    base = f"http://{target}"
    headers = {"X-Pin": pin}
    try:
        req = urllib.request.Request(f"{base}/meta", headers=headers)
        with urllib.request.urlopen(req, timeout=10) as resp:
            meta = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        print(f"[projshare] Gagal ({e.code}): PIN salah atau ditolak.", flush=True)
        sys.exit(1)
    except Exception as e:
        print(f"[projshare] Gagal terhubung ke {base}: {e}", flush=True)
        sys.exit(1)

    proj_name = Path(meta["name"]).name or "project_received"
    out_dir = Path(args.out).resolve() / proj_name
    out_dir.mkdir(parents=True, exist_ok=True)

    _tf = tempfile.NamedTemporaryFile(delete=False, suffix=".zip", prefix="projshare_dl_")
    _tf.close()
    tmp_zip = Path(_tf.name)
    print(f"[projshare] Mengunduh '{proj_name}' ({meta['size']/1024:.1f} KB)...", flush=True)
    h = hashlib.sha256()
    try:
        req = urllib.request.Request(f"{base}/download", headers=headers)
        with urllib.request.urlopen(req, timeout=60) as resp, open(tmp_zip, "wb") as f:
            while True:
                chunk = resp.read(65536)
                if not chunk:
                    break
                f.write(chunk)
                h.update(chunk)
    except Exception as e:
        print(f"[projshare] Gagal mengunduh: {e}", flush=True)
        tmp_zip.unlink(missing_ok=True)
        sys.exit(1)

    if h.hexdigest() != meta["sha256"]:
        print("[projshare] ERROR: SHA-256 tidak cocok! File korup.", flush=True)
        tmp_zip.unlink(missing_ok=True)
        sys.exit(1)

    with zipfile.ZipFile(tmp_zip, "r") as zf:
        for member in zf.infolist():
            dest = (out_dir / member.filename).resolve()
            if os.path.commonpath([str(out_dir), str(dest)]) != str(out_dir):
                continue
            zf.extract(member, out_dir)
    tmp_zip.unlink(missing_ok=True)
    print(f"[projshare] SUKSES! SHA-256 valid. Proyek tersimpan di: {out_dir}", flush=True)


def main():
    p = argparse.ArgumentParser(prog="projshare")
    sub = p.add_subparsers(dest="cmd", required=True)

    ps = sub.add_parser("send", help="Bagikan folder proyek via Wi-Fi/Hotspot")
    ps.add_argument("path", nargs="?", default=".")
    ps.add_argument("--port", type=int, default=0)
    ps.add_argument("--pin", default=None)
    ps.add_argument("--once", action="store_true")
    ps.set_defaults(func=cmd_send)

    pr = sub.add_parser("recv", help="Terima folder proyek via Wi-Fi/Hotspot")
    pr.add_argument("--ip", default=None, help="IP:PORT pengirim")
    pr.add_argument("--pin", default=None, help="PIN 6 digit")
    pr.add_argument("--out", default=".", help="Folder tujuan")
    pr.add_argument("--timeout", type=float, default=10.0)
    pr.set_defaults(func=cmd_recv)

    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
