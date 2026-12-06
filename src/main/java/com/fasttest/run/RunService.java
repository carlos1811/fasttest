package com.fasttest.run;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.compile.CompileService;
import com.fasttest.internal.Authorship;
import com.fasttest.internal.RunStats;
import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.OutputSanitizer;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;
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
            .create();
    private static final Pattern COUNT = Pattern.compile("(\\d+)\\s+tests\\s+(found|successful|failed|skipped)");

    /** Límite total de un `fasttest run` (compilar + tests). */
    public static final long RUN_TIMEOUT_MS = 4 * 60_000L + 30_000L; // 4m 30s

    private RunService() {}

    public static TestReport run(Path project, String target) throws FtException {
        long deadline = System.currentTimeMillis() + RUN_TIMEOUT_MS;
        long runCount = RunStats.incrementAndGet();
        ProjectState state = ProjectState.load(project);
        Path pom = project.resolve("pom.xml");
        if (Files.isRegularFile(pom)) {
            String h = PathsUtil.hashFile(pom);
            if (!h.equals(state.pomHash)) {
                throw new FtException("pom.xml cambió desde `fasttest init`; vuelve a ejecutar `fasttest init`");
            }
        }

        String className;
        String method = null;
        int hash = target.indexOf('#');
        if (hash >= 0) {
            className = target.substring(0, hash).trim();
            method = target.substring(hash + 1).trim();
        } else {
            className = target.trim();
        }

        ensureTestPresent(state, className);

        // JDK del proyecto (.fasttest/project.json de init), no el JAVA_HOME de Claude
        Path javaHome = resolveProjectJavaHome(state);
        String javaVersion = PathsUtil.readJavaVersion(javaHome);

        long t0 = System.currentTimeMillis();
        CompileService.CompileResult cre =
                CompileService.compileDirty(state, javaHome, remainingMs(deadline), className);
        long compileMs = System.currentTimeMillis() - t0;

        List<String> warnings = new ArrayList<>();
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

        String cp = ClasspathService.buildRuntimeClasspath(state);
        String java = PathsUtil.tool(javaHome, "java");
        Path cache = PathsUtil.cacheDir(project);
        Path argfile = cache.resolve("java-run.args");

        List<String> jvmArgs = new ArrayList<>();
        jvmArgs.add("-cp");
        jvmArgs.add(cp);
        // Menos ruido que ConsoleLauncher "legacy"
        jvmArgs.add("org.junit.platform.console.ConsoleLauncher");
        jvmArgs.add("execute");
        jvmArgs.add("--disable-banner");
        jvmArgs.add("--details=summary");
        jvmArgs.add("--details-theme=ascii");
        if (method != null) {
            jvmArgs.add("--select-method=" + className + "#" + method);
        } else {
            jvmArgs.add("--select-class=" + className);
        }
        PathsUtil.writeArgfile(argfile, jvmArgs);

        Map<String, String> env = new HashMap<>();
        env.put("NO_COLOR", "1");
        env.put("TERM", "dumb");
        env.put("JAVA_HOME", PathsUtil.pathForTools(javaHome));

        long t1 = System.currentTimeMillis();
        ProcessUtil.Result r = ProcessUtil.run(
                List.of(java, "@" + PathsUtil.pathForTools(argfile)),
                null,
                env,
                remainingMs(deadline));
        long runMs = System.currentTimeMillis() - t1;

        Parsed parsed = parseConsole(r.combined());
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
        report.rawSummary = OutputSanitizer.cleanSummary(r.combined(), report.ok);
        report.warning = warnings.isEmpty() ? null : String.join("; ", warnings);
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
            if (low.contains("unsupportedclassversion")
                    || low.contains("incompatible class")
                    || low.contains("class file version")
                    || low.contains("compiled by a more recent version")) {
                name = "bytecode/jdk mismatch";
            }
            parsed.failures.add(new TestReport.Failure(name, OutputSanitizer.truncate(msg, 500)));
        }
    }

    public static String toJson(TestReport report) {
        return GSON.toJson(report);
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
            System.out.println("FAIL: " + f.displayName + " — " + f.message);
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
        return PathsUtil.findJavaHome();
    }

    private static void ensureTestPresent(ProjectState state, String className) throws FtException {
        String rel = className.replace('.', '/') + ".java";
        Path src = Path.of(state.testSources).resolve(rel);
        Path cls = Path.of(state.testClasses).resolve(className.replace('.', '/') + ".class");
        if (Files.isRegularFile(src) || Files.isRegularFile(cls)) {
            return;
        }
        String simple = className.contains(".")
                ? className.substring(className.lastIndexOf('.') + 1)
                : className;
        Path testRoot = Path.of(state.testSources);
        if (Files.isDirectory(testRoot)) {
            try (Stream<Path> walk = Files.walk(testRoot)) {
                boolean found = walk.anyMatch(p -> p.getFileName().toString().equals(simple + ".java"));
                if (found) {
                    return;
                }
            } catch (IOException e) {
                throw new FtException("error buscando test", e);
            }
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
