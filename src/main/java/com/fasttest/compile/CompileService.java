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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public final class CompileService {

    /**
     * @param error null si ok; mensaje de javac (ya recortable) si falló la compilación
     * @param changedMain clases main recompiladas (nombre interno a/b/C), vacío si falló
     * @param changedTest clases de test recompiladas (nombre interno), vacío si falló
     */
    public record CompileResult(
            List<String> compiled, boolean skipped, boolean wipedStaleBytecode, String error,
            Set<String> changedMain, Set<String> changedTest, int orphansRemoved) {
        public boolean ok() {
            return error == null;
        }
    }

    private CompileService() {}

    public static CompileResult compileDirty(ProjectState state) throws FtException {
        return compileDirty(state, Path.of(state.javaHome), 0L, List.of(), true);
    }

    public static CompileResult compileDirty(ProjectState state, Path javaHome) throws FtException {
        return compileDirty(state, javaHome, 0L, List.of(), true);
    }

    public static CompileResult compileDirty(ProjectState state, Path javaHome, long timeoutMs)
            throws FtException {
        return compileDirty(state, javaHome, timeoutMs, List.of(), true);
    }

    public static CompileResult compileDirty(
            ProjectState state, Path javaHome, long timeoutMs, List<String> forceTestClasses)
            throws FtException {
        return compileDirty(state, javaHome, timeoutMs, forceTestClasses, true);
    }

    /**
     * @param forceTestClasses FQCN de los tests pedidos; si el main está sucio, se recompilan aunque
     *     su .java no haya cambiado (evita NoSuchMethodError / bytecode viejo del test).
     * @param purgeOrphans si false, no barre todos los {@code .class} de target buscando huérfanos
     *     (camino caliente: un {@code run} de clases concretas). true en {@code --affected} / paquetes.
     */
    public static CompileResult compileDirty(
            ProjectState state,
            Path javaHome,
            long timeoutMs,
            List<String> forceTestClasses,
            boolean purgeOrphans)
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
        Path cache = PathsUtil.cacheDir(projectRoot);
        boolean wiped = false;
        // Con --release N el major del .class es el de N, no el del JDK anfitrión.
        int feature = release != null && release > 0
                ? release
                : ClassFileUtil.featureFromVersionLine(PathsUtil.readJavaVersion(javaHome));
        int expectedMajor = feature > 0 ? ClassFileUtil.classMajorForFeature(feature) : -1;
        if (expectedMajor > 0) {
            try {
                if (ClassFileUtil.needsBytecodeWipe(cache, mainOut, testOut, expectedMajor, javaHome, release)) {
                    ClassFileUtil.deleteClassFiles(mainOut);
                    ClassFileUtil.deleteClassFiles(testOut);
                    wiped = true;
                    try {
                        Files.deleteIfExists(cache.resolve("class-major.txt"));
                    } catch (IOException ignored) {
                    }
                }
            } catch (IOException e) {
                throw new FtException("error comprobando bytecode: " + e.getMessage(), e);
            }
        }

        // Sin bytecode previo (init, mvn clean, JDK cambiado) es la línea base, no "cambios".
        boolean baseline = !hasClassFiles(mainOut) && !hasClassFiles(testOut);
        List<Path> mainRoots = roots(mainSrc, state.generatedMainSources);
        List<Path> testRoots = roots(testSrc, state.generatedTestSources);
        // Huérfanos: caro en proyectos grandes; en run de clases concretas basta el filtro de --affected.
        int orphans = 0;
        if (purgeOrphans) {
            orphans = purgeOrphanClasses(mainRoots, mainOut) + purgeOrphanClasses(testRoots, testOut);
        }
        List<Path> dirtyMain = new ArrayList<>();
        for (Path root : mainRoots) {
            dirtyMain.addAll(collectDirty(root, mainOut));
        }
        List<Path> dirtyTest = new ArrayList<>();
        for (Path root : testRoots) {
            dirtyTest.addAll(collectDirty(root, testOut));
        }
        if (!dirtyMain.isEmpty() && forceTestClasses != null) {
            for (String forceTestClass : forceTestClasses) {
                Path forced = resolveTestSource(testSrc, forceTestClass);
                if (forced != null && !containsPath(dirtyTest, forced)) {
                    dirtyTest.add(forced);
                }
            }
        }
        if (dirtyMain.isEmpty() && dirtyTest.isEmpty()) {
            if (!wiped) {
                ClassFileUtil.writeClassMajorStamp(cache, expectedMajor, javaHome, release);
            }
            return new CompileResult(List.of(), true, wiped, null, Set.of(), Set.of(), orphans);
        }
        addDependents(mainRoots, testRoots, mainOut, testOut,
                projectRoot.resolve("target/generated-sources/annotations"), dirtyMain, dirtyTest);
        Set<String> changedMain = baseline ? Set.of() : internalNames(dirtyMain, mainRoots);
        Set<String> changedTest = baseline ? Set.of() : internalNames(dirtyTest, testRoots);

        List<String> cpEntries;
        try {
            String raw = Files.readString(Path.of(state.classpathFile));
            cpEntries = new ArrayList<>(ProjectState.splitClasspath(raw));
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath", e);
        }
        String javac = PathsUtil.tool(javaHome, "javac");
        List<String> processing = processingArgs(state);
        List<String> compiled = new ArrayList<>();
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : 0L;
        if (!dirtyMain.isEmpty()) {
            // Las clases ya compiladas (con Lombok aplicado) deben verse: si no, javac compila
            // implícitamente desde -sourcepath y ahí no corren los procesadores.
            List<String> mainCp = new ArrayList<>();
            mainCp.add(mainOut.toString());
            mainCp.addAll(cpEntries);
            String err =
                    compileBatch(
                            javac,
                            release,
                            ProjectState.joinClasspath(mainCp),
                            mainOut,
                            mainRoots,
                            dirtyMain,
                            processing,
                            projectRoot.resolve("target/generated-sources/annotations"),
                            cache,
                            "main",
                            remaining(deadline));
            if (err != null) {
                dirtyMain.forEach(p -> compiled.add(relativize(projectRoot, p)));
                return new CompileResult(compiled, false, wiped, err, Set.of(), Set.of(), orphans);
            }
            dirtyMain.forEach(p -> compiled.add(relativize(projectRoot, p)));
        }
        if (!dirtyTest.isEmpty()) {
            List<String> testCp = new ArrayList<>();
            testCp.add(testOut.toString());
            testCp.add(mainOut.toString());
            testCp.addAll(cpEntries);
            String err =
                    compileBatch(
                            javac,
                            release,
                            ProjectState.joinClasspath(testCp),
                            testOut,
                            testRoots,
                            dirtyTest,
                            processing,
                            projectRoot.resolve("target/generated-test-sources/test-annotations"),
                            cache,
                            "test",
                            remaining(deadline));
            dirtyTest.forEach(p -> compiled.add(relativize(projectRoot, p)));
            if (err != null) {
                return new CompileResult(compiled, false, wiped, err, Set.of(), Set.of(), orphans);
            }
        }
        ClassFileUtil.writeClassMajorStamp(cache, expectedMajor, javaHome, release);
        return new CompileResult(compiled, false, wiped, null, changedMain, changedTest, orphans);
    }

    /**
     * Borra {@code .class} (y anidadas {@code Outer$Inner.class}) sin {@code .java} correspondiente.
     * Evita ejecutar tests borrados que siguen en {@code target/test-classes}.
     */
    public static int purgeOrphanClasses(List<Path> srcRoots, Path outRoot) {
        if (!Files.isDirectory(outRoot) || srcRoots == null || srcRoots.isEmpty()) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> walk = Files.walk(outRoot)) {
            List<Path> classes = walk.filter(p -> p.toString().endsWith(".class")).toList();
            for (Path cls : classes) {
                String internal = outRoot.relativize(cls).toString().replace('\\', '/');
                if (!internal.endsWith(".class")) {
                    continue;
                }
                internal = internal.substring(0, internal.length() - ".class".length());
                int dollar = internal.indexOf('$');
                String top = dollar >= 0 ? internal.substring(0, dollar) : internal;
                if (sourceExists(srcRoots, top)) {
                    continue;
                }
                try {
                    if (Files.deleteIfExists(cls)) {
                        removed++;
                    }
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return removed;
    }

    private static boolean sourceExists(List<Path> srcRoots, String internalTop) {
        String rel = internalTop + ".java";
        for (Path root : srcRoots) {
            if (Files.isRegularFile(root.resolve(rel))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Añade las fuentes cuyo bytecode ya compilado referencia a una clase modificada: si cambia una
     * firma, quien la usa debe recompilarse o fallará en ejecución (NoSuchMethodError...). Un nivel:
     * los dependientes de los dependientes solo cambian si también cambió su API.
     */
    private static void addDependents(
            List<Path> mainRoots, List<Path> testRoots, Path mainOut, Path testOut, Path annotationsDir,
            List<Path> dirtyMain, List<Path> dirtyTest) throws FtException {
        Set<String> changedMain = internalNames(dirtyMain, mainRoots);
        Set<String> changedTest = internalNames(dirtyTest, testRoots);
        if (!changedMain.isEmpty()) {
            collectDependents(mainOut, mainRoots, annotationsDir, changedMain, dirtyMain);
        }
        Set<String> forTests = new HashSet<>(changedMain);
        forTests.addAll(changedTest);
        if (!forTests.isEmpty()) {
            collectDependents(testOut, testRoots, null, forTests, dirtyTest);
        }
    }

    private static boolean hasClassFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.anyMatch(p -> p.toString().endsWith(".class"));
        } catch (IOException e) {
            return false;
        }
    }

    static Set<String> internalNames(List<Path> sources, List<Path> roots) {
        Set<String> out = new HashSet<>();
        for (Path src : sources) {
            Path abs = src.toAbsolutePath().normalize();
            for (Path root : roots) {
                Path r = root.toAbsolutePath().normalize();
                if (abs.startsWith(r)) {
                    String rel = r.relativize(abs).toString().replace('\\', '/');
                    out.add(rel.substring(0, rel.length() - ".java".length()));
                    break;
                }
            }
        }
        return out;
    }

    private static void collectDependents(
            Path outRoot, List<Path> roots, Path annotationsDir, Set<String> changed, List<Path> dirty)
            throws FtException {
        if (!Files.isDirectory(outRoot)) {
            return;
        }
        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(outRoot)) {
            classFiles = walk.filter(p -> p.toString().endsWith(".class")).toList();
        } catch (IOException e) {
            throw new FtException("error recorriendo " + outRoot, e);
        }
        for (Path cls : classFiles) {
            String internal = outRoot.relativize(cls).toString().replace('\\', '/');
            internal = internal.substring(0, internal.length() - ".class".length());
            int dollar = internal.indexOf('$');
            String top = dollar >= 0 ? internal.substring(0, dollar) : internal;
            if (changed.contains(top)) {
                continue;
            }
            Path src = sourceFor(top, roots, annotationsDir);
            if (src == null || containsPath(dirty, src)) {
                continue;
            }
            try {
                if (ClassFileUtil.references(ClassFileUtil.readUtf8Constants(cls), changed)) {
                    dirty.add(src);
                }
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Fuente de una clase top-level. Para código de procesadores (MapStruct {@code FooImpl}, metamodelo
     * JPA {@code Foo_}, QueryDSL {@code QFoo}) devuelve la fuente que lo origina: recompilarla lo regenera.
     */
    private static Path sourceFor(String top, List<Path> roots, Path annotationsDir) {
        for (Path root : roots) {
            Path p = root.resolve(top + ".java");
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath().normalize();
            }
        }
        if (annotationsDir == null || !Files.isRegularFile(annotationsDir.resolve(top + ".java"))) {
            return null;
        }
        int slash = top.lastIndexOf('/');
        String pkg = slash >= 0 ? top.substring(0, slash + 1) : "";
        String simple = top.substring(slash + 1);
        List<String> origins = new ArrayList<>();
        if (simple.endsWith("Impl")) {
            origins.add(simple.substring(0, simple.length() - 4));
        }
        if (simple.endsWith("_")) {
            origins.add(simple.substring(0, simple.length() - 1));
        }
        if (simple.length() > 1 && simple.charAt(0) == 'Q' && Character.isUpperCase(simple.charAt(1))) {
            origins.add(simple.substring(1));
        }
        for (String o : origins) {
            for (Path root : roots) {
                Path p = root.resolve(pkg + o + ".java");
                if (Files.isRegularFile(p)) {
                    return p.toAbsolutePath().normalize();
                }
            }
        }
        return null;
    }

    /** -processorpath y opciones del maven-compiler-plugin guardadas en init. */
    private static List<String> processingArgs(ProjectState state) throws FtException {
        List<String> out = new ArrayList<>();
        if (state.processorPathFile != null) {
            try {
                String raw = Files.readString(Path.of(state.processorPathFile)).trim();
                if (!raw.isEmpty()) {
                    out.add("-processorpath");
                    out.add(raw);
                }
            } catch (IOException e) {
                throw new FtException("no se pudo leer " + state.processorPathFile, e);
            }
        }
        if (state.javacArgs != null) {
            out.addAll(state.javacArgs);
        }
        return out;
    }

    private static List<Path> roots(Path primary, List<String> generated) {
        List<Path> out = new ArrayList<>();
        out.add(primary);
        if (generated != null) {
            for (String g : generated) {
                Path p = Path.of(g);
                if (!out.contains(p)) {
                    out.add(p);
                }
            }
        }
        return out;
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
        // Anidadas: Outer$Inner → Outer.java
        int dollar = fq.indexOf('$');
        if (dollar >= 0) {
            fq = fq.substring(0, dollar);
        }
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
            List<Path> srcRoots,
            List<Path> sources,
            List<String> processing,
            Path generatedDir,
            Path cache,
            String label,
            long timeoutMs)
            throws FtException {
        if (!Files.isRegularFile(Path.of(javac))) {
            throw new FtException("javac no encontrado: " + javac);
        }
        try {
            Files.createDirectories(generatedDir);
        } catch (IOException e) {
            throw new FtException("no se pudo crear " + generatedDir, e);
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
        args.add("-s");
        args.add(PathsUtil.pathForTools(generatedDir));
        args.addAll(processing);
        List<String> sourcepath = new ArrayList<>();
        for (Path root : srcRoots) {
            if (Files.isDirectory(root)) {
                sourcepath.add(PathsUtil.pathForTools(root));
            }
        }
        if (!sourcepath.isEmpty()) {
            args.add("-sourcepath");
            args.add(ProjectState.joinClasspath(sourcepath));
        }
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
