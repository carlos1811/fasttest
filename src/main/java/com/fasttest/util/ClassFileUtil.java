package com.fasttest.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ClassFileUtil {

    private static final Pattern FEATURE = Pattern.compile("(?:version|openjdk).*?\"?(\\d+)(?:\\.\\d+)?");

    private ClassFileUtil() {}

    /** major de .class: Java N → 44+N (17→61, 21→65, 25→69). */
    public static int classMajorForFeature(int feature) {
        return 44 + feature;
    }

    public static int featureFromVersionLine(String javaVersionLine) {
        if (javaVersionLine == null) {
            return -1;
        }
        String low = javaVersionLine.toLowerCase(Locale.ROOT);
        Matcher m = FEATURE.matcher(low);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        return -1;
    }

    public static int readClassMajor(Path classFile) throws IOException {
        try (InputStream in = Files.newInputStream(classFile)) {
            byte[] hdr = in.readNBytes(8);
            if (hdr.length < 8) {
                return -1;
            }
            // cafe babe, minor, major
            if ((hdr[0] & 0xFF) != 0xCA || (hdr[1] & 0xFF) != 0xFE
                    || (hdr[2] & 0xFF) != 0xBA || (hdr[3] & 0xFF) != 0xBE) {
                return -1;
            }
            return ((hdr[6] & 0xFF) << 8) | (hdr[7] & 0xFF);
        }
    }

    /** true si algún .class bajo root tiene major distinto del esperado. */
    public static boolean hasMismatchedBytecode(Path classesRoot, int expectedMajor) throws IOException {
        if (!Files.isDirectory(classesRoot) || expectedMajor < 0) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(classesRoot)) {
            return walk
                    .filter(p -> p.toString().endsWith(".class"))
                    .limit(5000)
                    .anyMatch(p -> {
                        try {
                            int maj = readClassMajor(p);
                            return maj > 0 && maj != expectedMajor;
                        } catch (IOException e) {
                            return false;
                        }
                    });
        }
    }

    public static void deleteClassFiles(Path classesRoot) throws IOException {
        if (!Files.isDirectory(classesRoot)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(classesRoot)) {
            walk.filter(p -> p.toString().endsWith(".class"))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }
}
