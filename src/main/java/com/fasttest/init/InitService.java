package com.fasttest.init;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.project.ProjectState;
import com.fasttest.util.CompilerConfig;
import com.fasttest.util.FtException;
import com.fasttest.util.GeneratedSourcesUtil;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.PomUtil;
import com.fasttest.util.ReactorUtil;
import com.fasttest.util.SurefireConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class InitService {

    public record Summary(
            Path cacheDir,
            Path javaHome,
            Integer javaRelease,
            int classpathEntries,
            boolean isolatedM2,
            String mavenRepo,
            String maven,
            String reactor,
            String junitConsole,
            List<String> testJvmArgs,
            boolean generateSources,
            List<String> generatedMainSources,
            List<String> specs,
            List<String> annotationProcessors,
            List<String> warnings) {}

    private InitService() {}

    public static Summary init(Path project) throws FtException {
        return init(project, ClasspathService.useIsolatedM2FromEnv(), true);
    }

    public static Summary init(Path project, boolean isolatedM2) throws FtException {
        return init(project, isolatedM2, true);
    }

    public static Summary init(Path project, boolean isolatedM2, boolean generate) throws FtException {
        Path pom = project.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            throw new FtException("no hay pom.xml en " + project
                    + " (en un harness usa --project con la raíz Maven del código bajo prueba)");
        }
        if (ReactorUtil.isAggregator(pom)) {
            List<String> mods = new ArrayList<>();
            for (Path m : ReactorUtil.modules(project)) {
                mods.add(project.toAbsolutePath().normalize().relativize(m).toString().replace('\\', '/'));
            }
            throw new FtException(project + " es un pom agregador (packaging pom), sin tests propios."
                    + " Usa --project con el módulo que tiene los tests"
                    + (mods.isEmpty() ? "" : ": " + String.join(", ", mods)));
        }
        ReactorUtil.Reactor reactor = ReactorUtil.find(project);
        Path cache = PathsUtil.cacheDir(project);
        String pomHash = PathsUtil.hashFile(pom);
        Integer javaRelease = PomUtil.readCompilerRelease(pom);
        if (javaRelease == null) {
            javaRelease = PomUtil.readCompilerRelease(ReactorUtil.pomWithRelease(project, reactor));
        }
        Path javaHome = PathsUtil.findJavaHome(javaRelease);
        List<String> warnings = new ArrayList<>();
        String envJh = System.getenv("JAVA_HOME");
        if (envJh != null && !envJh.isBlank() && javaRelease != null) {
            Path envPath = Path.of(envJh.trim());
            int envFeat = PathsUtil.isUsableJdk(envPath) ? PathsUtil.javaFeature(envPath) : 0;
            int used = PathsUtil.javaFeature(javaHome);
            if (envFeat > 0 && envFeat < javaRelease && used >= javaRelease) {
                warnings.add("JAVA_HOME es JDK " + envFeat + " pero el pom pide " + javaRelease
                        + "; se usa " + javaHome + " (JDK " + used + "). "
                        + "Un JDK nuevo sirve para releases menores con --release.");
            }
        }
        String maven = ClasspathService.findMvn(project);
        Path cpFile = ClasspathService.resolveAndCache(project, cache, javaHome, isolatedM2, generate, reactor);
        List<String> cpEntries;
        try {
            cpEntries = ProjectState.splitClasspath(Files.readString(cpFile));
        } catch (Exception e) {
            throw new FtException("no se pudo leer " + cpFile, e);
        }
        String platform = ClasspathService.detectPlatformVersion(cpEntries);
        String consoleVersion = platform != null ? platform : ClasspathService.DEFAULT_CONSOLE_VERSION;

        Path effective = ClasspathService.effectivePomFile(cache);
        CompilerConfig compiler = CompilerConfig.fromEffectivePom(effective);
        if (!Files.isRegularFile(effective) && fileContains(pom, "annotationProcessorPaths")) {
            warnings.add("Maven no generó el effective POM: los annotationProcessorPaths (Lombok/MapStruct)"
                    + " no se aplicarán");
        }
        warnings.addAll(compiler.warnings());
        Path localRepo = ClasspathService.localRepository(cache, isolatedM2, cpEntries);
        SurefireConfig surefire = SurefireConfig.fromEffectivePom(effective, cpEntries, localRepo);
        warnings.addAll(surefire.warnings());
        ClasspathService.ToolsResult tools = ClasspathService.resolveTools(
                project, cache, javaHome, isolatedM2, consoleVersion, compiler.processorPaths(), localRepo);
        if (tools.warning() != null) {
            warnings.add(tools.warning());
        }
        Path console = ClasspathService.ensureConsoleJar(cache, consoleVersion);
        Path processorPath = tools.processorPath();
        List<String> processors = new ArrayList<>();
        for (CompilerConfig.Coordinate c : compiler.processorPaths()) {
            processors.add(c.gav());
        }

        List<String> genMain = toStrings(GeneratedSourcesUtil.mainRoots(project));
        List<String> genTest = toStrings(GeneratedSourcesUtil.testRoots(project));
        Map<String, String> specHashes = new LinkedHashMap<>();
        for (Path spec : PomUtil.readInputSpecs(pom, project)) {
            specHashes.put(PathsUtil.pathForTools(spec), PathsUtil.hashFile(spec));
        }

        boolean codegen = PomUtil.looksLikeCodegen(pom);
        if (codegen && !generate) {
            warnings.add("el pom genera código (OpenAPI/JAXB...) y has usado --no-generate:"
                    + " las clases generadas no estarán disponibles para javac");
        } else if (codegen && genMain.isEmpty()) {
            warnings.add("el pom parece generar código pero no hay fuentes en target/generated-sources;"
                    + " revisa la configuración del generador");
        }

        ProjectState state =
                ProjectState.createNew(project, javaHome, pomHash, cpFile, console, javaRelease);
        state.isolatedM2 = isolatedM2;
        state.generateSources = generate;
        state.generatedMainSources = genMain;
        state.generatedTestSources = genTest;
        state.specHashes = specHashes;
        state.processorPathFile = processorPath != null ? PathsUtil.pathForTools(processorPath) : null;
        state.javacArgs = compiler.javacArgs().isEmpty() ? null : compiler.javacArgs();
        state.consoleVersion = consoleVersion;
        state.testJvmArgs = surefire.jvmArgs().isEmpty() ? null : surefire.jvmArgs();
        state.testSystemProperties = surefire.systemProperties().isEmpty() ? null : surefire.systemProperties();
        state.testEnvironment = surefire.environment().isEmpty() ? null : surefire.environment();
        if (reactor != null) {
            state.reactorRoot = PathsUtil.pathForTools(reactor.root());
            state.reactorModule = reactor.module();
        }
        state.save(project);

        return new Summary(
                cache,
                javaHome,
                javaRelease,
                cpEntries.size(),
                isolatedM2,
                ClasspathService.describeMavenRepo(cache, isolatedM2, cpEntries),
                maven,
                reactor == null ? null : reactor.root() + " (-pl " + reactor.module() + " -am)",
                consoleVersion + (platform == null ? " (por defecto; sin JUnit Platform en el classpath)" : "")
                        + " desde " + (tools.consoleSource() != null ? tools.consoleSource()
                        : "descarga directa de Maven Central"),
                surefire.jvmArgs(),
                generate,
                genMain,
                new ArrayList<>(specHashes.keySet()),
                processors,
                warnings);
    }

    /** Motivo por el que la caché ya no vale (null si sigue al día). */
    public static String staleReason(Path project, ProjectState state) throws FtException {
        Path pom = project.resolve("pom.xml");
        if (state.format == null || state.format < ProjectState.FORMAT) {
            return "caché de una versión anterior de FastTest";
        }
        if (Files.isRegularFile(pom) && !PathsUtil.hashFile(pom).equals(state.pomHash)) {
            return "pom.xml cambió";
        }
        if (state.specHashes != null) {
            for (Map.Entry<String, String> e : state.specHashes.entrySet()) {
                Path spec = Path.of(e.getKey());
                if (!Files.isRegularFile(spec)) {
                    return "no existe el contrato " + e.getKey();
                }
                if (!PathsUtil.hashFile(spec).equals(e.getValue())) {
                    return "el contrato cambió: " + spec.getFileName();
                }
            }
        }
        if (state.generatedMainSources != null) {
            for (String root : state.generatedMainSources) {
                if (!Files.isDirectory(Path.of(root))) {
                    return "faltan fuentes generadas (¿mvn clean?): " + root;
                }
            }
        }
        if (!Files.isRegularFile(Path.of(state.classpathFile))) {
            return "falta " + state.classpathFile;
        }
        if (state.processorPathFile != null && !Files.isRegularFile(Path.of(state.processorPathFile))) {
            return "falta " + state.processorPathFile;
        }
        if (state.reactorRoot != null) {
            return reactorStaleReason(project, state);
        }
        return null;
    }

    /**
     * Los módulos hermanos llegan como {@code target/classes} compilados por Maven en init: si cambian
     * sus fuentes o algún pom del reactor, hay que volver a compilarlos.
     */
    private static String reactorStaleReason(Path project, ProjectState state) {
        // createdAt y no la fecha de classpath.txt: build-classpath no reescribe el fichero si no cambia.
        long since;
        String raw;
        try {
            since = Instant.parse(state.createdAt).toEpochMilli();
            raw = Files.readString(Path.of(state.classpathFile));
        } catch (Exception e) {
            return "caché incompleta (" + e.getMessage() + ")";
        }
        Path root = Path.of(state.reactorRoot);
        Path self = project.toAbsolutePath().normalize();
        for (Path dir = self.getParent(); dir != null && dir.startsWith(root); dir = dir.getParent()) {
            if (newerThan(dir.resolve("pom.xml"), since)) {
                return "cambió " + root.relativize(dir.resolve("pom.xml")).toString().replace('\\', '/');
            }
        }
        for (String entry : ProjectState.splitClasspath(raw)) {
            Path p = Path.of(entry).toAbsolutePath().normalize();
            if (!Files.isDirectory(p) || !p.startsWith(root) || p.startsWith(self)) {
                continue;
            }
            Path module = p.getParent() != null ? p.getParent().getParent() : null;
            if (module == null || !Files.isRegularFile(module.resolve("pom.xml"))) {
                continue;
            }
            String name = root.relativize(module).toString().replace('\\', '/');
            if (newerThan(module.resolve("pom.xml"), since)) {
                return "cambió el pom del módulo " + name;
            }
            if (anyNewer(module.resolve("src/main"), since)) {
                return "cambió el código del módulo " + name;
            }
        }
        return null;
    }

    private static boolean newerThan(Path file, long since) {
        try {
            return Files.isRegularFile(file) && Files.getLastModifiedTime(file).toMillis() > since;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean anyNewer(Path dir, long since) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.anyMatch(p -> newerThan(p, since));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean fileContains(Path file, String text) {
        try {
            return Files.readString(file).contains(text);
        } catch (Exception e) {
            return false;
        }
    }

    private static List<String> toStrings(List<Path> paths) {
        List<String> out = new ArrayList<>();
        for (Path p : paths) {
            out.add(PathsUtil.pathForTools(p));
        }
        return out;
    }
}
