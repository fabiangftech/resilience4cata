package dev.resilience4cata.spring.features;

import dev.resilience4cata.CallRejectedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.RateLimitExceededException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// tag::spring-feature-rejections[]
@RestControllerAdvice
public class ResilienceErrors {

    @ExceptionHandler(RateLimitExceededException.class)   // the most specific handler wins
    ResponseEntity<ProblemDetail> tooManyRequests(RateLimitExceededException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    @ExceptionHandler(CallRejectedException.class)   // an open breaker, a full bulkhead or adaptive limit
    ProblemDetail unavailable(CallRejectedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(CallTimeoutException.class)
    ProblemDetail timedOut(CallTimeoutException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
    }
}
// end::spring-feature-rejections[]
