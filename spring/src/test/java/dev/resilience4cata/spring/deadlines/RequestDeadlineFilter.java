package dev.resilience4cata.spring.deadlines;

import dev.resilience4cata.Deadline;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// tag::spring-request-deadline-filter[]
@Component
public class RequestDeadlineFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("X-Request-Timeout");   // milliseconds, sent by the caller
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
// end::spring-request-deadline-filter[]
