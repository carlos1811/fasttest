package com.fasttest.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Proyectos Maven multi-módulo: raíz del reactor y módulos declarados en {@code <modules>}. */
public final class ReactorUtil {

    /**
     * @param root raíz del reactor (cwd de Maven)
     * @param module ruta del módulo relativa a la raíz, con '/' (valor de {@code -pl})
     */
    public record Reactor(Path root, String module) {}

    private static final Pattern COMMENT = Pattern.compile("<!--[\\s\\S]*?-->");
    private static final Pattern MODULE = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>");
    private static final Pattern PACKAGING = Pattern.compile("<packaging>\\s*([^<]+?)\\s*</packaging>");
    private static final Pattern PARENT = Pattern.compile("<parent>[\\s\\S]*?</parent>");
    private static final Pattern RELEASE_LIKE = Pattern.compile("<maven\\.compiler\\.(release|source|target)>|<release>\\s*\\d");

    private ReactorUtil() {}

    /** Reactor más externo que incluye {@code project} como módulo, o null si es un proyecto suelto. */
    public static Reactor find(Path project) {
        Path cur = project.toAbsolutePath().normalize();
        Path root = null;
        Path dir = cur.getParent();
        while (dir != null && Files.isRegularFile(dir.resolve("pom.xml"))
                && modules(dir).contains(cur)) {
            root = dir;
            cur = dir;
            dir = dir.getParent();
        }
        if (root == null) {
            return null;
        }
        Path p = project.toAbsolutePath().normalize();
        return new Reactor(root, root.relativize(p).toString().replace('\\', '/'));
    }

    /** Directorios de los módulos declarados en el pom de {@code dir} (incluidos los de perfiles). */
    public static List<Path> modules(Path dir) {
        List<Path> out = new ArrayList<>();
        String raw = read(dir.resolve("pom.xml"));
        Matcher m = MODULE.matcher(raw);
        while (m.find()) {
            Path mod = dir.resolve(m.group(1).trim()).toAbsolutePath().normalize();
            if (mod.getFileName() != null && mod.getFileName().toString().endsWith(".xml")) {
                mod = mod.getParent();
            }
            out.add(mod);
        }
        return out;
    }

    /** La raíz y todos sus módulos, recursivamente. */
    public static Set<Path> allModules(Path root) {
        Set<Path> out = new LinkedHashSet<>();
        collect(root.toAbsolutePath().normalize(), out);
        return out;
    }

    private static void collect(Path dir, Set<Path> out) {
        if (!out.add(dir) || !Files.isRegularFile(dir.resolve("pom.xml"))) {
            return;
        }
        for (Path m : modules(dir)) {
            collect(m, out);
        }
    }

    /** true si el pom es un agregador/padre ({@code <packaging>pom</packaging>}). */
    public static boolean isAggregator(Path pom) {
        String raw = PARENT.matcher(read(pom)).replaceAll("");
        Matcher m = PACKAGING.matcher(raw);
        return m.find() && "pom".equals(m.group(1).trim());
    }

    /** Pom del ancestro más cercano (hasta la raíz del reactor) que fija la versión de Java. */
    public static Path pomWithRelease(Path project, Reactor reactor) {
        if (reactor == null) {
            return null;
        }
        Path root = reactor.root();
        for (Path dir = project.toAbsolutePath().normalize().getParent();
                dir != null && dir.startsWith(root);
                dir = dir.getParent()) {
            Path pom = dir.resolve("pom.xml");
            if (Files.isRegularFile(pom) && RELEASE_LIKE.matcher(read(pom)).find()) {
                return pom;
            }
        }
        return null;
    }

    private static String read(Path pom) {
        try {
            return COMMENT.matcher(Files.readString(pom, StandardCharsets.UTF_8)).replaceAll("");
        } catch (IOException e) {
            return "";
        }
    }
}
