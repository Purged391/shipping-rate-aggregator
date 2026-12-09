package dev.shippingrateaggregator.providers;

import java.util.Objects;
import java.util.concurrent.Semaphore;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;

/**
 * Allows up to two concurrent calls to the wrapped provider. Share one decorator instance
 * across requests to enforce the same limit for that provider.
 */
public final class LimitedShippingProvider implements ShippingProvider {
    private final ShippingProvider provider;
    private final Semaphore permits = new Semaphore(2);

    /**
     * Wraps a provider with its own concurrency limit.
     *
     * @param provider the non-null provider to wrap, which must support two concurrent calls
     */
    public LimitedShippingProvider(ShippingProvider provider) {
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    /** {@inheritDoc} */
    @Override
    public ShippingQuote requestQuote(Shipment shipment) throws InterruptedException {
        permits.acquire();
        try {
            return provider.requestQuote(shipment);
        } finally {
            permits.release();
        }
    }
}
