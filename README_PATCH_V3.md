# Termux AI Studio v3 — Forensic Bugfix Patch

Paket ini menambal seluruh 18 bug CRITICAL, HIGH, dan MEDIUM hasil audit forensik 6 modul repositori:

1. **Isolasi Paket (`com.termux.aistudio`):**
   - Menjaga 7 konstanta nama kelas Java di `TermuxConstants.java` tetap pada namespace `com.termux`.
   - Menambal `shortcuts.xml` (`targetPackage` + `failsafe_session` extra) dan XML `<!ENTITY>` di `app/` & `termux-shared/strings.xml`.
   - Menambahkan `android:largeHeap="true"` di `AndroidManifest.xml` (anti-OOM saat ekstrak bootstrap kustom + WebView).
2. **Keyboard & Layar Login WebView:**
   - Memperbaiki listener fokus `TermuxTerminalViewClient.java` agar keyboard tidak langsung menutup saat mengetik di `Perintah Boss` atau form login WebView.
   - Mode `Web/Login` otomatis memperluas area WebView ke 80% agar nyaman saat login, dan kembali ke 45%/55% di mode `Chat AI`.
   - Tombol Back saat di `Web/Login` tidak dicegat oleh `TerminalView`.
3. **OAuth Popup & Keamanan RCE:**
   - `onCreateWindow` memakai overlay popup WebView sungguhan (menjaga `window.opener` OAuth Google/SSO & bebas memory leak).
   - Validasi allowlist domain AI resmi sebelum mengizinkan akses `@JavascriptInterface`; tautan luar dibuka di browser sistem.
   - Konfirmasi dialog pada tombol `Run` manual; blokir `rm -r -f`, `curl|bash`, `base64 -d|bash`.
4. **Otomatisasi DOM & Eksekusi PTY:**
   - Selector respons dipisah per-platform (Gemini, ChatGPT, DeepSeek, Claude) + stabilisasi 2-siklus + tanpa fallback kode lama.
   - Input prompt memakai `execCommand('insertText')` agar dibaca state ProseMirror/Quill.
   - Eksekusi multi-baris ditulis ke `~/.aistudio_exec.sh` di background thread (`set -e`, anti-ANR `ByteQueue` 4 KB, aman komentar `#`/`;`, cek `getPid() > 0`).
5. **Orkestrator, Quick-Trigger & CI:**
   - Scan konteks Termux di background thread; Clipboard/Manual tidak memicu Self-Heal misi lama; Self-Heal menghormati auditor aktif.
   - `FileObserver` Quick-Trigger otomatis dipasang ulang setelah bootstrap membuat `$HOME` & `~/bin`, plus shell-quoting path berspasi.
   - Mirror Savannah mencakup `gnu` + `nongnu`; `assembleRelease` fallback signing `testkey`.

## Cara Pasang di Termux
```bash
cd ~/termux-app
unzip -o ~/storage/downloads/termux-ai-studio-v3-fix.zip -d .
chmod +x scripts/setup_aistudio_isolation.sh
bash scripts/setup_aistudio_isolation.sh true
git add -A
git commit -m "fix: Termux AI Studio v3 forensic bugfixes"
git push origin master
```
