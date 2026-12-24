package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.AwsProperties;
import com.oliveresm.youtubeclone.config.UploadProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs S3 presigned POSTs by hand with SigV4, as validated in spikes/spike2-java. Policy conditions:
 * docs/architecture.md section 8. It never contacts S3.
 */
@Component
class PresignedPostSigner {

    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter EXPIRATION =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final AwsCredentialsProvider credentialsProvider;
    private final String region;
    private final String bucket;
    private final Duration expiry;
    private final JsonMapper json;

    PresignedPostSigner(
            AwsCredentialsProvider credentialsProvider, AwsProperties aws, UploadProperties uploads, JsonMapper json) {
        this.credentialsProvider = credentialsProvider;
        this.region = aws.region();
        this.bucket = aws.rawBucket();
        this.expiry = uploads.permissionExpiry();
        this.json = json;
    }

    /** @param metadata {@code x-amz-meta-*} fields that S3 must store with the file */
    UploadPermission sign(String key, long maxBytes, Map<String, String> metadata, Instant now) {
        AwsCredentials credentials = credentialsProvider.resolveCredentials();
        String date = DATE.format(now);
        Instant expiresAt = now.truncatedTo(ChronoUnit.SECONDS).plus(expiry);

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("key", key);
        fields.put("Content-Type", "video/mp4");
        fields.put("success_action_status", "201");
        fields.putAll(metadata);
        fields.put("x-amz-algorithm", ALGORITHM);
        fields.put("x-amz-credential", credentials.accessKeyId() + "/" + date + "/" + region + "/s3/aws4_request");
        fields.put("x-amz-date", DATE_TIME.format(now));
        if (credentials instanceof AwsSessionCredentials session) {
            fields.put("x-amz-security-token", session.sessionToken());
        }

        String policy = policy(fields, maxBytes, expiresAt);
        fields.put("policy", policy);
        fields.put("x-amz-signature", signature(credentials.secretAccessKey(), date, policy));
        return new UploadPermission("https://" + bucket + ".s3." + region + ".amazonaws.com/", fields, expiresAt);
    }

    /** Requires the exact value of every field, so the browser cannot change, add or leave out any. */
    private String policy(Map<String, String> fields, long maxBytes, Instant expiresAt) {
        List<Object> conditions = new ArrayList<>();
        conditions.add(Map.of("bucket", bucket));
        conditions.add(List.of("content-length-range", 1, maxBytes));
        fields.forEach((name, value) -> conditions.add(Map.of(name, value)));

        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("expiration", EXPIRATION.format(expiresAt));
        policy.put("conditions", conditions);
        return Base64.getEncoder().encodeToString(json.writeValueAsBytes(policy));
    }

    private String signature(String secretKey, String date, String policy) {
        byte[] key = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        key = hmac(key, region);
        key = hmac(key, "s3");
        key = hmac(key, "aws4_request");
        return HexFormat.of().formatHex(hmac(key, policy));
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
