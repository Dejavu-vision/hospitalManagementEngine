package com.curamatrix.hsm.config;

import com.curamatrix.hsm.repository.TenantRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.lang.NonNull;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Simplified JWT filter — extracts role-based authorities only.
 * No permission authorities in the token anymore.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final ObjectProvider<TenantRepository> tenantRepositoryProvider;
    private final ObjectProvider<CacheManager> cacheManagerProvider;

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_SUSPENDED = "SUSPENDED";
    private static final String STATUS_OFFBOARDED = "OFFBOARDED";

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        try {
            String jwt = extractJwtFromRequest(request);

            if (StringUtils.hasText(jwt) && SecurityContextHolder.getContext().getAuthentication() == null) {
                Claims claims = jwtUtil.getAllClaims(jwt);
                request.setAttribute("hsm.jwtClaims", claims);
                String username = claims.getSubject();

                // Authorities = role names (e.g. ROLE_ADMIN, ROLE_DOCTOR)
                List<?> authorityClaims = claims.get("authorities", List.class);
                List<SimpleGrantedAuthority> authorities = authorityClaims == null
                        ? Collections.emptyList()
                        : authorityClaims.stream()
                            .map(String::valueOf)
                            .map(SimpleGrantedAuthority::new)
                            .collect(Collectors.toList());

                if (username != null && !username.isBlank()) {
                    boolean isSuperAdmin = authorities.stream()
                            .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
                    String uri = request.getRequestURI();
                    boolean isBypassPath = uri != null && (uri.startsWith("/api/auth/") || uri.startsWith("/api/public/"));
                    Object tenantIdObj = claims.get("tenantId");

                    if (!isSuperAdmin && !isBypassPath && tenantIdObj != null) {
                        Long tenantId = Long.valueOf(tenantIdObj.toString());
                        String tenantStatus = getTenantStatus(tenantId);
                        if (!STATUS_ACTIVE.equals(tenantStatus)) {
                            String msg = STATUS_OFFBOARDED.equals(tenantStatus)
                                    ? "Hospital account has been offboarded. Access is disabled."
                                    : "Hospital account is suspended. Please contact support.";
                            log.info("Blocked active JWT for inactive tenant: tenantId={}, status={}, user={}, uri={}",
                                    tenantId, tenantStatus, username, uri);
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json");
                            response.getWriter().write(
                                    "{\"timestamp\":\"" + java.time.Instant.now() + "\"," +
                                    "\"status\":401,\"error\":\"Unauthorized\"," +
                                    "\"message\":\"" + msg + "\"," +
                                    "\"path\":\"" + (uri != null ? uri.replace("\"", "") : "") + "\"}");
                            return;
                        }
                    }

                    UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(username, null, authorities);
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
        } catch (Exception e) {
            log.error("Cannot set user authentication", e);
        }

        filterChain.doFilter(request, response);
    }

    private String getTenantStatus(Long tenantId) {
        CacheManager cacheManager = cacheManagerProvider.getIfAvailable();
        Cache cache = cacheManager != null ? cacheManager.getCache(CacheConfig.CACHE_TENANT_ACTIVE) : null;
        if (cache != null) {
            String cachedStatus = cache.get(tenantId, String.class);
            if (cachedStatus != null) {
                return cachedStatus;
            }
        }

        TenantRepository tenantRepository = tenantRepositoryProvider.getIfAvailable();
        if (tenantRepository == null) {
            return STATUS_ACTIVE;
        }

        String status = tenantRepository.findById(tenantId)
                .map(tenant -> {
                    if (Boolean.TRUE.equals(tenant.getOffboarded())) {
                        return STATUS_OFFBOARDED;
                    }
                    return Boolean.TRUE.equals(tenant.getIsActive()) ? STATUS_ACTIVE : STATUS_SUSPENDED;
                })
                .orElse(STATUS_SUSPENDED);

        if (cache != null) {
            cache.put(tenantId, status);
        }
        return status;
    }

    private String extractJwtFromRequest(HttpServletRequest request) {
        // 1. Try Authorization header (all normal requests)
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        // 2. Fall back to ?token= query param (SSE EventSource connections —
        //    the browser's native EventSource API cannot set custom headers)
        String tokenParam = request.getParameter("token");
        if (StringUtils.hasText(tokenParam)) {
            return tokenParam;
        }
        return null;
    }
}
