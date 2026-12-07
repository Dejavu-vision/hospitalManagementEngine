package com.curamatrix.hsm.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * One-time schema migration: drops legacy unique constraints that were replaced
 * by per-doctor-scoped constraints in the per-doctor token sequence fix.
 *
 * Safe to run repeatedly — each DROP is guarded by an existence check.
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class SchemaConstraintMigration implements CommandLineRunner {

    private final JdbcTemplate jdbc;

    @Override
    public void run(String... args) {
        // Log all current constraints on walk_in_token_sequence so we know exact names
        logConstraints("walk_in_token_sequence");
        logConstraints("blocked_tokens");

        // Drop all non-PRIMARY unique constraints on walk_in_token_sequence
        // then let Hibernate recreate the correct (date, tenant_id, doctor_id) one
        dropAllUniqueConstraints("walk_in_token_sequence");
        dropAllUniqueConstraints("blocked_tokens");

        // Clean up legacy PENDING_ACCEPTANCE appointments to CHECKED_IN
        cleanupPendingAcceptanceAppointments();

        // Ensure billing discount breakdown columns exist (idempotent — safe to run every startup)
        ensureBillingDiscountColumns();

        // Ensure tenant branding columns (signature and TEXT logo)
        ensureTenantBrandingColumns();

        // Drop legacy tenant_id column from role_pages if it exists
        dropTenantIdFromRolePages();

        // Ensure staff_chat_messages.recipient_id allows NULL for group messages
        ensureStaffChatColumns();

        // Ensure lab_services.category accepts all extended ServiceCategory enum values
        ensureLabServiceCategoryColumn();
    }

    private void ensureLabServiceCategoryColumn() {
        try {
            jdbc.execute("ALTER TABLE lab_services DROP CONSTRAINT IF EXISTS lab_services_category_check");
            log.info("SchemaConstraintMigration: ensured lab_services_category_check constraint is dropped (PostgreSQL)");
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: postgres lab_services check drop skipped: {}", e.getMessage());
        }
        try {
            jdbc.execute("ALTER TABLE lab_services ALTER COLUMN category TYPE VARCHAR(50)");
        } catch (Exception e) {
            try {
                jdbc.execute("ALTER TABLE lab_services MODIFY COLUMN category VARCHAR(50) NOT NULL");
                log.info("SchemaConstraintMigration: modified lab_services.category to VARCHAR(50) (MySQL)");
            } catch (Exception ex) {
                log.debug("SchemaConstraintMigration: lab_services.category alter skipped: {}", ex.getMessage());
            }
        }
    }

    private void ensureStaffChatColumns() {
        try {
            jdbc.execute("ALTER TABLE staff_chat_messages ALTER COLUMN recipient_id DROP NOT NULL");
            log.info("SchemaConstraintMigration: ensured staff_chat_messages.recipient_id is nullable");
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: staff_chat_messages alter skipped: {}", e.getMessage());
        }
    }

    private void ensureTenantBrandingColumns() {
        try {
            jdbc.execute("ALTER TABLE tenants ADD COLUMN IF NOT EXISTS signature TEXT");
            log.info("SchemaConstraintMigration: ensured tenants.signature column exists");
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not add column tenants.signature: {}", e.getMessage());
        }

        try {
            jdbc.execute("ALTER TABLE tenants ALTER COLUMN logo TYPE TEXT");
            log.info("SchemaConstraintMigration: ensured tenants.logo is TEXT");
        } catch (Exception e) {
            try {
                jdbc.execute("ALTER TABLE tenants MODIFY COLUMN logo TEXT");
                log.info("SchemaConstraintMigration: modified tenants.logo to TEXT (MySQL syntax)");
            } catch (Exception ex) {
                log.debug("SchemaConstraintMigration: logo column alter skipped: {}", ex.getMessage());
            }
        }
    }

    private void dropTenantIdFromRolePages() {
        try {
            Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'role_pages' AND COLUMN_NAME = 'tenant_id'",
                Integer.class);

            if (count != null && count > 0) {
                jdbc.execute("ALTER TABLE `role_pages` DROP COLUMN `tenant_id`");
                log.info("SchemaConstraintMigration: dropped legacy column 'role_pages.tenant_id'");
            }
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not drop legacy column 'role_pages.tenant_id': {}", e.getMessage());
        }
    }

    private void cleanupPendingAcceptanceAppointments() {
        try {
            int updatedAppts = jdbc.update(
                "UPDATE appointments SET status = 'CHECKED_IN' WHERE status = 'PENDING_ACCEPTANCE'"
            );
            log.info("SchemaConstraintMigration: successfully cleaned up {} legacy appointments from PENDING_ACCEPTANCE to CHECKED_IN", updatedAppts);
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not clean up PENDING_ACCEPTANCE appointments: {}", e.getMessage());
        }

        try {
            int updatedNewLogs = jdbc.update(
                "UPDATE appointment_status_log SET new_status = 'CHECKED_IN' WHERE new_status = 'PENDING_ACCEPTANCE'"
            );
            int updatedPrevLogs = jdbc.update(
                "UPDATE appointment_status_log SET previous_status = 'CHECKED_IN' WHERE previous_status = 'PENDING_ACCEPTANCE'"
            );
            log.info("SchemaConstraintMigration: successfully cleaned up {}/{} legacy appointment status logs from PENDING_ACCEPTANCE to CHECKED_IN", 
                updatedNewLogs, updatedPrevLogs);
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not clean up PENDING_ACCEPTANCE logs: {}", e.getMessage());
        }
    }

    private void logConstraints(String table) {
        try {
            jdbc.query(
                "SELECT CONSTRAINT_NAME, CONSTRAINT_TYPE FROM information_schema.TABLE_CONSTRAINTS " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                (rs) -> {
                    log.info("SchemaConstraintMigration: table='{}' constraint='{}' type='{}'",
                            table, rs.getString("CONSTRAINT_NAME"), rs.getString("CONSTRAINT_TYPE"));
                }, table);
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not list constraints for '{}': {}", table, e.getMessage());
        }
    }

    private void dropAllUniqueConstraints(String table) {
        try {
            // Find all UNIQUE constraints (not PRIMARY KEY) on this table
            var constraints = jdbc.queryForList(
                "SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND CONSTRAINT_TYPE = 'UNIQUE'",
                String.class, table);

            for (String name : constraints) {
                try {
                    jdbc.execute("ALTER TABLE `" + table + "` DROP INDEX `" + name + "`");
                    log.info("SchemaConstraintMigration: dropped UNIQUE index '{}' on '{}'", name, table);
                } catch (Exception e) {
                    log.warn("SchemaConstraintMigration: could not drop '{}' on '{}': {}", name, table, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: error processing table '{}': {}", table, e.getMessage());
        }
    }

    /**
     * Ensures discount breakdown columns exist on the billings table.
     * Checks information_schema before altering — completely safe to run on every startup.
     * This permanently fixes the case where Flyway V16 hasn't run on the target DB.
     */
    private void ensureBillingDiscountColumns() {
        addColumnIfMissing("billings", "section_discounts",   "VARCHAR(1000) NULL");
        addColumnIfMissing("billings", "discount_approved_by","VARCHAR(100) NULL");
        addColumnIfMissing("billings", "discount_feedback",   "VARCHAR(500) NULL");
        addColumnIfMissing("billings", "discount_approved",   "BOOLEAN NOT NULL DEFAULT TRUE");
    }

    private void addColumnIfMissing(String table, String column, String definition) {
        try {
            Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                Integer.class, table, column);

            if (count == null || count == 0) {
                jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
                log.info("SchemaConstraintMigration: added missing column '{}.{}'", table, column);
            } else {
                log.debug("SchemaConstraintMigration: column '{}.{}' already exists — skipping", table, column);
            }
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not ensure column '{}.{}': {}", table, column, e.getMessage());
        }
    }
}
