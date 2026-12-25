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

        // Drop legacy non-uk_ unique constraints on walk_in_token_sequence and blocked_tokens,
        // then guarantee the per-doctor composite unique constraints exist so ON CONFLICT never fails.
        dropAllUniqueConstraints("walk_in_token_sequence");
        dropAllUniqueConstraints("blocked_tokens");
        dropAllUniqueConstraints("departments");
        ensurePerDoctorUniqueConstraints();
        ensureDepartmentUniqueConstraint();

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

        // Ensure prescriptions.medicine_id allows NULL for custom medicines (ddl-auto: update never drops NOT NULL)
        ensurePrescriptionMedicineNullable();

        // Ensure lab_services.category accepts all extended ServiceCategory enum values
        ensureLabServiceCategoryColumn();

        // Ensure roles.name accepts newly added RoleName enum values (e.g. ROLE_NURSE, ROLE_PHARMACIST)
        ensureRolesEnumConstraint();

        // Ensure PostgreSQL trigram GIN indexes exist for fast search/autocomplete
        ensurePostgresTrigramIndexes();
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

    private void ensurePrescriptionMedicineNullable() {
        String[] nullableCols = {"medicine_id", "dosage", "frequency", "duration_days"};
        for (String col : nullableCols) {
            try {
                jdbc.execute("ALTER TABLE prescriptions ALTER COLUMN " + col + " DROP NOT NULL");
                log.info("SchemaConstraintMigration: ensured prescriptions.{} is nullable", col);
            } catch (Exception e) {
                log.debug("SchemaConstraintMigration: prescriptions.{} alter skipped: {}", col, e.getMessage());
            }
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
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema = current_schema() AND table_name = 'role_pages' AND column_name = 'tenant_id'",
                Integer.class);

            if (count != null && count > 0) {
                jdbc.execute("ALTER TABLE role_pages DROP COLUMN IF EXISTS tenant_id");
                log.info("SchemaConstraintMigration: dropped legacy column 'role_pages.tenant_id'");
            }
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: could not inspect/drop 'role_pages.tenant_id': {}", e.getMessage());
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
                "SELECT constraint_name, constraint_type FROM information_schema.table_constraints " +
                "WHERE table_schema = current_schema() AND table_name = ?",
                (rs) -> {
                    log.debug("SchemaConstraintMigration: table='{}' constraint='{}' type='{}'",
                            table, rs.getString("constraint_name"), rs.getString("constraint_type"));
                }, table);
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: could not list constraints for '{}': {}", table, e.getMessage());
        }
    }

    private void dropAllUniqueConstraints(String table) {
        try {
            var constraints = jdbc.queryForList(
                "SELECT constraint_name FROM information_schema.table_constraints " +
                "WHERE table_schema = current_schema() AND table_name = ? AND constraint_type = 'UNIQUE'",
                String.class, table);

            for (String name : constraints) {
                // Keep Hibernate's tenant+doctor+date / tenant+token constraints intact if already named cleanly
                if (name.startsWith("uk_")) continue;
                try {
                    jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT IF EXISTS " + name);
                    log.info("SchemaConstraintMigration: dropped UNIQUE constraint '{}' on '{}'", name, table);
                } catch (Exception e) {
                    log.debug("SchemaConstraintMigration: could not drop '{}' on '{}': {}", name, table, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: error processing table '{}': {}", table, e.getMessage());
        }
    }

    private void ensurePerDoctorUniqueConstraints() {
        try {
            jdbc.execute("DELETE FROM walk_in_token_sequence a USING walk_in_token_sequence b " +
                    "WHERE a.id < b.id AND a.appointment_date = b.appointment_date " +
                    "AND a.tenant_id = b.tenant_id AND a.doctor_id = b.doctor_id");
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: walk_in_token_sequence dedup skipped: {}", e.getMessage());
        }
        ensureUniqueConstraint("walk_in_token_sequence",
                "uk_walk_in_token_seq_date_tenant_doc",
                "appointment_date, tenant_id, doctor_id");
        ensureUniqueConstraint("blocked_tokens",
                "uk_blocked_tokens_num_date_tenant_doc",
                "token_number, appointment_date, tenant_id, doctor_id");
    }

    private void ensureUniqueConstraint(String table, String constraintName, String columns) {
        try {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.table_constraints " +
                    "WHERE table_schema = current_schema() AND table_name = ? AND constraint_name = ?",
                    Integer.class, table, constraintName);
            if (count == null || count == 0) {
                jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraintName + " UNIQUE (" + columns + ")");
                log.info("SchemaConstraintMigration: added UNIQUE constraint '{}' on '{}' ({})",
                        constraintName, table, columns);
            }
        } catch (Exception e) {
            log.warn("SchemaConstraintMigration: could not add '{}' on '{}': {}",
                    constraintName, table, e.getMessage());
        }
    }

    /**
     * Ensures discount breakdown columns exist on the billings table.
     */
    private void ensureBillingDiscountColumns() {
        addColumnIfMissing("billings", "section_discounts",    "VARCHAR(1000)");
        addColumnIfMissing("billings", "discount_approved_by", "VARCHAR(100)");
        addColumnIfMissing("billings", "discount_feedback",    "VARCHAR(500)");
        addColumnIfMissing("billings", "discount_approved",    "BOOLEAN NOT NULL DEFAULT TRUE");
    }

    private void addColumnIfMissing(String table, String column, String definition) {
        try {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + column + " " + definition);
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: could not ensure column '{}.{}': {}", table, column, e.getMessage());
        }
    }

    private void ensureDepartmentUniqueConstraint() {
        try {
            jdbc.update("UPDATE departments SET is_active = TRUE WHERE is_active IS NULL");
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: departments is_active backfill skipped: {}", e.getMessage());
        }
        ensureUniqueConstraint(
                "departments",
                "uk_department_name_tenant",
                "name, tenant_id"
        );
    }

    private void ensureRolesEnumConstraint() {
        try {
            java.util.List<String> checkConstraints = jdbc.queryForList(
                    "SELECT conname FROM pg_constraint WHERE conrelid = 'roles'::regclass AND contype = 'c'",
                    String.class
            );
            for (String c : checkConstraints) {
                jdbc.execute("ALTER TABLE roles DROP CONSTRAINT IF EXISTS \"" + c + "\"");
                log.info("SchemaConstraintMigration: dropped check constraint {} on roles", c);
            }
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: roles check constraint cleanup skipped: {}", e.getMessage());
        }
    }

    private void ensurePostgresTrigramIndexes() {
        try {
            jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
        } catch (Exception e) {
            log.debug("SchemaConstraintMigration: pg_trgm extension creation skipped: {}", e.getMessage());
            return;
        }
        String[] ddlStatements = {
            "CREATE INDEX IF NOT EXISTS idx_patient_fullname_trgm ON patients USING gin ((LOWER(first_name || ' ' || COALESCE(last_name, ''))) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_patient_phone_trgm ON patients USING gin (phone gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_patient_code_trgm ON patients USING gin (LOWER(patient_code) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_med_name_trgm ON medicines USING gin (LOWER(name) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_med_generic_trgm ON medicines USING gin (LOWER(COALESCE(generic_name, '')) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_labsvc_name_trgm ON lab_services USING gin (LOWER(service_name) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_labsvc_code_trgm ON lab_services USING gin (LOWER(service_code) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_invmaster_name_trgm ON investigation_masters USING gin (LOWER(name) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_invmaster_code_trgm ON investigation_masters USING gin (LOWER(code) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_hospinv_name_trgm ON hospital_investigations USING gin (LOWER(name) gin_trgm_ops)",
            "CREATE INDEX IF NOT EXISTS idx_hospinv_code_trgm ON hospital_investigations USING gin (LOWER(local_code) gin_trgm_ops)"
        };
        for (String ddl : ddlStatements) {
            try {
                jdbc.execute(ddl);
            } catch (Exception e) {
                log.debug("SchemaConstraintMigration: index DDL skipped ({}): {}", ddl, e.getMessage());
            }
        }
    }
}
