package dev.shippingrateaggregator.model;

/**
 * A provider's price and estimated delivery time for a shipment.
 *
 * @param id identifier of the provider
 * @param price price in euro cents
 * @param deliveryDays estimated delivery time in days
 */
public record ShippingQuote(long id, long price, int deliveryDays) {}
