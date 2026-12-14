package dev.resilience4cata.examples.docs.bulkhead;

import dev.resilience4cata.annotation.Bulkhead;
import java.util.List;

/** Step 2: one connection pool behind two methods. */
public interface OrderRepository {

    // tag::bulkhead-step-2[]
    @Bulkhead(name = "orders-db", maxConcurrent = 10, maxWait = "100ms")
    String find(String orderId);

    @Bulkhead(name = "orders-db", maxConcurrent = 10, maxWait = "100ms")
    List<String> byCustomer(String customerId);
    // end::bulkhead-step-2[]
}
