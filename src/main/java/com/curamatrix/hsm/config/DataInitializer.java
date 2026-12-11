package com.curamatrix.hsm.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.sql.Connection;

@Configuration
@RequiredArgsConstructor
@Slf4j
public class DataInitializer {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Bean
    CommandLineRunner seedDatabase() {
        return args -> {
            // Check tenants — the first meaningful table seeded after roles
            try {
                Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tenants", Integer.class);
                if (count != null && count > 0) {
                    log.info("Database already seeded ({} tenants found), skipping.", count);
                    return;
                }
            } catch (Exception e) {
                log.info("Checking tenants failed ({}), attempting seed anyway.", e.getMessage());
            }

            log.info("Seeding database from data.sql...");
            try (Connection conn = dataSource.getConnection()) {
                ScriptUtils.executeSqlScript(
                        conn,
                        new EncodedResource(new ClassPathResource("data.sql")),
                        true,   // continueOnError — don't stop on a single statement failure
                        false,  // ignoreFailedDrops
                        ScriptUtils.DEFAULT_COMMENT_PREFIXES,
                        ScriptUtils.DEFAULT_STATEMENT_SEPARATOR,
                        ScriptUtils.DEFAULT_BLOCK_COMMENT_START_DELIMITER,
                        ScriptUtils.DEFAULT_BLOCK_COMMENT_END_DELIMITER
                );
                log.info("Database seeded successfully.");
            } catch (Exception e) {
                log.error("Failed to seed database: {}", e.getMessage(), e);
            }
        };
    }
}
