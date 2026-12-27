# Termux AI Studio (`com.termux.aistudio`)

Fork kustom dari [Termux](https://github.com/termux/termux-app) dengan **workspace Multi-AI** (Gemini, DeepSeek, Claude, ChatGPT) yang terhubung langsung ke terminal Linux di Android, **Mode Cepat**, **Mode Sidang** (kolaborasi & perbaikan error otomatis), installer **APK/XAPK/APKS/APKM** bawaan, serta pelindung perintah berbahaya (`TerminalSecurityGuard`).

> **Catatan Penting Sebelum Instal:**
> - **Butuh Termux Standar (`com.termux`):** Aplikasi ini memakai package name terpisah (`com.termux.aistudio`) agar bisa dipasang berdampingan tanpa menimpa Termux resmi. Untuk fitur **Smart Fallback & `pkg install` otomatis lewat AI**, pasang **Termux standar** (dari F-Droid/GitHub) dan aktifkan `allow-external-apps=true` di `~/.termux/termux.properties`.
> - **Mau Linux Penuh (`apt install` mandiri tanpa Termux standar)?** Jalankan skrip 1 baris di bawah untuk memasang `proot`, `tmux`, `tree`, dan `proot-distro`.

## Download APK
Unduh APK terbaru langsung di **[GitHub Releases](https://github.com/zhakejs/termux-app/releases/latest)** (`Termux-AI-Studio-arm64-v8a.apk`).

## Fitur Utama
- **Multi-AI Terminal Workspace:** Gemini, DeepSeek, Claude, dan ChatGPT langsung di samping terminal.
- **Mode Cepat & Mode Sidang:** Eksekusi 1 langkah atau diskusi multi-AI untuk membaca dan memperbaiki error otomatis.
- **Bootstrap Kustom `aarch64`:** Sudah membawa `bash`, `git`, `python3`, `nano`, `openssh`, `jq`.
- **Native Package Installer:** Instal `.apk`, `.xapk`, `.apks`, dan `.apkm` langsung dari menu.
- **Keamanan Terminal (`TerminalSecurityGuard`):** Otomatis memblokir perintah destruktif dari AI (`rm -rf`, *fork bomb*, `dd`, `mkfs`, dll.).

## Aktifkan Linux Debian Penuh (`proot-distro`, `tmux`, `tree`)
Buka **Termux AI Studio**, lalu jalankan 1 baris ini:

```bash
curl -fsSL [https://raw.githubusercontent.com/zhakejs/termux-app/master/scripts/setup-proot.sh](https://raw.githubusercontent.com/zhakejs/termux-app/master/scripts/setup-proot.sh) | bash
```

Setelah selesai, pasang dan masuk ke Debian Linux penuh:

```bash
proot-distro install debian && proot-distro login debian
```

Di dalam Debian (`root@localhost:~#`), kamu bebas memakai `apt update && apt install` secara mandiri.
