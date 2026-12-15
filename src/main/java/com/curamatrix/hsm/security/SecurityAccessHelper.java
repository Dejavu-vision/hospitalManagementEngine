package com.curamatrix.hsm.security;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.enums.RoleName;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Collection;

/**
 * Centralized tenant and role-boundary guard for services and @PreAuthorize expressions.
 */
@Component("accessGuard")
public class SecurityAccessHelper {

    public boolean isSuperAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> RoleName.ROLE_SUPER_ADMIN.name().equals(a.getAuthority()));
    }

    public Long requireTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required for this operation.");
        }
        return tenantId;
    }

    /**
     * Verifies that a resource belongs to the caller's tenant unless the caller is SUPER_ADMIN.
     */
    public void verifySameTenant(Long entityTenantId, String resourceName) {
        if (isSuperAdmin()) {
            return;
        }
        Long callerTenantId = requireTenantId();
        if (entityTenantId == null || !callerTenantId.equals(entityTenantId)) {
            throw new AccessDeniedException(
                    "Access denied: " + resourceName + " does not belong to your hospital.");
        }
    }

    /**
     * Prevents non-SUPER_ADMIN users from assigning or revoking ROLE_SUPER_ADMIN.
     */
    public void assertCanManageRole(RoleName targetRole) {
        if (targetRole == RoleName.ROLE_SUPER_ADMIN && !isSuperAdmin()) {
            throw new AccessDeniedException("Only Super Admin can assign or revoke ROLE_SUPER_ADMIN.");
        }
    }

    public void assertCanManageRoles(Collection<RoleName> targetRoles) {
        if (targetRoles == null || isSuperAdmin()) {
            return;
        }
        if (targetRoles.contains(RoleName.ROLE_SUPER_ADMIN)) {
            throw new AccessDeniedException("Only Super Admin can assign or revoke ROLE_SUPER_ADMIN.");
        }
    }

    /**
     * Sanitizes an uploaded filename to prevent path traversal and unsafe characters.
     */
    public static String sanitizeFilename(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return "document";
        }
        // Strip any directory components (Windows or POSIX)
        String base = originalFilename.replace('\\', '/');
        int lastSlash = base.lastIndexOf('/');
        if (lastSlash >= 0) {
            base = base.substring(lastSlash + 1);
        }
        base = base.replaceAll("\\.\\.+", ".").replaceAll("[^a-zA-Z0-9._-]", "_");
        if (base.isBlank() || ".".equals(base) || "..".equals(base)) {
            return "document";
        }
        return base.length() > 180 ? base.substring(base.length() - 180) : base;
    }
}
