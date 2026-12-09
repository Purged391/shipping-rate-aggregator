package dev.shippingrateaggregator.demo;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import dev.shippingrateaggregator.aggregator.ShippingRateAggregator;
import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.providers.FixedRateShippingProvider;
import dev.shippingrateaggregator.providers.LimitedShippingProvider;
import dev.shippingrateaggregator.providers.ShippingProvider;

/** Runs a quote request against three simulated carriers. */
public final class Main {
    private Main() {}

    /**
     * Prints the best quote obtained under a shared timeout.
     *
     * @param args unused command-line arguments
     * @throws InterruptedException if the demo is interrupted while waiting for quotes
     */
    public static void main(String[] args) throws InterruptedException {
        var providers = List.of(
                simulatedProvider(1, 1_200, 3, Duration.ofMillis(80)),
                simulatedProvider(2, 950, 5, Duration.ofMillis(180)),
                simulatedProvider(3, 600, 4, Duration.ofMillis(700)));
        var shipment = new Shipment(1_500, "28001", "08001");

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, providers);
            var best = aggregator.findBestQuote(shipment, Duration.ofMillis(300));
            if (best.isPresent()) {
                var quote = best.orElseThrow();
                System.out.printf("Provider %d quoted EUR %s with delivery in %d days.%n",
                        quote.id(), BigDecimal.valueOf(quote.price(), 2).toPlainString(), quote.deliveryDays());
            } else {
                System.out.println("No shipping quote arrived before the deadline.");
            }
        }
    }

    private static ShippingProvider simulatedProvider(long id, long price, int deliveryDays, Duration latency) {
        var fixedRate = new FixedRateShippingProvider(id, price, deliveryDays);
        return new LimitedShippingProvider(shipment -> {
            Thread.sleep(latency);
            return fixedRate.requestQuote(shipment);
        });
    }
}
