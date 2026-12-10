package com.fasttest.classpath;

import com.fasttest.project.ProjectState;
import com.fasttest.util.ClassFileUtil;
import com.fasttest.util.CompilerConfig;
import com.fasttest.util.FtException;
import com.fasttest.util.OutputSanitizer;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;
import com.fasttest.util.ReactorUtil;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ClasspathService {

    private static final String CONSOLE_GROUP = "org.junit.platform";
    private static final String CONSOLE_ARTIFACT = "junit-platform-console-standalone";
    /** Para proyectos sin JUnit Platform en el classpath (p.ej. solo JUnit 4). */
    public static final String DEFAULT_CONSOLE_VERSION = "1.11.4";
    private static final Pattern PLATFORM_JAR =
            Pattern.compile("junit-platform-(?:commons|engine|launcher)-(\\d+\\.\\d+\\.\\d+[\\w.-]*?)\\.jar$");

    private static final String DEPENDENCY_PLUGIN = "org.apache.maven.plugins:maven-dependency-plugin:3.8.1";
    private static final String HELP_PLUGIN = "org.apache.maven.plugins:maven-help-plugin:3.5.1";

    private static final long MAVEN_TIMEOUT_MS = 10 * 60_000L;

    /** Resultado del Maven auxiliar (JUnit Console + annotationProcessorPaths). */
    /** @param consoleSource de dónde salió JUnit Console; null si hay que descargarla de Maven Central */
    public record ToolsResult(Path processorPath, String consoleSource, String warning) {}

    private ClasspathService() {}

    /**
     * Resuelve el classpath de test con Maven.
     * Por defecto reutiliza el repo local del usuario (~/.m2/repository o settings.xml).
     * Solo si {@code isolatedM2} es true (o env {@code FASTTEST_ISOLATED_M2=1}) usa {@code .fasttest/m2}.
     */
    public static Path resolveAndCache(Path project, Path cache, Path javaHome) throws FtException {
        return resolveAndCache(project, cache, javaHome, useIsolatedM2FromEnv(), true, null);
    }

    /**
     * @param generate ejecuta antes la fase {@code generate-sources} (OpenAPI, JAXB...) en la misma
     *     invocación de Maven, con el {@code .m2} elegido.
     * @param reactor si no es null, Maven corre desde la raíz con {@code -pl módulo -am compile}: los
     *     módulos hermanos entran al classpath como {@code target/classes} sin instalarlos.
     */
    public static Path resolveAndCache(
            Path project, Path cache, Path javaHome, boolean isolatedM2, boolean generate,
            ReactorUtil.Reactor reactor)
            throws FtException {
        Path outFile = cache.resolve("classpath.txt");
        Path effective = effectivePomFile(cache);
        try {
            Files.deleteIfExists(effective);
        } catch (IOException ignored) {
        }
        Path cwd = reactor != null ? reactor.root() : project;
        List<String> base = mavenCommand(project, cwd, cache, isolatedM2);
        base.add("-DincludeScope=test");
        // Parámetro de tipo File: Maven lo resuelve desde la carpeta de cada módulo.
        base.add("-Dmdep.outputFile=" + rel(project, outFile));
        if (reactor != null) {
            base.add("-pl");
            base.add(reactor.module());
            base.add("-am");
            base.add("-Dmaven.compiler.failOnError=false");
            base.add("compile");
        } else if (generate) {
            base.add("generate-sources");
        }
        base.add(DEPENDENCY_PLUGIN + ":build-classpath");

        // El effective POM (para leer el maven-compiler-plugin) va en la misma invocación.
        // En reactor se escribe uno solo, en la raíz, con todos los proyectos.
        List<String> cmd = new ArrayList<>(base);
        cmd.add("-Doutput=" + rel(cwd, effective));
        cmd.add(HELP_PLUGIN + ":effective-pom");
        Set<Path> hadCache = reactor != null ? modulesWithCache(reactor.root()) : Set.of();
        ProcessUtil.Result r;
        try {
            r = runMaven(cmd, cwd, javaHome, reactor == null);
            if (!r.ok() && r.combined().contains("maven-help-plugin")) {
                r = runMaven(base, cwd, javaHome, reactor == null);
            }
        } finally {
            if (reactor != null) {
                removeForeignCaches(reactor.root(), project, hadCache);
            }
        }
        if (!r.ok()) {
            String out = OutputSanitizer.truncate(mavenOutput(r), 4000);
            throw new FtException(
                    "Maven falló en init"
                            + (reactor != null ? " (reactor " + reactor.root() + " -pl " + reactor.module()
                                    + " -am compile + build-classpath)"
                            : generate ? " (generate-sources + build-classpath)" : " (build-classpath)")
                            + (isolatedM2 ? " con repo aislado .fasttest/m2" : " con el repo Maven del usuario")
                            + ":\n"
                            + out
                            + "\n"
                            + hintFor(r.combined(), isolatedM2, generate));
        }
        if (!Files.isRegularFile(outFile)) {
            throw new FtException("Maven no generó classpath.txt");
        }
        try {
            String raw = Files.readString(outFile, StandardCharsets.UTF_8);
            if (ProjectState.splitClasspath(raw).isEmpty()) {
                throw new FtException(
                        "classpath vacío; descarga deps del proyecto primero"
                                + " (p.ej. `mvn -q dependency:resolve -DincludeScope=test`)");
            }
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath.txt", e);
        }
        return outFile;
    }

    public static Path effectivePomFile(Path cache) {
        return cache.resolve("effective-pom.xml");
    }

    private static Set<Path> modulesWithCache(Path root) {
        Set<Path> out = new HashSet<>();
        for (Path m : ReactorUtil.allModules(root)) {
            if (Files.isDirectory(PathsUtil.cacheDir(m))) {
                out.add(m);
            }
        }
        return out;
    }

    /** build-classpath escribe un classpath.txt en cada módulo del reactor; solo vale el nuestro. */
    private static void removeForeignCaches(Path root, Path project, Set<Path> hadCache) {
        Path self = project.toAbsolutePath().normalize();
        for (Path m : ReactorUtil.allModules(root)) {
            if (m.equals(self)) {
                continue;
            }
            Path c = PathsUtil.cacheDir(m);
            if (!hadCache.contains(m)) {
                ClassFileUtil.deleteTree(c);
            }
        }
    }

    /**
     * Segundo Maven, sobre un POM mínimo en .fasttest (sin plugins ni fases del proyecto): JUnit
     * Console vía repositorio (respeta settings.xml, mirrors y proxy) y annotationProcessorPaths con
     * sus transitivas. No se lanza si no hace falta ninguna de las dos cosas.
     */
    public static ToolsResult resolveTools(
            Path project, Path cache, Path javaHome, boolean isolatedM2, String consoleVersion,
            List<CompilerConfig.Coordinate> processors, Path localRepo)
            throws FtException {
        Path console = cache.resolve(consoleJarName(consoleVersion));
        Path processorFile = cache.resolve("processorpath.txt");
        boolean consoleWasCached = Files.isRegularFile(console);
        boolean needConsole = !consoleWasCached;
        boolean needProcessors = !processors.isEmpty();
        try {
            Files.deleteIfExists(processorFile);
        } catch (IOException ignored) {
        }
        // Atajos sin Maven: lo que ya está en el repo local (lo descargó Maven antes, con settings.xml).
        boolean consoleFromRepo = false;
        if (needConsole && localRepo != null) {
            Path inRepo = LocalRepo.artifact(localRepo, CONSOLE_GROUP, CONSOLE_ARTIFACT, consoleVersion, null, "jar");
            if (Files.isRegularFile(inRepo)) {
                try {
                    Files.copy(inRepo, console, StandardCopyOption.REPLACE_EXISTING);
                    needConsole = false;
                    consoleFromRepo = true;
                } catch (IOException ignored) {
                }
            }
        }
        if (needProcessors) {
            List<Path> jars = LocalRepo.selfContainedJars(localRepo, processors);
            if (jars != null) {
                List<String> entries = new ArrayList<>();
                jars.forEach(j -> entries.add(j.toString()));
                try {
                    Files.writeString(processorFile, ProjectState.joinClasspath(entries), StandardCharsets.UTF_8);
                    needProcessors = false;
                } catch (IOException ignored) {
                }
            }
        }
        if (!needConsole && !needProcessors) {
            return new ToolsResult(
                    processors.isEmpty() ? null : processorFile,
                    consoleWasCached ? "caché .fasttest" : "repo Maven local",
                    null);
        }
        Path pom = cache.resolve("tools").resolve("pom.xml");
        try {
            Files.createDirectories(pom.getParent());
            Files.writeString(pom, CompilerConfig.processorPom(needProcessors ? processors : List.of()),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new FtException("no se pudo preparar " + pom + ": " + e.getMessage(), e);
        }
        // Con -f, Maven resuelve las rutas de los plugins desde la carpeta de ese pom.
        Path toolsDir = pom.getParent();
        List<String> cmd = mavenCommand(project, project, cache, isolatedM2);
        cmd.add("-f");
        cmd.add(rel(project, pom));
        if (needConsole) {
            cmd.add("-Dartifact=" + CONSOLE_GROUP + ":" + CONSOLE_ARTIFACT + ":" + consoleVersion);
            cmd.add("-DoutputDirectory=" + rel(toolsDir, cache));
            cmd.add(DEPENDENCY_PLUGIN + ":copy");
        }
        if (needProcessors) {
            cmd.add("-Dmdep.outputFile=" + rel(toolsDir, processorFile));
            cmd.add(DEPENDENCY_PLUGIN + ":build-classpath");
        }
        ProcessUtil.Result r = runMaven(cmd, project, javaHome);
        if (needProcessors && (!r.ok() || !Files.isRegularFile(processorFile))) {
            StringBuilder gavs = new StringBuilder();
            for (CompilerConfig.Coordinate c : processors) {
                gavs.append("\n  ").append(c.gav());
            }
            throw new FtException("Maven no pudo resolver los annotationProcessorPaths del pom:" + gavs + "\n"
                    + OutputSanitizer.truncate(mavenOutput(r), 3000)
                    + "\nRevisa versiones y mirrors/credenciales en settings.xml.");
        }
        String warning = null;
        if (!r.ok()) {
            warning = "Maven no pudo copiar JUnit Console; se intentará la descarga directa: "
                    + OutputSanitizer.truncate(mavenOutput(r), 600);
        }
        return new ToolsResult(
                processors.isEmpty() ? null : processorFile,
                consoleWasCached ? "caché .fasttest"
                        : consoleFromRepo ? "repo Maven local"
                        : needConsole && Files.isRegularFile(console) ? "Maven (settings.xml)"
                        : null,
                warning);
    }

    private static List<String> mavenCommand(Path project, Path cwd, Path cache, boolean isolatedM2)
            throws FtException {
        try {
            Files.createDirectories(cache);
            if (isolatedM2) {
                Files.createDirectories(cache.resolve("m2"));
            }
        } catch (IOException e) {
            throw new FtException("no se pudo crear " + cache, e);
        }
        List<String> cmd = new ArrayList<>(mvnLauncher(findMvn(project)));
        cmd.add("-q");
        cmd.add("-B");
        if (isolatedM2) {
            cmd.add("-Dmaven.repo.local=" + rel(cwd, cache.resolve("m2")));
        }
        return cmd;
    }

    /**
     * Rutas relativas al proyecto (Maven corre con cwd = proyecto): así ningún argumento lleva
     * espacios y {@code cmd /c} no rompe las comillas en Windows.
     */
    private static String rel(Path base, Path p) {
        Path abs = p.toAbsolutePath().normalize();
        Path b = base.toAbsolutePath().normalize();
        String s;
        try {
            s = b.getRoot() != null && b.getRoot().equals(abs.getRoot())
                    ? b.relativize(abs).toString()
                    : PathsUtil.pathForTools(abs);
        } catch (IllegalArgumentException e) {
            s = PathsUtil.pathForTools(abs);
        }
        return s.isEmpty() ? "." : s.replace('\\', '/');
    }

    private static List<String> mvnLauncher(String mvn) {
        String low = mvn.toLowerCase(Locale.ROOT);
        if (PathsUtil.isWindows() && (low.endsWith(".cmd") || low.endsWith(".bat"))) {
            return List.of("cmd.exe", "/c", mvn);
        }
        if (!PathsUtil.isWindows() && Path.of(mvn).getFileName().toString().equals("mvnw")) {
            // mvnw puede venir del repo sin bit de ejecución
            return List.of("sh", mvn);
        }
        return List.of(mvn);
    }

    private static ProcessUtil.Result runMaven(List<String> cmd, Path project, Path javaHome) throws FtException {
        return runMaven(cmd, project, javaHome, true);
    }

    /**
     * @param quickJvm Maven de vida corta (resolver deps, generate-sources): solo C1 y SerialGC
     *     arrancan ~25% antes. No para el reactor, que compila módulos enteros.
     */
    private static ProcessUtil.Result runMaven(List<String> cmd, Path project, Path javaHome, boolean quickJvm)
            throws FtException {
        Map<String, String> env = new HashMap<>();
        env.put("JAVA_HOME", PathsUtil.pathForTools(javaHome));
        String opts = System.getenv("MAVEN_OPTS");
        if (quickJvm && !"0".equals(System.getenv("FASTTEST_QUICK_MAVEN"))) {
            String user = (opts == null ? "" : opts) + " " + jvmConfig(project);
            StringBuilder extra = new StringBuilder(opts == null ? "" : opts);
            if (!user.contains("TieredStopAtLevel") && !user.contains("TieredCompilation")) {
                extra.append(" -XX:TieredStopAtLevel=1");
            }
            if (!user.matches("(?s).*-XX:\\+Use\\w*GC.*")) {
                extra.append(" -XX:+UseSerialGC");
            }
            env.put("MAVEN_OPTS", extra.toString().trim());
        }
        // getenv(String) no distingue mayúsculas en Windows ("Path"); getenv().get("PATH") sí.
        String inherited = System.getenv("PATH");
        env.put("PATH", javaHome.resolve("bin") + (PathsUtil.isWindows() ? ";" : ":")
                + (inherited == null ? "" : inherited));
        // mvnw escribe en ~/.m2/wrapper/dists; un junction/symlink roto hace NoSuchFileException.
        if (looksLikeWrapper(cmd) && needsAltMavenUserHome()) {
            Path alt = Path.of(System.getProperty("java.io.tmpdir"), "fasttest-mvnw-home");
            try {
                Files.createDirectories(alt);
                env.put("MAVEN_USER_HOME", PathsUtil.pathForTools(alt));
            } catch (IOException ignored) {
            }
        }
        return ProcessUtil.run(cmd, new ProcessUtil.PathWork(project), env, MAVEN_TIMEOUT_MS);
    }

    private static boolean looksLikeWrapper(List<String> cmd) {
        for (String c : cmd) {
            // No usar Path.of: en Windows "g:a:v:goal" (Maven) lanza IllegalArgumentException por ':'.
            String n = c.replace('\\', '/');
            int slash = n.lastIndexOf('/');
            if (slash >= 0) {
                n = n.substring(slash + 1);
            }
            n = n.toLowerCase(Locale.ROOT);
            if (n.equals("mvnw") || n.equals("mvnw.cmd") || n.equals("mvnw.bat")) {
                return true;
            }
        }
        return false;
    }

    /**
     * true si no se puede escribir bajo ~/.m2/wrapper/dists. En Windows un junction a una ruta
     * inexistente (p.ej. C:\Desde-C\...) hace que {@code exists} diga true pero
     * {@code createDirectories} falle con NoSuchFileException — típico al usar mvnw.
     */
    private static boolean needsAltMavenUserHome() {
        if (System.getenv("MAVEN_USER_HOME") != null && !System.getenv("MAVEN_USER_HOME").isBlank()) {
            return false;
        }
        Path dists = Path.of(System.getProperty("user.home"), ".m2", "wrapper", "dists");
        Path probe = dists.resolve("fasttest-write-probe");
        try {
            Files.createDirectories(probe);
            Files.deleteIfExists(probe);
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /** Contenido de {@code .mvn/jvm.config} del proyecto o de un padre (Maven lo suma a MAVEN_OPTS). */
    private static String jvmConfig(Path dir) {
        for (Path d = dir.toAbsolutePath().normalize(); d != null; d = d.getParent()) {
            Path cfg = d.resolve(".mvn").resolve("jvm.config");
            if (Files.isRegularFile(cfg)) {
                try {
                    return Files.readString(cfg);
                } catch (IOException e) {
                    return "";
                }
            }
            if (Files.isDirectory(d.resolve(".mvn"))) {
                return "";
            }
        }
        return "";
    }

    /** Salida de Maven sin los avisos de la JVM ("WARNING: ..."); los de Maven son "[WARNING]". */
    private static String mavenOutput(ProcessUtil.Result r) {
        StringBuilder sb = new StringBuilder();
        for (String line : r.combined().split("\\R")) {
            if (!line.startsWith("WARNING: ") && !line.isBlank()) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static String hintFor(String out, boolean isolatedM2, boolean generate) {
        String low = out == null ? "" : out.toLowerCase(Locale.ROOT);
        List<String> hints = new ArrayList<>();
        if (low.contains("could not resolve") || low.contains("could not be resolved")
                || low.contains("could not find artifact")) {
            hints.add("Maven no encuentra un artefacto (p.ej. el contrato OpenAPI publicado como"
                    + " dependencia). Si solo existe en local, instálalo en tu ~/.m2 con `mvn install`"
                    + " en el repo del contrato, o revisa mirrors/credenciales en settings.xml.");
            if (isolatedM2) {
                hints.add("Estás usando --isolated-m2: ese repo no ve tu ~/.m2. Quita --isolated-m2.");
            }
        }
        boolean specFile = low.contains(".yaml") || low.contains(".yml") || low.contains(".json");
        boolean missing = low.contains("not found") || low.contains("does not exist")
                || low.contains("could not find") || low.contains("no such file");
        if (low.contains("inputspec") || low.contains("spec file") || (specFile && missing)
                || (low.contains("openapi") && missing)) {
            hints.add("El generador OpenAPI no encuentra el contrato: revisa <inputSpec> en el pom. Las"
                    + " rutas relativas se resuelven desde el pom de ESTE proyecto (--project), no desde"
                    + " el harness.");
        }
        if (low.contains("nosuchfileexception") && (low.contains("wrapper") || low.contains("dists"))) {
            hints.add("mvnw no puede escribir en ~/.m2/wrapper/dists (enlace roto o sin permiso)."
                    + " FastTest debería usar un MAVEN_USER_HOME temporal; si sigue fallando,"
                    + " define MAVEN_USER_HOME a una carpeta escribible o usa FASTTEST_MVN con un mvn.cmd real.");
        }
        if (hints.isEmpty()) {
            hints.add("Pista: prueba `mvn -q generate-sources` en la raíz del proyecto; si ahí falla,"
                    + " el problema es del pom/Maven, no de FastTest."
                    + (generate ? " Si no necesitas codegen: `fasttest init --no-generate`." : ""));
        }
        return String.join("\n", hints);
    }

    public static boolean useIsolatedM2FromEnv() {
        String v = System.getenv("FASTTEST_ISOLATED_M2");
        if (v == null || v.isBlank()) {
            return false;
        }
        String low = v.trim().toLowerCase();
        return "1".equals(low) || "true".equals(low) || "yes".equals(low);
    }

    /** Descripción corta del repo usado (para logs de init). */
    public static String describeMavenRepo(Path cache, boolean isolatedM2, List<String> classpath) {
        Path repo = localRepository(cache, isolatedM2, classpath);
        return PathsUtil.pathForTools(repo)
                + (isolatedM2 ? " (aislado)" : " (Maven del usuario; respeta settings.xml)");
    }

    private static String consoleJarName(String version) {
        return CONSOLE_ARTIFACT + "-" + version + ".jar";
    }

    /**
     * Versión de JUnit Platform del proyecto (junit-platform-commons/engine/launcher del classpath).
     * La consola standalone debe coincidir: lleva dentro su propia copia de la plataforma.
     */
    public static String detectPlatformVersion(List<String> classpath) {
        for (String entry : classpath) {
            Matcher m = PLATFORM_JAR.matcher(entry.replace('\\', '/'));
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    /** true si la consola entiende el subcomando {@code execute} (JUnit Platform 1.10+). */
    public static boolean consoleSupportsExecute(String version) {
        if (version == null) {
            return true;
        }
        String[] p = version.split("[.-]");
        try {
            int major = Integer.parseInt(p[0]);
            int minor = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            return major > 1 || minor >= 10;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** Repo Maven local efectivo: deducido del classpath (respeta localRepository de settings.xml). */
    public static Path localRepository(Path cache, boolean isolatedM2, List<String> classpath) {
        if (isolatedM2) {
            return cache.resolve("m2");
        }
        for (String entry : classpath) {
            String unix = entry.replace('\\', '/');
            int i = unix.indexOf("/org/junit/");
            if (i > 0) {
                return Path.of(entry.substring(0, i));
            }
        }
        return Path.of(System.getProperty("user.home"), ".m2", "repository");
    }

    /** JUnit Console en caché; si Maven no lo trajo, último recurso: descarga directa de Maven Central. */
    public static Path ensureConsoleJar(Path cache, String version) throws FtException {
        String jar = consoleJarName(version);
        Path dest = cache.resolve(jar);
        if (Files.isRegularFile(dest)) {
            return dest;
        }
        String url = "https://repo1.maven.org/maven2/org/junit/platform/" + CONSOLE_ARTIFACT + "/"
                + version + "/" + jar;
        try {
            Files.createDirectories(cache);
            Path tmp = cache.resolve(jar + ".part");
            try (InputStream in = URI.create(url).toURL().openStream()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new FtException(
                    "no se pudo obtener " + jar + " ni vía Maven ni de Maven Central — " + e.getMessage()
                            + "\nCópialo manualmente a " + dest
                            + " (o `mvn dependency:copy -Dartifact=" + CONSOLE_GROUP + ":" + CONSOLE_ARTIFACT
                            + ":" + version + " -DoutputDirectory=.fasttest`)", e);
        }
        return dest;
    }

    public static String buildRuntimeClasspath(ProjectState state) throws FtException {
        try {
            String raw = Files.readString(Path.of(state.classpathFile), StandardCharsets.UTF_8);
            List<String> entries = new ArrayList<>();
            entries.add(state.mainClasses);
            entries.add(state.testClasses);
            // FastTest no ejecuta process-resources: los recursos (yaml del contrato, application.yml...)
            // se exponen directamente desde src/.
            Path root = Path.of(state.projectRoot);
            for (String res : List.of("src/test/resources", "src/main/resources")) {
                Path dir = root.resolve(res);
                if (Files.isDirectory(dir)) {
                    entries.add(PathsUtil.pathForTools(dir));
                }
            }
            entries.addAll(ProjectState.splitClasspath(raw));
            entries.add(state.consoleJar);
            return ProjectState.joinClasspath(entries);
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath cacheado", e);
        }
    }

    public static String findMvn() throws FtException {
        return findMvn(null);
    }

    /**
     * Orden: {@code FASTTEST_MVN}, Maven Wrapper del proyecto (o de un pom padre), MAVEN_HOME/M2_HOME,
     * {@code mvn} en el PATH y, por último, distribuciones ya descargadas por mvnw en ~/.m2/wrapper.
     */
    public static String findMvn(Path project) throws FtException {
        String override = System.getenv("FASTTEST_MVN");
        if (override != null && !override.isBlank()) {
            return override.trim();
        }
        Path wrapper = findWrapper(project);
        if (wrapper != null) {
            return PathsUtil.pathForTools(wrapper);
        }

        String exe = PathsUtil.isWindows() ? "mvn.cmd" : "mvn";
        for (String var : new String[] {"MAVEN_HOME", "M2_HOME"}) {
            String home = System.getenv(var);
            if (home != null && !home.isBlank()) {
                Path p = Path.of(home.trim()).resolve("bin").resolve(exe);
                if (Files.isRegularFile(p)) {
                    return p.toString();
                }
            }
        }

        Path onPath = findOnPath(PathsUtil.isWindows() ? new String[] {"mvn.cmd", "mvn.bat"} : new String[] {"mvn"});
        if (onPath != null) {
            return onPath.toString();
        }

        Path cached = newestWrapperDist(exe);
        if (cached != null) {
            return cached.toString();
        }
        throw new FtException("no se encontró Maven: ni mvnw en el proyecto, ni MAVEN_HOME, ni mvn en el PATH"
                + " (define FASTTEST_MVN con la ruta a mvn). Solo hace falta para `fasttest init`.");
    }

    /** {@code mvnw} junto al pom o en un directorio padre que también tenga pom (multi-módulo). */
    private static Path findWrapper(Path project) {
        if (project == null) {
            return null;
        }
        String name = PathsUtil.isWindows() ? "mvnw.cmd" : "mvnw";
        Path cur = project.toAbsolutePath().normalize();
        while (cur != null) {
            Path w = cur.resolve(name);
            if (Files.isRegularFile(w)
                    && Files.isRegularFile(cur.resolve(".mvn").resolve("wrapper").resolve("maven-wrapper.properties"))) {
                return w;
            }
            Path parent = cur.getParent();
            if (parent == null || !Files.isRegularFile(parent.resolve("pom.xml"))) {
                return null;
            }
            cur = parent;
        }
        return null;
    }

    private static Path findOnPath(String[] names) {
        String path = System.getenv("PATH");
        if (path == null) {
            path = System.getenv("Path");
        }
        if (path == null) {
            return null;
        }
        for (String dir : path.split(PathsUtil.isWindows() ? ";" : ":")) {
            if (dir.isBlank()) {
                continue;
            }
            for (String n : names) {
                try {
                    Path p = Path.of(dir.trim().replace("\"", "")).resolve(n);
                    if (Files.isRegularFile(p)) {
                        return p;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    /** Maven ya descargado por cualquier mvnw: ~/.m2/wrapper/dists/apache-maven-X-bin/<hash>/apache-maven-X/bin. */
    private static Path newestWrapperDist(String exe) {
        Path dists = Path.of(System.getProperty("user.home"), ".m2", "wrapper", "dists");
        if (!Files.isDirectory(dists)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(dists, 5, FileVisitOption.FOLLOW_LINKS)) {
            return walk.filter(p -> p.getFileName().toString().equals(exe)
                            && p.getParent() != null
                            && p.getParent().getFileName().toString().equals("bin")
                            && Files.isRegularFile(p))
                    .max(Comparator.comparing(p -> p.getParent().getParent().getFileName().toString()))
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }
}
