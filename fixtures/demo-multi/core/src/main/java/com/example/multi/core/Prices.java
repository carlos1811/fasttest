package com.example.multi.core;

public final class Prices {

    private Prices() {}

    public static long withVat(long cents) {
        return Math.round(cents * 1.21);
    }
}
