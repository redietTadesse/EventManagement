package com.aicc.eventmanagement.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.DriverManager;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DefenseDatabaseConfigurationTest {
    @Test
    void restartKeepsOnlyTheNamedSyntheticVendorAccountAndRotatesItsPassword() throws Exception {
        var encoder = new BCryptPasswordEncoder(4);
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:defense_account_setup");
             var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TABLE users (
                        username VARCHAR(60) PRIMARY KEY, email VARCHAR(100), role VARCHAR(15),
                        password_hash VARCHAR(255), is_active BOOLEAN, token_version INTEGER
                    )
                    """);
            try (var insert = connection.prepareStatement("INSERT INTO users VALUES (?, ?, 'VENDOR', ?, TRUE, 0)")) {
                for (var account : Map.of(
                        "test_vendor1", "vendor@example.test",
                        "defense_cedar_av", "cedar_av@aicc-defense.example.invalid",
                        "defense_ripple_av", "ripple_av@another.example.test",
                        "defense_unlisted", "unlisted@aicc-defense.example.invalid").entrySet()) {
                    insert.setString(1, account.getKey());
                    insert.setString(2, account.getValue());
                    insert.setString(3, encoder.encode("old fixture password"));
                    insert.executeUpdate();
                }
            }

            ReflectionTestUtils.invokeMethod(DefenseDatabaseConfiguration.class, "secureAccounts", connection,
                    Map.of("test_vendor1", "updated fixture password"), encoder);

            try (var result = sql.executeQuery("SELECT username, is_active, password_hash FROM users ORDER BY username")) {
                int checked = 0;
                while (result.next()) {
                    String username = result.getString("username");
                    boolean permitted = username.equals("test_vendor1") || username.equals("defense_cedar_av");
                    assertThat(result.getBoolean("is_active")).as(username).isEqualTo(permitted);
                    if (permitted) assertThat(encoder.matches("updated fixture password", result.getString("password_hash"))).isTrue();
                    checked++;
                }
                assertThat(checked).isEqualTo(4);
            }
        }
    }
}
