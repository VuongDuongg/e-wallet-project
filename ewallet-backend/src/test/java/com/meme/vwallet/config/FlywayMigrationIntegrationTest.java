package com.meme.vwallet.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class FlywayMigrationIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Flyway applied V1 schema, V2 system wallet, and V3 dev demo accounts cleanly")
    void flywayAppliedMigrationsAndSeedInTestContext() {
        List<String> versions = jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history WHERE version IS NOT NULL AND success = TRUE ORDER BY installed_rank",
                String.class
        );
        assertThat(versions).containsExactly("1", "2", "3");

        Integer systemCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE id = 1 AND phone_number = '0000000000'",
                Integer.class
        );
        assertThat(systemCount).isEqualTo(1);
    }

    @Test
    @DisplayName("Prod Flyway locations (db/migration only) creates schema and system wallet without demo users")
    void flywayProdLocations_excludesDemoAccounts() {
        Flyway prodFlyway = Flyway.configure()
                .dataSource("jdbc:h2:mem:prod_flyway_verify;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "")
                .locations("classpath:db/migration")
                .load();

        var result = prodFlyway.migrate();
        assertThat(result.migrationsExecuted).isEqualTo(2);

        JdbcTemplate prodJdbc = new JdbcTemplate(prodFlyway.getConfiguration().getDataSource());
        Integer totalUsers = prodJdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        Integer systemWallet = prodJdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE id = 1", Integer.class);
        assertThat(totalUsers).isEqualTo(1);
        assertThat(systemWallet).isEqualTo(1);
    }
}
