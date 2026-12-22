package dev.resilience4cata.nativeimage.micronaut4.features;

import dev.resilience4cata.Deadline;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.http.context.ServerRequestContext;
import jakarta.inject.Singleton;
import java.time.Duration;

/** The guide's interceptor: the deadline from the request's header, around the action, on the action's own thread. */
@Singleton
@InterceptorBean(RequestDeadline.class)
public class RequestDeadlineInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Duration allowed = ServerRequestContext.currentRequest()
                .flatMap(request -> request.getHeaders().get(FeatureApi.TIMEOUT_HEADER, Long.class))   // milliseconds
                .map(Duration::ofMillis)
                .orElse(Duration.ofSeconds(2));
        return Deadline.after(allowed).call(context::proceed);   // on the controller's own thread
    }
}
