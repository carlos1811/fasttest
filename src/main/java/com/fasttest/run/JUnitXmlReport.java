package com.fasttest.run;

import com.fasttest.project.ProjectState;
import com.fasttest.util.OutputSanitizer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Fallos por test a partir del informe XML de JUnit Console ({@code --reports-dir}). */
final class JUnitXmlReport {

    static final int MAX_FAILURES = 10;
    private static final int MAX_TRACE_LINES = 10;
    private static final Pattern FRAME = Pattern.compile("^at\\s+([\\w$.]+)\\.[\\w$<>]+\\(([^:)]+):(\\d+)\\)");

    record Counts(int found, int succeeded, int failed, int skipped) {}

    private JUnitXmlReport() {}

    /**
     * Contadores desde {@code TEST-*.xml}. Con {@code --details=none} la consola no imprime el
     * resumen; el XML sí. Suma engines (Jupiter/Vintage/Suite) sin duplicar casos.
     */
    static Counts counts(Path reportsDir) {
        int tests = 0;
        int failures = 0;
        int errors = 0;
        int skipped = 0;
        if (!Files.isDirectory(reportsDir)) {
            return new Counts(0, 0, 0, 0);
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(reportsDir)) {
            files = s.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("TEST-") && n.endsWith(".xml");
            }).toList();
        } catch (IOException e) {
            return new Counts(0, 0, 0, 0);
        }
        for (Path f : files) {
            Document doc = parse(f);
            if (doc == null) {
                continue;
            }
            NodeList suites = doc.getElementsByTagName("testsuite");
            for (int i = 0; i < suites.getLength(); i++) {
                Element suite = (Element) suites.item(i);
                tests += attrInt(suite, "tests");
                failures += attrInt(suite, "failures");
                errors += attrInt(suite, "errors");
                skipped += attrInt(suite, "skipped");
            }
        }
        int failed = failures + errors;
        int succeeded = Math.max(0, tests - failed - skipped);
        return new Counts(tests, succeeded, failed, skipped);
    }

    private static int attrInt(Element e, String name) {
        String v = e.getAttribute(name);
        if (v == null || v.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Lista vacía si no hay informe o no contiene fallos. */
    static List<TestReport.Failure> failures(Path reportsDir, ProjectState state) {
        List<TestReport.Failure> out = new ArrayList<>();
        if (!Files.isDirectory(reportsDir)) {
            return out;
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(reportsDir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".xml")).sorted().toList();
        } catch (IOException e) {
            return out;
        }
        for (Path f : files) {
            Document doc = parse(f);
            if (doc == null) {
                continue;
            }
            NodeList cases = doc.getElementsByTagName("testcase");
            for (int i = 0; i < cases.getLength() && out.size() < MAX_FAILURES; i++) {
                Element tc = (Element) cases.item(i);
                Element problem = firstChild(tc, "failure", "error");
                if (problem != null) {
                    out.add(toFailure(tc, problem, state));
                }
            }
        }
        return out;
    }

    private static TestReport.Failure toFailure(Element tc, Element problem, ProjectState state) {
        String cls = tc.getAttribute("classname");
        String name = tc.getAttribute("name");
        if (name.endsWith("()")) {
            name = name.substring(0, name.length() - 2);
        }
        String type = problem.getAttribute("type");
        String msg = problem.getAttribute("message");
        String stack = problem.getTextContent() == null ? "" : problem.getTextContent();
        String[] lines = stack.split("\\R");
        if (msg == null || msg.isBlank()) {
            msg = lines.length > 0 ? lines[0].trim() : "";
        } else if (type != null && !type.isBlank()) {
            msg = shortType(type) + ": " + msg;
        }

        String location = null;
        List<String> trace = new ArrayList<>();
        for (String raw : lines) {
            String l = raw.trim();
            if (l.isEmpty()) {
                continue;
            }
            if (trace.isEmpty() || l.startsWith("Caused by:")) {
                trace.add(OutputSanitizer.truncate(l, 300));
                continue;
            }
            Matcher m = FRAME.matcher(l);
            if (m.find() && isProjectClass(m.group(1), state)) {
                trace.add(l);
                if (location == null) {
                    location = sourceLocation(m.group(1), m.group(3), state);
                }
            }
            if (trace.size() >= MAX_TRACE_LINES) {
                break;
            }
        }
        TestReport.Failure f = new TestReport.Failure(
                (cls.isBlank() ? "" : cls + "#") + name, OutputSanitizer.truncate(msg, 800));
        f.location = location;
        f.trace = trace.size() > 1 ? String.join("\n", trace) : null;
        return f;
    }

    private static String shortType(String fqcn) {
        int dot = fqcn.lastIndexOf('.');
        return dot >= 0 ? fqcn.substring(dot + 1) : fqcn;
    }

    /** Clase compilada por FastTest (main o test), no de una librería. */
    private static boolean isProjectClass(String fqcn, ProjectState state) {
        String top = topLevel(fqcn).replace('.', '/') + ".class";
        return Files.isRegularFile(Path.of(state.testClasses).resolve(top))
                || Files.isRegularFile(Path.of(state.mainClasses).resolve(top));
    }

    /** {@code src/test/java/a/b/FooTest.java:42}, relativo a la raíz del proyecto. */
    private static String sourceLocation(String fqcn, String line, ProjectState state) {
        String rel = topLevel(fqcn).replace('.', '/') + ".java";
        Path root = Path.of(state.projectRoot);
        List<String> roots = new ArrayList<>(List.of(state.testSources, state.mainSources));
        if (state.generatedTestSources != null) {
            roots.addAll(state.generatedTestSources);
        }
        if (state.generatedMainSources != null) {
            roots.addAll(state.generatedMainSources);
        }
        for (String r : roots) {
            Path src = Path.of(r).resolve(rel);
            if (Files.isRegularFile(src)) {
                String shown = src.startsWith(root) ? root.relativize(src).toString() : src.toString();
                return shown.replace('\\', '/') + ":" + line;
            }
        }
        return rel + ":" + line;
    }

    private static String topLevel(String fqcn) {
        int d = fqcn.indexOf('$');
        return d >= 0 ? fqcn.substring(0, d) : fqcn;
    }

    private static Element firstChild(Element e, String... names) {
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el) {
                for (String name : names) {
                    if (name.equals(el.getTagName())) {
                        return el;
                    }
                }
            }
        }
        return null;
    }

    private static Document parse(Path f) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return dbf.newDocumentBuilder().parse(f.toFile());
        } catch (Exception e) {
            return null;
        }
    }
}
