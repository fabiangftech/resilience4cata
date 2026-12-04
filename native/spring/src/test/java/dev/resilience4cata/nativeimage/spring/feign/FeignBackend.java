package dev.resilience4cata.nativeimage.spring.feign;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What {@link FeignPrices} calls: answers a status a number of times first, or takes 30 s to answer. */
@RestController
public class FeignBackend {

    final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile int status = 200;
    private volatile boolean slow;

    @PostMapping("/feign-backend/prepare")
    void prepare(@RequestParam(defaultValue = "0") int failures, @RequestParam(defaultValue = "503") int status,
            @RequestParam(defaultValue = "false") boolean slow) {
        calls.set(0);
        this.failures.set(failures);
        this.status = status;
        this.slow = slow;
    }

    @GetMapping("/feign-backend/prices/{sku}")
    ResponseEntity<String> price(@PathVariable String sku) throws InterruptedException {
        calls.incrementAndGet();
        if (slow) {
            Thread.sleep(30_000);
        }
        if (failures.getAndDecrement() > 0) {
            return ResponseEntity.status(status).body("error");
        }
        return ResponseEntity.ok("42");
    }

    @GetMapping("/feign-backend/calls")
    int calls() {
        return calls.get();
    }
}
