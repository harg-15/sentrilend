package com.sentrilend.web;

import com.sentrilend.ratelimit.RedisRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;

/**
 * Rate-limits specific write endpoints against a misbehaving or
 * retry-storming client. Backed by Redis rather than an in-memory counter,
 * so the limit is a real fleet-wide cap that holds across multiple app
 * instances behind a load balancer, not "N per second per instance."
 * Limits are per-route, not per-user — the goal is protecting the endpoint
 * and what backs it (the DB connection pool, the ingestion pipeline), not
 * fairness between callers.
 */
// Right after CorrelationIdFilter and before the security filters. Without an
// order it runs last, so requests with no valid login would never be counted.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Map<String, Long> LIMITED_ROUTES = Map.of(
            "/api/auth/login", 10L,
            "/api/repayments", 50L,
            "/api/settlements/batch", 5L
    );

    private final RedisRateLimiter rateLimiter;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain filterChain) throws ServletException, IOException {
        Long permitsPerSecond = "POST".equalsIgnoreCase(request.getMethod())
                ? LIMITED_ROUTES.get(request.getRequestURI())
                : null;

        if (permitsPerSecond != null && !rateLimiter.tryAcquire(request.getRequestURI(), permitsPerSecond)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Too many requests, try again shortly\"}");
            return;
        }

        filterChain.doFilter(request, response);
    }
}
