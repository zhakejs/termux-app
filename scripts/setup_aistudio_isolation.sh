#!/usr/bin/env bash
set -euo pipefail

ISOLATE_PKG="${1:-true}"
NEW_PKG="com.termux.aistudio"
NEW_APP_NAME="Termux AI Studio"

echo "==> Menyiapkan Termux AI Studio (ISOLATE_PKG=${ISOLATE_PKG})"

python3 - "$ISOLATE_PKG" "$NEW_PKG" "$NEW_APP_NAME" << 'PYEOF'
import os
import re
import sys

isolate = sys.argv[1].lower() == "true"
new_pkg = sys.argv[2]
new_name = sys.argv[3]
target_pkg = new_pkg if isolate else "com.termux"

def read_file(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()

def write_file(path, content):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(content)

# 1. Patch app/build.gradle
gradle_path = "app/build.gradle"
if os.path.exists(gradle_path):
    g = read_file(gradle_path)
    if isolate:
        if 'applicationId "' not in g:
            g = g.replace(
                'defaultConfig {\n',
                f'defaultConfig {{\n        applicationId "{new_pkg}"\n',
                1
            )
        else:
            g = re.sub(r'applicationId\s+"[^"]+"', f'applicationId "{new_pkg}"', g)
    else:
        g = re.sub(r'\n[ \t]*applicationId\s+"[^"]+"', '', g)

    g = re.sub(
        r'manifestPlaceholders\.TERMUX_PACKAGE_NAME\s*=\s*"[^"]+"',
        f'manifestPlaceholders.TERMUX_PACKAGE_NAME = "{target_pkg}"',
        g
    )
    g = re.sub(
        r'manifestPlaceholders\.TERMUX_APP_NAME\s*=\s*"[^"]+"',
        f'manifestPlaceholders.TERMUX_APP_NAME = "{new_name}"',
        g
    )
    g = g.replace('"termux-app_"', '"termux-ai-studio_"')
    write_file(gradle_path, g)
    print(f"[OK] app/build.gradle diperbarui -> {target_pkg}")

# 2. Patch TermuxConstants.java (jaga 7 konstanta nama kelas Java tetap di namespace com.termux!)
const_path = "termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java"
if os.path.exists(const_path):
    c = read_file(const_path)
    c = re.sub(
        r'public static final String TERMUX_PACKAGE_NAME = "[^"]+";',
        f'public static final String TERMUX_PACKAGE_NAME = "{target_pkg}";',
        c
    )
    c = re.sub(
        r'public static final String TERMUX_APP_NAME = "[^"]+";',
        f'public static final String TERMUX_APP_NAME = "{new_name}";',
        c
    )
    # 7 konstanta nama kelas komponen HARUS tetap memakai namespace "com.termux"
    class_const_fixes = [
        ("BUILD_CONFIG_CLASS_NAME", '".BuildConfig"'),
        ("FILE_SHARE_RECEIVER_ACTIVITY_CLASS_NAME", '".app.api.file.FileShareReceiverActivity"'),
        ("FILE_VIEW_RECEIVER_ACTIVITY_CLASS_NAME", '".app.api.file.FileViewReceiverActivity"'),
        ("TERMUX_ACTIVITY_NAME", '".app.TermuxActivity"'),
        ("TERMUX_SETTINGS_ACTIVITY_NAME", '".app.activities.SettingsActivity"'),
        ("TERMUX_SERVICE_NAME", '".app.TermuxService"'),
        ("RUN_COMMAND_SERVICE_NAME", '".app.RunCommandService"'),
    ]
    for const_name, suffix in class_const_fixes:
        c = re.sub(
            rf'(public static final String {const_name} = )TERMUX_PACKAGE_NAME \+ {re.escape(suffix)};',
            rf'\1"com.termux" + {suffix};',
            c
        )
    write_file(const_path, c)
    print(f"[OK] TermuxConstants.java diperbarui -> {target_pkg} (class names pinned ke com.termux)")

# 3. Patch strings.xml di app/ dan termux-shared/ (termasuk XML <!ENTITY>)
for strings_path in [
    "app/src/main/res/values/strings.xml",
    "termux-shared/src/main/res/values/strings.xml",
]:
    if os.path.exists(strings_path):
        s = read_file(strings_path)
        s = re.sub(
            r'<!ENTITY TERMUX_PACKAGE_NAME "[^"]*">',
            f'<!ENTITY TERMUX_PACKAGE_NAME "{target_pkg}">',
            s
        )
        s = re.sub(
            r'<!ENTITY TERMUX_APP_NAME "[^"]*">',
            f'<!ENTITY TERMUX_APP_NAME "{new_name}">',
            s
        )
        s = re.sub(
            r'<!ENTITY TERMUX_PREFIX_DIR_PATH "[^"]*">',
            f'<!ENTITY TERMUX_PREFIX_DIR_PATH "/data/data/{target_pkg}/files/usr">',
            s
        )
        s = re.sub(
            r'<string name="application_name">[^<]*</string>',
            f'<string name="application_name">{new_name}</string>',
            s
        )
        write_file(strings_path, s)
        print(f"[OK] {strings_path} diperbarui.")

# 4. Patch app/src/main/res/xml/shortcuts.xml (targetPackage + failsafe extra)
shortcuts_path = "app/src/main/res/xml/shortcuts.xml"
if os.path.exists(shortcuts_path):
    sc = read_file(shortcuts_path)
    sc = re.sub(
        r'android:targetPackage="[^"]+"',
        f'android:targetPackage="{target_pkg}"',
        sc
    )
    sc = re.sub(
        r'android:name="[^"]+\.app\.failsafe_session"',
        f'android:name="{target_pkg}.app.failsafe_session"',
        sc
    )
    write_file(shortcuts_path, sc)
    print(f"[OK] shortcuts.xml diperbarui -> {target_pkg}")

# 5. Patch AndroidManifest.xml (adjustResize + largeHeap untuk bootstrap besar + WebView)
manifest_path = "app/src/main/AndroidManifest.xml"
if os.path.exists(manifest_path):
    m = read_file(manifest_path)
    if 'android:windowSoftInputMode' not in m:
        m = m.replace(
            'android:name=".app.TermuxActivity"',
            'android:name=".app.TermuxActivity"\n            android:windowSoftInputMode="adjustResize"',
            1
        )
    if 'android:largeHeap' not in m:
        m = m.replace(
            'android:name=".app.TermuxApplication"',
            'android:name=".app.TermuxApplication"\n        android:largeHeap="true"',
            1
        )
    write_file(manifest_path, m)
    print("[OK] AndroidManifest.xml diperbarui.")

# 6. Patch TermuxTerminalViewClient.java secara bedah aman (fix keyboard Boss/WebView & tombol Back WebView)
tvc_path = "app/src/main/java/com/termux/app/terminal/TermuxTerminalViewClient.java"
if os.path.exists(tvc_path):
    tvc = read_file(tvc_path)
    changed = False

    if "isShowingWebView()" not in tvc:
        new_tvc, n = re.subn(
            r'(public boolean shouldBackButtonBeMappedToEscape\(\)\s*\{\s*)(return mActivity\.getProperties\(\)\.isBackKeyTheEscapeKey\(\);)',
            r'\1if (mActivity.getAiStudioController() != null && mActivity.getAiStudioController().isShowingWebView()) {\n            return false;\n        }\n        \2',
            tvc,
            count=1
        )
        if n > 0:
            tvc = new_tvc
            changed = True

    if "aistudio_boss_input" not in tvc:
        old_focus_call = "KeyboardUtils.setSoftKeyboardVisibility(getShowSoftKeyboardRunnable(), mActivity, mActivity.getTerminalView(), hasFocus || textInputViewHasFocus);"
        new_focus_call = (
            "if (hasFocus || textInputViewHasFocus) {\n"
            "                    KeyboardUtils.setSoftKeyboardVisibility(getShowSoftKeyboardRunnable(), mActivity, mActivity.getTerminalView(), true);\n"
            "                } else {\n"
            "                    mActivity.getTerminalView().removeCallbacks(getShowSoftKeyboardRunnable());\n"
            "                    view.post(() -> {\n"
            "                        View focused = mActivity.getCurrentFocus();\n"
            "                        boolean keepKeyboardOpen = focused != null && (\n"
            "                            focused == mActivity.getTerminalView()\n"
            "                            || focused.getId() == R.id.terminal_toolbar_text_input\n"
            "                            || focused.getId() == R.id.aistudio_boss_input\n"
            "                            || focused instanceof EditText\n"
            "                            || focused instanceof android.webkit.WebView\n"
            "                        );\n"
            "                        if (!keepKeyboardOpen) {\n"
            "                            KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());\n"
            "                        }\n"
            "                    });\n"
            "                }"
        )
        if old_focus_call in tvc:
            tvc = tvc.replace(old_focus_call, new_focus_call, 1)
            changed = True

    if changed:
        write_file(tvc_path, tvc)
        print("[OK] TermuxTerminalViewClient.java ditambal (fix keyboard Boss/WebView & Back).")
    else:
        print("[INFO] TermuxTerminalViewClient.java sudah terpasang patch.")

# 7. Patch app/proguard-rules.pro
pg_path = "app/proguard-rules.pro"
pg_rule = (
    "\n# Termux AI Studio WebView JS Bridge\n"
    "-keepattributes JavascriptInterface\n"
    "-keepclassmembers class com.termux.app.aistudio.** {\n"
    "    @android.webkit.JavascriptInterface <methods>;\n"
    "}\n"
)
pg = read_file(pg_path) if os.path.exists(pg_path) else ""
if "com.termux.app.aistudio" not in pg:
    write_file(pg_path, pg + "\n" + pg_rule)
    print("[OK] proguard-rules.pro diperbarui.")
PYEOF
