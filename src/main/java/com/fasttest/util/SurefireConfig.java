package com.fasttest.util;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /** Token que es solo un placeholder Maven/Surefire ({@code ${x}} / {@code @{x}}). */
    private static final Pattern ONLY_PLACEHOLDER = Pattern.compile("^\\s*[@$]\\{[^}]+}\\s*$");

    /**
     * Opciones JVM cuyo valor va en el siguiente argv (no pegado con {@code :} / {@code =}).
     * Tras expandir una propiedad hay que separarlas de su valor sin partir rutas con espacios.
     */
    private static final Set<String> OPTIONS_WITH_SEPARATE_VALUE = Set.of(
            "--add-opens",
            "--add-exports",
            "--add-reads",
            "--add-modules",
            "--limit-modules",
            "--patch-module",
            "--module-path",
            "--upgrade-module-path",
            "--class-path",
            "-classpath",
            "-cp",
            "-p",
            "-jar");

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
                } else if (resolved.isBlank()) {
                    // p.ej. @{argLine} vacío
                } else if (ONLY_PLACEHOLDER.matcher(token).matches()) {
                    // Maven interpola ${prop} en el argLine entero y LUEGO trocea.
                    // Si prop = "--add-opens a --add-opens b", hay que volver a trocear;
                    // si no, la JVM recibe un solo argv y falla con Unrecognized option.
                    // tokenizeJvmArgs no parte -javaagent con rutas que tengan espacios.
                    args.addAll(tokenizeJvmArgs(resolved));
                } else {
                    // p.ej. -javaagent:${mockito}: un solo argv aunque la ruta tenga espacios
                    args.add(resolved);
                }
            }
        }
        List<String> expanded = expandJvmArgs(args);
        String sanity = sanityCheckJvmArgs(expanded);
        if (sanity != null) {
            warnings.add(sanity);
        }
        return new SurefireConfig(expanded, props, env, warnings);
    }

    /**
     * Parte entradas que quedaron como una sola cadena con varias opciones JVM
     * (cachés antiguas o argLine mal troceado). No parte {@code -javaagent:} /
     * {@code -D...} solo por espacios en la ruta.
     */
    public static List<String> expandJvmArgs(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String a : raw) {
            if (a == null || a.isBlank()) {
                continue;
            }
            if (hasEmbeddedJvmOption(a)) {
                out.addAll(tokenizeJvmArgs(a));
            } else {
                out.add(a);
            }
        }
        return out;
    }

    /**
     * null si la lista es usable; mensaje si aún queda un argv imposible para la JVM
     * (p.ej. varios {@code --add-opens} pegados).
     */
    public static String sanityCheckJvmArgs(List<String> args) {
        if (args == null) {
            return null;
        }
        for (String a : args) {
            if (a != null && hasEmbeddedJvmOption(a)) {
                return "argLine aún tiene varias opciones JVM en un solo argumento (len="
                        + a.length()
                        + "); la JVM fallará con Unrecognized option";
            }
        }
        return null;
    }

    /** true si hay otra opción JVM tras un espacio (p.ej. {@code --add-opens a --add-opens b}). */
    static boolean hasEmbeddedJvmOption(String a) {
        for (int i = 0; i < a.length() - 1; i++) {
            if (Character.isWhitespace(a.charAt(i)) && isOptionStart(a, i + 1)) {
                return true;
            }
        }
        return false;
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

    /** Separa por espacios respetando comillas dobles (estilo Surefire CommandLineUtils). */
    public static List<String> tokenize(String s) {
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

    /**
     * Trocea una línea de opciones JVM ya interpolada.
     * Diferencia respecto a {@link #tokenize}: no parte rutas con espacios dentro de
     * {@code -javaagent:}, {@code -D}, {@code -Xmx…}; sí separa {@code --add-opens} de su valor.
     */
    static List<String> tokenizeJvmArgs(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                i++;
                continue;
            }
            if (!quoted && Character.isWhitespace(c)) {
                int j = i;
                while (j < s.length() && Character.isWhitespace(s.charAt(j))) {
                    j++;
                }
                if (j >= s.length()) {
                    break;
                }
                boolean split = OPTIONS_WITH_SEPARATE_VALUE.contains(cur.toString()) || isOptionStart(s, j);
                if (split) {
                    if (cur.length() > 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    }
                    i = j;
                    continue;
                }
                // Espacio dentro del valor (ruta con espacios, etc.)
                cur.append(c);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    /** {@code s[i]} inicia una opción JVM ({@code -X…}, {@code -D…}, {@code --…}, {@code -java…}). */
    static boolean isOptionStart(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        if (i >= s.length() || s.charAt(i) != '-') {
            return false;
        }
        if (i + 1 < s.length() && s.charAt(i + 1) == '-') {
            return i + 2 < s.length() && Character.isLetterOrDigit(s.charAt(i + 2));
        }
        // -D, -X, -javaagent, -cp, -ea, …
        return i + 1 < s.length() && Character.isLetter(s.charAt(i + 1));
    }
}
