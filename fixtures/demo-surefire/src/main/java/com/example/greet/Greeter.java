package com.example.greet;

public final class Greeter {

    private Greeter() {}

    public static String greet(String name) {
        return "Hola, " + name;
    }
}
