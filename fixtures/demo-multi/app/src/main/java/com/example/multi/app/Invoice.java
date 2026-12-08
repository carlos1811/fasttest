package com.example.multi.app;

import com.example.multi.core.Prices;

public record Invoice(long netCents) {

    public long totalCents() {
        return Prices.withVat(netCents);
    }
}
