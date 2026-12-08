package com.example.multi.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class InvoiceTest {

    @Test
    void addsVatFromCoreModule() {
        assertEquals(12100, new Invoice(10000).totalCents());
    }
}
