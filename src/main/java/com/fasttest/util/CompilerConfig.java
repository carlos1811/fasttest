package com.fasttest.util;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/**
 * Configuración de javac del maven-compiler-plugin leída del effective POM (propiedades, parent y
 * pluginManagement ya resueltos por Maven).
 */
public record CompilerConfig(List<Coordinate> processorPaths, List<String> javacArgs, List<String> warnings) {

    public record Coordinate(String groupId, String artifactId, String version, String type, String classifier) {
        public String gav() {
            return groupId + ":" + artifactId + ":" + version;
        }
    }

    public static CompilerConfig empty() {
        return new CompilerConfig(List.of(), List.of(), List.of());
    }

    public boolean hasProcessorPaths() {
        return !processorPaths.isEmpty();
    }

    public static CompilerConfig fromEffectivePom(Path effectivePom) throws FtException {
        Element project = loadProject(effectivePom);
        if (project == null) {
            return empty();
        }
        List<Element> configs = pluginConfigs(project, "maven-compiler-plugin", "default-compile", "default-testCompile");

        List<Coordinate> coords = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Set<String> processors = new LinkedHashSet<>();
        List<String> args = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String proc = null;
        for (Element cfg : configs) {
            Element paths = child(cfg, "annotationProcessorPaths");
            if (paths != null) {
                for (Element p : children(paths, null)) {
                    String g = text(p, "groupId");
                    String a = text(p, "artifactId");
                    if (g == null || a == null) {
                        continue;
                    }
                    String v = text(p, "version");
                    if (v == null || v.isBlank() || v.contains("${")) {
                        v = managedVersion(project, g, a);
                    }
                    if (v == null) {
                        warnings.add("annotationProcessorPaths: sin versión para " + g + ":" + a + "; se ignora");
                        continue;
                    }
                    String type = text(p, "type");
                    String classifier = text(p, "classifier");
                    if (seen.add(g + ":" + a + ":" + v + ":" + classifier)) {
                        coords.add(new Coordinate(g, a, v, type, classifier));
                    }
                }
            }
            Element names = child(cfg, "annotationProcessors");
            if (names != null) {
                for (Element n : children(names, null)) {
                    String t = n.getTextContent();
                    if (t != null && !t.isBlank()) {
                        processors.add(t.trim());
                    }
                }
            }
            Element compilerArgs = child(cfg, "compilerArgs");
            if (compilerArgs != null) {
                for (Element arg : children(compilerArgs, null)) {
                    String t = arg.getTextContent() == null ? "" : arg.getTextContent().trim();
                    if (t.startsWith("-A") && !args.contains(t)) {
                        args.add(t);
                    }
                }
            }
            String p = text(cfg, "proc");
            if (p != null && !p.isBlank()) {
                proc = p.trim();
            }
        }
        if (!processors.isEmpty()) {
            args.add("-processor");
            args.add(String.join(",", processors));
        }
        if ("none".equals(proc) || "full".equals(proc)) {
            args.add("-proc:" + proc);
        }
        return new CompilerConfig(coords, args, warnings);
    }

    /** Versión desde dependencyManagement o dependencies del effective POM. */
    private static String managedVersion(Element project, String g, String a) {
        for (Element deps : new Element[] {path(project, "dependencyManagement", "dependencies"),
                child(project, "dependencies")}) {
            if (deps == null) {
                continue;
            }
            for (Element d : children(deps, "dependency")) {
                if (g.equals(text(d, "groupId")) && a.equals(text(d, "artifactId"))) {
                    String v = text(d, "version");
                    if (v != null && !v.isBlank() && !v.contains("${")) {
                        return v.trim();
                    }
                }
            }
        }
        return null;
    }

    /** POM mínimo para que Maven resuelva los procesadores con sus dependencias transitivas. */
    public static String processorPom(List<Coordinate> coords) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n")
                .append("  <modelVersion>4.0.0</modelVersion>\n")
                .append("  <groupId>fasttest.local</groupId>\n")
                .append("  <artifactId>annotation-processors</artifactId>\n")
                .append("  <version>0</version>\n")
                .append("  <packaging>pom</packaging>\n")
                .append("  <dependencies>\n");
        for (Coordinate c : coords) {
            sb.append("    <dependency>\n");
            tag(sb, "groupId", c.groupId());
            tag(sb, "artifactId", c.artifactId());
            tag(sb, "version", c.version());
            tag(sb, "type", c.type());
            tag(sb, "classifier", c.classifier());
            sb.append("    </dependency>\n");
        }
        sb.append("  </dependencies>\n</project>\n");
        return sb.toString();
    }

    private static void tag(StringBuilder sb, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String v = value.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        sb.append("      <").append(name).append('>').append(v).append("</").append(name).append(">\n");
    }

    /** Elemento {@code <project>} del effective POM, o null si no existe. */
    static Element loadProject(Path effectivePom) throws FtException {
        if (!Files.isRegularFile(effectivePom)) {
            return null;
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            // maven-help-plugin a veces repite la declaración <?xml?> tras su cabecera de comentarios
            String xml = Files.readString(effectivePom, StandardCharsets.UTF_8)
                    .replaceAll("<\\?xml[^>]*\\?>", "")
                    .trim();
            Document doc = b.parse(new InputSource(new StringReader(xml)));
            Element root = doc.getDocumentElement();
            if ("project".equals(localName(root))) {
                return root;
            }
            // Reactor (-pl módulo -am): <projects> en orden de build; el módulo pedido va el último.
            List<Element> projects = children(root, "project");
            return projects.isEmpty() ? null : projects.get(projects.size() - 1);
        } catch (Exception e) {
            throw new FtException("no se pudo leer el effective POM " + effectivePom + ": " + e.getMessage(), e);
        }
    }

    /** {@code <configuration>} del plugin y de las ejecuciones indicadas, en ese orden. */
    static List<Element> pluginConfigs(Element project, String artifactId, String... executionIds) {
        List<Element> configs = new ArrayList<>();
        Element plugins = path(project, "build", "plugins");
        if (plugins == null) {
            return configs;
        }
        for (Element plugin : children(plugins, "plugin")) {
            if (!artifactId.equals(text(plugin, "artifactId"))) {
                continue;
            }
            Element cfg = child(plugin, "configuration");
            if (cfg != null) {
                configs.add(cfg);
            }
            Element executions = child(plugin, "executions");
            if (executions == null) {
                continue;
            }
            for (Element ex : children(executions, "execution")) {
                Element exCfg = child(ex, "configuration");
                if (exCfg != null && List.of(executionIds).contains(text(ex, "id"))) {
                    configs.add(exCfg);
                }
            }
        }
        return configs;
    }

    static Element path(Element e, String... names) {
        Element cur = e;
        for (String n : names) {
            if (cur == null) {
                return null;
            }
            cur = child(cur, n);
        }
        return cur;
    }

    static Element child(Element e, String name) {
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el && name.equals(localName(el))) {
                return el;
            }
        }
        return null;
    }

    static List<Element> children(Element e, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el && (name == null || name.equals(localName(el)))) {
                out.add(el);
            }
        }
        return out;
    }

    static String localName(Element el) {
        String n = el.getLocalName() != null ? el.getLocalName() : el.getTagName();
        int i = n.indexOf(':');
        return i >= 0 ? n.substring(i + 1) : n;
    }

    static String text(Element e, String name) {
        Element c = child(e, name);
        if (c == null || c.getTextContent() == null) {
            return null;
        }
        String t = c.getTextContent().trim();
        return t.isEmpty() ? null : t;
    }
}
