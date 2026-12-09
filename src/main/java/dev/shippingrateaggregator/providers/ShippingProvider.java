package dev.shippingrateaggregator.providers;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;

/**
 * Supplies shipping quotes. A provider shared by multiple requests must support concurrent calls.
 */
@FunctionalInterface
public interface ShippingProvider {
    /**
     * Requests a quote for a shipment.
     *
     * @param shipment details of the shipment
     * @return the non-null shipping quote
     * @throws InterruptedException if the current thread is interrupted while waiting
     */
    ShippingQuote requestQuote(Shipment shipment) throws InterruptedException;
}
