# Shipping Rate Aggregator

A Java 25 shipping quote aggregator that calls carriers concurrently, chooses the best available quote within a shared deadline, and limits the load on each carrier.

## Run locally

Requires JDK 25 or later and Maven 3.9 or later.

~~~sh
mvn clean verify
java -jar target/shipping-rate-aggregator-1.0.0-SNAPSHOT.jar
~~~

The demo requests quotes for a 1,500 g shipment from postal code 28001 to 08001. The simulated carriers offer EUR 12.00 after 80 ms, EUR 9.50 after 180 ms, and EUR 6.00 after 700 ms. With a 300 ms budget, the demo is expected to print the following line.

~~~text
Provider 2 quoted EUR 9.50 with delivery in 5 days.
~~~

## How it works

- The demo owns the virtual-thread executor and closes it after the request. The aggregator receives the executor in its constructor so the caller can share it across requests.
- Each request has its own `ExecutorCompletionService`. The aggregator reads responses in completion order and ranks eligible quotes by price, delivery days, then provider ID. Prices are stored as integer euro cents.
- Each carrier is wrapped in one `LimitedShippingProvider`. Requests to the same carrier share its two semaphore permits. Different carriers have independent limits.
- A single timeout covers submission, waiting for permits, and provider calls. The aggregator keeps available quotes that arrived within the budget. A failed or null response is skipped, and an empty result means no usable quote was available.
- On exit, the aggregator requests interruption of pending work. A permit is released when the provider call exits, including when it fails or responds to interruption.

## Tests and API documentation

`mvn test` runs the JUnit tests. They cover quote ordering, failed providers, deadline boundaries, interruption, and contention between requests. The concurrent tests use latches and bounded waits to control when providers can proceed.

~~~sh
javadoc --release 25 -Werror -d target/javadoc -sourcepath src/main/java -subpackages dev.shippingrateaggregator
~~~

Open `target/javadoc/index.html` to browse the API. If `javadoc` is missing from your PATH, use the executable in your JDK's `bin` directory.
