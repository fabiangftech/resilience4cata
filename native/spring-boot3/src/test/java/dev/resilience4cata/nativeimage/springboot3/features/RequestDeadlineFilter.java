package dev.resilience4cata.nativeimage.springboot3.features;

import dev.resilience4cata.Deadline;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The Spring Boot guide's request deadline filter ({@code docs/en/guides/spring-policies.md#feature-deadlines}), for
 * {@code /features/deadline/} only: the other tests of the application share its beans.
 */
@Component
public class RequestDeadlineFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/features/deadline/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(FeatureApi.TIMEOUT_HEADER);   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        try {
            Deadline.after(allowed).call(() -> {
                chain.doFilter(request, response);   // the controller, and every protected call it makes
                return null;
            });
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {   // never: with two checked exceptions, call() declares their common type
            throw new ServletException(e);
        }
    }
}
