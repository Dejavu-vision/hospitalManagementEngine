package com.curamatrix.hsm.config;

import com.curamatrix.hsm.context.TenantContext;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Intercepts all requests and sets tenant context from JWT claims.
 * Reuses Claims already parsed by JwtAuthenticationFilter when present.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // Skip tenant context for public endpoints
        String path = request.getRequestURI();
        if (isPublicEndpoint(path)) {
            log.debug("Skipping tenant context for public endpoint: {}", path);
            return true;
        }

        Claims claims = (request.getAttribute("hsm.jwtClaims") instanceof Claims cachedClaims)
                ? cachedClaims
                : null;
        if (claims == null) {
            String token = extractToken(request);
            if (token != null) {
                try {
                    claims = jwtUtil.getAllClaims(token);
                } catch (Exception e) {
                    log.error("Failed to extract tenant from token", e);
                }
            }
        }

        if (claims != null) {
            Object rawTenantId = claims.get("tenantId");
            Long tenantId = null;
            if (rawTenantId instanceof Number number) {
                tenantId = number.longValue();
            } else if (rawTenantId != null) {
                tenantId = Long.parseLong(rawTenantId.toString());
            }
            String tenantKey = claims.get("tenantKey", String.class);

            if (tenantId != null) {
                TenantContext.setTenantId(tenantId);
                TenantContext.setTenantKey(tenantKey);
                log.debug("Tenant context set from JWT: tenantId={}, tenantKey={}", tenantId, tenantKey);
            }
        }

        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, 
                                Object handler, Exception ex) {
        TenantContext.clear();
    }

    private String extractToken(HttpServletRequest request) {
        // 1. Try Authorization header (all normal requests)
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        // 2. Fall back to ?token= query param (SSE EventSource connections)
        String tokenParam = request.getParameter("token");
        if (StringUtils.hasText(tokenParam)) {
            return tokenParam;
        }
        return null;
    }

    private boolean isPublicEndpoint(String path) {
        return path.startsWith("/api/auth/") ||
               path.startsWith("/swagger-ui") ||
               path.startsWith("/v3/api-docs") ||
               path.startsWith("/api/super-admin/tenants") && path.contains("register");
    }
}
