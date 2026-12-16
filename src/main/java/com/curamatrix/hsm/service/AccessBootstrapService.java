package com.curamatrix.hsm.service;

import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.RoleName;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Seeds default pages and role→page mappings on startup.
 * No permissions layer — only pages.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccessBootstrapService {

    private final RoleRepository roleRepository;
    private final UiPageRepository uiPageRepository;
    private final RolePageRepository rolePageRepository;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void bootstrapAccess() {
        seedRoles();
        seedPages();
        seedRolePages();
        log.info("Access-control bootstrap completed (simplified page-based)");
    }

    private void seedRoles() {
        for (RoleName rn : RoleName.values()) {
            if (roleRepository.findByName(rn).isEmpty()) {
                roleRepository.save(Role.builder().name(rn).build());
            }
        }
    }

    private void seedPages() {
        upsertPage("ADMIN_DASHBOARD", "/admin/dashboard", "Admin Dashboard");
        upsertPage("ADMIN_USERS", "/admin/users", "User Management");
        upsertPage("ADMIN_ROLES", "/admin/roles", "Role Management");
        upsertPage("ADMIN_PAGES", "/admin/pages", "Page Management");
        upsertPage("ADMIN_SETTINGS", "/admin/settings", "Hospital Settings");
        upsertPage("LAB_SERVICES", "/admin/services", "Service Catalog");
        upsertPage("DOCTOR_DASHBOARD", "/doctor/dashboard", "Doctor Dashboard");
        upsertPage("DOCTOR_PRESCRIPTION", "/doctor/prescriptions", "Prescription");
        upsertPage("DOCTOR_PATIENTS", "/doctor/patients", "My Patients");
        upsertPage("RECEPTIONIST_APPOINTMENTS", "/receptionist/appointments", "Appointments");
        upsertPage("RECEPTIONIST_PATIENTS", "/receptionist/patients", "Patient Registration");
        upsertPage("RECEPTIONIST_BILLING", "/receptionist/billing", "Billing");
        upsertPage("RECEPTIONIST_QUEUE", "/reception/queue", "Queue Management");
        upsertPage("LAB_DASHBOARD", "/lab/dashboard", "Lab Dashboard");
        upsertPage("LAB_CATALOG", "/lab/investigations", "Hospital Investigations");
        upsertPage("LAB_CATEGORIES", "/lab/categories", "Lab Categories");
        upsertPage("LAB_TEMPLATE_BUILDER", "/lab/templates", "Investigation Templates");
    }

    private void upsertPage(String pageKey, String route, String displayName) {
        UiPage page = uiPageRepository.findByPageKey(pageKey)
                .orElse(UiPage.builder().pageKey(pageKey).build());
        page.setRoute(route);
        page.setDisplayName(displayName);
        page.setIsActive(true);
        uiPageRepository.save(page);
    }

    private void seedRolePages() {
        Map<String, UiPage> pageMap = uiPageRepository.findAll().stream()
                .collect(Collectors.toMap(UiPage::getPageKey, p -> p));

        // Admin gets all admin + lab config pages
        assignRolePages(RoleName.ROLE_ADMIN, Set.of(
                "ADMIN_DASHBOARD", "ADMIN_USERS", "ADMIN_ROLES", "ADMIN_PAGES",
                "ADMIN_SETTINGS", "LAB_SERVICES", "LAB_CATALOG", "LAB_CATEGORIES", "LAB_TEMPLATE_BUILDER"
        ), pageMap);

        // Doctor gets doctor pages
        assignRolePages(RoleName.ROLE_DOCTOR, Set.of(
                "DOCTOR_DASHBOARD", "DOCTOR_PRESCRIPTION", "DOCTOR_PATIENTS"
        ), pageMap);

        // Receptionist gets receptionist pages
        assignRolePages(RoleName.ROLE_RECEPTIONIST, Set.of(
                "RECEPTIONIST_APPOINTMENTS",
                "RECEPTIONIST_PATIENTS", "RECEPTIONIST_BILLING", "RECEPTIONIST_QUEUE"
        ), pageMap);

        // Lab staff gets lab dashboard and lab config pages
        assignRolePages(RoleName.ROLE_LAB_STAFF, Set.of(
                "LAB_DASHBOARD", "LAB_CATALOG", "LAB_CATEGORIES", "LAB_TEMPLATE_BUILDER"
        ), pageMap);

        // Nurse & Pharmacist default pages
        assignRolePages(RoleName.ROLE_NURSE, Set.of("RECEPTIONIST_PATIENTS"), pageMap);
        assignRolePages(RoleName.ROLE_PHARMACIST, Set.of("RECEPTIONIST_PATIENTS"), pageMap);

        // Super Admin gets everything
        assignRolePages(RoleName.ROLE_SUPER_ADMIN, pageMap.keySet(), pageMap);
    }

    private void assignRolePages(RoleName roleName, Set<String> pageKeys, Map<String, UiPage> pageMap) {
        Role role = roleRepository.findByName(roleName).orElse(null);
        if (role == null) return;

        List<String> existingKeys = rolePageRepository.findActivePageKeysByRoleId(role.getId());
        Set<String> existingSet = Set.copyOf(existingKeys);

        for (String key : pageKeys) {
            if (!existingSet.contains(key) && pageMap.containsKey(key)) {
                rolePageRepository.save(RolePage.builder()
                        .role(role)
                        .page(pageMap.get(key))
                        .build());
            }
        }
    }
}
