package com.fasttest.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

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
        return run(command, dir, extraEnv, 0L);
    }

    /**
     * @param timeoutMs 0 = sin límite; si se supera, se mata el proceso y se lanza FtException
     */
    public static Result run(
            List<String> command, PathWork dir, Map<String, String> extraEnv, long timeoutMs)
            throws FtException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (dir != null && dir.path != null) {
            pb.directory(dir.path.toFile());
        }
        if (extraEnv != null) {
            pb.environment().putAll(extraEnv);
        }
        try {
            pb.redirectErrorStream(true);
            Process p = pb.start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try {
                    p.getInputStream().transferTo(buf);
                } catch (IOException ignored) {
                }
            }, "fasttest-proc-reader");
            reader.setDaemon(true);
            reader.start();

            boolean finished;
            if (timeoutMs > 0) {
                finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } else {
                p.waitFor();
                finished = true;
            }

            if (!finished) {
                p.destroyForcibly();
                try {
                    reader.join(2_000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                throw new FtException(
                        "timeout tras " + formatMs(timeoutMs) + ": " + String.join(" ", command));
            }

            reader.join(30_000);
            String out = buf.toString(StandardCharsets.UTF_8);
            return new Result(p.exitValue(), out, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FtException("falló al ejecutar: " + String.join(" ", command) + " — " + e.getMessage(), e);
        } catch (IOException e) {
            throw new FtException("falló al ejecutar: " + String.join(" ", command) + " — " + e.getMessage(), e);
        }
    }

    public static String formatMs(long ms) {
        long sec = Math.max(0, ms / 1000);
        long m = sec / 60;
        long s = sec % 60;
        if (m > 0) {
            return m + "m " + s + "s";
        }
        return s + "s";
    }

    /** Wrapper mínimo para no confundir Path de NIO con java.nio.file.Path en firmas. */
    public static final class PathWork {
        public final java.nio.file.Path path;

        public PathWork(java.nio.file.Path path) {
            this.path = path;
        }
    }
}
