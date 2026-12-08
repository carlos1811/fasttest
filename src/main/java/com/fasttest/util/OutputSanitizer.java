package com.fasttest.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class OutputSanitizer {

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]|\\u001B\\].*?\\u0007");
    private static final int DEFAULT_MAX = 900;

    private OutputSanitizer() {}

    public static String cleanSummary(String raw, boolean ok) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String plain = ANSI.matcher(raw).replaceAll("");
        List<String> keep = new ArrayList<>();
        for (String line : plain.split("\\R")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (isNoise(t)) {
                continue;
            }
            keep.add(t);
        }
        if (ok) {
            // Solo contadores / resultado corto
            List<String> shortOnes = new ArrayList<>();
            for (String t : keep) {
                String low = t.toLowerCase(Locale.ROOT);
                if (low.contains("tests found")
                        || low.contains("tests successful")
                        || low.contains("tests failed")
                        || low.contains("tests skipped")
                        || low.contains("test run finished")) {
                    shortOnes.add(t);
                }
            }
            if (!shortOnes.isEmpty()) {
                return truncate(String.join("\n", shortOnes), DEFAULT_MAX);
            }
            return "ok";
        }
        // Fallos: priorizar errores, sin árboles enormes
        List<String> failLines = new ArrayList<>();
        for (String t : keep) {
            String low = t.toLowerCase(Locale.ROOT);
            if (low.contains("fail")
                    || low.contains("error")
                    || low.contains("exception")
                    || low.contains("assertion")
                    || low.contains("incompatible class")
                    || low.contains("class file version")
                    || low.contains("unsupportedclassversion")
                    || low.contains("compiled by a more recent")
                    || low.contains("cannot find symbol")
                    || low.contains("javac (")
                    || low.contains(".java:")
                    || low.startsWith("expected")
                    || low.startsWith("but was")
                    || low.startsWith("symbol:")
                    || low.startsWith("location:")
                    || low.startsWith("at ")) {
                failLines.add(t);
            }
        }
        if (failLines.isEmpty()) {
            failLines = keep.size() > 40 ? keep.subList(keep.size() - 40, keep.size()) : keep;
        }
        return truncate(String.join("\n", failLines), DEFAULT_MAX);
    }

    private static boolean isNoise(String t) {
        String low = t.toLowerCase(Locale.ROOT);
        return low.contains("stty")
                || low.contains("not a tty")
                || low.contains("delegated to the 'execute'")
                || low.contains("delegated to the \"execute\"")
                || low.contains("this behaviour has been deprecated")
                || low.contains("please use the 'execute' command")
                || low.contains("please use the \"execute\" command")
                || low.contains("sharing is only supported for boot loader")
                || low.contains("warning: delegated")
                || low.startsWith("java hotspot")
                || low.contains("openjdk 64-bit")
                || (low.startsWith("+--") && !low.contains("fail"))
                || (low.startsWith("|") && low.contains("[ok]"))
                || low.equals("'-- junit vintage [ok]")
                || low.equals("+-- junit platform suite [ok]")
                || low.equals("+-- junit jupiter [ok]")
                || low.equals(".");
    }

    /**
     * Escapa a \\uXXXX todo carácter no ASCII. La consola de Windows decodifica stdout con otra
     * codepage y rompe los acentos; JSON escapado se lee igual en cualquier shell.
     */
    public static String asciiJson(String json) {
        StringBuilder sb = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c < 128) {
                sb.append(c);
            } else {
                sb.append(String.format("\\u%04x", (int) c));
            }
        }
        return sb.toString();
    }

    public static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
