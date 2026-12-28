package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.generated.BulkheadPolicy;
import dev.resilience4cata.generated.PolicyEnvironment;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BulkheadTimerCleanupTest {

    @Test
    void handingOffAQueuedCallCancelsItsWaitTimerBeforeItExpires() throws Exception {
        ManualTestTicker clock = new ManualTestTicker();
        BulkheadPolicy bulkhead = new BulkheadPolicy("test",
                BulkheadConfig.builder().maxConcurrent(1).maxWait(Duration.ofHours(1)).build(),
                PolicyEnvironment.of(clock, null));

        assertThat(bulkhead.tryEnter()).isTrue();

        CompletableFuture<String> queued = bulkhead.executeAsync(
                () -> CompletableFuture.completedFuture("ok"));

        assertThat(queued).isNotDone();
        assertThat(clock.pendingTasks()).isEqualTo(1);
        bulkhead.exit();

        assertThat(queued.get(5, TimeUnit.SECONDS)).isEqualTo("ok");
        assertThat(bulkhead.concurrentCalls()).isZero();
        assertThat(bulkhead.waitingCalls()).isZero();
        assertThat(clock.pendingTasks()).as("the granted call's wait timer was cancelled").isZero();
    }
}
