package dev.resilience4cata.micronaut.deadlines;

import dev.resilience4cata.Deadline;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.context.ServerRequestContext;
import jakarta.inject.Singleton;
import java.time.Duration;

@Requires(env = "deadlines")
// tag::micronaut-request-deadline-interceptor[]
@Singleton
@InterceptorBean(RequestDeadline.class)
public class RequestDeadlineInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Duration allowed = ServerRequestContext.currentRequest()
                .flatMap(request -> request.getHeaders().get("X-Request-Timeout", Long.class))   // milliseconds
                .map(Duration::ofMillis)
                .orElse(Duration.ofSeconds(2));
        return Deadline.after(allowed).call(context::proceed);   // on the controller's own thread
    }
}
// end::micronaut-request-deadline-interceptor[]
