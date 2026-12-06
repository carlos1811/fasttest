package com.fasttest.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Contador global de ejecuciones (por usuario), para banners discretos. */
public final class RunStats {

    private RunStats() {}

    private static Path statsFile() {
        String home = System.getProperty("user.home", ".");
        return Path.of(home, ".fasttest", "run_count");
    }

    public static long incrementAndGet() {
        Path f = statsFile();
        long n = 0;
        try {
            Files.createDirectories(f.getParent());
            if (Files.isRegularFile(f)) {
                String s = Files.readString(f, StandardCharsets.UTF_8).trim();
                if (!s.isEmpty()) {
                    n = Long.parseLong(s);
                }
            }
            n++;
            Files.writeString(f, Long.toString(n), StandardCharsets.UTF_8);
        } catch (IOException | NumberFormatException ignored) {
            n = Math.max(n, 1);
        }
        return n;
    }
}
