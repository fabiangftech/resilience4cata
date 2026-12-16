package dev.resilience4cata.spring.deadlines;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.DeadlineExceededException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The statuses of a request that ran out of time. */
@RestControllerAdvice
class DeadlineErrors {

    // tag::spring-request-deadline-status[]
    @ExceptionHandler(DeadlineExceededException.class)   // more specific than CallRejectedException's 503
    ProblemDetail outOfTime(DeadlineExceededException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
    }
    // end::spring-request-deadline-status[]

    @ExceptionHandler(CallTimeoutException.class)
    ProblemDetail timedOut(CallTimeoutException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
    }
}
