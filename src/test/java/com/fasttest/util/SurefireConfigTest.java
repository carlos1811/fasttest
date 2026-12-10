package com.fasttest.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SurefireConfigTest {

    @TempDir
    Path tmp;

    @Test
    void tokenizeSplitsAddOpensPairs() {
        List<String> t = SurefireConfig.tokenize(
                "--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED");
        assertEquals(
                List.of(
                        "--add-opens",
                        "java.base/java.lang=ALL-UNNAMED",
                        "--add-opens",
                        "java.base/java.util=ALL-UNNAMED"),
                t);
    }

    @Test
    void tokenizeJvmArgsKeepsJavaagentPathWithSpaces() {
        String agent = "-javaagent:C:\\Users\\carlos pc\\.m2\\mockito.jar";
        String line = "--add-opens java.base/java.lang=ALL-UNNAMED " + agent + " -Xshare:off";
        List<String> t = SurefireConfig.tokenizeJvmArgs(line);
        assertEquals(
                List.of(
                        "--add-opens",
                        "java.base/java.lang=ALL-UNNAMED",
                        agent,
                        "-Xshare:off"),
                t);
    }

    @Test
    void tokenizeJvmArgsKeepsDashDWithSpaces() {
        List<String> t = SurefireConfig.tokenizeJvmArgs(
                "-Dbasedir=C:\\Users\\carlos pc\\proj --add-opens java.base/java.lang=ALL-UNNAMED");
        assertEquals(
                List.of(
                        "-Dbasedir=C:\\Users\\carlos pc\\proj",
                        "--add-opens",
                        "java.base/java.lang=ALL-UNNAMED"),
                t);
    }

    @Test
    void expandJvmArgsSplitsLegacyBlob() {
        String blob =
                "--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED"
                        + " --add-opens java.base/java.io=ALL-UNNAMED";
        assertTrue(blob.length() > 80);
        List<String> expanded = SurefireConfig.expandJvmArgs(List.of(blob, "-Xshare:off"));
        assertEquals(7, expanded.size());
        assertEquals("--add-opens", expanded.get(0));
        assertEquals("java.base/java.lang=ALL-UNNAMED", expanded.get(1));
        assertEquals("-Xshare:off", expanded.get(6));
        assertNull(SurefireConfig.sanityCheckJvmArgs(expanded));
    }

    @Test
    void expandJvmArgsDoesNotSplitLoneJavaagentWithSpaces() {
        String agent = "-javaagent:C:\\Users\\carlos pc\\.m2\\mockito.jar";
        List<String> expanded = SurefireConfig.expandJvmArgs(List.of(agent));
        assertEquals(List.of(agent), expanded);
    }

    @Test
    void longAddOpensBlobLikeRealProjects() {
        StringBuilder sb = new StringBuilder();
        List<String> expected = new ArrayList<>();
        String[] pkgs = {
            "java.lang", "java.lang.invoke", "java.lang.reflect", "java.io", "java.net",
            "java.nio", "java.util", "java.util.concurrent", "java.time", "java.text",
            "java.math", "java.security", "javax.crypto", "sun.nio.ch", "sun.security.util"
        };
        for (String p : pkgs) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append("--add-opens java.base/").append(p).append("=ALL-UNNAMED");
            expected.add("--add-opens");
            expected.add("java.base/" + p + "=ALL-UNNAMED");
        }
        String blob = sb.toString();
        assertTrue(blob.length() > 400, "blob len=" + blob.length());
        List<String> expanded = SurefireConfig.expandJvmArgs(List.of(blob));
        assertEquals(expected, expanded);
        assertNull(SurefireConfig.sanityCheckJvmArgs(expanded));
        assertTrue(SurefireConfig.hasEmbeddedJvmOption(blob));
        assertFalse(SurefireConfig.hasEmbeddedJvmOption(expanded.get(0)));
    }

    @Test
    void fromEffectivePomRetokenizesLatePlaceholderProperty() throws Exception {
        Path pom = tmp.resolve("effective-pom.xml");
        String opens =
                "--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED";
        String xml =
                """
                <project>
                  <properties>
                    <argLine></argLine>
                    <fasttest.addOpens>%s</fasttest.addOpens>
                  </properties>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>default-test</id>
                            <configuration>
                              <argLine>@{argLine} @{fasttest.addOpens} -javaagent:D:/m2/mockito.jar -Xshare:off</argLine>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """
                        .formatted(opens);
        Files.writeString(pom, xml, StandardCharsets.UTF_8);

        SurefireConfig cfg = SurefireConfig.fromEffectivePom(pom, List.of(), null);
        assertEquals(
                List.of(
                        "--add-opens",
                        "java.base/java.lang=ALL-UNNAMED",
                        "--add-opens",
                        "java.base/java.util=ALL-UNNAMED",
                        "-javaagent:D:/m2/mockito.jar",
                        "-Xshare:off"),
                cfg.jvmArgs());
        assertNull(SurefireConfig.sanityCheckJvmArgs(cfg.jvmArgs()));
    }

    @Test
    void fromEffectivePomResolvesArgLinePropertyWithManyOpens() throws Exception {
        Path pom = tmp.resolve("effective-pom.xml");
        String opens =
                "--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED"
                        + " --add-exports java.base/sun.nio.ch=ALL-UNNAMED";
        String xml =
                """
                <project>
                  <properties>
                    <argLine>%s</argLine>
                  </properties>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>default-test</id>
                            <configuration>
                              <argLine>@{argLine}</argLine>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """
                        .formatted(opens);
        Files.writeString(pom, xml, StandardCharsets.UTF_8);

        SurefireConfig cfg = SurefireConfig.fromEffectivePom(pom, List.of(), null);
        assertEquals(
                List.of(
                        "--add-opens",
                        "java.base/java.lang=ALL-UNNAMED",
                        "--add-opens",
                        "java.base/java.util=ALL-UNNAMED",
                        "--add-exports",
                        "java.base/sun.nio.ch=ALL-UNNAMED"),
                cfg.jvmArgs());
    }

    @Test
    void fromEffectivePomKeepsEmptyArgLinePlaceholderSilent() throws Exception {
        Path pom = tmp.resolve("effective-pom.xml");
        String xml =
                """
                <project>
                  <properties>
                    <argLine></argLine>
                  </properties>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>default-test</id>
                            <configuration>
                              <argLine>@{argLine} -Xshare:off</argLine>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """;
        Files.writeString(pom, xml, StandardCharsets.UTF_8);
        SurefireConfig cfg = SurefireConfig.fromEffectivePom(pom, List.of(), null);
        assertEquals(List.of("-Xshare:off"), cfg.jvmArgs());
    }

    @Test
    void sanityCheckFlagsJammedArg() {
        assertTrue(
                SurefireConfig.sanityCheckJvmArgs(
                                List.of("--add-opens java.base/java.lang=ALL-UNNAMED --add-opens x"))
                        .contains("Unrecognized option"));
    }
}
