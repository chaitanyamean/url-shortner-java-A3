package com.url_shortner.project.interceptor;

import com.url_shortner.project.service.RateLimitingService;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Slf4j
@RequiredArgsConstructor
public class RateLimitInterceptor extends OncePerRequestFilter {

    private final RateLimitingService rateLimitingService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        long startTime = System.currentTimeMillis();

        String requestURI = request.getRequestURI();
        String method = request.getMethod();

        String key = null;

        if (requestURI.equals("/shorten") && "POST".equalsIgnoreCase(method)) {
            org.springframework.security.core.Authentication authentication = org.springframework.security.core.context.SecurityContextHolder
                    .getContext().getAuthentication();
            if (authentication != null && authentication.isAuthenticated()
                    && !"anonymousUser".equals(authentication.getPrincipal())) {
                key = "user_" + authentication.getName();
            }
            // If authentication is null, we pass through (let Security handle it)
        } else if (requestURI.startsWith("/redirect") && "GET".equalsIgnoreCase(method)) {
            key = getClientIp(request);
        }

        if (key != null) {
            Bucket bucket = rateLimitingService.resolveBucket(key);
            ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
            if (probe.isConsumed()) {
                response.addHeader("X-Rate-Limit-Remaining", String.valueOf(probe.getRemainingTokens()));
            } else {
                long waitForRefill = probe.getNanosToWaitForRefill() / 1_000_000_000;
                response.addHeader("X-Rate-Limit-Retry-After-Seconds", String.valueOf(waitForRefill));
                response.sendError(HttpStatus.TOO_MANY_REQUESTS.value(), "You have exhausted your API Request Quota");

                long duration = System.currentTimeMillis() - startTime;
                log.info("Middleware [RateLimitInterceptor] logic took {} ms (BLOCKED)", duration);

                return; // Stop the chain
            }
        }

        // Proceed with the request
        long duration = System.currentTimeMillis() - startTime;
        log.info("Middleware [RateLimitInterceptor] logic took {} ms (ALLOWED)", duration);

        filterChain.doFilter(request, response);
    }

    private String getClientIp(HttpServletRequest request) {
        String xfHeader = request.getHeader("X-Forwarded-For");
        if (xfHeader == null) {
            return request.getRemoteAddr();
        }
        return xfHeader.split(",")[0];
    }
}
