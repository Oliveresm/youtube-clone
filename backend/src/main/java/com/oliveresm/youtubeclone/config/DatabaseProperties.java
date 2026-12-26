package com.oliveresm.youtubeclone.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Only checks the connection values: Spring Boot reads the same properties to connect. The messages never include a
 * value, because one of them is the password.
 */
@ConfigurationProperties("spring.datasource")
public record DatabaseProperties(String url, String username, String password) {

    public DatabaseProperties {
        if (url == null || !url.startsWith("jdbc:postgresql://")) {
            throw new IllegalArgumentException("DB_URL is missing or is not a PostgreSQL JDBC URL");
        }
        requireValue(username, "DB_USERNAME");
        requireValue(password, "DB_PASSWORD");
    }

    @Override
    public String toString() {
        return "DatabaseProperties[hidden]";
    }

    private static void requireValue(String value, String variable) {
        // A missing variable can arrive here as the literal text "${DB_PASSWORD}"
        if (value == null || value.isBlank() || value.equals("${" + variable + "}")) {
            throw new IllegalArgumentException(variable + " is missing");
        }
    }
}
