package com.example.greet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class GreetingServiceTest {

    @Test
    void welcomesByName() {
        assertEquals("Hola, Ada!", new GreetingService().welcome("Ada"));
    }

    @Test
    void mocksWithAgentFromArgLine() {
        boolean agent = ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .anyMatch(a -> a.startsWith("-javaagent:") && a.contains("mockito-core"));
        assertTrue(agent, "falta el -javaagent de Mockito del argLine de surefire");
        GreetingService service = mock(GreetingService.class);
        when(service.welcome("x")).thenReturn("mocked");
        assertEquals("mocked", service.welcome("x"));
    }

    @Test
    void addOpensFromPropertyAreAppliedAsSeparateJvmArgs() {
        // Si @{fasttest.addOpens} se pasara como un solo argv, la JVM ni arrancaría.
        var input = ManagementFactory.getRuntimeMXBean().getInputArguments();
        assertTrue(
                input.stream().anyMatch(a -> a.contains("java.base/java.lang=ALL-UNNAMED")),
                "falta --add-opens java.base/java.lang; input=" + input);
        assertTrue(
                input.stream().anyMatch(a -> a.contains("java.base/java.util=ALL-UNNAMED")),
                "falta --add-opens java.base/java.util; input=" + input);
        assertTrue(
                input.stream().anyMatch(a -> a.contains("java.base/java.util.concurrent=ALL-UNNAMED")),
                "falta --add-opens java.base/java.util.concurrent; input=" + input);
        assertTrue(
                input.stream().anyMatch(a -> a.contains("sun.nio.ch=ALL-UNNAMED")),
                "falta --add-exports sun.nio.ch; input=" + input);
        // Ningún argv debe seguir siendo un blob con varias flags.
        assertTrue(
                input.stream().noneMatch(a -> a.contains(" --add-opens ") || a.contains(" --add-exports ")),
                "hay un argv con varias opciones JVM pegadas; input=" + input);
    }

    @Test
    void surefireSystemPropertiesAndEnvironment() {
        assertEquals("test", System.getProperty("app.env"));
        assertEquals("on", System.getenv("FASTTEST_DEMO"));
    }

    @Test
    void workingDirectoryIsProjectRoot() {
        assertTrue(Files.exists(Path.of("src/test/resources/data.txt")), "cwd != raíz del proyecto");
    }
}
