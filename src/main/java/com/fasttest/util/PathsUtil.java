package com.fasttest.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public final class PathsUtil {

    private PathsUtil() {}

    public static Path resolveProjectRoot(Optional<Path> explicit) throws FtException {
        if (explicit.isPresent()) {
            return explicit.get().toAbsolutePath().normalize();
        }
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path cur = cwd;
        while (true) {
            if (Files.isRegularFile(cur.resolve("pom.xml"))) {
                return cur;
            }
            Path parent = cur.getParent();
            if (parent == null || parent.equals(cur)) {
                break;
            }
            cur = parent;
        }
        return cwd;
    }

    public static Path cacheDir(Path project) {
        return project.resolve(".fasttest");
    }

    public static String hashFile(Path path) throws FtException {
        try {
            byte[] bytes = Files.readAllBytes(path);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new FtException("no se pudo hashear " + path + ": " + e.getMessage(), e);
        }
    }

    public static Path findJavaHome() throws FtException {
        List<Path> candidates = new ArrayList<>();
        String env = System.getenv("JAVA_HOME");
        if (env != null && !env.isBlank()) {
            candidates.add(Path.of(env));
        }
        String[] hints = {
            "C:\\Program Files\\Java\\jdk-21",
            "C:\\Program Files\\Java\\jdk-25",
            "C:\\Program Files\\Eclipse Adoptium",
            "C:\\Program Files\\Microsoft"
        };
        for (String h : hints) {
            Path p = Path.of(h);
            if (Files.isDirectory(p)) {
                candidates.add(p);
                try (var stream = Files.list(p)) {
                    stream.filter(x -> x.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("jdk"))
                            .forEach(candidates::add);
                } catch (IOException ignored) {
                }
            }
        }
        try (var stream = Files.list(Path.of("C:\\Program Files\\Java"))) {
            stream.filter(x -> x.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("jdk"))
                    .forEach(candidates::add);
        } catch (IOException ignored) {
        }

        for (Path p : candidates) {
            if (hasJdk(p)) {
                return p.toAbsolutePath().normalize();
            }
        }

        // java.home property (puede ser JRE)
        Path home = Path.of(System.getProperty("java.home"));
        if (home.getFileName().toString().equalsIgnoreCase("jre") && home.getParent() != null) {
            home = home.getParent();
        }
        if (hasJdk(home)) {
            return home.toAbsolutePath().normalize();
        }
        throw new FtException("no se encontró un JDK con javac; define JAVA_HOME a un JDK 21+");
    }

    private static boolean hasJdk(Path home) {
        return isUsableJdk(home);
    }

    public static boolean isUsableJdk(Path home) {
        if (home == null) {
            return false;
        }
        return Files.isRegularFile(home.resolve("bin").resolve(isWindows() ? "javac.exe" : "javac"))
                && Files.isRegularFile(home.resolve("bin").resolve(isWindows() ? "java.exe" : "java"));
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static String tool(Path javaHome, String name) {
        String exe = isWindows() ? name + ".exe" : name;
        return javaHome.resolve("bin").resolve(exe).toString();
    }

    public static void writeArgfile(Path path, List<String> args) throws FtException {
        try {
            Files.createDirectories(path.getParent());
            StringBuilder sb = new StringBuilder();
            for (String a : args) {
                if (a.indexOf(' ') >= 0 || a.indexOf('\t') >= 0) {
                    sb.append('"').append(a.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                } else {
                    sb.append(a);
                }
                sb.append('\n');
            }
            Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new FtException("no se pudo escribir argfile " + path + ": " + e.getMessage(), e);
        }
    }

    public static String pathForTools(Path p) {
        // Evitar prefijo \\?\ que rompe Maven/javac
        String s = p.toAbsolutePath().normalize().toString();
        if (s.startsWith("\\\\?\\UNC\\")) {
            return "\\\\" + s.substring(8);
        }
        if (s.startsWith("\\\\?\\")) {
            return s.substring(4);
        }
        return s;
    }

    public static String toUnix(Path p) {
        return pathForTools(p).replace('\\', '/');
    }

    public static String readJavaVersion(Path javaHome) {
        try {
            ProcessBuilder pb = new ProcessBuilder(tool(javaHome, "java"), "-version");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor();
            for (String line : out.split("\\R")) {
                String t = line.trim();
                if (!t.isEmpty()) {
                    return t;
                }
            }
        } catch (Exception ignored) {
        }
        return System.getProperty("java.version", "unknown");
    }
}
