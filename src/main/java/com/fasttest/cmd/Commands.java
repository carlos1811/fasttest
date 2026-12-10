package com.fasttest.cmd;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.init.InitService;
import com.fasttest.internal.Authorship;
import com.fasttest.project.ProjectState;
import com.fasttest.run.RunService;
import com.fasttest.run.TestReport;
import com.fasttest.util.FtException;
import com.fasttest.util.OutputSanitizer;
import com.fasttest.util.PathsUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class Commands {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    static final String VERSION = Optional.ofNullable(Commands.class.getPackage().getImplementationVersion())
            .orElse("dev");

    private Commands() {}

    public static int dispatch(String[] args) throws Exception {
        if (args.length == 0) {
            printHelp();
            return 1;
        }
        String cmd = args[0];
        return switch (cmd) {
            case "init" -> doInit(args);
            case "run" -> doRun(args);
            case "status" -> doStatus(args);
            case "doctor" -> doDoctor(args);
            case "help", "-h", "--help" -> {
                printHelp();
                yield 0;
            }
            case "version", "-V", "--version" -> {
                System.out.println("fasttest " + VERSION);
                yield 0;
            }
            default -> {
                System.err.println("comando desconocido: " + cmd);
                printHelp();
                yield 1;
            }
        };
    }

    private static int doInit(String[] args) throws FtException {
        Optional<Path> projectOpt = Optional.empty();
        boolean isolatedM2 = ClasspathService.useIsolatedM2FromEnv();
        boolean generate = true;
        for (int i = 1; i < args.length; i++) {
            if ("--project".equals(args[i]) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            } else if ("--isolated-m2".equals(args[i])) {
                isolatedM2 = true;
            } else if ("--no-generate".equals(args[i])) {
                generate = false;
            }
        }
        Path root = PathsUtil.resolveProjectRoot(projectOpt);
        InitService.Summary s = InitService.init(root, isolatedM2, generate);
        System.out.println("ok: classpath cacheado en " + s.cacheDir());
        System.out.println("  java: " + s.javaHome());
        System.out.println("  java_version: " + PathsUtil.readJavaVersion(s.javaHome()));
        if (s.javaRelease() != null) {
            System.out.println("  java_release: " + s.javaRelease()
                    + " (javac --release; vale cualquier JDK " + s.javaRelease() + "+)");
        } else {
            System.out.println("  java_release: (no detectado en pom; javac sin --release)");
        }
        System.out.println("  maven: " + s.maven());
        if (s.reactor() != null) {
            System.out.println("  reactor: " + s.reactor());
        }
        System.out.println("  maven_repo: " + s.mavenRepo());
        System.out.println("  junit_console: " + s.junitConsole());
        if (!s.testJvmArgs().isEmpty()) {
            List<String> jvmArgs = s.testJvmArgs();
            String joined = String.join(" ", jvmArgs);
            if (joined.length() > 160) {
                System.out.println("  surefire_argLine: " + jvmArgs.size() + " args ("
                        + joined.substring(0, 120) + "…)");
            } else {
                System.out.println("  surefire_argLine: " + joined);
            }
        }
        for (String p : s.annotationProcessors()) {
            System.out.println("  annotation_processor: " + p);
        }
        System.out.println("  entries classpath: " + s.classpathEntries());
        System.out.println("  generate_sources: " + (s.generateSources() ? "sí" : "no (--no-generate)"));
        for (String g : s.generatedMainSources()) {
            System.out.println("  generated: " + g);
        }
        for (String spec : s.specs()) {
            System.out.println("  contrato: " + spec);
        }
        for (String w : s.warnings()) {
            System.out.println("  warning: " + w);
        }
        System.out.println("  nota: init usa Maven una vez; el ciclo run ya no");
        return 0;
    }

    private static int doRun(String[] args) throws FtException {
        List<String> targets = new ArrayList<>();
        boolean json = false;
        boolean affected = false;
        Optional<Path> projectOpt = Optional.empty();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if ("--json".equals(a)) {
                json = true;
            } else if ("--affected".equals(a)) {
                affected = true;
            } else if ("--project".equals(a) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            } else if (!a.startsWith("-")) {
                targets.add(a);
            }
        }
        if (targets.isEmpty() && !affected) {
            throw new FtException("uso: fasttest run <Clase|Clase::metodo|paquete.*>... [--affected] [--json] [--project ruta]");
        }
        String target = targets.isEmpty() ? "--affected" : String.join(" ", targets);
        TestReport report;
        try {
            // resolveProjectRoot también aquí: en harness sin --project el error debe ser JSON.
            Path root = PathsUtil.resolveProjectRoot(projectOpt);
            report = RunService.run(root, targets, affected);
        } catch (FtException e) {
            if (!json) {
                throw e;
            }
            // Con --json el error de herramienta también debe ser JSON, para que Claude lo lea.
            report = new TestReport();
            report.version = VERSION;
            report.engine = Authorship.productName();
            report.ok = false;
            report.target = target;
            report.failures.add(new TestReport.Failure("fasttest", e.getMessage()));
            report.rawSummary = e.getMessage();
            System.out.println(RunService.toJson(report));
            return 1;
        }
        if (json) {
            System.out.println(RunService.toJson(report));
        } else {
            RunService.printHuman(report);
        }
        return report.ok ? 0 : 2;
    }

    private static int doStatus(String[] args) throws FtException {
        boolean json = false;
        Optional<Path> projectOpt = Optional.empty();
        for (int i = 1; i < args.length; i++) {
            if ("--json".equals(args[i])) {
                json = true;
            } else if ("--project".equals(args[i]) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            }
        }
        Path root = PathsUtil.resolveProjectRoot(projectOpt);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("project_root", root.toString());
        boolean initialized = Files.isRegularFile(ProjectState.statePath(root));
        st.put("initialized", initialized);
        if (initialized) {
            ProjectState s = ProjectState.load(root);
            st.put("pom_hash", s.pomHash);
            st.put("java_home", s.javaHome);
            st.put("java_release", s.javaRelease);
            try {
                int n = ProjectState.splitClasspath(Files.readString(Path.of(s.classpathFile))).size();
                st.put("classpath_entries", n);
            } catch (Exception e) {
                st.put("classpath_entries", 0);
            }
        }
        if (json) {
            System.out.println(OutputSanitizer.asciiJson(GSON.toJson(st)));
        } else {
            System.out.println("project: " + st.get("project_root"));
            System.out.println("initialized: " + st.get("initialized"));
            if (st.containsKey("classpath_entries")) {
                System.out.println("classpath_entries: " + st.get("classpath_entries"));
            }
            if (st.containsKey("java_release")) {
                System.out.println("java_release: " + st.get("java_release"));
            }
            if (st.containsKey("pom_hash")) {
                System.out.println("pom_hash: " + st.get("pom_hash"));
            }
        }
        return 0;
    }

    private static int doDoctor(String[] args) throws FtException {
        boolean json = false;
        Optional<Path> projectOpt = Optional.empty();
        for (int i = 1; i < args.length; i++) {
            if ("--json".equals(args[i])) {
                json = true;
            } else if ("--project".equals(args[i]) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            }
        }
        Path root = PathsUtil.resolveProjectRoot(projectOpt);
        Map<String, Object> d = DoctorService.diagnose(root, VERSION);
        if (json) {
            System.out.println(OutputSanitizer.asciiJson(GSON.toJson(d)));
        } else {
            System.out.println("project: " + d.get("project_root"));
            @SuppressWarnings("unchecked")
            List<DoctorService.Check> checks = (List<DoctorService.Check>) d.get("checks");
            for (DoctorService.Check c : checks) {
                System.out.printf("[%-5s] %-15s %s%n", c.status(), c.name(), c.detail());
            }
        }
        return Boolean.TRUE.equals(d.get("ok")) ? 0 : 1;
    }

    private static void printHelp() {
        System.out.println("""
                FastTest %s - tests Java/JUnit sin Maven en el ciclo

                Timeout: run corta a los 4m 30s.
                JDK: FastTest arranca con 17+. El proyecto usa un JDK >= release del pom
                     (17/21/25: el más nuevo vale para releases menores vía --release).
                     Orden: FASTTEST_JAVA_HOME, JAVA_HOME, JDK en ejecución, instalados.
                Maven (solo init): mvnw del proyecto, MAVEN_HOME, PATH o FASTTEST_MVN.
                Lombok/MapStruct: annotationProcessorPaths del pom -> -processorpath.

                Uso:
                  fasttest init [--project ruta] [--isolated-m2] [--no-generate]
                  fasttest run <Clase|Clase::metodo|paquete.*>... [--affected] [--json] [--project ruta]
                  fasttest status [--json] [--project ruta]
                  fasttest doctor [--json] [--project ruta]

                Ejemplos:
                  fasttest init
                  fasttest init --isolated-m2
                  fasttest run com.example.UserServiceTest --json
                  fasttest run UserServiceTest::shouldFind OrderTest --json
                  fasttest run ATest BTest CTest --json
                  fasttest run "com.example.billing.*" --json
                  fasttest run --affected --json

                Método: preferir Clase::metodo (seguro en PowerShell/Bash). Clase#metodo solo entre comillas.
                  Parametrizados/sobrecarga: FastTest ejecuta la clase entera si no puede tipar el método.
                Paquete: "paquete.*". Glob de clase: "FtPrueba*". Anidadas: Outer$Inner o Outer.Inner.
                Varias clases: un solo run (1 JVM). Tres run = tres JVM (caro con Spring).
                Harness: --project con ruta absoluta. Opts extra JVM tests: FASTTEST_TEST_JAVA_OPTS.
                --affected: tests cambiados y los que usan clases main cambiadas desde el
                  último --affected en verde.
                Multi-módulo: --project con el módulo; init usa la raíz del reactor (-pl -am).
                init ejecuta generate-sources (OpenAPI...) y reutiliza ~/.m2.
                run hace init solo si falta, cambió el pom/contrato/módulo hermano o hubo mvn clean.
                """.formatted(VERSION).replace("FastTest", Authorship.productName()));
    }
}
