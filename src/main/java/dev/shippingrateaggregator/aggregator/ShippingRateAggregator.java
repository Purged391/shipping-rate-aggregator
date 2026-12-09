package dev.shippingrateaggregator.aggregator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;
import dev.shippingrateaggregator.providers.ShippingProvider;

/** Requests and ranks quotes from independent providers under a shared per-request timeout. */
public class ShippingRateAggregator {

    private static final Comparator<ShippingQuote> QUOTE_ORDER = Comparator.comparingLong(ShippingQuote::price)
            .thenComparingInt(ShippingQuote::deliveryDays)
            .thenComparingLong(ShippingQuote::id);

    private final List<ShippingProvider> providers;
    private final ExecutorService executor;

    /**
     * Creates an aggregator that can share its executor and providers across requests.
     *
     * @param executor the caller-owned executor used to dispatch provider tasks
     * @param providers the providers to query, copied at construction
     */
    public ShippingRateAggregator(ExecutorService executor, List<ShippingProvider> providers) {
        this.providers = List.copyOf(providers);
        this.executor = executor;
    }

    /**
     * Finds the best available quote from providers that responded within the request timeout.
     * The timeout starts before any provider task is submitted.
     *
     * @param shipment the shipment to quote
     * @param timeout a positive duration covering all provider tasks for this request
     * @return the best quote by price, delivery time, then provider ID, or empty if none qualifies
     * @throws IllegalArgumentException if the timeout is zero or negative
     * @throws ArithmeticException if the timeout cannot be represented in nanoseconds
     * @throws InterruptedException if the caller is interrupted while collecting quotes
     */
    public Optional<ShippingQuote> findBestQuote(Shipment shipment, Duration timeout) throws InterruptedException {
        if (!timeout.isPositive()) {
            throw new IllegalArgumentException("The timeout must be positive");
        }
        long timeoutNanos = timeout.toNanos();
        long startedAt = System.nanoTime();
        var completions = new ExecutorCompletionService<TimedQuote>(executor);
        List<Future<TimedQuote>> tasks = new ArrayList<>(providers.size());

        try {
            for (ShippingProvider provider : providers) {
                tasks.add(completions.submit(() -> {
                    ShippingQuote quote = Objects.requireNonNull(
                            provider.requestQuote(shipment), "A provider must return a quote");
                    return new TimedQuote(quote, System.nanoTime() - startedAt);
                }));
            }

            return collectQuotes(completions, startedAt, timeoutNanos).stream()
                    .min(QUOTE_ORDER);
        } finally {
            for (Future<TimedQuote> task : tasks) {
                task.cancel(true);
            }
        }
    }

    private List<ShippingQuote> collectQuotes(ExecutorCompletionService<TimedQuote> completions,
            long startedAt, long timeoutNanos) throws InterruptedException {
        List<ShippingQuote> quotes = new ArrayList<>();
        for (int i = 0; i < providers.size(); i++) {
            long remainingNanos = timeoutNanos - (System.nanoTime() - startedAt);
            // After expiry, collect queued completions without waiting for more.
            Future<TimedQuote> completed = completions.poll(Math.max(0, remainingNanos), TimeUnit.NANOSECONDS);
            if (completed == null) {
                break;
            }

            try {
                TimedQuote result = completed.get();
                if (result.elapsedNanos() <= timeoutNanos) {
                    quotes.add(result.quote());
                }
            } catch (ExecutionException providerFailure) {
                // A failed provider does not invalidate quotes from the other providers.
            }
        }
        return quotes;
    }

    private record TimedQuote(ShippingQuote quote, long elapsedNanos) {}
}
