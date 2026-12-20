package com.aicc.eventmanagement.config;

import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Sets up the dedicated database and demo accounts used for a defense run.
 *
 * <p>This setup refuses to run against any schema other than {@code aicc_defense}. It applies
 * the account changes together, so a failed update cannot leave only some demo accounts ready.
 */
@Configuration(proxyBeanMethods = false)
@Profile("defense")
public class DefenseDatabaseConfiguration {
    private static final Set<String> FIXTURE_VENDORS = Set.of("cedar_av", "ripple_av", "atlas_av", "luma_av",
            "signal_av", "horizon_av", "woven_photo", "terrace_food");


    @Bean
    FlywayMigrationStrategy defenseMigrationStrategy(Environment environment) {
        var encoder = new BCryptPasswordEncoder();
        Map<String, String> passwords = new LinkedHashMap<>();
        passwords.put("test_admin", requireSecret(environment, "DEFENSE_ADMIN_PASSWORD"));
        passwords.put("test_coordinator", requireSecret(environment, "DEFENSE_COORDINATOR_PASSWORD"));
        passwords.put("test_client1", requireSecret(environment, "DEFENSE_CLIENT_PASSWORD"));
        passwords.put("test_vendor1", requireSecret(environment, "DEFENSE_VENDOR_PASSWORD"));
        var secrets = new HashSet<>(passwords.values());
        secrets.add(requireSecret(environment, "JWT_SECRET"));
        if (secrets.size() != passwords.size() + 1) {
            throw new IllegalStateException("Defense role passwords and JWT_SECRET must all differ.");
        }

        return flyway -> {
            var dataSource = flyway.getConfiguration().getDataSource();
            try (var connection = dataSource.getConnection()) {
                if (!"MySQL".equals(connection.getMetaData().getDatabaseProductName())
                        || !"aicc_defense".equals(connection.getCatalog())) {
                    throw new IllegalStateException("The defense profile requires the dedicated MySQL schema aicc_defense.");
                }
                flyway.migrate();
                secureAccounts(connection, passwords, encoder);
            } catch (SQLException ex) {
                throw new IllegalStateException("Could not prepare the defense database accounts.", ex);
            }
        };
    }

    private static String requireSecret(Environment environment, String name) {
        String value = environment.getRequiredProperty(name);
        if (!value.matches("[A-Za-z0-9+/=_-]{32,64}")) {
            throw new IllegalStateException(name + " must contain 32 to 64 randomly generated characters.");
        }
        return value;
    }

    private static void secureAccounts(Connection connection, Map<String, String> passwords,
                                       PasswordEncoder encoder) throws SQLException {
        connection.setAutoCommit(false);
        try {
            var accounts = new LinkedHashMap<>(passwords);
            try (var fixtures = connection.prepareStatement("""
                    SELECT username, email FROM users WHERE role = 'VENDOR' AND email LIKE '%@aicc-defense.example.invalid'
                    """); var rows = fixtures.executeQuery()) {
                while (rows.next()) {
                    String username = rows.getString("username");
                    String key = username.startsWith("defense_") ? username.substring("defense_".length()) : "";
                    if (FIXTURE_VENDORS.contains(key) && (key + "@aicc-defense.example.invalid").equals(rows.getString("email"))) {
                        accounts.put(username, passwords.get("test_vendor1"));
                    }
                }
            }
            applyAccountSettings(connection, accounts, encoder);
            connection.commit();
        } catch (SQLException | RuntimeException ex) {
            connection.rollback();
            throw ex;
        }
    }

    private static void applyAccountSettings(Connection connection, Map<String, String> passwords,
                                             PasswordEncoder encoder) throws SQLException {
        String placeholders = String.join(", ", Collections.nCopies(passwords.size(), "?"));
        try (var disable = connection.prepareStatement("""
                     UPDATE users SET is_active = false, token_version = token_version + 1
                     WHERE is_active = true AND username NOT IN (%s)
                     """.formatted(placeholders));
             var find = connection.prepareStatement("SELECT password_hash FROM users WHERE username = ? FOR UPDATE");
             var replace = connection.prepareStatement("""
                     UPDATE users SET password_hash = ?, token_version = token_version + 1
                     WHERE username = ?
                     """)) {
            int parameter = 1;
            for (String username : passwords.keySet()) {
                disable.setString(parameter++, username);
            }
            disable.executeUpdate();

            for (var account : passwords.entrySet()) {
                find.setString(1, account.getKey());
                try (var row = find.executeQuery()) {
                    if (!row.next()) {
                        throw new IllegalStateException("Missing defense seed account: " + account.getKey());
                    }
                    if (encoder.matches(account.getValue(), row.getString("password_hash"))) {
                        continue;
                    }
                }
                replace.setString(1, encoder.encode(account.getValue()));
                replace.setString(2, account.getKey());
                replace.executeUpdate();
            }
        }
    }
}
