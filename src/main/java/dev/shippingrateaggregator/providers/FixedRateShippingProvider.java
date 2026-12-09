package dev.shippingrateaggregator.providers;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;

/** Returns a fixed quote for every shipment. */
public final class FixedRateShippingProvider implements ShippingProvider {
    private final ShippingQuote quote;

    /**
     * Creates a provider with a fixed price and delivery estimate.
     *
     * @param id identifier of the provider
     * @param price price in euro cents
     * @param deliveryDays estimated delivery time in days
     */
    public FixedRateShippingProvider(long id, long price, int deliveryDays) {
        this.quote = new ShippingQuote(id, price, deliveryDays);
    }

    /** {@inheritDoc} */
    @Override
    public ShippingQuote requestQuote(Shipment shipment) {
        return quote;
    }
}
