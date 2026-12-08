package com.example.greet;

public class GreetingService {

    public String welcome(String name) {
        return Greeter.greet(name) + "!";
    }
}
