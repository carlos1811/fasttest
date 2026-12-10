package com.fasttest.run;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.compile.CompileService;
import com.fasttest.init.InitService;
import com.fasttest.internal.Authorship;
import com.fasttest.internal.RunStats;
import com.fasttest.project.ProjectState;
import com.fasttest.util.ClassFileUtil;
import com.fasttest.util.FtException;
import com.fasttest.util.MethodSelector;
import com.fasttest.util.OutputSanitizer;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;
import com.fasttest.util.SurefireConfig;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class RunService {

    /** JSON compacto (sin pretty): menos tokens para Claude. */
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .disableHtmlEscaping()
            .create();
    private static final Pattern COUNT = Pattern.compile("(\\d+)\\s+tests\\s+(found|successful|failed|skipped)");
    private static final int MAX_COMPILED_IN_JSON = 12;
    private static final String VERSION = Optional.ofNullable(RunService.class.getPackage().getImplementationVersion())
            .orElse("dev");

    /** Límite total de un `fasttest run` (compilar + tests). */
    public static final long RUN_TIMEOUT_MS = 4 * 60_000L + 30_000L; // 4m 30s

    private RunService() {}

    public static TestReport run(Path project, String target) throws FtException {
        return run(project, List.of(target), false);
    }

    /**
     * @param targets clases ({@code a.b.FooTest} o {@code FooTest}), métodos ({@code FooTest#m}) o
     *     paquetes ({@code a.b.*})
     * @param affected añade los tests que referencian clases cambiadas desde el último
     *     {@code run --affected} en verde
     */
    public static TestReport run(Path project, List<String> targets, boolean affected) throws FtException {
        long deadline = System.currentTimeMillis() + RUN_TIMEOUT_MS;
        long runCount = RunStats.incrementAndGet();
        String autoInit = null;
        ProjectState state;
        if (!Files.isRegularFile(ProjectState.statePath(project))) {
            autoInit = "proyecto sin inicializar";
            state = null;
        } else {
            state = ProjectState.load(project);
            autoInit = InitService.staleReason(project, state);
        }
        if (autoInit != null) {
            boolean isolated = state != null && Boolean.TRUE.equals(state.isolatedM2)
                    || ClasspathService.useIsolatedM2FromEnv();
            boolean generate = state == null || !Boolean.FALSE.equals(state.generateSources);
            try {
                InitService.init(project, isolated, generate);
            } catch (FtException e) {
                throw new FtException("init automático (" + autoInit + ") falló:\n" + e.getMessage(), e);
            }
            state = ProjectState.load(project);
        }

        // Primero resolvemos clases (el --select-method con tipos va tras compilar).
        List<String> selectors = new ArrayList<>();
        List<String> classes = new ArrayList<>();
        List<String> selectorNotes = new ArrayList<>();
        List<MethodTarget> pendingMethods = new ArrayList<>();
        String className = null;
        String method = null;
        for (String raw : targets) {
            String t = raw.trim();
            if (t.endsWith(".*") && !t.substring(0, t.length() - 2).contains("*")) {
                selectors.add("--select-package=" + t.substring(0, t.length() - 2));
                continue;
            }
            MethodTarget mt = splitMethodTarget(t);
            if (isClassNameGlob(mt.classPart())) {
                if (mt.methodPart() != null) {
                    throw new FtException("no se puede combinar comodin de clase con ::metodo (`" + t
                            + "`); usa el comodin solo o Clase::metodo");
                }
                List<String> matched = expandClassGlob(state, mt.classPart());
                if (matched.isEmpty()) {
                    throw new FtException("ninguna clase coincide con `" + mt.classPart() + "` bajo "
                            + state.testSources);
                }
                for (String cls : matched) {
                    classes.add(cls);
                    selectors.add("--select-class=" + cls);
                }
                selectorNotes.add("glob `" + mt.classPart() + "` → " + matched.size() + " clase(s)");
                continue;
            }
            String cls = resolveClassName(state, mt.classPart());
            classes.add(cls);
            if (mt.methodPart() != null) {
                method = mt.methodPart();
                pendingMethods.add(new MethodTarget(cls, method));
            } else {
                selectors.add("--select-class=" + cls);
            }
            className = cls;
        }
        String target = targets.isEmpty() ? "--affected" : String.join(" ", targets);
        boolean packageSelect = selectors.stream().anyMatch(s -> s.startsWith("--select-package="));
        // Purga de .class huérfanos solo si puede ejecutarse código sin fuente (--affected / paquete).
        boolean purgeOrphans = affected || packageSelect;

        // JDK del proyecto (.fasttest/project.json de init), no el JAVA_HOME de Claude
        Path javaHome = resolveProjectJavaHome(state);
        String javaVersion = PathsUtil.readJavaVersion(javaHome);

        long t0 = System.currentTimeMillis();
        CompileService.CompileResult cre =
                CompileService.compileDirty(
                        state, javaHome, remainingMs(deadline), classes, purgeOrphans);
        long compileMs = System.currentTimeMillis() - t0;

        List<String> warnings = new ArrayList<>();
        if (autoInit != null) {
            warnings.add("reinit: " + autoInit);
        }
        if (cre.wipedStaleBytecode()) {
            warnings.add("bytecode stale vs JDK; wiped+recompiled");
        }
        if (cre.orphansRemoved() > 0) {
            warnings.add("purged " + cre.orphansRemoved() + " orphan .class (fuente borrada)");
        }
        // Tras javac: select-method con tipos (parametrizados) o fallback a la clase.
        for (MethodTarget pm : pendingMethods) {
            selectors.add(resolveMethodSelector(state, pm.classPart(), pm.methodPart(), selectorNotes));
        }
        if (targets.size() != 1 || selectors.isEmpty() || selectors.get(0).startsWith("--select-package")
                || selectors.size() > 1) {
            className = null;
            method = null;
        }
        warnings.addAll(selectorNotes);
        String envHome = System.getenv("JAVA_HOME");
        if (envHome != null && !envHome.isBlank()
                && !PathsUtil.pathForTools(javaHome).equalsIgnoreCase(PathsUtil.pathForTools(Path.of(envHome)))) {
            warnings.add("JAVA_HOME env ignored; using init JDK");
        }

        if (!cre.ok()) {
            TestReport report = baseReport(runCount, target, className, method, javaHome, javaVersion, compileMs, 0);
            report.ok = false;
            report.testsFound = 0;
            report.testsSucceeded = 0;
            report.testsFailed = 1;
            report.testsSkipped = 0;
            report.compileSkipped = false;
            report.compiledFiles = trimCompiled(cre.compiled(), warnings);
            String compileMsg = OutputSanitizer.cleanSummary(cre.error(), false);
            if (compileMsg == null || compileMsg.isBlank()) {
                compileMsg = OutputSanitizer.truncate(cre.error(), 900);
            }
            report.failures = List.of(new TestReport.Failure("compile", compileMsg));
            report.rawSummary = compileMsg;
            report.warning = joinWarnings(warnings);
            return report;
        }

        Path cache = PathsUtil.cacheDir(project);
        AffectedStore.record(cache, cre.changedMain(), cre.changedTest());
        if (affected) {
            List<String> tests = AffectedStore.affectedTests(cache, state);
            for (String t : tests) {
                if (!classes.contains(t)) {
                    selectors.add("--select-class=" + t);
                }
            }
            if (tests.isEmpty()) {
                warnings.add("affected: 0 clase(s) de test");
            } else if (tests.size() <= 5) {
                warnings.add("affected: " + tests.size() + " (" + String.join(", ", tests) + ")");
            } else {
                warnings.add("affected: " + tests.size() + " clases (p.ej. "
                        + String.join(", ", tests.subList(0, 3)) + ", …)");
            }
            if (selectors.isEmpty()) {
                TestReport report = baseReport(runCount, target, className, method, javaHome, javaVersion, compileMs, 0);
                report.ok = true;
                report.testsFound = 0;
                report.testsSucceeded = 0;
                report.testsFailed = 0;
                report.testsSkipped = 0;
                report.compileSkipped = cre.skipped();
                report.compiledFiles = trimCompiled(cre.compiled(), warnings);
                warnings.add("affected: nada pendiente");
                report.warning = joinWarnings(warnings);
                return report;
            }
        }

        String cp = ClasspathService.buildRuntimeClasspath(state);
        String java = PathsUtil.tool(javaHome, "java");
        Path argfile = cache.resolve("java-run.args");
        Path reportsDir = cache.resolve("reports");
        ClassFileUtil.deleteTree(reportsDir);

        // Igual que surefire: argLine, -Dbasedir y systemPropertyVariables antes del main.
        // expandJvmArgs re-trocea cachés viejas donde ${prop} con varios --add-opens
        // quedó como un solo argv (Unrecognized option).
        List<String> jvmArgs = new ArrayList<>(SurefireConfig.expandJvmArgs(state.testJvmArgs));
        String argLineSanity = SurefireConfig.sanityCheckJvmArgs(jvmArgs);
        if (argLineSanity != null) {
            throw new FtException(argLineSanity + "; borra .fasttest y vuelve a ejecutar (re-init)");
        }
        validateAgentJars(jvmArgs);
        // Opcional: FASTTEST_TEST_JAVA_OPTS="-XX:TieredStopAtLevel=1" (suites cortas; Spring largo puede ir peor).
        prependTestJavaOpts(jvmArgs);
        jvmArgs.add("-Dbasedir=" + state.projectRoot);
        if (state.testSystemProperties != null) {
            state.testSystemProperties.forEach((k, v) -> jvmArgs.add("-D" + k + "=" + v));
        }
        jvmArgs.add("-cp");
        jvmArgs.add(cp);
        jvmArgs.add("org.junit.platform.console.ConsoleLauncher");
        if (ClasspathService.consoleSupportsExecute(state.consoleVersion)) {
            // Menos ruido que ConsoleLauncher "legacy"
            jvmArgs.add("execute");
        }
        jvmArgs.add("--disable-banner");
        // none: menos I/O; los fallos vienen del XML (--reports-dir) y los contadores siguen en stdout.
        jvmArgs.add("--details=none");
        jvmArgs.add("--reports-dir=" + PathsUtil.pathForTools(reportsDir));
        jvmArgs.addAll(selectors);
        PathsUtil.writeArgfile(argfile, jvmArgs);

        Map<String, String> env = new HashMap<>();
        if (state.testEnvironment != null) {
            env.putAll(state.testEnvironment);
        }
        env.put("NO_COLOR", "1");
        env.put("TERM", "dumb");
        env.put("JAVA_HOME", PathsUtil.pathForTools(javaHome));

        // cwd = raíz del proyecto, como surefire: los tests leen rutas relativas (src/test/resources/...).
        long t1 = System.currentTimeMillis();
        ProcessUtil.Result r = ProcessUtil.run(
                List.of(java, "@" + PathsUtil.pathForTools(argfile)),
                new ProcessUtil.PathWork(project),
                env,
                remainingMs(deadline));
        long runMs = System.currentTimeMillis() - t1;

        Parsed parsed = parseConsole(r.combined());
        // Con --details=none los contadores vienen del XML, no del stdout.
        mergeXmlCounts(parsed, JUnitXmlReport.counts(reportsDir));
        List<TestReport.Failure> detailed = JUnitXmlReport.failures(reportsDir, state);
        if (!detailed.isEmpty()) {
            parsed.failures = detailed;
        }
        normalizeProcessFailure(r, parsed);
        if (!classes.isEmpty() && parsed.found == 0 && r.ok()) {
            // Selectores de clase/método sin tests: no marcar OK en silencio.
            parsed.failed = 1;
            if (parsed.failures.isEmpty()) {
                parsed.failures.add(new TestReport.Failure(
                        "no-tests",
                        "0 tests for " + target + "; revisa el nombre de clase/método o el filtro"));
            }
        }

        TestReport report = baseReport(runCount, target, className, method, javaHome, javaVersion, compileMs, runMs);
        report.ok = r.ok() && parsed.failed == 0 && parsed.failures.isEmpty()
                && (classes.isEmpty() || parsed.found > 0);
        report.testsFound = parsed.found;
        report.testsSucceeded = parsed.succeeded;
        report.testsFailed = parsed.failed;
        report.testsSkipped = parsed.skipped;
        report.compileSkipped = cre.skipped();
        report.compiledFiles = trimCompiled(cre.compiled(), warnings);
        report.failures = parsed.failures;
        // OK / XML detallado: no hace falta el volcado de consola (ahorra tokens).
        if (!report.ok && detailed.isEmpty()) {
            report.rawSummary = OutputSanitizer.cleanSummary(r.combined(), false);
        }
        if (parsed.failed > detailed.size() && detailed.size() == JUnitXmlReport.MAX_FAILURES) {
            warnings.add("failures capped at " + JUnitXmlReport.MAX_FAILURES);
        }
        report.warning = joinWarnings(warnings);
        if (affected && report.ok) {
            AffectedStore.clear(cache);
        }
        return report;
    }

    private static TestReport baseReport(
            long runCount,
            String target,
            String className,
            String method,
            Path javaHome,
            String javaVersion,
            long compileMs,
            long junitMs) {
        TestReport report = new TestReport();
        report.version = VERSION;
        report.engine = Authorship.displayName(runCount);
        report.target = target;
        report.className = className;
        report.method = method;
        report.compileMs = compileMs;
        report.junitMs = junitMs;
        report.durationMs = compileMs + junitMs;
        report.javaHome = PathsUtil.pathForTools(javaHome);
        report.javaVersion = javaVersion;
        return report;
    }

    private static String joinWarnings(List<String> warnings) {
        return warnings == null || warnings.isEmpty() ? null : String.join("; ", warnings);
    }

    private static List<String> trimCompiled(List<String> compiled, List<String> warnings) {
        if (compiled == null || compiled.isEmpty()) {
            return null;
        }
        if (compiled.size() <= MAX_COMPILED_IN_JSON) {
            return compiled;
        }
        warnings.add("compiled_files truncated " + compiled.size() + "->" + MAX_COMPILED_IN_JSON);
        return new ArrayList<>(compiled.subList(0, MAX_COMPILED_IN_JSON));
    }

    /** Falla pronto si un -javaagent apunta a un jar que ya no está (p.ej. limpia de ~/.m2). */
    private static void prependTestJavaOpts(List<String> jvmArgs) {
        String raw = System.getenv("FASTTEST_TEST_JAVA_OPTS");
        if (raw == null || raw.isBlank()) {
            return;
        }
        List<String> extra = SurefireConfig.expandJvmArgs(SurefireConfig.tokenize(raw.trim()));
        if (!extra.isEmpty()) {
            jvmArgs.addAll(0, extra);
        }
    }

    private static void validateAgentJars(List<String> jvmArgs) throws FtException {
        for (String a : jvmArgs) {
            if (a == null) {
                continue;
            }
            String path = null;
            if (a.startsWith("-javaagent:")) {
                path = a.substring("-javaagent:".length());
            } else if (a.startsWith("-agentpath:")) {
                path = a.substring("-agentpath:".length());
            }
            if (path == null || path.isBlank()) {
                continue;
            }
            int cut = indexOfAgentOptions(path);
            if (cut >= 0) {
                path = path.substring(0, cut);
            }
            Path p = Path.of(path);
            if (!Files.isRegularFile(p)) {
                throw new FtException(
                        "argLine: no existe el agente `" + path + "`; borra .fasttest y ejecuta de nuevo (re-init)");
            }
        }
    }

    private static int indexOfAgentOptions(String path) {
        // -javaagent:jar=options  |  -javaagent:jar=opt1,opt2
        int eq = path.indexOf('=');
        return eq;
    }

    /**
     * Si el proceso falla pero JUnit no contabilizó failures (p.ej. UnsupportedClassVersionError /
     * Incompatible class format), rellenar failures y tests_failed.
     */
    private static void normalizeProcessFailure(ProcessUtil.Result r, Parsed parsed) {
        if (r.ok()) {
            return;
        }
        String combined = r.combined() == null ? "" : r.combined();
        String clean = OutputSanitizer.cleanSummary(combined, false);
        if (parsed.failed == 0) {
            int inferred = 1;
            if (parsed.found > 0 && parsed.succeeded >= 0 && parsed.succeeded < parsed.found) {
                inferred = parsed.found - parsed.succeeded;
            }
            parsed.failed = Math.max(1, inferred);
        }
        if (parsed.failures.isEmpty()) {
            String msg = clean;
            if (msg == null || msg.isBlank() || "ok".equals(msg)) {
                msg = OutputSanitizer.truncate(combined.replaceAll("\\s+", " ").trim(), 500);
            }
            if (msg.isBlank()) {
                msg = "process exited with code " + r.exitCode() + " (no JUnit failure details)";
            }
            String name = "runtime";
            String low = msg.toLowerCase(Locale.ROOT);
            String helpish = combined.toLowerCase(Locale.ROOT);
            if (low.contains("unsupportedclassversion")
                    || low.contains("incompatible class")
                    || low.contains("class file version")
                    || low.contains("compiled by a more recent version")) {
                name = "bytecode/jdk mismatch";
                msg = "Bytecode/JDK incompatible. FastTest recompila con --release del pom; "
                        + "borra target/ y .fasttest/ o lanza de nuevo tras `fasttest init`. "
                        + "Detalle: " + OutputSanitizer.truncate(msg.replaceAll("\\s+", " ").trim(), 240);
            } else if (helpish.contains("--fail-if-no-tests")
                    || helpish.contains("for more information, please refer to the junit")
                    || (helpish.contains("usage:") && helpish.contains("consolelauncher"))) {
                // Ayuda de JUnit Console: suele ser --select-method mal formado (argfile y '#').
                name = "junit-console";
                msg = "JUnit Console rechazó los selectores (salida de ayuda). "
                        + "Prueba la clase entera o un método con Clase::metodo (sin #). "
                        + "Detalle: " + OutputSanitizer.truncate(msg.replaceAll("\\s+", " ").trim(), 240);
            }
            parsed.failures.add(new TestReport.Failure(name, OutputSanitizer.truncate(msg, 500)));
        }
    }

    public static String toJson(TestReport report) {
        slimForJson(report);
        return OutputSanitizer.asciiJson(GSON.toJson(report));
    }

    /**
     * Quita ruido en OK (listas vacías, raw_summary redundante). En fallo mantiene
     * failures/location/java para diagnosticar con pocos tokens extra.
     */
    static void slimForJson(TestReport r) {
        if (r.failures != null && r.failures.isEmpty()) {
            r.failures = null;
        }
        if (r.compiledFiles != null && r.compiledFiles.isEmpty()) {
            r.compiledFiles = null;
        }
        if (r.ok) {
            r.rawSummary = null;
            // En verde basta version + contadores + ms; java_* solo si hubo reinit/aviso.
            if (r.warning == null || !r.warning.contains("reinit")) {
                r.javaHome = null;
                r.javaVersion = null;
            }
        }
    }

    public static void printHuman(TestReport r) {
        if (r.ok) {
            System.out.printf(
                    Locale.ROOT,
                    "ok  %s  tests=%s  compile=%dms junit=%sms total=%dms%s%n",
                    r.target,
                    r.testsSucceeded == null ? "?" : r.testsSucceeded,
                    r.compileMs,
                    r.junitMs == null ? "?" : r.junitMs,
                    r.durationMs,
                    r.warning == null ? "" : "  (" + r.warning + ")");
            return;
        }
        System.out.printf(
                Locale.ROOT,
                "FAIL  %s  compile=%dms total=%dms%n",
                r.target, r.compileMs, r.durationMs);
        if (r.javaVersion != null) {
            System.out.println("java: " + r.javaVersion + " @ " + r.javaHome);
        }
        System.out.printf(
                Locale.ROOT,
                "tests: found=%s succeeded=%s failed=%s skipped=%s%n",
                r.testsFound, r.testsSucceeded, r.testsFailed, r.testsSkipped);
        if (r.failures != null) {
            for (TestReport.Failure f : r.failures) {
                System.out.println("FAIL: " + f.displayName + " - " + f.message);
                if (f.location != null) {
                    System.out.println("  at " + f.location);
                }
            }
        }
        if (r.warning != null) {
            System.out.println("warning: " + r.warning);
        }
        if (r.rawSummary != null && !r.rawSummary.isBlank()) {
            System.out.println("---");
            System.out.println(r.rawSummary);
        }
    }

    private static long remainingMs(long deadline) throws FtException {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) {
            throw new FtException(
                    "timeout tras " + ProcessUtil.formatMs(RUN_TIMEOUT_MS) + " (límite de fasttest run)");
        }
        return left;
    }

    /** Preferir el JDK fijado en init (project.json). Fallback solo si ya no existe. */
    private static Path resolveProjectJavaHome(ProjectState state) throws FtException {
        if (state.javaHome != null && !state.javaHome.isBlank()) {
            Path pinned = Path.of(state.javaHome);
            if (PathsUtil.isUsableJdk(pinned)) {
                return pinned.toAbsolutePath().normalize();
            }
        }
        return PathsUtil.findJavaHome(state.javaRelease);
    }

    /**
     * Parte clase/método. Preferir {@code Clase::metodo} (no rompe PowerShell/Bash).
     * {@code Clase#metodo} también vale si el shell no se come el {@code #}.
     */
    private record MethodTarget(String classPart, String methodPart) {}

    private static MethodTarget splitMethodTarget(String t) throws FtException {
        int colons = t.indexOf("::");
        if (colons >= 0) {
            String m = t.substring(colons + 2).trim();
            if (m.isEmpty()) {
                throw new FtException("falta el nombre del método tras `::` en `" + t + "`");
            }
            return new MethodTarget(t.substring(0, colons).trim(), m);
        }
        int hash = t.indexOf('#');
        if (hash >= 0) {
            String m = t.substring(hash + 1).trim();
            if (m.isEmpty()) {
                throw new FtException("falta el nombre del método tras `#` en `" + t + "`");
            }
            return new MethodTarget(t.substring(0, hash).trim(), m);
        }
        return new MethodTarget(t, null);
    }

    private static boolean isClassNameGlob(String classPart) {
        return classPart != null && (classPart.contains("*") || classPart.contains("?"));
    }

    /**
     * Expande {@code FtPrueba*} / {@code *Test} a FQCN bajo src/test/java (no usa Path con {@code *},
     * que en Windows lanza InvalidPathException).
     */
    private static List<String> expandClassGlob(ProjectState state, String pattern) throws FtException {
        Path testRoot = Path.of(state.testSources);
        if (!Files.isDirectory(testRoot)) {
            return List.of();
        }
        String glob = pattern.contains("/") || pattern.contains(".")
                ? pattern.replace('.', '/')
                : pattern;
        // Solo nombre simple: FtPrueba* → coincide contra el filename
        boolean simpleOnly = !pattern.contains(".") && !pattern.contains("/") && !pattern.contains("$");
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + (simpleOnly ? pattern : glob));
        List<String> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(testRoot)) {
            walk.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                String rel = testRoot.relativize(p).toString().replace('\\', '/');
                String noExt = rel.substring(0, rel.length() - ".java".length());
                String simple = noExt.substring(noExt.lastIndexOf('/') + 1);
                boolean ok = simpleOnly
                        ? matcher.matches(Path.of(simple))
                        : matcher.matches(Path.of(noExt));
                if (ok) {
                    out.add(noExt.replace('/', '.'));
                }
            });
        } catch (IOException e) {
            throw new FtException("error expandiendo comodin `" + pattern + "`", e);
        }
        out.sort(String::compareTo);
        return out;
    }

    /**
     * {@code --select-method} con tipos si hace falta (parametrizados). Si no se puede
     * desambiguar, cae a {@code --select-class} y lo anota en notes.
     */
    private static String resolveMethodSelector(
            ProjectState state, String cls, String method, List<String> notes) throws FtException {
        // Nombre binario: com.foo.Outer$Inner → com/foo/Outer$Inner.class
        Path classFile = Path.of(state.testClasses).resolve(cls.replace('.', '/') + ".class");
        if (Files.isRegularFile(classFile)) {
            String unique = MethodSelector.selectMethod(classFile, cls, method);
            if (unique != null) {
                return "--select-method=" + unique;
            }
            notes.add("metodo `" + method + "` parametrizado/sobrecargado → se ejecuta la clase entera");
            return "--select-class=" + cls;
        }
        return "--select-method=" + cls + "#" + method;
    }

    /**
     * FQCN del test (binario con {@code $} si es anidada). Acepta {@code Outer.Inner} y
     * {@code Outer$Inner}.
     */
    private static String resolveClassName(ProjectState state, String className) throws FtException {
        try {
            return resolveClassNameUnsafe(state, className);
        } catch (InvalidPathException e) {
            throw new FtException("nombre de clase invalido `" + className
                    + "` (¿comodin? usa FtPrueba* entre comillas o paquete com.x.*): " + e.getMessage(), e);
        }
    }

    private static String resolveClassNameUnsafe(ProjectState state, String className) throws FtException {
        Path testRoot = Path.of(state.testSources);
        Path testClasses = Path.of(state.testClasses);
        // Normalizar: Outer.Inner → probar Outer$Inner
        String binary = toBinaryNameCandidate(className);
        if (existsTest(testRoot, testClasses, binary)) {
            return binary;
        }
        // Probar variantes Outer.Inner / Outer$Inner
        for (String cand : nestedCandidates(className)) {
            if (existsTest(testRoot, testClasses, cand)) {
                return cand;
            }
        }
        int dot = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$'));
        final String simpleName = dot >= 0 ? className.substring(dot + 1) : className;
        List<String> matches = new ArrayList<>();
        if (Files.isDirectory(testRoot)) {
            try (Stream<Path> walk = Files.walk(testRoot)) {
                walk.filter(p -> p.getFileName().toString().equals(simpleName + ".java"))
                        .forEach(p -> {
                            String r = testRoot.relativize(p).toString().replace('\\', '/');
                            matches.add(r.substring(0, r.length() - ".java".length()).replace('/', '.'));
                        });
            } catch (IOException e) {
                throw new FtException("error buscando test", e);
            }
        }
        // Anidadas: buscar Outer$Simple.class si Outer.java existe
        if (Files.isDirectory(testClasses)) {
            try (Stream<Path> walk = Files.walk(testClasses)) {
                final String suffix = "$" + simpleName + ".class";
                walk.filter(p -> p.getFileName().toString().equals(simpleName + ".class")
                                || p.getFileName().toString().endsWith(suffix))
                        .forEach(p -> {
                            String r = testClasses.relativize(p).toString().replace('\\', '/');
                            String internal = r.substring(0, r.length() - ".class".length());
                            String fq = internal.replace('/', '.');
                            if (!matches.contains(fq) && existsTest(testRoot, testClasses, fq)) {
                                matches.add(fq);
                            }
                        });
            } catch (IOException e) {
                throw new FtException("error buscando clase anidada", e);
            }
        }
        if (matches.size() == 1) {
            return matches.get(0);
        }
        if (matches.size() > 1) {
            throw new FtException("`" + className + "` es ambiguo; usa el nombre completo: " + String.join(", ", matches));
        }
        throw new FtException("no se encontró el test `" + className + "` bajo " + state.testSources
                + " (anidadas: Outer$Inner o Outer.Inner; parametrizados: mejor la clase entera)");
    }

    private static String toBinaryNameCandidate(String className) {
        // Si ya trae $, es nombre binario.
        if (className.indexOf('$') >= 0) {
            return className;
        }
        return className;
    }

    /** Variantes con {@code $} sustituyendo puntos finales (Outer.Inner → Outer$Inner). */
    private static List<String> nestedCandidates(String className) {
        List<String> out = new ArrayList<>();
        if (className.indexOf('$') >= 0 || !className.contains(".")) {
            return out;
        }
        char[] chars = className.toCharArray();
        for (int i = chars.length - 1; i >= 0; i--) {
            if (chars[i] == '.') {
                chars[i] = '$';
                out.add(new String(chars));
            }
        }
        return out;
    }

    private static boolean existsTest(Path testRoot, Path testClasses, String binaryFqcn) {
        String top = binaryFqcn;
        int dollar = top.indexOf('$');
        if (dollar >= 0) {
            top = top.substring(0, dollar);
        }
        Path java = testRoot.resolve(top.replace('.', '/') + ".java");
        Path cls = testClasses.resolve(binaryFqcn.replace('.', '/') + ".class");
        return Files.isRegularFile(java) || Files.isRegularFile(cls);
    }

    private static final class Parsed {
        int found;
        int succeeded;
        int failed;
        int skipped;
        List<TestReport.Failure> failures = new ArrayList<>();
    }

    private static void mergeXmlCounts(Parsed parsed, JUnitXmlReport.Counts xml) {
        if (xml == null || xml.found() <= 0 && xml.failed() <= 0) {
            return;
        }
        // XML manda cuando la consola no imprimió resumen (--details=none).
        if (parsed.found <= 0 || xml.found() >= parsed.found) {
            parsed.found = xml.found();
            parsed.succeeded = xml.succeeded();
            parsed.failed = Math.max(parsed.failed, xml.failed());
            parsed.skipped = xml.skipped();
        }
    }

    private static Parsed parseConsole(String text) {
        Parsed p = new Parsed();
        String plain = text == null ? "" : text.replaceAll("\\u001B\\[[0-9;?]*[ -/]*[@-~]", "");
        StringBuilder msg = new StringBuilder();
        for (String line : plain.split("\\R")) {
            String l = line.trim();
            Matcher m = COUNT.matcher(l);
            if (m.find()) {
                int n = Integer.parseInt(m.group(1));
                switch (m.group(2)) {
                    case "found" -> p.found = n;
                    case "successful" -> p.succeeded = n;
                    case "failed" -> p.failed = n;
                    case "skipped" -> p.skipped = n;
                    default -> {
                    }
                }
            }
            if (l.startsWith("[X]") || l.contains("FAILED") || l.startsWith("✖")) {
                p.failures.add(new TestReport.Failure(l, ""));
            }
            if (l.contains("AssertionFailedError") || l.contains("Mockito")
                    || (l.contains("Exception") && !l.toLowerCase(Locale.ROOT).contains("deprecated"))
                    || l.contains("Error:")) {
                msg.append(l).append(' ');
            }
        }
        if (!msg.isEmpty()) {
            String m = OutputSanitizer.truncate(msg.toString(), 500);
            if (!p.failures.isEmpty()) {
                p.failures.get(0).message = m;
            } else if (p.failed > 0) {
                p.failures.add(new TestReport.Failure("failure", m));
            }
        }
        return p;
    }
}
