package dev.resilience4cata.micronaut.features;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;

/**
 * A stand-in for a vendor's client: a final class without an interface, which the application cannot annotate. A
 * {@link VendorClients} factory method makes it a bean.
 */
public final class LegacyRatesClient {

    private final RemoteApi api;

    LegacyRatesClient(RemoteApi api) {
        this.api = api;
    }

    public BigDecimal rate(String from, String to) throws IOException {
        try {
            api.get("/rates/" + from + "/" + to);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return new BigDecimal("1.08");
    }
}
