package com.oliveresm.youtubeclone;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Stands in for Firebase: signs tokens with a key generated on the spot and publishes its public part on
 * localhost, so the real decoder runs without internet.
 */
public final class FirebaseTokens {

    public static final String PROJECT_ID = "test-project";
    public static final String ADMIN_UID = "admin-uid";
    public static final String USER_UID = "user-uid";

    private static final String KEY_ID = "test-key";
    private static final RSAKey KEY = newKey();
    // Same key id, but its public part is never published
    private static final RSAKey FORGED_KEY = newKey();
    private static final String JWK_SET_URI = publish(KEY);

    private FirebaseTokens() {}

    public static void configure(DynamicPropertyRegistry registry) {
        registry.add("app.auth.firebase-project-id", () -> PROJECT_ID);
        registry.add("app.auth.admin-firebase-uids", () -> ADMIN_UID);
        registry.add("app.auth.jwk-set-uri", () -> JWK_SET_URI);
    }

    /** Token of a Google account with a verified email. */
    public static String user() {
        return with(claims -> {});
    }

    public static String admin() {
        return with(claims -> claims.subject(ADMIN_UID));
    }

    /** A valid user token with some claims changed. */
    public static String with(Consumer<JWTClaimsSet.Builder> changes) {
        return sign(KEY, changes);
    }

    public static String forged() {
        return sign(FORGED_KEY, claims -> {});
    }

    private static String sign(RSAKey key, Consumer<JWTClaimsSet.Builder> changes) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer("https://securetoken.google.com/" + PROJECT_ID)
                .audience(PROJECT_ID)
                .subject(USER_UID)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600)))
                .claim("email", "user@example.com")
                .claim("email_verified", true)
                .claim("firebase", Map.of("sign_in_provider", "google.com"));
        changes.accept(claims);

        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(KEY_ID)
                .build();
        SignedJWT token = new SignedJWT(header, claims.build());
        try {
            token.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return token.serialize();
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(KEY_ID).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String publish(RSAKey key) {
        byte[] body = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        try {
            HttpServer server =
                    HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return "http://localhost:" + server.getAddress().getPort() + "/jwks";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
