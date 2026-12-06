package com.example.demo;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CalculatorTest {

    private final Calculator calculator = new Calculator();

    @Test
    void shouldAdd() {
        assertEquals(5, calculator.add(2, 3));
    }

    @Test
    void shouldMultiply() {
        assertEquals(6, calculator.multiply(2, 3));
    }
}
