package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.config.AwsProperties;
import com.oliveresm.youtubeclone.config.UploadProperties;
import com.oliveresm.youtubeclone.config.UploadProperties.VideoLimits;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import tools.jackson.databind.json.JsonMapper;

class PresignedPostSignerTests {

    /** Calculated outside this project, with the hmac module of Python over the same policy. */
    private static final String EXPECTED_SIGNATURE = "2cb015bf5aa285e66d2f83bdf5e07114e320738a15d7ecaee68767ab025dc126";

    private static final VideoLimits LIMITS = new VideoLimits(Duration.ofMinutes(15), DataSize.ofGigabytes(1));

    @Test
    void signatureMatchesAnIndependentCalculation() {
        UploadPermission permission =
                sign(AwsSessionCredentials.create("test-key-id", "test-secret", "test-token"));

        assertThat(new String(Base64.getDecoder().decode(permission.fields().get("policy"))))
                .isEqualTo("{\"expiration\":\"2026-03-17T10:15:00.000Z\",\"conditions\":["
                        + "{\"bucket\":\"test-raw\"},[\"content-length-range\",1,1073741824],"
                        + "{\"key\":\"raw/7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11.mp4\"},"
                        + "{\"Content-Type\":\"video/mp4\"},{\"success_action_status\":\"201\"},"
                        + "{\"x-amz-meta-upload-deadline\":\"1773748800\"},"
                        + "{\"x-amz-meta-max-duration-seconds\":\"900\"},"
                        + "{\"x-amz-algorithm\":\"AWS4-HMAC-SHA256\"},"
                        + "{\"x-amz-credential\":\"test-key-id/20260317/us-east-1/s3/aws4_request\"},"
                        + "{\"x-amz-date\":\"20260317T100000Z\"},{\"x-amz-security-token\":\"test-token\"}]}");
        assertThat(permission.fields().get("x-amz-signature")).isEqualTo(EXPECTED_SIGNATURE);
        assertThat(permission.url()).isEqualTo("https://test-raw.s3.us-east-1.amazonaws.com/");
        assertThat(permission.expiresAt()).isEqualTo("2026-03-17T10:15:00Z");
    }

    @Test
    void credentialsWithoutSessionTokenSendNoToken() {
        UploadPermission permission = sign(AwsBasicCredentials.create("test-key-id", "test-secret"));

        assertThat(permission.fields()).doesNotContainKey("x-amz-security-token");
        assertThat(new String(Base64.getDecoder().decode(permission.fields().get("policy"))))
                .doesNotContain("security-token");
    }

    @Test
    void textFormHidesTheFields() {
        UploadPermission permission =
                sign(AwsSessionCredentials.create("test-key-id", "test-secret", "test-token"));

        assertThat(permission.toString())
                .doesNotContain(permission.fields().get("policy"), EXPECTED_SIGNATURE, "test-token", "test-key-id");
    }

    private static UploadPermission sign(AwsCredentials credentials) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("x-amz-meta-upload-deadline", "1773748800");
        metadata.put("x-amz-meta-max-duration-seconds", "900");
        var properties = new UploadProperties(
                3, LIMITS, LIMITS, Duration.ofHours(2), Duration.ofHours(10),
                Duration.ofMinutes(15), Duration.ofHours(1), Duration.ofHours(2));
        return new PresignedPostSigner(
                        StaticCredentialsProvider.create(credentials),
                        new AwsProperties("us-east-1", "test-raw", "test-processed"),
                        properties,
                        JsonMapper.builder().build())
                .sign(
                        "raw/7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11.mp4",
                        LIMITS.maxFileSize().toBytes(),
                        metadata,
                        Instant.parse("2026-03-17T10:00:00.999Z"));
    }
}
