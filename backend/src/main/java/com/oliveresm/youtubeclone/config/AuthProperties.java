package com.oliveresm.youtubeclone.config;

import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param firebaseProjectId expected audience of the tokens, and last part of their issuer
 * @param adminFirebaseUids Firebase UIDs of the admins; empty means that nobody is admin
 * @param jwkSetUri where the public keys that sign the tokens are published
 */
@ConfigurationProperties("app.auth")
public record AuthProperties(String firebaseProjectId, Set<String> adminFirebaseUids, String jwkSetUri) {

    private static final Pattern PROJECT_ID = Pattern.compile("[a-z][a-z0-9-]{4,28}[a-z0-9]");

    public AuthProperties {
        // A missing variable can arrive here as the literal text "${FIREBASE_PROJECT_ID}"
        if (firebaseProjectId == null || !PROJECT_ID.matcher(firebaseProjectId).matches()) {
            throw new IllegalArgumentException("FIREBASE_PROJECT_ID is missing or is not a valid project ID");
        }
        adminFirebaseUids = adminFirebaseUids == null
                ? Set.of()
                : adminFirebaseUids.stream()
                        .map(String::strip)
                        .filter(uid -> !uid.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
    }

    String issuer() {
        return "https://securetoken.google.com/" + firebaseProjectId;
    }
}
