package com.fasttest.run;

import java.util.ArrayList;
import java.util.List;

public final class TestReport {
    /** Versión de FastTest (p.ej. 0.2.3); útil en JSON corto para Claude. */
    public String version;
    public String engine;
    public boolean ok;
    public String target;
    public String className;
    public String method;
    public Integer testsFound;
    public Integer testsSucceeded;
    public Integer testsFailed;
    public Integer testsSkipped;
    public long durationMs;
    public long compileMs;
    /** Tiempo de la JVM de tests (duration_ms - compile_ms). */
    public Long junitMs;
    public boolean compileSkipped;
    public String javaHome;
    public String javaVersion;
    public List<String> compiledFiles = new ArrayList<>();
    public List<Failure> failures = new ArrayList<>();
    public String rawSummary;
    public String warning;

    public static final class Failure {
        public String displayName;
        public String message;
        /** Primera línea del proyecto en la traza: {@code src/test/java/.../FooTest.java:42}. */
        public String location;
        /** Excepción, "Caused by" y frames del proyecto (sin JUnit/Mockito/JDK). */
        public String trace;

        public Failure(String displayName, String message) {
            this.displayName = displayName;
            this.message = message;
        }
    }
}
