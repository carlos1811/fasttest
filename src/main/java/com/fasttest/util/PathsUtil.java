package com.fasttest.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class PathsUtil {

    private PathsUtil() {}

    public static Path resolveProjectRoot(Optional<Path> explicit) throws FtException {
        if (explicit.isPresent()) {
            Path root = explicit.get().toAbsolutePath().normalize();
            if (!Files.isRegularFile(root.resolve("pom.xml"))) {
                throw new FtException("no hay pom.xml en --project " + root
                        + " (en un harness, --project debe ser la raíz Maven del código bajo prueba,"
                        + " no el directorio del harness)");
            }
            return root;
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
        throw new FtException("no hay pom.xml en " + cwd
                + " ni en sus padres. Estás en un harness u otra carpeta sin Maven:"
                + " añade --project con la ruta absoluta del módulo/proyecto que tiene el pom.xml");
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
        return findJavaHome(null);
    }

    /**
     * JDK para compilar y ejecutar el <em>proyecto</em> (no el de arranque de FastTest).
     * <ul>
     *   <li>FastTest en sí arranca con Java 17+.</li>
     *   <li>El proyecto necesita un JDK con {@code javac} ≥ {@code minFeature} (release del pom).
     *       Un JDK 25 sirve para poms 17/21/25 gracias a {@code javac --release}.</li>
     * </ul>
     * Orden: {@code FASTTEST_JAVA_HOME}, {@code JAVA_HOME}, JDK que ejecuta FastTest; si son
     * demasiado viejos, el instalado más cercano ≥ release (17, 21, 25…).
     */
    public static Path findJavaHome(Integer minFeature) throws FtException {
        int need = minFeature == null ? 0 : minFeature;
        List<Path> preferred = new ArrayList<>();
        addEnv(preferred, "FASTTEST_JAVA_HOME");
        addEnv(preferred, "JAVA_HOME");
        preferred.add(runningJdkHome());

        // 1) Preferidos con versión conocida que cumplan el release.
        for (Path p : preferred) {
            if (!isUsableJdk(p)) {
                continue;
            }
            int f = javaFeature(p);
            if (f > 0 && f >= need) {
                return p.toAbsolutePath().normalize();
            }
        }
        // Sin release en el pom: cualquier preferred usable (aunque no leamos la versión).
        if (need == 0) {
            for (Path p : preferred) {
                if (isUsableJdk(p)) {
                    return p.toAbsolutePath().normalize();
                }
            }
        }

        // 2) Instalados: el más cercano ≥ release (pom 21 → 21 antes que 25).
        Path best = null;
        int bestFeature = Integer.MAX_VALUE;
        for (Path p : installedJdks()) {
            int f = javaFeature(p);
            if (f <= 0) {
                continue;
            }
            if (need == 0) {
                if (best == null || f > bestFeature) {
                    best = p;
                    bestFeature = f;
                }
            } else if (f >= need && f < bestFeature) {
                best = p;
                bestFeature = f;
            }
        }
        if (best != null) {
            return best.toAbsolutePath().normalize();
        }

        throw new FtException(jdkNotFoundMessage(need));
    }

    /** JDK que está ejecutando FastTest (java.home → a veces …/jre). */
    public static Path runningJdkHome() {
        Path running = Path.of(System.getProperty("java.home"));
        if (running.getFileName() != null
                && running.getFileName().toString().equalsIgnoreCase("jre")
                && running.getParent() != null) {
            running = running.getParent();
        }
        return running.toAbsolutePath().normalize();
    }

    private static String jdkNotFoundMessage(int need) {
        StringBuilder sb = new StringBuilder();
        if (need > 0) {
            sb.append("el pom pide Java ").append(need)
                    .append(" (javac --release ").append(need).append("). ");
            sb.append("Hace falta un JDK ").append(need)
                    .append("+ con javac; un JDK más nuevo también vale (p.ej. 25 para un pom 21). ");
        } else {
            sb.append("no se encontró un JDK con javac. ");
        }
        List<String> found = new ArrayList<>();
        for (Path p : installedJdks()) {
            int f = javaFeature(p);
            if (f > 0) {
                found.add(f + " @ " + p);
            }
        }
        Path run = runningJdkHome();
        int rf = javaFeature(run);
        if (rf > 0) {
            found.add(0, rf + " (en ejecución) @ " + run);
        }
        if (found.isEmpty()) {
            sb.append("No hay JDKs detectados. Instala Temurin/Oracle ").append(need > 0 ? need : 17)
                    .append("+ y/o define JAVA_HOME o FASTTEST_JAVA_HOME.");
        } else {
            sb.append("Detectados: ").append(String.join("; ", found))
                    .append(". Define FASTTEST_JAVA_HOME al JDK ").append(need > 0 ? need + "+" : "adecuado")
                    .append(" o instala uno que cumpla.");
        }
        return sb.toString();
    }

    private static void addEnv(List<Path> out, String name) {
        String v = System.getenv(name);
        if (v != null && !v.isBlank()) {
            out.add(Path.of(v.trim()));
        }
    }

    public static List<Path> installedJdks() {
        String home = System.getProperty("user.home", "");
        List<Path> bases = new ArrayList<>();
        if (isWindows()) {
            for (String pf : new String[] {System.getenv("ProgramFiles"), "C:\\Program Files"}) {
                if (pf == null) {
                    continue;
                }
                for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Microsoft", "Zulu",
                        "Amazon Corretto", "BellSoft", "Semeru"}) {
                    bases.add(Path.of(pf, vendor));
                }
            }
        } else {
            bases.add(Path.of("/usr/lib/jvm"));
            bases.add(Path.of("/usr/java"));
            bases.add(Path.of("/opt/java"));
            bases.add(Path.of("/Library/Java/JavaVirtualMachines"));
            bases.add(Path.of("/opt/homebrew/opt"));
            bases.add(Path.of("/usr/local/opt"));
        }
        bases.add(Path.of(home, ".jdks"));
        bases.add(Path.of(home, ".sdkman", "candidates", "java"));

        List<Path> out = new ArrayList<>();
        for (Path base : bases) {
            if (!Files.isDirectory(base)) {
                continue;
            }
            try (var stream = Files.list(base)) {
                stream.forEach(p -> {
                    if (isUsableJdk(p)) {
                        out.add(p);
                    } else if (isUsableJdk(p.resolve("Contents").resolve("Home"))) {
                        out.add(p.resolve("Contents").resolve("Home"));
                    } else if (isUsableJdk(p.resolve("libexec").resolve("openjdk.jdk")
                            .resolve("Contents").resolve("Home"))) {
                        out.add(p.resolve("libexec").resolve("openjdk.jdk").resolve("Contents").resolve("Home"));
                    }
                });
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /** Versión mayor (17, 21, 25...) leída del fichero {@code release} del JDK; 0 si no se sabe. */
    public static int javaFeature(Path javaHome) {
        try {
            for (String line : Files.readAllLines(javaHome.resolve("release"), StandardCharsets.UTF_8)) {
                if (line.startsWith("JAVA_VERSION=")) {
                    String v = line.substring("JAVA_VERSION=".length()).replace("\"", "").trim();
                    if (v.startsWith("1.")) {
                        v = v.substring(2);
                    }
                    int end = 0;
                    while (end < v.length() && Character.isDigit(v.charAt(end))) {
                        end++;
                    }
                    return end == 0 ? 0 : Integer.parseInt(v.substring(0, end));
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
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
                // En @argfiles, # hasta fin de línea es comentario: hay que citar
                // --select-method=Clase#metodo o se pierde el método.
                if (needsArgfileQuotes(a)) {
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

    private static boolean needsArgfileQuotes(String a) {
        // Selectores de JUnit y rutas: citar siempre evita sorpresas (# comentario, espacios, *).
        if (a.startsWith("--select-") || a.startsWith("-D") || a.startsWith("-javaagent:")) {
            return true;
        }
        for (int i = 0; i < a.length(); i++) {
            char c = a.charAt(i);
            if (c <= ' ' || c == '#' || c == '"' || c == '\'' || c == '*' || c == '?' || c == '{' || c == '}') {
                return true;
            }
        }
        return false;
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
        // El fichero release evita lanzar `java -version` (~150 ms) en cada run.
        Path release = javaHome.resolve("release");
        if (Files.isRegularFile(release)) {
            try {
                Map<String, String> props = new HashMap<>();
                for (String line : Files.readAllLines(release, StandardCharsets.UTF_8)) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        props.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim().replace("\"", ""));
                    }
                }
                String v = props.getOrDefault("JAVA_RUNTIME_VERSION", props.get("JAVA_VERSION"));
                if (v != null && !v.isBlank()) {
                    String vendor = props.getOrDefault("IMPLEMENTOR", "");
                    return (vendor.isBlank() ? "java " : vendor + " ") + v;
                }
            } catch (IOException ignored) {
            }
        }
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
