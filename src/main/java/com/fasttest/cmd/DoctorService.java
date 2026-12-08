package com.fasttest.cmd;

import com.fasttest.FastTestMain;
import com.fasttest.classpath.ClasspathService;
import com.fasttest.init.InitService;
import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.PomUtil;
import com.fasttest.util.ReactorUtil;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Diagnóstico sin lanzar Maven: qué JDK, Maven y caché usaría FastTest y qué falta. */
final class DoctorService {

    record Check(String name, String status, String detail) {}

    private DoctorService() {}

    static Map<String, Object> diagnose(Path project, String version) {
        List<Check> checks = new ArrayList<>();
        checks.add(new Check("fasttest", "ok", version + " @ " + jarLocation()));
        checks.add(new Check("runtime_java", "ok",
                System.getProperty("java.version") + " @ " + System.getProperty("java.home")));

        Path pom = project.resolve("pom.xml");
        Integer release = null;
        ReactorUtil.Reactor reactor = null;
        if (!Files.isRegularFile(pom)) {
            checks.add(new Check("pom", "error", "no hay pom.xml en " + project));
        } else if (ReactorUtil.isAggregator(pom)) {
            checks.add(new Check("pom", "error",
                    "pom agregador (packaging pom): usa --project con un módulo que tenga tests"));
        } else {
            reactor = ReactorUtil.find(project);
            try {
                release = PomUtil.readCompilerRelease(pom);
                if (release == null) {
                    release = PomUtil.readCompilerRelease(ReactorUtil.pomWithRelease(project, reactor));
                }
            } catch (FtException e) {
                checks.add(new Check("pom", "warn", e.getMessage()));
            }
            checks.add(new Check("pom", "ok", pom + (release == null ? " (sin release de Java)" : " (Java " + release + ")")));
            checks.add(new Check("reactor", "ok", reactor == null
                    ? "proyecto suelto"
                    : reactor.root() + " (init usará -pl " + reactor.module() + " -am)"));
        }

        try {
            Path jdk = PathsUtil.findJavaHome(release);
            checks.add(new Check("project_jdk", "ok", PathsUtil.readJavaVersion(jdk) + " @ " + jdk));
        } catch (FtException e) {
            checks.add(new Check("project_jdk", "error", e.getMessage()));
        }
        Set<String> jdks = new LinkedHashSet<>();
        for (Path j : PathsUtil.installedJdks()) {
            jdks.add(PathsUtil.javaFeature(j) + " @ " + j.toAbsolutePath().normalize());
        }
        checks.add(new Check("installed_jdks", jdks.isEmpty() ? "warn" : "ok",
                jdks.isEmpty() ? "no se encontraron JDKs en las rutas habituales" : String.join("; ", jdks)));

        try {
            checks.add(new Check("maven", "ok", ClasspathService.findMvn(project)));
        } catch (FtException e) {
            checks.add(new Check("maven", "error", e.getMessage()));
        }
        checks.add(wrapperDists());

        Path statePath = ProjectState.statePath(project);
        if (!Files.isRegularFile(statePath)) {
            checks.add(new Check("cache", "warn", "sin inicializar: el primer run hará init (Maven, una vez)"));
        } else {
            try {
                ProjectState state = ProjectState.load(project);
                String stale = InitService.staleReason(project, state);
                checks.add(new Check("cache", stale == null ? "ok" : "warn", stale == null
                        ? "al día (" + state.createdAt + ", JDK " + state.javaHome + ")"
                        : "el próximo run rehará init: " + stale));
            } catch (FtException e) {
                checks.add(new Check("cache", "warn", e.getMessage()));
            }
        }

        boolean ok = checks.stream().noneMatch(c -> "error".equals(c.status()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("project_root", project.toString());
        out.put("checks", checks);
        return out;
    }

    /** mvnw descarga Maven en ~/.m2/wrapper/dists (o MAVEN_USER_HOME); un enlace roto lo rompe. */
    private static Check wrapperDists() {
        String userHome = System.getenv("MAVEN_USER_HOME");
        Path base = userHome != null && !userHome.isBlank()
                ? Path.of(userHome)
                : Path.of(System.getProperty("user.home"), ".m2");
        Path dists = base.resolve("wrapper").resolve("dists");
        if (Files.exists(dists, LinkOption.NOFOLLOW_LINKS) && !Files.exists(dists)) {
            return new Check("wrapper_dists", "warn", dists + " es un enlace roto: mvnw fallará al descargar"
                    + " Maven. Arréglalo o define MAVEN_USER_HOME con una carpeta escribible.");
        }
        Path probe = Files.isDirectory(dists) ? dists : base;
        if (Files.isDirectory(probe) && !Files.isWritable(probe)) {
            return new Check("wrapper_dists", "warn", probe + " no es escribible (mvnw no podrá descargar Maven)");
        }
        return new Check("wrapper_dists", "ok", dists.toString());
    }

    private static String jarLocation() {
        try {
            return Path.of(FastTestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            return "?";
        }
    }
}
