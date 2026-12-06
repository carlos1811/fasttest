package com.fasttest.run;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.compile.CompileService;
import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class RunService {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();
    private static final Pattern COUNT = Pattern.compile("(\\d+)\\s+tests\\s+(found|successful|failed|skipped)");

    private RunService() {}

    public static TestReport run(Path project, String target) throws FtException {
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

        long t0 = System.currentTimeMillis();
        CompileService.CompileResult cre = CompileService.compileDirty(state);
        long compileMs = System.currentTimeMillis() - t0;

        ensureTestPresent(state, className);

        String cp = ClasspathService.buildRuntimeClasspath(state);
        String java = PathsUtil.tool(Path.of(state.javaHome), "java");
        Path cache = PathsUtil.cacheDir(project);
        Path argfile = cache.resolve("java-run.args");

        List<String> jvmArgs = new ArrayList<>();
        jvmArgs.add("-cp");
        jvmArgs.add(cp);
        jvmArgs.add("org.junit.platform.console.ConsoleLauncher");
        jvmArgs.add("--disable-banner");
        jvmArgs.add("--details=tree");
        jvmArgs.add("--details-theme=ascii");
        if (method != null) {
            jvmArgs.add("--select-method=" + className + "#" + method);
        } else {
            jvmArgs.add("--select-class=" + className);
        }
        PathsUtil.writeArgfile(argfile, jvmArgs);

        long t1 = System.currentTimeMillis();
        ProcessUtil.Result r = ProcessUtil.run(
                List.of(java, "@" + PathsUtil.pathForTools(argfile)), null, null);
        long runMs = System.currentTimeMillis() - t1;

        Parsed parsed = parseConsole(r.combined());
        TestReport report = new TestReport();
        report.ok = r.ok() && parsed.failed == 0;
        report.target = target;
        report.className = className;
        report.method = method;
        report.testsFound = parsed.found;
        report.testsSucceeded = parsed.succeeded;
        report.testsFailed = parsed.failed;
        report.testsSkipped = parsed.skipped;
        report.durationMs = compileMs + runMs;
        report.compileMs = compileMs;
        report.compiledFiles = cre.compiled();
        report.failures = parsed.failures;
        report.rawSummary = truncate(r.combined(), 4000);
        return report;
    }

    public static String toJson(TestReport report) {
        return GSON.toJson(report);
    }

    public static void printHuman(TestReport r) {
        System.out.printf(
                Locale.ROOT,
                "target: %s  ok=%s  compile=%dms  total=%dms%n",
                r.target, r.ok, r.compileMs, r.durationMs);
        if (!r.compiledFiles.isEmpty()) {
            System.out.println("compiled: " + r.compiledFiles.size());
        }
        System.out.printf(
                Locale.ROOT,
                "tests: found=%s succeeded=%s failed=%s skipped=%s%n",
                r.testsFound, r.testsSucceeded, r.testsFailed, r.testsSkipped);
        for (TestReport.Failure f : r.failures) {
            System.out.println("FAIL: " + f.displayName + " — " + f.message);
        }
        if (!r.ok) {
            System.out.println("---");
            System.out.println(r.rawSummary);
        }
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
        StringBuilder msg = new StringBuilder();
        for (String line : text.split("\\R")) {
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
            if (l.contains("AssertionFailedError") || l.contains("Exception") || l.contains("Error:")) {
                msg.append(l).append(' ');
            }
        }
        if (!msg.isEmpty()) {
            String m = truncate(msg.toString(), 500);
            if (!p.failures.isEmpty()) {
                p.failures.get(0).message = m;
            } else if (p.failed > 0) {
                p.failures.add(new TestReport.Failure("failure", m));
            }
        }
        return p;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
