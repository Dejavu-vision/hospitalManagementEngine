package com.curamatrix.hsm.security;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.enums.RoleName;
import com.curamatrix.hsm.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SecurityAndValidationRegressionTest {

    private final SecurityAccessHelper accessGuard = new SecurityAccessHelper();
    private final GlobalExceptionHandler exceptionHandler = new GlobalExceptionHandler();

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private void authenticate(String email, String role, Long tenantId) {
        var auth = new UsernamePasswordAuthenticationToken(
                email, null, List.of(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(auth);
        if (tenantId != null) {
            TenantContext.setTenantId(tenantId);
        }
    }

    @Test
    void verifySameTenant_blocksCrossTenantAccessForHospitalAdmin() {
        authenticate("admin@hosp1.com", "ROLE_ADMIN", 1L);
        assertDoesNotThrow(() -> accessGuard.verifySameTenant(1L, "patient"));
        assertThrows(AccessDeniedException.class, () -> accessGuard.verifySameTenant(2L, "patient"));
    }

    @Test
    void verifySameTenant_allowsSuperAdminAcrossTenants() {
        authenticate("super@curamatrix.com", "ROLE_SUPER_ADMIN", null);
        assertDoesNotThrow(() -> accessGuard.verifySameTenant(1L, "patient"));
        assertDoesNotThrow(() -> accessGuard.verifySameTenant(2L, "patient"));
    }

    @Test
    void assertCanManageRoles_blocksHospitalAdminFromSuperAdminEscalation() {
        authenticate("admin@hosp1.com", "ROLE_ADMIN", 1L);
        assertThrows(AccessDeniedException.class,
                () -> accessGuard.assertCanManageRole(RoleName.ROLE_SUPER_ADMIN));
        assertThrows(AccessDeniedException.class,
                () -> accessGuard.assertCanManageRoles(Set.of(RoleName.ROLE_DOCTOR, RoleName.ROLE_SUPER_ADMIN)));
        assertDoesNotThrow(() -> accessGuard.assertCanManageRole(RoleName.ROLE_RECEPTIONIST));
    }

    @Test
    void sanitizeFilename_stripsTraversalAndUnsafeCharacters() {
        assertEquals("._._etc_passwd", SecurityAccessHelper.sanitizeFilename("../../../etc/passwd"));
        assertEquals("._win.ini", SecurityAccessHelper.sanitizeFilename("..\\..\\win.ini"));
        assertEquals("report_2026-final.pdf", SecurityAccessHelper.sanitizeFilename("report 2026/final.pdf".replace("report 2026/", "")));
        assertEquals("document", SecurityAccessHelper.sanitizeFilename("   "));
    }

    @Test
    void genericExceptionHandler_doesNotLeakInternalExceptionClass() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/test");
        ResponseEntity<Map<String, Object>> resp = exceptionHandler.handleGenericException(
                new RuntimeException("java.sql.SQLException: internal table users"), req);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, resp.getStatusCode());
        assertNotNull(resp.getBody());
        String msg = String.valueOf(resp.getBody().get("message"));
        assertFalse(msg.contains("SQLException"));
        assertFalse(msg.contains("RuntimeException"));
    }
}
