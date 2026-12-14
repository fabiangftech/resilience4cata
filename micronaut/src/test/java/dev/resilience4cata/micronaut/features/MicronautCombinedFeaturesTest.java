package dev.resilience4cata.micronaut.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Runs the "Combined" step of each policy in the Micronaut guide's "Every feature, the Micronaut way" section, in the
 * {@code features} environment, on a {@link ManualClock}.
 */
@MicronautTest(environments = "features")
class MicronautCombinedFeaturesTest {

    @Inject
    ResilienceRegistry registry;

    @Inject
    ManualClock clock;

    @Inject
    RemoteApi remote;

    @Inject
    InventoryService inventory;

    @Inject
    StockService stock;

    @Inject
    NotificationService notifications;

    @Inject
    ExportService exports;

    @Inject
    SuggestionService suggestions;

    @Inject
    ForecastService forecasts;

    @Inject
    FareService fares;

    @Inject
    ProfileService profiles;

    @BeforeEach
    void reset() {
        remote.reset();
        for (String breaker : List.of("warehouse", "exports", "fares", "profiles")) {
            registry.circuitBreaker(breaker).reset();
        }
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void retryRepeatsWhatGotNoAnswerButNotAnHttpErrorResponse() {
        remote.fail(2, path -> new HttpClientException("Connect Error: connection refused"));
        assertThat(inventory.stock("a")).isEqualTo("/stock/a ok");
        assertThat(remote.calls()).isEqualTo(3);

        remote.reset();
        remote.fail(1, path -> new HttpClientResponseException("Not Found", HttpResponse.notFound()));
        assertThatThrownBy(() -> inventory.stock("a")).isInstanceOf(HttpClientResponseException.class);
        assertThat(remote.calls()).as("abortOn wins over retryOn").isEqualTo(1);

        remote.reset();
        remote.delay(Duration.ofSeconds(5));
        assertThatThrownBy(() -> inventory.stock("a")).isInstanceOf(CallTimeoutException.class);
        assertThat(remote.calls()).as("each attempt cut at 1 s, and retried").isEqualTo(3);
    }

    @Test
    void theBreakerRecordsEveryAttemptAndTheFallbackAnswersOnlyWhileItIsOpen() {
        remote.fail(100);
        assertThatThrownBy(() -> stock.level("a")).isInstanceOf(UncheckedIOException.class);
        assertThat(remote.calls()).isEqualTo(2);
        assertThatThrownBy(() -> stock.level("a")).isInstanceOf(UncheckedIOException.class);
        assertThat(remote.calls()).isEqualTo(4);
        assertThat(registry.circuitBreaker("warehouse").state()).isEqualTo(CircuitBreakerState.OPEN);

        assertThat(stock.level("a")).isEqualTo("unknown");
        assertThat(remote.calls()).as("not called while open").isEqualTo(4);
    }

    @Test
    void everyAttemptTakesAPermitAndARejectionIsNotRetried() {
        clock.advance(Duration.ofSeconds(1)); // a full quota
        remote.fail(1);
        assertThat(notifications.push("d-1")).isEqualTo("/push/d-1 ok"); // two attempts, two permits
        assertThat(notifications.push("d-2")).isEqualTo("/push/d-2 ok"); // the third permit
        assertThatThrownBy(() -> notifications.push("d-3")).isInstanceOf(RateLimitExceededException.class);
        assertThat(remote.calls()).isEqualTo(3);
    }

    @Test
    void aFullBulkheadNeverOpensTheBreakerButFailuresDo() throws Exception {
        remote.hold();
        List<CompletableFuture<String>> held = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String file = "f-" + i;
            held.add(CompletableFuture.supplyAsync(() -> exports.upload(file)));
        }
        assertThat(remote.awaitHeld(2)).isTrue();
        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> exports.upload("more")).isInstanceOf(BulkheadFullException.class);
        }
        assertThat(registry.circuitBreaker("exports").state()).isEqualTo(CircuitBreakerState.CLOSED);
        remote.release();
        for (CompletableFuture<String> upload : held) {
            assertThat(upload.get(20, TimeUnit.SECONDS)).startsWith("/uploads/f-");
        }

        // six rejections at 100% would have opened it (minimumCalls = 5): they were not recorded. Three failures,
        // after the two uploads that worked, are 5 calls at 60%: it opens
        remote.fail(3);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> exports.upload("broken")).isInstanceOf(UncheckedIOException.class);
        }
        assertThat(registry.circuitBreaker("exports").state()).isEqualTo(CircuitBreakerState.OPEN);
    }

    @Test
    void overTheAdaptiveLimitTheFallbackAnswersAtOnce() {
        remote.leavePending(2);
        CompletableFuture<List<String>> first = suggestions.suggest("bo");
        CompletableFuture<List<String>> second = suggestions.suggest("boo");
        assertThat(suggestions.suggest("boot")).isCompletedWithValue(List.of());
        assertThat(remote.calls()).isEqualTo(2);

        remote.pending().forEach(future -> future.complete("boots"));
        assertThat(first).isCompletedWithValue(List.of("boots"));
        assertThat(second).isCompletedWithValue(List.of("boots"));
    }

    @Test
    void eachAttemptHasItsTimeoutAndTheBudgetBoundsTheWhole() {
        remote.delay(Duration.ofSeconds(5));
        assertThatThrownBy(() -> forecasts.forecast("Santiago")).isInstanceOf(CallTimeoutException.class);
        assertThat(remote.calls()).as("both attempts cut at 1 s; the default retryOn retries a timeout").isEqualTo(2);
    }

    @Test
    void anOpenBreakerStopsEveryHedgedAttemptAndTheFallbackAnswers() {
        registry.circuitBreaker("fares").forceOpen();
        CompletableFuture<String> fare = fares.fare("SCL-LIM");
        clock.advance(Duration.ZERO);
        assertThat(fare).isCompletedWithValue("fares are paused");
        assertThat(remote.calls()).isZero();
    }

    @Test
    void theFallbackOverloadsAnswerEachFailureTheirOwnWay() {
        remote.delay(Duration.ofSeconds(5));
        assertThat(profiles.profile("u-1")).isEqualTo("basic profile of u-1");

        remote.reset();
        registry.circuitBreaker("profiles").forceOpen();
        assertThat(profiles.profile("u-1")).isEqualTo("profiles are paused");
        assertThat(remote.calls()).isZero();

        registry.circuitBreaker("profiles").reset();
        remote.fail(1);
        assertThatThrownBy(() -> profiles.profile("u-1")).isInstanceOf(UncheckedIOException.class);
    }
}
