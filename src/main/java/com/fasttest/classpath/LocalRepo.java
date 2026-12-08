package com.fasttest.classpath;

import com.fasttest.util.CompilerConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Atajos sobre el repo Maven local para no lanzar Maven (unos 4-5 s por llamada) cuando lo que
 * hace falta ya está descargado. Ante cualquier duda devuelve null y se usa Maven.
 */
final class LocalRepo {

    private static final Pattern COMMENT = Pattern.compile("<!--[\\s\\S]*?-->");
    /** Secciones cuyas {@code <dependency>} no son dependencias de runtime del artefacto. */
    private static final Pattern NOT_RUNTIME = Pattern.compile(
            "<(dependencyManagement|build|reporting)>[\\s\\S]*?</\\1>");
    private static final Pattern DEPENDENCY = Pattern.compile("<dependency>([\\s\\S]*?)</dependency>");
    private static final Pattern SCOPE = Pattern.compile("<scope>\\s*(\\w+)\\s*</scope>");
    private static final Pattern OPTIONAL = Pattern.compile("<optional>\\s*true\\s*</optional>");
    private static final Pattern PARENT = Pattern.compile("<parent>([\\s\\S]*?)</parent>");
    private static final int MAX_PARENTS = 10;

    private LocalRepo() {}

    static Path artifact(Path repo, String g, String a, String v, String classifier, String ext) {
        String name = a + "-" + v + (classifier == null || classifier.isBlank() ? "" : "-" + classifier) + "." + ext;
        return repo.resolve(g.replace('.', '/')).resolve(a).resolve(v).resolve(name);
    }

    /**
     * Processorpath sin Maven si todos los procesadores están en el repo local y no tienen
     * dependencias de runtime (Lombok, MapStruct, binding...). null si alguno necesita resolver
     * transitivas.
     */
    static List<Path> selfContainedJars(Path repo, List<CompilerConfig.Coordinate> coords) {
        if (repo == null || !Files.isDirectory(repo)) {
            return null;
        }
        List<Path> jars = new ArrayList<>();
        for (CompilerConfig.Coordinate c : coords) {
            if (c.version() == null || c.version().contains("${") || c.version().endsWith("-SNAPSHOT")
                    || (c.type() != null && !c.type().isBlank() && !"jar".equals(c.type()))) {
                return null;
            }
            Path jar = artifact(repo, c.groupId(), c.artifactId(), c.version(), c.classifier(), "jar");
            if (!Files.isRegularFile(jar) || !noRuntimeDependencies(repo, c.groupId(), c.artifactId(), c.version())) {
                return null;
            }
            jars.add(jar);
        }
        return jars;
    }

    private static boolean noRuntimeDependencies(Path repo, String g, String a, String v) {
        for (int depth = 0; depth < MAX_PARENTS; depth++) {
            Path pom = artifact(repo, g, a, v, null, "pom");
            String raw;
            try {
                raw = COMMENT.matcher(Files.readString(pom, StandardCharsets.UTF_8)).replaceAll("");
            } catch (IOException e) {
                return false;
            }
            if (raw.contains("<relocation>")) {
                return false;
            }
            Matcher parent = PARENT.matcher(raw);
            String body = NOT_RUNTIME.matcher(parent.find() ? parent.replaceFirst("") : raw).replaceAll("");
            Matcher dep = DEPENDENCY.matcher(body);
            while (dep.find()) {
                String d = dep.group(1);
                Matcher scope = SCOPE.matcher(d);
                String s = scope.find() ? scope.group(1) : "compile";
                if (!"test".equals(s) && !"provided".equals(s) && !OPTIONAL.matcher(d).find()) {
                    return false;
                }
            }
            parent.reset();
            if (!parent.find()) {
                return true;
            }
            String p = parent.group(1);
            g = tag(p, "groupId");
            a = tag(p, "artifactId");
            v = tag(p, "version");
            if (g == null || a == null || v == null || v.contains("${")) {
                return false;
            }
        }
        return false;
    }

    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + ">\\s*([^<]+?)\\s*</" + name + ">").matcher(xml);
        return m.find() ? m.group(1) : null;
    }
}
