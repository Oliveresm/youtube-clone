package com.oliveresm.youtubeclone.config;

import jakarta.servlet.DispatcherType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/** Access levels of docs/api-contract.md section 1. */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class SecurityConfig {

    /** Google account with a verified email. A valid token without this role is treated as a visitor. */
    public static final String ROLE_USER = "ROLE_USER";

    public static final String ROLE_ADMIN = "ROLE_ADMIN";

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, SecurityProblemHandler problems, AuthProperties properties) throws Exception {
        return http
                .authorizeHttpRequests(authorize -> authorize
                        // Internal error dispatch only: without it, a 404 or a 500 would turn into a 401
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        // Public endpoints, one by one
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness").permitAll()
                        .requestMatchers(HttpMethod.GET, "/videos", "/videos/{id}").permitAll()
                        .requestMatchers(HttpMethod.POST, "/videos/{id}/views").permitAll()
                        .requestMatchers("/admin/**").hasAuthority(ROLE_ADMIN)
                        .anyRequest().hasAuthority(ROLE_USER))
                .oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(authenticationConverter(properties)))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // The token travels in a header, never in a cookie, so CSRF does not apply
                .csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .build();
    }

    @Bean
    JwtDecoder jwtDecoder(AuthProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()),
                // The default validators accept a token without expiration
                new JwtClaimValidator<Instant>("exp", Objects::nonNull),
                new JwtClaimValidator<List<String>>(
                        "aud", audience -> audience != null && audience.contains(properties.firebaseProjectId())),
                new JwtClaimValidator<String>("sub", subject -> subject != null && !subject.isBlank())));
        return decoder;
    }

    private static JwtAuthenticationConverter authenticationConverter(AuthProperties properties) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> authorities(jwt, properties));
        return converter;
    }

    private static Collection<GrantedAuthority> authorities(Jwt jwt, AuthProperties properties) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        if (isVerifiedGoogleAccount(jwt)) {
            authorities.add(new SimpleGrantedAuthority(ROLE_USER));
            if (properties.adminFirebaseUids().contains(jwt.getSubject())) {
                authorities.add(new SimpleGrantedAuthority(ROLE_ADMIN));
            }
        }
        return authorities;
    }

    private static boolean isVerifiedGoogleAccount(Jwt jwt) {
        return Boolean.TRUE.equals(jwt.getClaim("email_verified"))
                && jwt.getClaim("firebase") instanceof Map<?, ?> firebase
                && "google.com".equals(firebase.get("sign_in_provider"));
    }
}
