package com.fasttest.run;

import com.fasttest.project.ProjectState;
import com.fasttest.util.ClassFileUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Clases cambiadas desde el último {@code run --affected} en verde, en {@code .fasttest/affected.txt}
 * ("M a/b/C" main, "T a/b/CTest" test). Cada compilación añade; un --affected que pasa lo vacía.
 */
final class AffectedStore {

    /** Mismos nombres que incluye surefire por defecto. */
    private static final Pattern TEST_NAME = Pattern.compile("^(Test.*|.*Test|.*Tests|.*TestCase)$");

    private AffectedStore() {}

    static void record(Path cache, Set<String> changedMain, Set<String> changedTest) {
        if (changedMain.isEmpty() && changedTest.isEmpty()) {
            return;
        }
        Set<String> lines = new LinkedHashSet<>(read(cache));
        changedMain.forEach(n -> lines.add("M " + n));
        changedTest.forEach(n -> lines.add("T " + n));
        try {
            Files.createDirectories(cache);
            Files.write(file(cache), lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    static void clear(Path cache) {
        try {
            Files.deleteIfExists(file(cache));
        } catch (IOException ignored) {
        }
    }

    /** FQCN de los tests cambiados o cuyo bytecode referencia una clase main cambiada. */
    static List<String> affectedTests(Path cache, ProjectState state) {
        Set<String> main = new LinkedHashSet<>();
        Set<String> tests = new TreeSet<>();
        for (String line : read(cache)) {
            if (line.startsWith("M ")) {
                main.add(line.substring(2));
            } else if (line.startsWith("T ") && isTestName(line.substring(2))) {
                tests.add(line.substring(2));
            }
        }
        Path testOut = Path.of(state.testClasses);
        if (!main.isEmpty() && Files.isDirectory(testOut)) {
            List<Path> classFiles;
            try (Stream<Path> walk = Files.walk(testOut)) {
                classFiles = walk.filter(p -> p.toString().endsWith(".class")).toList();
            } catch (IOException e) {
                classFiles = List.of();
            }
            for (Path cls : classFiles) {
                String internal = testOut.relativize(cls).toString().replace('\\', '/');
                internal = internal.substring(0, internal.length() - ".class".length());
                int dollar = internal.indexOf('$');
                String top = dollar >= 0 ? internal.substring(0, dollar) : internal;
                if (tests.contains(top) || !isTestName(top)) {
                    continue;
                }
                try {
                    if (ClassFileUtil.references(ClassFileUtil.readUtf8Constants(cls), main)) {
                        tests.add(top);
                    }
                } catch (IOException ignored) {
                }
            }
        }
        Path testSrc = Path.of(state.testSources);
        List<String> out = new ArrayList<>();
        for (String t : tests) {
            // Solo si sigue el .class y el .java (evita tests borrados que quedaron en affected.txt).
            if (!Files.isRegularFile(testOut.resolve(t + ".class"))) {
                continue;
            }
            if (!Files.isRegularFile(testSrc.resolve(t + ".java"))) {
                continue;
            }
            out.add(t.replace('/', '.'));
        }
        return out;
    }

    private static boolean isTestName(String internal) {
        return TEST_NAME.matcher(internal.substring(internal.lastIndexOf('/') + 1)).matches();
    }

    private static List<String> read(Path cache) {
        try {
            return Files.isRegularFile(file(cache))
                    ? Files.readAllLines(file(cache), StandardCharsets.UTF_8)
                    : List.of();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static Path file(Path cache) {
        return cache.resolve("affected.txt");
    }
}
