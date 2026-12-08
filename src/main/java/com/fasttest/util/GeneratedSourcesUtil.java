package com.fasttest.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Localiza las raíces de paquetes de código generado (OpenAPI, JAXB, etc.) bajo target/. */
public final class GeneratedSourcesUtil {

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;");
    /** Fuentes de annotation processors: javac las regenera al compilar; incluirlas duplica clases. */
    private static final Set<String> EXCLUDED_DIRS = Set.of("annotations", "test-annotations");

    private GeneratedSourcesUtil() {}

    public static List<Path> mainRoots(Path project) throws FtException {
        return findRoots(project.resolve("target").resolve("generated-sources"));
    }

    public static List<Path> testRoots(Path project) throws FtException {
        return findRoots(project.resolve("target").resolve("generated-test-sources"));
    }

    static List<Path> findRoots(Path base) throws FtException {
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        Set<Path> roots = new LinkedHashSet<>();
        try (Stream<Path> walk = Files.walk(base)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                Path rel = base.relativize(file);
                if (rel.getNameCount() > 1
                        && EXCLUDED_DIRS.contains(rel.getName(0).toString().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (PathsUtil.toUnix(file).contains("/src/test/")) {
                    continue;
                }
                Path root = packageRoot(file);
                if (root != null) {
                    roots.add(root.toAbsolutePath().normalize());
                }
            }
        } catch (IOException e) {
            throw new FtException("error recorriendo " + base + ": " + e.getMessage(), e);
        }
        return new ArrayList<>(roots);
    }

    private static Path packageRoot(Path javaFile) {
        String pkg = "";
        try (BufferedReader r = Files.newBufferedReader(javaFile, StandardCharsets.UTF_8)) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null && n++ < 200) {
                Matcher m = PACKAGE.matcher(line);
                if (m.find()) {
                    pkg = m.group(1);
                    break;
                }
            }
        } catch (IOException e) {
            return null;
        }
        Path dir = javaFile.getParent();
        if (pkg.isEmpty()) {
            return dir;
        }
        String[] parts = pkg.split("\\.");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (dir == null || !dir.getFileName().toString().equals(parts[i])) {
                return null;
            }
            dir = dir.getParent();
        }
        return dir;
    }
}
