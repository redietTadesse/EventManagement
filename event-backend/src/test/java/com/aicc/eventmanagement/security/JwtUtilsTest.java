package com.aicc.eventmanagement.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class JwtUtilsTest {

    @Test
    void usesTheOneDayDefaultWhenExpirationPropertyIsMissing() {
        String secret = "local-test-secret-at-least-thirty-two-bytes";
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("test", Map.of("jwt.secret", secret)));
            context.register(JwtUtils.class);
            context.refresh();

            Instant before = Instant.now();
            String token = context.getBean(JwtUtils.class).generateJwtToken("applicant", "VENDOR");
            Date expiration = Jwts.parser()
                    .verifyWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload()
                    .getExpiration();

            assertThat(expiration.toInstant()).isBetween(
                    before.plusMillis(86_400_000).minusSeconds(1),
                    Instant.now().plusMillis(86_400_000).plusSeconds(1));
        }
    }
}
