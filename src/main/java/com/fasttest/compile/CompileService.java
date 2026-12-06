package com.fasttest.compile;

import com.fasttest.project.ProjectState;
import com.fasttest.util.ClassFileUtil;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.PomUtil;
import com.fasttest.util.ProcessUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public final class CompileService {

    /**
     * @param error null si ok; mensaje de javac (ya recortable) si falló la compilación
     */
    public record CompileResult(
            List<String> compiled, boolean skipped, boolean wipedStaleBytecode, String error) {
        public boolean ok() {
            return error == null;
        }
    }

    private CompileService() {}

    public static CompileResult compileDirty(ProjectState state) throws FtException {
        return compileDirty(state, Path.of(state.javaHome), 0L, null);
    }

    public static CompileResult compileDirty(ProjectState state, Path javaHome) throws FtException {
        return compileDirty(state, javaHome, 0L, null);
    }

    public static CompileResult compileDirty(ProjectState state, Path javaHome, long timeoutMs)
            throws FtException {
        return compileDirty(state, javaHome, timeoutMs, null);
    }

    /**
     * @param forceTestClass FQCN del test pedido; si el main está sucio, se recompila aunque su
     *     .java no haya cambiado (evita NoSuchMethodError / bytecode viejo del test).
     */
    public static CompileResult compileDirty(
            ProjectState state, Path javaHome, long timeoutMs, String forceTestClass)
            throws FtException {
        Path mainSrc = Path.of(state.mainSources);
        Path testSrc = Path.of(state.testSources);
        Path mainOut = Path.of(state.mainClasses);
        Path testOut = Path.of(state.testClasses);
        Path projectRoot = Path.of(state.projectRoot);
        try {
            Files.createDirectories(mainOut);
            Files.createDirectories(testOut);
        } catch (IOException e) {
            throw new FtException("no se pudieron crear directorios de clases", e);
        }

        Integer release = resolveRelease(state, projectRoot);
        boolean wiped = false;
        // Con --release N el major del .class es el de N, no el del JDK anfitrión.
        int feature = release != null && release > 0
                ? release
                : ClassFileUtil.featureFromVersionLine(PathsUtil.readJavaVersion(javaHome));
        int expectedMajor = feature > 0 ? ClassFileUtil.classMajorForFeature(feature) : -1;
        if (expectedMajor > 0) {
            try {
                boolean badMain = ClassFileUtil.hasMismatchedBytecode(mainOut, expectedMajor);
                boolean badTest = ClassFileUtil.hasMismatchedBytecode(testOut, expectedMajor);
                if (badMain || badTest) {
                    ClassFileUtil.deleteClassFiles(mainOut);
                    ClassFileUtil.deleteClassFiles(testOut);
                    wiped = true;
                }
            } catch (IOException e) {
                throw new FtException("error comprobando bytecode: " + e.getMessage(), e);
            }
        }

        List<Path> dirtyMain = collectDirty(mainSrc, mainOut);
        List<Path> dirtyTest = collectDirty(testSrc, testOut);
        if (!dirtyMain.isEmpty() && forceTestClass != null && !forceTestClass.isBlank()) {
            Path forced = resolveTestSource(testSrc, forceTestClass);
            if (forced != null && !containsPath(dirtyTest, forced)) {
                dirtyTest.add(forced);
            }
        }
        if (dirtyMain.isEmpty() && dirtyTest.isEmpty()) {
            return new CompileResult(List.of(), true, wiped, null);
        }

        List<String> cpEntries;
        try {
            String raw = Files.readString(Path.of(state.classpathFile));
            cpEntries = new ArrayList<>(ProjectState.splitClasspath(raw));
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath", e);
        }
        String javac = PathsUtil.tool(javaHome, "javac");
        Path cache = PathsUtil.cacheDir(projectRoot);
        List<String> compiled = new ArrayList<>();
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : 0L;
        if (!dirtyMain.isEmpty()) {
            String err =
                    compileBatch(
                            javac,
                            release,
                            ProjectState.joinClasspath(cpEntries),
                            mainOut,
                            mainSrc,
                            dirtyMain,
                            cache,
                            "main",
                            remaining(deadline));
            if (err != null) {
                dirtyMain.forEach(p -> compiled.add(relativize(projectRoot, p)));
                return new CompileResult(compiled, false, wiped, err);
            }
            dirtyMain.forEach(p -> compiled.add(relativize(projectRoot, p)));
        }
        if (!dirtyTest.isEmpty()) {
            List<String> testCp = new ArrayList<>();
            testCp.add(mainOut.toString());
            testCp.addAll(cpEntries);
            String err =
                    compileBatch(
                            javac,
                            release,
                            ProjectState.joinClasspath(testCp),
                            testOut,
                            testSrc,
                            dirtyTest,
                            cache,
                            "test",
                            remaining(deadline));
            dirtyTest.forEach(p -> compiled.add(relativize(projectRoot, p)));
            if (err != null) {
                return new CompileResult(compiled, false, wiped, err);
            }
        }
        return new CompileResult(compiled, false, wiped, null);
    }

    private static Integer resolveRelease(ProjectState state, Path projectRoot) throws FtException {
        if (state.javaRelease != null && state.javaRelease > 0) {
            return state.javaRelease;
        }
        Path pom = projectRoot.resolve("pom.xml");
        return PomUtil.readCompilerRelease(pom);
    }

    private static Path resolveTestSource(Path testRoot, String className) {
        if (className == null || className.isBlank() || !Files.isDirectory(testRoot)) {
            return null;
        }
        String fq = className.contains("#") ? className.substring(0, className.indexOf('#')).trim() : className.trim();
        Path direct = testRoot.resolve(fq.replace('.', '/') + ".java");
        if (Files.isRegularFile(direct)) {
            return direct.toAbsolutePath().normalize();
        }
        String simple = fq.contains(".") ? fq.substring(fq.lastIndexOf('.') + 1) : fq;
        try (Stream<Path> walk = Files.walk(testRoot)) {
            return walk
                    .filter(p -> p.getFileName().toString().equals(simple + ".java"))
                    .findFirst()
                    .map(p -> p.toAbsolutePath().normalize())
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean containsPath(List<Path> list, Path target) {
        Path norm = target.toAbsolutePath().normalize();
        for (Path p : list) {
            if (p.toAbsolutePath().normalize().equals(norm)) {
                return true;
            }
        }
        return false;
    }

    private static long remaining(long deadlineMs) throws FtException {
        if (deadlineMs <= 0) {
            return 0L;
        }
        long left = deadlineMs - System.currentTimeMillis();
        if (left <= 0) {
            throw new FtException("timeout: se agotó el tiempo en compilación");
        }
        return left;
    }

    private static String relativize(Path root, Path file) {
        try {
            return root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        } catch (Exception e) {
            return file.toString().replace('\\', '/');
        }
    }

    private static List<Path> collectDirty(Path srcRoot, Path outRoot) throws FtException {
        List<Path> dirty = new ArrayList<>();
        if (!Files.isDirectory(srcRoot)) {
            return dirty;
        }
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            for (Path path : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                Path rel = srcRoot.relativize(path);
                Path parent = rel.getParent();
                String className = rel.getFileName().toString().replace(".java", ".class");
                Path classFile =
                        parent == null ? outRoot.resolve(className) : outRoot.resolve(parent).resolve(className);
                if (needsCompile(path, classFile)) {
                    dirty.add(path);
                }
            }
        } catch (IOException e) {
            throw new FtException("error recorriendo " + srcRoot, e);
        }
        return dirty;
    }

    private static boolean needsCompile(Path src, Path cls) {
        try {
            if (!Files.isRegularFile(cls)) {
                return true;
            }
            FileTime st = Files.getLastModifiedTime(src);
            FileTime ct = Files.getLastModifiedTime(cls);
            return st.compareTo(ct) > 0;
        } catch (IOException e) {
            return true;
        }
    }

    /** null = ok; mensaje = fallo de javac (sin lanzar). Timeout / javac ausente sí lanzan. */
    private static String compileBatch(
            String javac,
            Integer release,
            String classpath,
            Path outDir,
            Path srcRoot,
            List<Path> sources,
            Path cache,
            String label,
            long timeoutMs)
            throws FtException {
        if (!Files.isRegularFile(Path.of(javac))) {
            throw new FtException("javac no encontrado: " + javac);
        }
        Path argfile = cache.resolve("javac-" + label + ".args");
        List<String> args = new ArrayList<>();
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-parameters");
        if (release != null && release > 0) {
            args.add("--release");
            args.add(Integer.toString(release));
        }
        args.add("-cp");
        args.add(classpath);
        args.add("-d");
        args.add(PathsUtil.pathForTools(outDir));
        args.add("-sourcepath");
        args.add(PathsUtil.pathForTools(srcRoot));
        for (Path s : sources) {
            args.add(PathsUtil.pathForTools(s));
        }
        PathsUtil.writeArgfile(argfile, args);

        List<String> cmd = List.of(javac, "@" + PathsUtil.pathForTools(argfile));
        ProcessUtil.Result r = ProcessUtil.run(cmd, null, null, timeoutMs);
        if (!r.ok()) {
            return "javac (" + label + ") falló:\n" + r.combined();
        }
        return null;
    }
}
