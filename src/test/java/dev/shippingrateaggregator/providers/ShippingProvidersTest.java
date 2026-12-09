package dev.shippingrateaggregator.providers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;

@Timeout(5)
class ShippingProvidersTest {
    private static final ShippingQuote QUOTE = new ShippingQuote(1, 1_200, 3);
    private static final Shipment SHIPMENT = new Shipment(1_500, "28001", "08001");

    @Test
    void fixedRateProviderReturnsTheConfiguredQuoteForDifferentShipments() {
        var provider = new FixedRateShippingProvider(1, 1_200, 3);

        assertEquals(QUOTE, provider.requestQuote(SHIPMENT));
        assertEquals(QUOTE, provider.requestQuote(new Shipment(2_000, "41001", "48001")));
    }

    @Test
    void limitedProviderRestoresThePermitAfterEachDelegateFailure() throws InterruptedException {
        var calls = new AtomicInteger();
        var provider = new LimitedShippingProvider(shipment -> {
            if (calls.getAndIncrement() < 2) {
                throw new IllegalStateException("Simulated carrier failure");
            }
            return QUOTE;
        });

        assertThrows(IllegalStateException.class, () -> provider.requestQuote(SHIPMENT));
        assertThrows(IllegalStateException.class, () -> provider.requestQuote(SHIPMENT));
        assertEquals(QUOTE, provider.requestQuote(SHIPMENT));
    }
}
