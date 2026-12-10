package com.curamatrix.hsm.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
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
            try {
                Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM roles", Integer.class);
                if (count != null && count > 0) {
                    log.info("Database already seeded ({} roles found), skipping.", count);
                    return;
                }
            } catch (Exception e) {
                // Table doesn't exist yet — Hibernate just created it, seed now
                log.info("Roles table is empty, seeding database...");
            }

            try (Connection conn = dataSource.getConnection()) {
                ScriptUtils.executeSqlScript(conn, new ClassPathResource("data.sql"));
                log.info("Database seeded successfully from data.sql");
            } catch (Exception e) {
                log.error("Failed to seed database: {}", e.getMessage(), e);
            }
        };
    }
}
