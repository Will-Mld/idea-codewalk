package dev.arahet.idea.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * The WSL distributions on this computer, and the text wsl.exe prints (a T2 distro typed as
 * "Ubunu-24.04" gave only "exit -1: …F", because wsl.exe writes its own messages in UTF-16 and they were read as
 * UTF-8). We start wsl.exe with WSL_UTF8=1, which makes it write UTF-8, and still read either. IDE-free.
 */
public final class Wsl {
    private Wsl() {}

    /** Text from wsl.exe: UTF-16LE (its default; with or without a BOM) or UTF-8 (WSL_UTF8=1, or Linux programs). */
    public static String decode(byte[] b) {
        if (b == null || b.length == 0) return "";
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        int pairs = b.length / 2, zeros = 0;
        for (int i = 1; i < b.length; i += 2) if (b[i] == 0) zeros++;
        if (pairs > 0 && zeros * 3 >= pairs * 2) return new String(b, StandardCharsets.UTF_16LE);   // mostly ASCII as UTF-16
        String s = new String(b, StandardCharsets.UTF_8);
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    /** The names in "wsl.exe -l -q" output: one per line; blank lines, NULs and BOMs dropped. */
    public static List<String> parseList(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.replace("\u0000", "").replace("﻿", "").split("\\R")) {
            String n = line.strip();
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    }

    /** WSL's own spelling of {@code wanted} (names are matched ignoring case), or null if it is not installed. */
    public static String match(String wanted, List<String> installed) {
        if (wanted == null || installed == null) return null;
        String w = wanted.strip();
        for (String n : installed) if (n.equalsIgnoreCase(w)) return n;
        return null;
    }

    /** Null if {@code wanted} is installed; otherwise what to tell the user. */
    public static String problem(String wanted, List<String> installed) {
        if (match(wanted, installed) != null) return null;
        String w = wanted == null ? "" : wanted.strip();
        return installed.isEmpty()
                ? "WSL distribution \"" + w + "\" is not installed: this computer has no WSL distribution. "
                  + "Clear it in Settings › Tools › Codewalk › Go deeper session (Claude on this computer then answers)."
                : "WSL distribution \"" + w + "\" is not installed on this computer (installed: " + String.join(", ", installed) + "). "
                  + "Choose it in Settings › Tools › Codewalk › Go deeper session.";
    }

    /**
     * The installed distributions, or null if that can't be found out (not Windows, no wsl.exe, an error, a timeout).
     * Blocking, at most {@code timeoutSeconds}: never on the EDT.
     */
    public static List<String> installed(int timeoutSeconds) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return null;
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(AnswerCli.wslExe(), "-l", "-q").redirectErrorStream(true);
            pb.environment().put("WSL_UTF8", "1");
            p = pb.start();
            p.getOutputStream().close();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = p.getInputStream();
            Thread reader = new Thread(() -> { try (in) { in.transferTo(out); } catch (IOException ignored) {} }, "arahet-wsl-list");
            reader.setDaemon(true);
            reader.start();                                     // a hung wsl.exe must not hold us past the timeout
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) return null;
            reader.join(2000);
            if (p.exitValue() != 0) return null;
            return parseList(decode(out.toByteArray()));
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }
}
