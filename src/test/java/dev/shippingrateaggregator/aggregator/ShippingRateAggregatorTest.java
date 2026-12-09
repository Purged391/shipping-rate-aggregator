package dev.shippingrateaggregator.aggregator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.shippingrateaggregator.model.Shipment;
import dev.shippingrateaggregator.model.ShippingQuote;
import dev.shippingrateaggregator.providers.ShippingProvider;

@Timeout(10)
class ShippingRateAggregatorTest {
    private static final Shipment SHIPMENT = new Shipment(1_500, "28001", "08001");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final ShippingQuote STANDARD_QUOTE = new ShippingQuote(1, 1_200, 3);

    @Test
    void picksPriceBeforeDeliveryTime() throws InterruptedException {
        var cheaper = new ShippingQuote(2, 950, 5);
        try (var executor = new InlineExecutor(number -> {})) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    shipment -> STANDARD_QUOTE,
                    shipment -> cheaper));

            assertEquals(Optional.of(cheaper), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void breaksPriceTiesByDeliveryTimeThenProviderId() throws InterruptedException {
        var slower = new ShippingQuote(1, 1_200, 5);
        var higherId = new ShippingQuote(3, 1_200, 3);
        var winner = new ShippingQuote(2, 1_200, 3);
        try (var executor = new InlineExecutor(number -> {})) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    shipment -> slower,
                    shipment -> higherId,
                    shipment -> winner));

            assertEquals(Optional.of(winner), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void returnsEmptyWithNoProviders() throws InterruptedException {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, List.of());

            assertEquals(Optional.empty(), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void keepsItsOwnCopyOfTheProviders() throws InterruptedException {
        var providers = new ArrayList<ShippingProvider>();
        providers.add(shipment -> STANDARD_QUOTE);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, providers);
            providers.clear();

            assertEquals(Optional.of(STANDARD_QUOTE), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void isolatesProviderFailuresAndNullQuotes() throws InterruptedException {
        ShippingProvider failing = shipment -> { throw new IllegalStateException("Simulated carrier failure"); };
        ShippingProvider invalid = shipment -> null;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    failing, invalid, shipment -> STANDARD_QUOTE));

            assertEquals(Optional.of(STANDARD_QUOTE), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void returnsEmptyWhenEveryProviderFails() throws InterruptedException {
        ShippingProvider failing = shipment -> { throw new IllegalStateException("Simulated carrier failure"); };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, List.of(failing, shipment -> null));

            assertEquals(Optional.empty(), aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
        }
    }

    @Test
    void rejectsInvalidTimeoutsBeforeDispatchingAnyTasks() {
        try (var executor = new InlineExecutor(number -> {})) {
            var aggregator = new ShippingRateAggregator(executor, List.of(shipment -> STANDARD_QUOTE));

            assertThrows(IllegalArgumentException.class, () -> aggregator.findBestQuote(SHIPMENT, Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> aggregator.findBestQuote(SHIPMENT, Duration.ofNanos(-1)));
            assertThrows(ArithmeticException.class, () -> aggregator.findBestQuote(SHIPMENT, Duration.ofSeconds(Long.MAX_VALUE)));
            assertEquals(0, executor.submissions);
        }
    }

    @Test
    void keepsAnOnTimeQuoteCollectedAfterExpiryAndExcludesTheLateQuote() throws InterruptedException {
        var timeout = Duration.ofMillis(750);
        var late = new ShippingQuote(2, 600, 4);
        try (var executor = new InlineExecutor(number -> {
            if (number == 2) {
                // Both responses are queued by the time the caller starts collecting them.
                Thread.sleep(timeout);
            }
        })) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    shipment -> STANDARD_QUOTE, shipment -> late));

            assertEquals(Optional.of(STANDARD_QUOTE), aggregator.findBestQuote(SHIPMENT, timeout));
        }
    }

    @Test
    void keepsTheAvailableQuoteAndInterruptsSlowWorkWhenTheDeadlineExpires() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    blockingProvider(entered, interrupted, release), shipment -> STANDARD_QUOTE));
            try {
                assertEquals(Optional.of(STANDARD_QUOTE), aggregator.findBestQuote(SHIPMENT, Duration.ofSeconds(1)));
                assertEquals(0, entered.getCount(), "The slow provider must have started");
                assertTrue(interrupted.await(3, TimeUnit.SECONDS), "Pending work was not interrupted");
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void propagatesCallerInterruptionAndCancelsPendingProviderWork() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var aggregator = new ShippingRateAggregator(executor, List.of(
                    blockingProvider(entered, interrupted, release)));
            var result = new FutureTask<>(() -> aggregator.findBestQuote(SHIPMENT, REQUEST_TIMEOUT));
            var caller = Thread.ofVirtual().start(result);
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS), "The provider did not start");
                caller.interrupt();

                var failure = assertThrows(ExecutionException.class, () -> result.get(3, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertTrue(interrupted.await(3, TimeUnit.SECONDS), "Pending work was not interrupted");
            } finally {
                release.countDown();
                caller.interrupt();
                assertTrue(caller.join(Duration.ofSeconds(3)), "The caller did not exit");
            }
        }
    }

    private static ShippingProvider blockingProvider(CountDownLatch entered, CountDownLatch interrupted,
            CountDownLatch release) {
        return shipment -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException exception) {
                interrupted.countDown();
                throw exception;
            }
            return STANDARD_QUOTE;
        };
    }

    @FunctionalInterface
    private interface BeforeExecution {
        void run(int submission) throws InterruptedException;
    }

    private static final class InlineExecutor extends AbstractExecutorService {
        private final BeforeExecution beforeExecution;
        private int submissions;
        private boolean shutdown;

        private InlineExecutor(BeforeExecution beforeExecution) {
            this.beforeExecution = beforeExecution;
        }

        @Override
        public void execute(Runnable command) {
            try {
                beforeExecution.run(++submissions);
                command.run();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            }
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown();
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return shutdown;
        }
    }
}
