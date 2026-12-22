package com.aicc.eventmanagement.security;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Sets which API routes are public, which require sign-in, and which browser requests are allowed.
 *
 * <p>Defense mode can close selected public routes while leaving the normal route rules unchanged.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    @Value("${cors.allowed-origins:http://localhost:3000,http://localhost:5173}")
    private String allowedOriginsProp;
    @Value("${app.defense.restrict-public-routes:false}")
    private boolean restrictPublicRoutes;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtFilter() {
        FilterRegistrationBean<JwtAuthFilter> registrationBean = new FilterRegistrationBean<>(jwtAuthFilter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .authorizeHttpRequests(auth -> {
                        // Pre-flight requests must never require auth, otherwise
                        // browsers report "CORS header missing" with status 403
                    auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
                    if (restrictPublicRoutes) {
                        auth.requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                                .requestMatchers(HttpMethod.GET, "/api/v1/vendors/service-categories").permitAll()
                                .requestMatchers("/api/auth/**", "/api-docs/**", "/swagger-ui/**",
                                        "/swagger-ui.html", "/v3/api-docs/**").denyAll()
                                .requestMatchers(HttpMethod.POST, "/api/v1/vendors/apply",
                                        "/api/v1/vendor-applications",
                                        "/api/v1/vendor-applications/fayda/start",
                                        "/api/v1/vendor-applications/verify-email",
                                        "/api/v1/vendor-applications/resend-verification").denyAll()
                                .anyRequest().authenticated();
                        return;
                    }
                    auth
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/email-test/status").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/email-test").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/vendors/apply").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/vendor-applications/fayda/start",
                                "/api/v1/vendor-applications/verify-email",
                                "/api/v1/vendor-applications/resend-verification").permitAll()
                        // Public vendor application form. Only the POST on the collection is open;
                        // listing and approve/reject stay ADMIN-only via @PreAuthorize.
                        .requestMatchers(HttpMethod.POST, "/api/v1/vendor-applications").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/vendors/service-categories").permitAll()
                        .requestMatchers("/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                        .anyRequest().authenticated();
                })
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        // Origins come from application.properties: cors.allowed-origins (comma-separated).
        // Explicit origins (no "*") so allowCredentials(true) is legal.
        List<String> origins = Arrays.stream(allowedOriginsProp.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        config.setAllowedOrigins(origins);
        // PATCH is required for /api/v1/inquiries/{id}/accept and /reject.
        // Missing PATCH here is what caused:
        //   OPTIONS .../accept -> 403 + "CORS header 'Access-Control-Allow-Origin' missing"
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of(
                "Authorization",
                "Content-Type",
                "Accept",
                "Origin",
                "X-Requested-With",
                "Access-Control-Request-Method",
                "Access-Control-Request-Headers"
        ));
        config.setExposedHeaders(List.of("Authorization"));
        // Set true if the frontend uses fetch({ credentials: "include" }) / axios withCredentials.
        // With explicit allowedOrigins this is safe. If you don't use cookies, it is harmless.
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
