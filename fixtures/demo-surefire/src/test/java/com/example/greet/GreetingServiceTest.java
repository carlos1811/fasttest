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
    void surefireSystemPropertiesAndEnvironment() {
        assertEquals("test", System.getProperty("app.env"));
        assertEquals("on", System.getenv("FASTTEST_DEMO"));
    }

    @Test
    void workingDirectoryIsProjectRoot() {
        assertTrue(Files.exists(Path.of("src/test/resources/data.txt")), "cwd != raíz del proyecto");
    }
}
