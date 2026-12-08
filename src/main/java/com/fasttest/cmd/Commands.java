package com.fasttest.cmd;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.init.InitService;
import com.fasttest.internal.Authorship;
import com.fasttest.project.ProjectState;
import com.fasttest.run.RunService;
import com.fasttest.run.TestReport;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class Commands {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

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
            case "help", "-h", "--help" -> {
                printHelp();
                yield 0;
            }
            case "version", "-V", "--version" -> {
                System.out.println("fasttest 0.1.5");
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
        for (int i = 1; i < args.length; i++) {
            if ("--project".equals(args[i]) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            } else if ("--isolated-m2".equals(args[i])) {
                isolatedM2 = true;
            }
        }
        Path root = PathsUtil.resolveProjectRoot(projectOpt);
        InitService.Summary s = InitService.init(root, isolatedM2);
        System.out.println("ok: classpath cacheado en " + s.cacheDir());
        System.out.println("  java: " + s.javaHome());
        System.out.println("  java_version: " + PathsUtil.readJavaVersion(s.javaHome()));
        if (s.javaRelease() != null) {
            System.out.println("  java_release: " + s.javaRelease() + " (--release en javac)");
        } else {
            System.out.println("  java_release: (no detectado en pom; javac sin --release)");
        }
        System.out.println("  maven_repo: " + s.mavenRepo());
        System.out.println("  entries classpath: " + s.classpathEntries());
        System.out.println("  nota: init usa Maven una vez; el ciclo run ya no");
        return 0;
    }

    private static int doRun(String[] args) throws FtException {
        String target = null;
        boolean json = false;
        Optional<Path> projectOpt = Optional.empty();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if ("--json".equals(a)) {
                json = true;
            } else if ("--project".equals(a) && i + 1 < args.length) {
                projectOpt = Optional.of(Path.of(args[++i]));
            } else if (!a.startsWith("-")) {
                target = a;
            }
        }
        if (target == null) {
            throw new FtException("uso: fasttest run <ClaseTest|#metodo> [--json] [--project ruta]");
        }
        Path root = PathsUtil.resolveProjectRoot(projectOpt);
        TestReport report = RunService.run(root, target);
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
            System.out.println(GSON.toJson(st));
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

    private static void printHelp() {
        System.out.println("""
                FastTest 0.1.5 — tests Java/JUnit sin Maven en el ciclo

                Timeout: run corta a los 4m 30s.
                JDK: el de init; javac usa --release del pom; invalida .class de otro major.

                Uso:
                  fasttest init [--project ruta] [--isolated-m2]
                  fasttest run <Clase|Clase#metodo> [--json] [--project ruta]
                  fasttest status [--json] [--project ruta]

                Ejemplos:
                  fasttest init
                  fasttest init --isolated-m2
                  fasttest run com.example.UserServiceTest --json
                  fasttest run UserServiceTest#shouldFind --json

                Tip: init reutiliza ~/.m2 por defecto; --isolated-m2 solo si hace falta.
                """.replace("FastTest", Authorship.productName()));
    }
}
