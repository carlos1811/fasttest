package com.fasttest.util;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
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

    /**
     * Comprueba major sin recorrer todo el árbol si el stamp de {@code .fasttest} coincide.
     * Stamp: {@code major|javaHome|release}.
     */
    public static boolean needsBytecodeWipe(
            Path cache, Path mainOut, Path testOut, int expectedMajor, Path javaHome, Integer release)
            throws IOException {
        if (expectedMajor <= 0) {
            return false;
        }
        Path stamp = cache.resolve("class-major.txt");
        String want = expectedMajor + "|"
                + PathsUtil.pathForTools(javaHome) + "|"
                + (release == null ? "" : release);
        if (Files.isRegularFile(stamp)) {
            try {
                String got = Files.readString(stamp).trim();
                if (want.equals(got)) {
                    // Confianza en stamp; muestra rápida de un .class por si alguien tocó target a mano.
                    return sampleMismatch(mainOut, expectedMajor) || sampleMismatch(testOut, expectedMajor);
                }
            } catch (IOException ignored) {
            }
        }
        return hasMismatchedBytecode(mainOut, expectedMajor) || hasMismatchedBytecode(testOut, expectedMajor);
    }

    public static void writeClassMajorStamp(
            Path cache, int expectedMajor, Path javaHome, Integer release) {
        if (expectedMajor <= 0) {
            return;
        }
        try {
            Files.createDirectories(cache);
            String want = expectedMajor + "|"
                    + PathsUtil.pathForTools(javaHome) + "|"
                    + (release == null ? "" : release);
            Files.writeString(cache.resolve("class-major.txt"), want);
        } catch (IOException ignored) {
        }
    }

    private static boolean sampleMismatch(Path classesRoot, int expectedMajor) throws IOException {
        if (!Files.isDirectory(classesRoot)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(classesRoot)) {
            Optional<Path> one = walk.filter(p -> p.toString().endsWith(".class")).findFirst();
            if (one.isEmpty()) {
                return false;
            }
            int maj = readClassMajor(one.get());
            return maj > 0 && maj != expectedMajor;
        }
    }

    /**
     * Cadenas UTF-8 del constant pool: nombres de clase, descriptores y firmas genéricas a los que
     * referencia el .class. Las constantes static final inlineadas no aparecen.
     */
    public static List<String> readUtf8Constants(Path classFile) throws IOException {
        List<String> out = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(classFile)))) {
            if (in.readInt() != 0xCAFEBABE) {
                return out;
            }
            in.readUnsignedShort();
            in.readUnsignedShort();
            int count = in.readUnsignedShort();
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> out.add(in.readUTF());
                    case 3, 4 -> in.skipNBytes(4);
                    case 5, 6 -> {
                        in.skipNBytes(8);
                        i++;
                    }
                    case 7, 8, 16, 19, 20 -> in.skipNBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> in.skipNBytes(4);
                    case 15 -> in.skipNBytes(3);
                    default -> {
                        return out;
                    }
                }
            }
        }
        return out;
    }

    /** true si alguna constante referencia la clase interna {@code a/b/C} (o sus anidadas). */
    public static boolean references(List<String> utf8, Set<String> internalNames) {
        for (String s : utf8) {
            for (String n : internalNames) {
                if (s.equals(n) || s.startsWith(n + "$")
                        || s.contains("L" + n + ";") || s.contains("L" + n + "$") || s.contains("L" + n + "<")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Borra un directorio y su contenido; ignora lo que no se pueda borrar. */
    public static void deleteTree(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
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
