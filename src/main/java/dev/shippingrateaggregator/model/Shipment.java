package dev.shippingrateaggregator.model;

/**
 * The shipment details supplied to each provider.
 *
 * @param weightInGrams weight of the shipment in grams
 * @param origin origin postal code
 * @param destination destination postal code
 */
public record Shipment(double weightInGrams, String origin, String destination) {}
