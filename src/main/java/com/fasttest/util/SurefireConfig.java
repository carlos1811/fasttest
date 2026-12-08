package com.fasttest.util;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.w3c.dom.Element;

/**
 * Lo que el maven-surefire-plugin aplica a la JVM de tests: argLine, systemPropertyVariables y
 * environmentVariables, leídos del effective POM.
 */
public record SurefireConfig(
        List<String> jvmArgs, Map<String, String> systemProperties, Map<String, String> environment,
        List<String> warnings) {

    private static final Pattern PLACEHOLDER = Pattern.compile("[@$]\\{([^}]+)}");

    public static SurefireConfig empty() {
        return new SurefireConfig(List.of(), Map.of(), Map.of(), List.of());
    }

    /**
     * @param classpath entradas resueltas por Maven, para placeholders tipo
     *     {@code @{org.mockito:mockito-core:jar}} (goal dependency:properties)
     * @param localRepo repo Maven local, para {@code ${settings.localRepository}}
     */
    public static SurefireConfig fromEffectivePom(Path effectivePom, List<String> classpath, Path localRepo)
            throws FtException {
        Element project = CompilerConfig.loadProject(effectivePom);
        if (project == null) {
            return empty();
        }
        String argLine = null;
        Map<String, String> props = new LinkedHashMap<>();
        Map<String, String> env = new LinkedHashMap<>();
        for (Element cfg : CompilerConfig.pluginConfigs(project, "maven-surefire-plugin", "default-test")) {
            String a = CompilerConfig.text(cfg, "argLine");
            if (a != null) {
                argLine = a;
            }
            Element spv = CompilerConfig.child(cfg, "systemPropertyVariables");
            if (spv != null) {
                for (Element p : CompilerConfig.children(spv, null)) {
                    props.put(CompilerConfig.localName(p), p.getTextContent() == null ? "" : p.getTextContent().trim());
                }
            }
            Element sp = CompilerConfig.child(cfg, "systemProperties");
            if (sp != null) {
                for (Element p : CompilerConfig.children(sp, null)) {
                    String name = CompilerConfig.text(p, "name");
                    if (name != null) {
                        String v = CompilerConfig.text(p, "value");
                        props.put(name, v == null ? "" : v);
                    } else {
                        props.put(CompilerConfig.localName(p), p.getTextContent() == null ? "" : p.getTextContent().trim());
                    }
                }
            }
            Element ev = CompilerConfig.child(cfg, "environmentVariables");
            if (ev != null) {
                for (Element e : CompilerConfig.children(ev, null)) {
                    env.put(CompilerConfig.localName(e), e.getTextContent() == null ? "" : e.getTextContent().trim());
                }
            }
        }
        Map<String, String> pomProps = new LinkedHashMap<>();
        Element properties = CompilerConfig.child(project, "properties");
        if (properties != null) {
            for (Element p : CompilerConfig.children(properties, null)) {
                pomProps.put(CompilerConfig.localName(p), p.getTextContent() == null ? "" : p.getTextContent().trim());
            }
        }
        if (argLine == null) {
            // Surefire lee la propiedad argLine si el plugin no la fija
            argLine = pomProps.get("argLine");
        }

        List<String> warnings = new ArrayList<>();
        List<String> args = new ArrayList<>();
        if (argLine != null) {
            for (String token : tokenize(argLine)) {
                String resolved = resolve(token, pomProps, classpath, localRepo);
                if (resolved == null) {
                    warnings.add("argLine de surefire: se ignora `" + token + "` (placeholder sin resolver)");
                } else if (!resolved.isBlank()) {
                    args.add(resolved);
                }
            }
        }
        return new SurefireConfig(args, props, env, warnings);
    }

    /** null si queda un placeholder sin resolver; "" si el token entero era un placeholder vacío. */
    private static String resolve(
            String token, Map<String, String> pomProps, List<String> classpath, Path localRepo) {
        Matcher m = PLACEHOLDER.matcher(token);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1).trim();
            String value;
            if (pomProps.containsKey(key)) {
                value = pomProps.get(key);
            } else if ("argLine".equals(key)) {
                // @{argLine} de JaCoCo sin prepare-agent: no aporta nada a la JVM de FastTest
                value = "";
            } else if ("settings.localRepository".equals(key)) {
                value = localRepo == null ? null : PathsUtil.pathForTools(localRepo);
            } else {
                value = artifactFromClasspath(key, classpath);
            }
            if (value == null) {
                return null;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    /** {@code groupId:artifactId:type[:classifier]} → jar del classpath resuelto. */
    private static String artifactFromClasspath(String key, List<String> classpath) {
        String[] parts = key.split(":");
        if (parts.length < 3) {
            return null;
        }
        String dir = "/" + parts[0].replace('.', '/') + "/" + parts[1] + "/";
        String classifier = parts.length >= 4 ? "-" + parts[3] : "";
        for (String entry : classpath) {
            String unix = entry.replace('\\', '/');
            String file = unix.substring(unix.lastIndexOf('/') + 1);
            if (unix.contains(dir) && file.startsWith(parts[1] + "-")
                    && file.endsWith(classifier + "." + parts[2])) {
                return entry;
            }
        }
        return null;
    }

    /** Separa por espacios respetando comillas dobles. */
    static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (char c : s.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }
}
