package com.fasttest.classpath;

import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ClasspathService {

    private static final String CONSOLE_VERSION = "1.11.4";
    private static final String CONSOLE_JAR =
            "junit-platform-console-standalone-" + CONSOLE_VERSION + ".jar";
    private static final String CONSOLE_URL =
            "https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/"
                    + CONSOLE_VERSION + "/" + CONSOLE_JAR;

    private ClasspathService() {}

    public static Path resolveAndCache(Path project, Path cache, Path javaHome) throws FtException {
        try {
            Files.createDirectories(cache);
        } catch (IOException e) {
            throw new FtException("no se pudo crear " + cache, e);
        }
        Path outFile = cache.resolve("classpath.txt");
        Path localRepo = cache.resolve("m2");
        try {
            Files.createDirectories(localRepo);
        } catch (IOException e) {
            throw new FtException("no se pudo crear repo local " + localRepo, e);
        }

        String mvn = findMvn();
        Map<String, String> env = new HashMap<>();
        env.put("JAVA_HOME", PathsUtil.pathForTools(javaHome));
        String path = javaHome.resolve("bin") + (PathsUtil.isWindows() ? ";" : ":")
                + System.getenv().getOrDefault("PATH", "");
        env.put("PATH", path);

        List<String> cmd = new ArrayList<>();
        // En Windows, .cmd/.bat necesitan cmd.exe /c
        if (PathsUtil.isWindows() && (mvn.endsWith(".cmd") || mvn.endsWith(".bat"))) {
            cmd.add("cmd.exe");
            cmd.add("/c");
        }
        cmd.add(mvn);
        cmd.add("-q");
        cmd.add("-Dmaven.repo.local=" + PathsUtil.toUnix(localRepo));
        cmd.add("-DincludeScope=test");
        cmd.add("-Dmdep.outputFile=" + PathsUtil.toUnix(outFile));
        cmd.add("org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath");

        ProcessUtil.Result r = ProcessUtil.run(cmd, new ProcessUtil.PathWork(project), env);
        if (!r.ok()) {
            throw new FtException("Maven dependency:build-classpath falló:\n" + r.combined());
        }
        if (!Files.isRegularFile(outFile)) {
            throw new FtException("Maven no generó classpath.txt");
        }
        try {
            String raw = Files.readString(outFile, StandardCharsets.UTF_8);
            if (ProjectState.splitClasspath(raw).isEmpty()) {
                throw new FtException("classpath vacío; descarga deps del proyecto primero");
            }
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath.txt", e);
        }
        return outFile;
    }

    public static Path ensureConsoleJar(Path cache) throws FtException {
        Path dest = cache.resolve(CONSOLE_JAR);
        if (Files.isRegularFile(dest)) {
            return dest;
        }
        try {
            Files.createDirectories(cache);
            try (InputStream in = URI.create(CONSOLE_URL).toURL().openStream()) {
                Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new FtException(
                    "no se pudo descargar " + CONSOLE_JAR + " — " + e.getMessage()
                            + "\nDescárgalo manualmente a " + dest, e);
        }
        return dest;
    }

    public static String buildRuntimeClasspath(ProjectState state) throws FtException {
        try {
            String raw = Files.readString(Path.of(state.classpathFile), StandardCharsets.UTF_8);
            List<String> entries = new ArrayList<>();
            entries.add(state.mainClasses);
            entries.add(state.testClasses);
            entries.addAll(ProjectState.splitClasspath(raw));
            entries.add(state.consoleJar);
            return ProjectState.joinClasspath(entries);
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath cacheado", e);
        }
    }

    public static String findMvn() throws FtException {
        List<String> candidates = new ArrayList<>();
        String mavenHome = System.getenv("MAVEN_HOME");
        if (mavenHome == null) {
            mavenHome = System.getenv("M2_HOME");
        }
        if (mavenHome != null) {
            Path bin = Path.of(mavenHome).resolve("bin");
            candidates.add(bin.resolve(PathsUtil.isWindows() ? "mvn.cmd" : "mvn").toString());
        }
        if (PathsUtil.isWindows()) {
            candidates.add("C:\\Tools\\apache-maven-3.9.9\\bin\\mvn.cmd");
            candidates.add("C:\\Tools\\apache-maven\\bin\\mvn.cmd");
            candidates.add("mvn.cmd");
            candidates.add("mvn.bat");
        } else {
            candidates.add("mvn");
        }
        for (String c : candidates) {
            Path p = Path.of(c);
            if (p.isAbsolute() && Files.isRegularFile(p)) {
                return p.toString();
            }
        }
        // PATH: probar con cmd /c en Windows
        for (String c : candidates) {
            if (Path.of(c).isAbsolute()) {
                continue;
            }
            try {
                List<String> probe = PathsUtil.isWindows()
                        ? List.of("cmd.exe", "/c", c, "-v")
                        : List.of(c, "-v");
                ProcessUtil.Result r = ProcessUtil.run(probe, null, null);
                String err = r.stderr() == null ? "" : r.stderr();
                if (r.ok() || err.contains("JAVA_HOME") || err.contains("Apache Maven")) {
                    return c;
                }
            } catch (FtException ignored) {
            }
        }
        throw new FtException("no se encontró Maven (mvn); hace falta solo para `fasttest init`");
    }
}
