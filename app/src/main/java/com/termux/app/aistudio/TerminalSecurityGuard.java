package com.termux.app.aistudio;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Filter keamanan perintah terminal dan sanitasi karakter sebelum dieksekusi ke PTY.
 */
public final class TerminalSecurityGuard {

    private static final Pattern[] DANGEROUS_PATTERNS = new Pattern[] {
        Pattern.compile("\\brm\\s+[^\\n]*(?:-[a-zA-Z]*[rR][a-zA-Z]*[fF]|-[a-zA-Z]*[fF][a-zA-Z]*[rR]|--recursive[^\\n]*--force|--force[^\\n]*--recursive)\\b"),
        Pattern.compile("\\brm\\s+[^\\n]*-[a-zA-Z]*[rR]\\b[^\\n]*\\s+-[a-zA-Z]*[fF]\\b"),
        Pattern.compile("\\brm\\s+[^\\n]*-[a-zA-Z]*[fF]\\b[^\\n]*\\s+-[a-zA-Z]*[rR]\\b"),
        Pattern.compile("\\brm\\s+[^\\n]*--no-preserve-root\\b"),
        Pattern.compile("\\brm\\s+[^\\n]*-[a-zA-Z]*[rR][a-zA-Z]*\\s+(/\\s*$|/system|/data|/sdcard|\\$HOME|\\$PREFIX|~(?:/\\s*|\\s*$)|\\*)"),
        Pattern.compile("\\bmkfs(\\.[a-z0-9]+)?\\b"),
        Pattern.compile("\\bdd\\s+[^\\n]*of=/dev/"),
        Pattern.compile(">\\s*/dev/(sd[a-z]|block/|mmcblk|nvme)"),
        Pattern.compile(":\\(\\)\\s*\\{\\s*:\\s*\\|\\s*:\\s*&\\s*\\}\\s*;\\s*:"),
        Pattern.compile("\\bchmod\\s+-R\\s+777\\s+/\\b"),
        Pattern.compile("\\b(?:curl|wget)\\b[^\\n|]*\\|\\s*(?:sudo\\s+)?(?:ba|z|da|a)?sh\\b"),
        Pattern.compile("\\bbase64\\s+(?:-d|--decode)\\b[^\\n|]*\\|\\s*(?:sudo\\s+)?(?:ba|z|da|a)?sh\\b")
    };

    private static final Set<String> NON_SHELL_LANGUAGES = new HashSet<>(Arrays.asList(
        "python", "py", "python3", "java", "kotlin", "kt", "javascript", "js", "jsx",
        "typescript", "ts", "tsx", "html", "xml", "css", "scss", "json", "yaml", "yml",
        "sql", "c", "cpp", "c++", "csharp", "cs", "go", "golang", "rust", "rs", "ruby",
        "php", "swift", "dart", "gdscript", "glsl", "markdown", "md", "diff", "toml", "ini"
    ));

    private TerminalSecurityGuard() {}

    public static String sanitizeCode(String raw) {
        if (raw == null) return "";
        return raw.replace('\u00A0', ' ')
            .replace("\u200B", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim();
    }

    public static boolean isShellLanguage(String language) {
        if (language == null) return true;
        String lower = language.toLowerCase(Locale.US).trim();
        if (lower.isEmpty()) return true;

        if (lower.contains("bash") || lower.contains("shell") || lower.contains("zsh")
            || lower.contains("console") || lower.contains("termux") || lower.equals("sh")
            || lower.equals("cmd") || lower.equals("posix")) {
            return true;
        }

        String[] tokens = lower.split("[\\s,;]+");
        for (String tok : tokens) {
            String clean = tok.replaceFirst("^(?:language-|lang-)", "");
            if (clean.equals("sh") || clean.equals("bash") || clean.equals("shell") || clean.equals("zsh")) {
                return true;
            }
            if (NON_SHELL_LANGUAGES.contains(clean)) {
                return false;
            }
        }
        return true;
    }

    public static String findDangerReason(String command) {
        if (command == null || command.trim().isEmpty()) return null;
        for (Pattern pattern : DANGEROUS_PATTERNS) {
            if (pattern.matcher(command).find()) {
                return "Pola destruktif diblokir (" + pattern.pattern() + ")";
            }
        }
        return null;
    }
}
