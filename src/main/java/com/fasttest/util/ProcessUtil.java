package com.fasttest.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class ProcessUtil {

    public record Result(int exitCode, String stdout, String stderr) {
        public boolean ok() {
            return exitCode == 0;
        }

        public String combined() {
            if (stderr == null || stderr.isBlank()) {
                return stdout == null ? "" : stdout;
            }
            if (stdout == null || stdout.isBlank()) {
                return stderr;
            }
            return stdout + "\n" + stderr;
        }
    }

    private ProcessUtil() {}

    public static Result run(List<String> command, PathWork dir, Map<String, String> extraEnv)
            throws FtException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (dir != null && dir.path != null) {
            pb.directory(dir.path.toFile());
        }
        if (extraEnv != null) {
            pb.environment().putAll(extraEnv);
        }
        try {
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            return new Result(code, out, err);
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FtException("falló al ejecutar: " + String.join(" ", command) + " — " + e.getMessage(), e);
        }
    }

    /** Wrapper mínimo para no confundir Path de NIO con java.nio.file.Path en firmas. */
    public static final class PathWork {
        public final java.nio.file.Path path;

        public PathWork(java.nio.file.Path path) {
            this.path = path;
        }
    }
}
