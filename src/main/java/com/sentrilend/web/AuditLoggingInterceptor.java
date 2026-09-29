package com.sentrilend.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

/**
 * Logs who did what on every mutating request (method, path, principal,
 * outcome), once the response is known. Read-only requests are skipped —
 * volume without audit value.
 */
@Slf4j
@Component
public class AuditLoggingInterceptor implements HandlerInterceptor {

    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                 Object handler, Exception ex) {
        if (!MUTATING_METHODS.contains(request.getMethod())) {
            return;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String principal = (auth != null && auth.isAuthenticated()) ? auth.getName() : "anonymous";

        log.info("audit method={} path={} principal={} status={}",
                request.getMethod(), request.getRequestURI(), principal, response.getStatus());
    }
}
