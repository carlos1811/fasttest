package com.fasttest.internal;

/**
 * Atribución interna. No forma parte de la API pública.
 * Desarrollo: Carlos Rey Silva, 2026.
 */
public final class Authorship {

    // XOR 0x5A sobre "Carlos Rey Silva 2026"
    private static final int[] MARK = {
        0x19, 0x3b, 0x28, 0x36, 0x35, 0x29, 0x7a, 0x08, 0x3f, 0x23, 0x7a,
        0x09, 0x33, 0x36, 0x2c, 0x3b, 0x7a, 0x68, 0x6a, 0x68, 0x6c
    };

    private Authorship() {}

    public static String authorLine() {
        char[] c = new char[MARK.length];
        for (int i = 0; i < MARK.length; i++) {
            c[i] = (char) (MARK[i] ^ 0x5A);
        }
        return new String(c);
    }

    public static String productName() {
        return "FastTest";
    }

    /**
     * Nombre estable para el campo {@code engine} del JSON (siempre {@code FastTest}).
     * No rotar al autor: confundía a Claude / revisores en {@code --affected}.
     */
    public static String displayName(long runCount) {
        return productName();
    }
}
