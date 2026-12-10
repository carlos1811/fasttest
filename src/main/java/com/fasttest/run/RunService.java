package com.fasttest.run;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.compile.CompileService;
import com.fasttest.init.InitService;
import com.fasttest.internal.Authorship;
import com.fasttest.internal.RunStats;
import com.fasttest.project.ProjectState;
import com.fasttest.util.ClassFileUtil;
import com.fasttest.util.FtException;
import com.fasttest.util.OutputSanitizer;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;
import com.fasttest.util.SurefireConfig;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class RunService {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .disableHtmlEscaping()
            .create();
    private static final Pattern COUNT = Pattern.compile("(\\d+)\\s+tests\\s+(found|successful|failed|skipped)");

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

        // Selectores de JUnit Console: --select-class / --select-method / --select-package
        List<String> selectors = new ArrayList<>();
        List<String> classes = new ArrayList<>();
        String className = null;
        String method = null;
        for (String raw : targets) {
            String t = raw.trim();
            if (t.endsWith(".*")) {
                selectors.add("--select-package=" + t.substring(0, t.length() - 2));
                continue;
            }
            MethodTarget mt = splitMethodTarget(t);
            String cls = resolveClassName(state, mt.classPart());
            classes.add(cls);
            if (mt.methodPart() != null) {
                method = mt.methodPart();
                // JUnit Console pide FQCN#metodo; el argfile lo cita por el #.
                selectors.add("--select-method=" + cls + "#" + method);
            } else {
                selectors.add("--select-class=" + cls);
            }
            className = cls;
        }
        if (targets.size() != 1 || selectors.get(0).startsWith("--select-package")) {
            className = null;
            method = null;
        }
        String target = targets.isEmpty() ? "--affected" : String.join(" ", targets);

        // JDK del proyecto (.fasttest/project.json de init), no el JAVA_HOME de Claude
        Path javaHome = resolveProjectJavaHome(state);
        String javaVersion = PathsUtil.readJavaVersion(javaHome);

        long t0 = System.currentTimeMillis();
        CompileService.CompileResult cre =
                CompileService.compileDirty(state, javaHome, remainingMs(deadline), classes);
        long compileMs = System.currentTimeMillis() - t0;

        List<String> warnings = new ArrayList<>();
        if (autoInit != null) {
            warnings.add("auto init: " + autoInit);
        }
        if (cre.wipedStaleBytecode()) {
            warnings.add("wiped stale bytecode (class major != project JDK); recompiled");
        }
        String envHome = System.getenv("JAVA_HOME");
        if (envHome != null && !envHome.isBlank()
                && !PathsUtil.pathForTools(javaHome).equalsIgnoreCase(PathsUtil.pathForTools(Path.of(envHome)))) {
            warnings.add("ignoring env JAVA_HOME=" + envHome + "; using project JDK from init");
        }

        if (!cre.ok()) {
            TestReport report = new TestReport();
            report.engine = Authorship.displayName(runCount);
            report.ok = false;
            report.target = target;
            report.className = className;
            report.method = method;
            report.testsFound = 0;
            report.testsSucceeded = 0;
            report.testsFailed = 1;
            report.testsSkipped = 0;
            report.durationMs = compileMs;
            report.compileMs = compileMs;
            report.compileSkipped = false;
            report.javaHome = PathsUtil.pathForTools(javaHome);
            report.javaVersion = javaVersion;
            report.compiledFiles = cre.compiled();
            String compileMsg = OutputSanitizer.cleanSummary(cre.error(), false);
            if (compileMsg == null || compileMsg.isBlank()) {
                compileMsg = OutputSanitizer.truncate(cre.error(), 900);
            }
            report.failures = List.of(new TestReport.Failure("compile", compileMsg));
            report.rawSummary = compileMsg;
            report.warning = warnings.isEmpty() ? null : String.join("; ", warnings);
            return report;
        }

        if (cre.skipped()) {
            warnings.add("compile_skipped: bytecode up-to-date (compiled_files empty is normal)");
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
            warnings.add("affected: " + tests.size() + " clase(s) de test"
                    + (tests.isEmpty() ? "" : " (" + String.join(", ", tests) + ")"));
            if (selectors.isEmpty()) {
                TestReport report = new TestReport();
                report.engine = Authorship.displayName(runCount);
                report.ok = true;
                report.target = target;
                report.testsFound = 0;
                report.testsSucceeded = 0;
                report.testsFailed = 0;
                report.testsSkipped = 0;
                report.durationMs = compileMs;
                report.compileMs = compileMs;
                report.compileSkipped = cre.skipped();
                report.javaHome = PathsUtil.pathForTools(javaHome);
                report.javaVersion = javaVersion;
                report.compiledFiles = cre.compiled();
                warnings.add("sin cambios pendientes desde el último run --affected en verde: nada que ejecutar");
                report.warning = String.join("; ", warnings);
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
        jvmArgs.add("--details=summary");
        jvmArgs.add("--details-theme=ascii");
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
        List<TestReport.Failure> detailed = JUnitXmlReport.failures(reportsDir, state);
        if (!detailed.isEmpty()) {
            parsed.failures = detailed;
        }
        normalizeProcessFailure(r, parsed);

        TestReport report = new TestReport();
        report.engine = Authorship.displayName(runCount);
        report.ok = r.ok() && parsed.failed == 0 && parsed.failures.isEmpty();
        report.target = target;
        report.className = className;
        report.method = method;
        report.testsFound = parsed.found;
        report.testsSucceeded = parsed.succeeded;
        report.testsFailed = parsed.failed;
        report.testsSkipped = parsed.skipped;
        report.durationMs = compileMs + runMs;
        report.compileMs = compileMs;
        report.compileSkipped = cre.skipped();
        report.javaHome = PathsUtil.pathForTools(javaHome);
        report.javaVersion = javaVersion;
        report.compiledFiles = cre.compiled();
        report.failures = parsed.failures;
        // Con fallos detallados del XML, el resumen solo lleva contadores (menos tokens).
        report.rawSummary = OutputSanitizer.cleanSummary(r.combined(), report.ok || !detailed.isEmpty());
        if (parsed.failed > detailed.size() && detailed.size() == JUnitXmlReport.MAX_FAILURES) {
            warnings.add("solo se detallan los primeros " + JUnitXmlReport.MAX_FAILURES + " fallos");
        }
        report.warning = warnings.isEmpty() ? null : String.join("; ", warnings);
        if (affected && report.ok) {
            AffectedStore.clear(cache);
        }
        return report;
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
        return OutputSanitizer.asciiJson(GSON.toJson(report));
    }

    public static void printHuman(TestReport r) {
        System.out.printf(
                Locale.ROOT,
                "%s  target=%s  ok=%s  compile=%dms  total=%dms%n",
                r.engine == null ? Authorship.productName() : r.engine,
                r.target, r.ok, r.compileMs, r.durationMs);
        if (r.javaVersion != null) {
            System.out.println("java: " + r.javaVersion + " @ " + r.javaHome);
        }
        if (r.compileSkipped) {
            System.out.println("compile: skipped (up-to-date)");
        } else if (!r.compiledFiles.isEmpty()) {
            System.out.println("compiled: " + r.compiledFiles.size());
        }
        System.out.printf(
                Locale.ROOT,
                "tests: found=%s succeeded=%s failed=%s skipped=%s%n",
                r.testsFound, r.testsSucceeded, r.testsFailed, r.testsSkipped);
        for (TestReport.Failure f : r.failures) {
            System.out.println("FAIL: " + f.displayName + " - " + f.message);
            if (f.location != null) {
                System.out.println("  at " + f.location);
            }
        }
        if (r.warning != null) {
            System.out.println("warning: " + r.warning);
        }
        if (!r.ok && r.rawSummary != null && !r.rawSummary.isBlank()) {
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

    /** FQCN del test: tal cual si existe; si es un nombre simple, se busca bajo src/test/java. */
    private static String resolveClassName(ProjectState state, String className) throws FtException {
        String rel = className.replace('.', '/') + ".java";
        Path testRoot = Path.of(state.testSources);
        Path cls = Path.of(state.testClasses).resolve(className.replace('.', '/') + ".class");
        if (Files.isRegularFile(testRoot.resolve(rel)) || Files.isRegularFile(cls)) {
            return className;
        }
        String simple = className.contains(".")
                ? className.substring(className.lastIndexOf('.') + 1)
                : className;
        List<String> matches = new ArrayList<>();
        if (Files.isDirectory(testRoot)) {
            try (Stream<Path> walk = Files.walk(testRoot)) {
                walk.filter(p -> p.getFileName().toString().equals(simple + ".java"))
                        .forEach(p -> {
                            String r = testRoot.relativize(p).toString().replace('\\', '/');
                            matches.add(r.substring(0, r.length() - ".java".length()).replace('/', '.'));
                        });
            } catch (IOException e) {
                throw new FtException("error buscando test", e);
            }
        }
        if (matches.size() == 1) {
            return matches.get(0);
        }
        if (matches.size() > 1) {
            throw new FtException("`" + className + "` es ambiguo; usa el nombre completo: " + String.join(", ", matches));
        }
        throw new FtException("no se encontró el test `" + className + "` bajo " + state.testSources);
    }

    private static final class Parsed {
        int found;
        int succeeded;
        int failed;
        int skipped;
        List<TestReport.Failure> failures = new ArrayList<>();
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
