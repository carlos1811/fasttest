package com.fasttest.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lectura mínima de propiedades de compilación en pom.xml (sin parser XML completo). */
public final class PomUtil {

    private static final Pattern RELEASE_PROP =
            Pattern.compile("<maven\\.compiler\\.release>\\s*(\\d+)\\s*</maven\\.compiler\\.release>");
    private static final Pattern SOURCE_PROP =
            Pattern.compile("<maven\\.compiler\\.source>\\s*(\\d+)\\s*</maven\\.compiler\\.source>");
    private static final Pattern TARGET_PROP =
            Pattern.compile("<maven\\.compiler\\.target>\\s*(\\d+)\\s*</maven\\.compiler\\.target>");
    private static final Pattern PLUGIN_RELEASE =
            Pattern.compile(
                    "<artifactId>\\s*maven-compiler-plugin\\s*</artifactId>[\\s\\S]*?"
                            + "<release>\\s*(\\d+)\\s*</release>",
                    Pattern.CASE_INSENSITIVE);

    private PomUtil() {}

    /**
     * Devuelve el feature release del pom (p.ej. 25), o null si no se puede inferir.
     * Orden: maven.compiler.release → plugin &lt;release&gt; → source/target coincidentes.
     */
    public static Integer readCompilerRelease(Path pom) throws FtException {
        if (pom == null || !Files.isRegularFile(pom)) {
            return null;
        }
        String raw;
        try {
            raw = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new FtException("no se pudo leer " + pom + ": " + e.getMessage(), e);
        }
        Integer release = firstGroupInt(RELEASE_PROP, raw);
        if (release != null) {
            return release;
        }
        release = firstGroupInt(PLUGIN_RELEASE, raw);
        if (release != null) {
            return release;
        }
        Integer source = firstGroupInt(SOURCE_PROP, raw);
        Integer target = firstGroupInt(TARGET_PROP, raw);
        if (source != null && target != null && source.equals(target)) {
            return source;
        }
        if (source != null) {
            return source;
        }
        return target;
    }

    private static Integer firstGroupInt(Pattern p, String raw) {
        Matcher m = p.matcher(raw);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        return null;
    }
}
