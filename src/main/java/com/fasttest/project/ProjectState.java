package com.fasttest.project;

import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class ProjectState {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Sube cuando init guarda datos nuevos; una caché con versión menor se rehace sola. */
    public static final int FORMAT = 3;

    public Integer format;
    public String projectRoot;
    public String javaHome;
    /** Feature release del pom (p.ej. 25) para pasar `--release` a javac. Puede ser null en caches viejas. */
    public Integer javaRelease;
    public String pomHash;
    public String classpathFile;
    public String consoleJar;
    public String mainSources;
    public String testSources;
    public String mainClasses;
    public String testClasses;
    public String createdAt;
    public Boolean isolatedM2;
    /** Si init ejecutó la fase generate-sources de Maven (OpenAPI, JAXB...). */
    public Boolean generateSources;
    public List<String> generatedMainSources;
    public List<String> generatedTestSources;
    /** Contrato (inputSpec) → sha256 en el momento del init. */
    public Map<String, String> specHashes;
    /** Fichero con el -processorpath (annotationProcessorPaths del pom: Lombok, MapStruct...). */
    public String processorPathFile;
    /** Opciones extra de javac sacadas del maven-compiler-plugin (-A..., -processor, -proc:...). */
    public List<String> javacArgs;
    /** Versión de junit-platform-console-standalone, alineada con la JUnit Platform del proyecto. */
    public String consoleVersion;
    /** argLine de surefire ya resuelto. */
    public List<String> testJvmArgs;
    /** systemPropertyVariables / systemProperties de surefire. */
    public Map<String, String> testSystemProperties;
    /** environmentVariables de surefire. */
    public Map<String, String> testEnvironment;
    /** Raíz del reactor Maven si el proyecto es un módulo (null en proyectos sueltos). */
    public String reactorRoot;
    /** Valor de {@code -pl} (ruta del módulo relativa a reactorRoot). */
    public String reactorModule;

    public static Path statePath(Path project) {
        return PathsUtil.cacheDir(project).resolve("project.json");
    }

    public static ProjectState load(Path project) throws FtException {
        Path p = statePath(project);
        if (!Files.isRegularFile(p)) {
            throw new FtException("proyecto no inicializado; ejecuta `fasttest init` en la raíz Maven");
        }
        try {
            String raw = Files.readString(p, StandardCharsets.UTF_8);
            return GSON.fromJson(raw, ProjectState.class);
        } catch (IOException e) {
            throw new FtException("no se pudo leer " + p + ": " + e.getMessage(), e);
        }
    }

    public void save(Path project) throws FtException {
        try {
            Path dir = PathsUtil.cacheDir(project);
            Files.createDirectories(dir);
            Files.writeString(statePath(project), GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new FtException("no se pudo guardar project.json: " + e.getMessage(), e);
        }
    }

    public static ProjectState createNew(
            Path project,
            Path javaHome,
            String pomHash,
            Path classpathFile,
            Path consoleJar,
            Integer javaRelease) {
        ProjectState s = new ProjectState();
        s.format = FORMAT;
        s.projectRoot = PathsUtil.pathForTools(project);
        s.javaHome = PathsUtil.pathForTools(javaHome);
        s.javaRelease = javaRelease;
        s.pomHash = pomHash;
        s.classpathFile = PathsUtil.pathForTools(classpathFile);
        s.consoleJar = PathsUtil.pathForTools(consoleJar);
        s.mainSources = PathsUtil.pathForTools(project.resolve("src/main/java"));
        s.testSources = PathsUtil.pathForTools(project.resolve("src/test/java"));
        s.mainClasses = PathsUtil.pathForTools(project.resolve("target/classes"));
        s.testClasses = PathsUtil.pathForTools(project.resolve("target/test-classes"));
        s.createdAt = Instant.now().toString();
        return s;
    }

    public static List<String> splitClasspath(String cp) {
        String sep = PathsUtil.isWindows() ? ";" : ":";
        return Arrays.stream(cp.trim().split(sep))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    public static String joinClasspath(List<String> entries) {
        String sep = PathsUtil.isWindows() ? ";" : ":";
        return String.join(sep, entries);
    }
}
