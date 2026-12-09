package dev.shippingrateaggregator.aggregator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;
import dev.shippingrateaggregator.providers.LimitedShippingProvider;
import dev.shippingrateaggregator.providers.ShippingProvider;

@Timeout(12)
class ShippingRateAggregatorConcurrencyTest {
    private static final Shipment FIRST = new Shipment(1_500, "28001", "46001");
    private static final Shipment SECOND = new Shipment(1_500, "28001", "41001");
    private static final Shipment THIRD = new Shipment(1_500, "28001", "48001");
    private static final Shipment NEXT = new Shipment(1_500, "28001", "36201");
    private static final ShippingQuote CHEAP = new ShippingQuote(1, 950, 5);
    private static final ShippingQuote BACKUP = new ShippingQuote(2, 1_200, 3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    @ParameterizedTest(name = "The first call fails: {0}")
    @ValueSource(booleans = {false, true})
    void sharesTwoPermitsAcrossRequestsAndAllowsAnotherProviderToProceed(boolean firstFails) throws Exception {
        var occupied = new CountDownLatch(2);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var thirdStarted = new CountDownLatch(1);
        var thirdEntered = new CountDownLatch(1);
        var backupAnswered = new CountDownLatch(1);

        var limited = new LimitedShippingProvider(shipment -> {
            if (shipment.equals(FIRST)) {
                occupied.countDown();
                releaseFirst.await();
                if (firstFails) {
                    throw new IllegalStateException("Simulated carrier failure");
                }
            } else if (shipment.equals(SECOND)) {
                occupied.countDown();
                releaseSecond.await();
            } else {
                thirdEntered.countDown();
            }
            return CHEAP;
        });
        ShippingProvider observed = shipment -> {
            if (shipment.equals(THIRD)) {
                thirdStarted.countDown();
            }
            return limited.requestQuote(shipment);
        };
        var backup = new LimitedShippingProvider(shipment -> {
            if (shipment.equals(THIRD)) {
                backupAnswered.countDown();
            }
            return BACKUP;
        });

        try (var providerExecutor = Executors.newVirtualThreadPerTaskExecutor();
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(providerExecutor, List.of(observed, backup));
            try {
                var first = callers.submit(() -> aggregator.findBestQuote(FIRST, REQUEST_TIMEOUT));
                var second = callers.submit(() -> aggregator.findBestQuote(SECOND, REQUEST_TIMEOUT));
                await(occupied, "The first two calls must hold both permits");

                var third = callers.submit(() -> aggregator.findBestQuote(THIRD, REQUEST_TIMEOUT));
                await(thirdStarted, "The third call must attempt to enter");
                await(backupAnswered, "The other provider should advance while the first one is full");
                assertFalse(thirdEntered.await(150, TimeUnit.MILLISECONDS), "A third call acquired a permit");

                releaseFirst.countDown();
                assertEquals(Optional.of(firstFails ? BACKUP : CHEAP), result(first));
                assertEquals(Optional.of(CHEAP), result(third));
                assertFalse(second.isDone(), "The second call should still be inside the provider");

                releaseSecond.countDown();
                assertEquals(Optional.of(CHEAP), result(second));
            } finally {
                releaseFirst.countDown();
                releaseSecond.countDown();
            }
        }
    }

    @Test
    void expiringWhileWaitingInterruptsTheCallWithoutAddingAPermit() throws Exception {
        var occupied = new CountDownLatch(2);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var expiredStarted = new CountDownLatch(1);
        var expiredInterrupted = new CountDownLatch(1);
        var expiredEntered = new AtomicBoolean();
        var nextStarted = new CountDownLatch(1);
        var nextEntered = new CountDownLatch(1);

        var limited = new LimitedShippingProvider(shipment -> {
            if (shipment.equals(THIRD)) {
                expiredEntered.set(true);
            } else if (shipment.equals(NEXT)) {
                nextEntered.countDown();
            } else {
                occupied.countDown();
                var release = shipment.equals(FIRST) ? releaseFirst : releaseSecond;
                release.await();
            }
            return CHEAP;
        });
        ShippingProvider observed = shipment -> {
            if (shipment.equals(NEXT)) {
                nextStarted.countDown();
            } else if (shipment.equals(THIRD)) {
                expiredStarted.countDown();
            }

            try {
                return limited.requestQuote(shipment);
            } catch (InterruptedException exception) {
                if (shipment.equals(THIRD)) {
                    expiredInterrupted.countDown();
                }
                throw exception;
            }
        };

        try (var providerExecutor = Executors.newVirtualThreadPerTaskExecutor();
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(providerExecutor, List.of(observed));
            try {
                var first = callers.submit(() -> aggregator.findBestQuote(FIRST, REQUEST_TIMEOUT));
                var second = callers.submit(() -> aggregator.findBestQuote(SECOND, REQUEST_TIMEOUT));
                await(occupied, "The first two calls must hold both permits");

                var expired = callers.submit(() -> aggregator.findBestQuote(THIRD, Duration.ofSeconds(1)));
                await(expiredStarted, "The short request must attempt to acquire a permit");
                assertEquals(Optional.empty(), result(expired));
                await(expiredInterrupted, "The waiting provider task must be interrupted");

                var next = callers.submit(() -> aggregator.findBestQuote(NEXT, REQUEST_TIMEOUT));
                await(nextStarted, "The next request must attempt to acquire a permit");
                assertFalse(nextEntered.await(150, TimeUnit.MILLISECONDS), "The cancelled call added an extra permit");

                releaseFirst.countDown();
                assertEquals(Optional.of(CHEAP), result(first));
                assertEquals(Optional.of(CHEAP), result(next));

                releaseSecond.countDown();
                assertEquals(Optional.of(CHEAP), result(second));
                assertFalse(expiredEntered.get(), "The expired call reached the wrapped provider");
            } finally {
                releaseFirst.countDown();
                releaseSecond.countDown();
            }
        }
    }

    private static Optional<ShippingQuote> result(Future<Optional<ShippingQuote>> future)
            throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(3, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        assertTrue(latch.await(3, TimeUnit.SECONDS), message);
    }
}
